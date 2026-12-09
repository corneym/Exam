package au.edu.eq.questionbank.service.workpackage;

import static au.edu.eq.questionbank.service.workpackage.SubjectDeletionStore.execute;
import static au.edu.eq.questionbank.service.workpackage.SubjectDeletionStore.exists;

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
import au.edu.eq.questionbank.service.backup.BackupException;

/**
 * Permanently deletes one locally authoritative Exam after a verified full
 * backup.
 */
public final class ExamDeletionService {

	private final ApplicationConfig config;
	private final SqliteDatabase database;
	private final FaultInjector faults;

	/**
	 * Creates a deletion service without accessing managed data.
	 *
	 * @param config application data root
	 */
	public ExamDeletionService(ApplicationConfig config) {
		this(config, _ -> {
		});
	}

	ExamDeletionService(ApplicationConfig config, FaultPoint target, FaultAction action) {
		this(config, point -> {

			// Match the requested checkpoint here so test callbacks need no point
			// parameter and production-only analysis sees its actual dispatch use.
			if (point == target) {
				action.run();
			}
		});
		Objects.requireNonNull(target, "target");
		Objects.requireNonNull(action, "action");
	}

	private ExamDeletionService(ApplicationConfig config, FaultInjector faults) {
		this.config = Objects.requireNonNull(config, "config");
		this.faults = Objects.requireNonNull(faults, "faults");
		database = new SqliteDatabase(config.databasePath());
	}

	/**
	 * Resolves the exact confirmation target and checks local deletion authority.
	 *
	 * @param subjectId Working Subject identifier
	 * @param examId    selected Exam identifier
	 * @return immutable confirmation identity
	 * @throws SQLException if selection, lifecycle, authority or dependencies
	 *                      prohibit deletion
	 */
	public Selection inspect(long subjectId, long examId) throws SQLException {
		try (Connection connection = database.openConnection()) {
			connection.setAutoCommit(false);
			return inspect(connection, subjectId, examId);
		}
	}

	private Selection inspect(Connection connection, long subjectId, long examId) throws SQLException {
		var identities = new SqlitePortableIdentityRepository(database);
		var subject = identities.findByLocalId(connection, EntityType.SUBJECT, subjectId)
				.orElseThrow(() -> new SQLException("The selected Subject no longer exists."));
		var exam = identities.findByLocalId(connection, EntityType.EXAM, examId)
				.orElseThrow(() -> new SQLException("The selected Exam no longer exists."));
		if (new SqliteImportedSubjectAuthorityRepository(database).find(connection, subjectId).isPresent()
				|| new ContributorCorpusScopeResolver(database).resolve(connection, subjectId)
						.context() != ContributorCorpusScope.Context.COORDINATOR
				|| (ContributorCorpusScopeResolver.hasAssignmentEvidence(connection, examId)
						&& !ContributorCorpusScopeResolver.hasIndependentEvidence(connection, EntityType.EXAM,
								exam.portableId().toString()))) {
			throw new SQLException(
					"Exam deletion requires locally authoritative coordinator data. Imported and contributor Exams cannot be deleted here.");
		}
		ExamDeletionStore.requireNoLiveDependencies(connection, examId, exam.portableId());
		try (var query = connection.prepareStatement("""
				SELECT s.subject_name, p.provider_name, e.exam_year, e.exam_name, e.capture_state
				FROM exams e JOIN subjects s ON s.id = e.subject_id JOIN exam_providers p ON p.id = e.provider_id
				WHERE e.id = ? AND s.id = ?
				""")) {
			query.setLong(1, examId);
			query.setLong(2, subjectId);
			try (var row = query.executeQuery()) {
				if (!row.next()) {
					throw new SQLException("The selected Exam does not belong to the Working Subject.");
				}
				if (!"ACTIVE".equals(row.getString(5))) {
					throw new SQLException("Reactivate the completed Exam before deleting it.");
				}
				return new Selection(subjectId, subject.portableId(), row.getString(1), examId, exam.portableId(),
						exam.revisionId(), row.getString(2), row.getInt(3), row.getString(4));
			}
		}
	}

	/**
	 * Revalidates and deletes the confirmed Exam atomically. File cleanup failures
	 * retain a sealed inventory and resume through ordinary startup recovery.
	 *
	 * @param selection previously confirmed Subject and Exam identity
	 * @return full backup path and cleanup status
	 * @throws SQLException    if selection or database deletion fails
	 * @throws IOException     if preflight, backup evidence or managed paths are
	 *                         unsafe
	 * @throws BackupException if the required full backup fails
	 */
	public Result delete(Selection selection) throws SQLException, IOException, BackupException {
		Objects.requireNonNull(selection, "selection");
		UUID operation = UUID.randomUUID();
		Path backupPath;
		try (var lock = ManagedAssetPublicationLock.acquire(config.dataRoot())) {
			ManagedAssetPublicationRecovery.recoverPending(config, lock);
			lock.requireNoPendingPublications();
			try (Connection connection = database.openConnection()) {
				connection.setAutoCommit(false);
				try {

					// Hold the writer reservation across backup and graph deletion.
					execute(connection,
							"UPDATE installation_identity SET installation_id = installation_id WHERE singleton_id = 1");
					if (!selection.equals(inspect(connection, selection.subjectId(), selection.examId()))) {
						throw new SQLException("Exam identity or metadata changed; confirm the current Exam again.");
					}
					var graph = ExamDeletionStore.inventory(connection, selection.subjectId(), selection.examId());
					var assets = new ExamDeletionAssets(config);
					var files = assets.inventory(connection, selection, graph);
					var gate = new SubjectImportBackupGate(config);
					var backup = gate.createVerifiedFullBackup(operation,
							config.dataRoot().resolve("backups/pre-exam-deletion").resolve(operation.toString()));
					backupPath = backup.backupPath();
					faults.reach(FaultPoint.AFTER_BACKUP);
					gate.requireIntact(operation, backup);
					var layout = new ManagedDataLayout(config.dataRoot());
					execute(connection, "INSERT INTO exam_deletions VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'DELETING')",
							operation.toString(), selection.subjectId(), selection.subjectPortableId().toString(),
							selection.subjectName(), selection.examId(), selection.examPortableId().toString(),
							layout.relativePath(assets.examDirectory(selection)), backupPath.toString(),
							backup.archiveSha256(), Instant.now().toString());
					ExamDeletionStore.recordInventory(connection, operation, graph);
					assets.recordInventory(connection, operation, files, backupPath);
					execute(connection, "PRAGMA defer_foreign_keys = ON");
					ExamDeletionStore.deleteGraph(connection, operation);
					faults.reach(FaultPoint.AFTER_GRAPH_DELETE);
					execute(connection, "UPDATE exam_deletions SET state = 'CLEANUP' WHERE operation_id = ?",
							operation.toString());
					if (exists(connection, "PRAGMA foreign_key_check")) {
						throw new SQLException("Exam deletion would leave a live dependency.");
					}
					gate.requireIntact(operation, backup);
					connection.commit();
				} catch (SQLException | IOException | BackupException | RuntimeException failure) {
					try {
						connection.rollback();
					} catch (SQLException rollback) {
						failure.addSuppressed(rollback);
					}
					throw failure;
				}
			}
			try {
				faults.reach(FaultPoint.AFTER_DATABASE_COMMIT);
				var pending = new ExamDeletionAssets(config).recover(lock, faults);
				return new Result(operation, backupPath,
						pending.stream().anyMatch(item -> item.operationId().equals(operation)));
			} catch (IOException | SQLException failure) {
				return new Result(operation, backupPath, true);
			}
		}
	}

	/**
	 * Immutable target bound to persistent identities and the Exam revision.
	 *
	 * @param subjectId         local Subject ID
	 * @param subjectPortableId portable Subject identity
	 * @param subjectName       Subject name
	 * @param examId            local Exam ID
	 * @param examPortableId    portable Exam identity
	 * @param examRevisionId    Exam revision at confirmation
	 * @param providerName      examination provider
	 * @param year              examination year
	 * @param examName          assessment name
	 */
	public record Selection(long subjectId, UUID subjectPortableId, String subjectName, long examId,
			UUID examPortableId, UUID examRevisionId, String providerName, int year, String examName) {
	}

	/**
	 * Committed deletion outcome.
	 *
	 * @param operationId    durable journal identity
	 * @param backupPath     verified full backup
	 * @param cleanupPending whether startup must retry file cleanup
	 */
	public record Result(UUID operationId, Path backupPath, boolean cleanupPending) {
	}

	@FunctionalInterface
	interface FaultAction {

		void run() throws IOException;
	}

	@FunctionalInterface
	interface FaultInjector {

		void reach(FaultPoint point) throws IOException;
	}

	enum FaultPoint {
		AFTER_BACKUP, AFTER_GRAPH_DELETE, AFTER_DATABASE_COMMIT, AFTER_FILE_DELETE
	}
}
