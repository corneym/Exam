package au.edu.eq.questionbank.service.workpackage;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.ManagedAssetPublicationLock;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.repository.sqlite.SqliteImportedSubjectAuthorityRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteSubjectImportLedger;
import au.edu.eq.questionbank.service.backup.BackupException;

/**
 * Deletes one confirmed Subject after a verified full backup, with restartable
 * file cleanup.
 */
public final class SubjectDeletionService {

	private final ApplicationConfig config;
	private final SqliteDatabase database;
	private final FaultInjector faults;

	/**
	 * Creates a deletion service for an application data root.
	 *
	 * @param config managed application configuration
	 */
	public SubjectDeletionService(ApplicationConfig config) {
		this(config, _ -> {
		});
	}

	SubjectDeletionService(ApplicationConfig config, FaultInjector faults) {
		this.config = Objects.requireNonNull(config, "config");
		this.faults = Objects.requireNonNull(faults, "faults");
		database = new SqliteDatabase(config.databasePath());
	}

	/**
	 * Identifies the exact Subject and authority to display for confirmation.
	 *
	 * @param subjectId selected local Subject identifier
	 * @return immutable confirmation identity
	 * @throws SQLException if the Subject is missing or has unresolved assignments
	 */
	public Selection inspect(long subjectId) throws SQLException {
		try (Connection connection = database.openConnection()) {
			connection.setAutoCommit(false);
			return inspect(connection, subjectId);
		}
	}

	/**
	 * Deletes the confirmed Subject. Cancellation belongs before this call. A
	 * database failure rolls back all graph and history changes. After commit,
	 * cleanup failure is reported as pending and resumed on startup or retry.
	 *
	 * @param selection exact previously confirmed Subject identity and authority
	 * @return backup location and cleanup outcome
	 * @throws SQLException    if selection, assignment checks or atomic deletion
	 *                         fail
	 * @throws IOException     if managed paths, backup evidence or recovery are
	 *                         unsafe
	 * @throws BackupException if the full backup cannot be created and verified
	 */
	public Result delete(Selection selection) throws SQLException, IOException, BackupException {
		return delete(selection, null);
	}

	/**
	 * Deletes a confirmed Subject, recovering missing legacy freshness evidence
	 * only from the exact last accepted archive. The archive is revalidated against
	 * immutable package history before any deletion; that history is never
	 * rewritten.
	 *
	 * @param selection        confirmed Subject identity and authority
	 * @param originalSnapshot last accepted archive for a legacy import, otherwise
	 *                         null
	 * @return committed deletion and cleanup outcome
	 * @throws SQLException    if authority, assignments or database integrity
	 *                         prevent deletion
	 * @throws IOException     if archive evidence or managed assets cannot be
	 *                         verified
	 * @throws BackupException if the required full backup fails
	 */
	public Result delete(Selection selection, Path originalSnapshot) throws SQLException, IOException, BackupException {
		Objects.requireNonNull(selection, "selection");
		UUID operation = UUID.randomUUID();
		Path backupPath;
		try (var lock = ManagedAssetPublicationLock.acquire(config.dataRoot())) {
			ManagedAssetPublicationRecovery.recoverPending(config, lock);
			lock.requireNoPendingPublications();
			try (Connection connection = database.openConnection()) {
				connection.setAutoCommit(false);
				try {

					// Reserve the writer before backup so the backed-up graph cannot change
					// between its snapshot and deletion. No graph mutation precedes backup.
					SubjectDeletionStore.execute(connection,
							"UPDATE installation_identity SET installation_id = installation_id WHERE singleton_id = 1");
					if (!selection.equals(inspect(connection, selection.localId()))) {
						throw new SQLException(
								"Subject identity or authority changed; confirm the current Subject again.");
					}
					var graph = SubjectDeletionStore.inventory(connection, selection.localId());
					var authority = new SqliteImportedSubjectAuthorityRepository(database)
							.find(connection, selection.localId()).orElse(null);
					var evidence = authority == null ? null
							: SubjectReinstallation.acceptedEvidence(connection, database, authority, selection.name(),
									originalSnapshot);
					var gate = new SubjectImportBackupGate(config);
					var backup = gate.createVerifiedFullBackup(operation,
							config.dataRoot().resolve("backups/pre-subject-deletion").resolve(operation.toString()));
					backupPath = backup.backupPath();
					faults.reach(FaultPoint.AFTER_BACKUP);
					gate.requireIntact(operation, backup);
					SubjectDeletionStore.execute(connection, """
							INSERT INTO subject_deletions VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'DELETING')
							""", operation.toString(), selection.localId(), selection.portableId().toString(),
							selection.name(), authority == null ? null : authority.originInstallationId().toString(),
							authority == null ? null : authority.originSubjectPortableId().toString(),
							authority == null ? null : authority.latestPackageId().toString(), backupPath.toString(),
							backup.archiveSha256(), Instant.now().toString());
					if (evidence != null) {
						SubjectDeletionStore.execute(connection,
								"INSERT INTO subject_deletion_snapshot_evidence VALUES (?, ?, ?)", operation.toString(),
								evidence.createdAt().toString(), evidence.contentSha256());
					}
					SubjectDeletionStore.recordInventory(connection, operation, graph);
					SubjectDeletionAssets.inventory(connection, new ManagedDataLayout(config.dataRoot()), graph,
							operation, backupPath);
					try (var statement = connection.createStatement()) {
						statement.execute("PRAGMA defer_foreign_keys = ON");
					}
					SubjectDeletionStore.deleteGraph(connection, operation, selection.portableId());
					faults.reach(FaultPoint.AFTER_GRAPH_DELETE);
					SubjectDeletionStore.execute(connection,
							"UPDATE subject_deletions SET state = 'CLEANUP' WHERE operation_id = ?",
							operation.toString());
					if (SubjectDeletionStore.exists(connection, "PRAGMA foreign_key_check")) {
						throw new SQLException("Subject deletion would leave a broken foreign-key reference.");
					}
					gate.requireIntact(operation, backup);
					connection.commit();
				} catch (SQLException | IOException | BackupException | RuntimeException failure) {
					try {
						connection.rollback();
					} catch (SQLException rollbackFailure) {
						failure.addSuppressed(rollbackFailure);
					}
					throw failure;
				}
			}
			try {
				faults.reach(FaultPoint.AFTER_DATABASE_COMMIT);
				var pending = SubjectDeletionAssets.recover(config, lock, faults);
				return new Result(operation, backupPath,
						pending.stream().anyMatch(item -> item.operationId().equals(operation)));
			} catch (IOException | SQLException failure) {
				return new Result(operation, backupPath, true);
			}
		}
	}

	private Selection inspect(Connection connection, long subjectId) throws SQLException {
		var identity = new SqlitePortableIdentityRepository(database)
				.findByLocalId(connection, EntityType.SUBJECT, subjectId)
				.orElseThrow(() -> new SQLException("The selected Subject no longer exists."));
		SubjectDeletionStore.requireNoAssignments(connection, subjectId, identity.portableId());
		var context = new ContributorCorpusScopeResolver(database).resolve(connection, subjectId).context();
		if (context != ContributorCorpusScope.Context.COORDINATOR && context != ContributorCorpusScope.Context.HOD) {
			throw new SQLException(
					"This Subject belongs to contributor assignment history. Use its assignment lifecycle controls.");
		}
		try (var statement = connection.prepareStatement("SELECT subject_name FROM subjects WHERE id = ?")) {
			statement.setLong(1, subjectId);
			try (var row = statement.executeQuery()) {
				if (!row.next()) {
					throw new SQLException("The selected Subject no longer exists.");
				}
				var authority = new SqliteImportedSubjectAuthorityRepository(database).find(connection, subjectId)
						.orElse(null);
				return new Selection(subjectId, identity.portableId(), row.getString(1),
						authority == null ? null : authority.originInstallationId(),
						authority != null && new SqliteSubjectImportLedger(database)
								.findOriginatingSnapshotEvidence(connection, authority.latestPackageId()).isEmpty());
			}
		}
	}

	/**
	 * Exact confirmation target; a null origin denotes local authority.
	 *
	 * @param localId                  local Subject identifier
	 * @param portableId               canonical Subject identity
	 * @param name                     stored Subject name
	 * @param originInstallationId     external authority, or null for local
	 *                                 authority
	 * @param requiresOriginalSnapshot whether legacy evidence requires the exact
	 *                                 last accepted archive
	 */
	public record Selection(long localId, UUID portableId, String name, UUID originInstallationId,
			boolean requiresOriginalSnapshot) {
	}

	/**
	 * A deferred cleanup that does not prevent use of unrelated application data.
	 *
	 * @param operationId durable deletion operation
	 * @param subjectName deleted Subject or Exam label
	 * @param backupPath  verified pre-deletion backup
	 * @param problem     reason exact-file cleanup could not finish
	 */
	public record PendingCleanup(UUID operationId, String subjectName, Path backupPath, String problem) {
	}

	/**
	 * Committed deletion result; pending cleanup resumes through ordinary startup
	 * recovery.
	 *
	 * @param operationId    durable deletion identity
	 * @param backupPath     verified full backup
	 * @param cleanupPending whether managed-file cleanup needs recovery
	 */
	public record Result(UUID operationId, Path backupPath, boolean cleanupPending) {
	}

	@FunctionalInterface
	interface FaultInjector {

		void reach(FaultPoint point) throws IOException;
	}

	enum FaultPoint {
		AFTER_BACKUP, AFTER_GRAPH_DELETE, AFTER_DATABASE_COMMIT, AFTER_FILE_DELETE
	}
}
