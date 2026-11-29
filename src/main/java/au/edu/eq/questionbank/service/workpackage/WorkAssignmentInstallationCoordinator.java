package au.edu.eq.questionbank.service.workpackage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.ApplicationVersion;
import au.edu.eq.questionbank.ManagedAssetPublicationLock;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.SqliteContributorAssignmentVisibilityRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.service.workpackage.SqliteContributorAssignmentSessionRepository.LocalIds;
import au.edu.eq.questionbank.service.workpackage.SubjectReconciliationReview.Key;
import au.edu.eq.questionbank.service.workpackage.WorkAssignmentArchiveStager.StagedAssignment;

/**
 * Installs coordinator-issued whole-Exam assignments into a contributor
 * installation.
 *
 * <p>
 * Installation uses a private validated archive, verified staged assets,
 * non-overwriting filesystem publication and one SQLite transaction for graph
 * insertion and immutable session registration.
 *
 * <p>
 * A shared data-root lock serialises both Subject and assignment publication
 * and recovery. A committed assignment session is the durable completion marker
 * used by the publication journal.
 *
 * <p>
 * An installed assignment is selected automatically. Re-importing the same
 * assignment and package does not reapply the original baseline over subsequent
 * contributor work.
 *
 * <p>
 * This service does not implement Dashboard controls or ordinary capture writer
 * restrictions. Those must use the persisted assignment selection and mutation
 * guard.
 */
public final class WorkAssignmentInstallationCoordinator {

	private final ApplicationConfig config;
	private final SqliteDatabase database;
	private final WorkAssignmentArchiveStager stager;
	private final WorkAssignmentPublicationJournal journal;
	private final SqliteContributorAssignmentSessionRepository sessions;

	/**
	 * Creates an installer for the configured contributor data root.
	 *
	 * @param config application filesystem configuration
	 * @throws NullPointerException if config is null
	 */
	public WorkAssignmentInstallationCoordinator(ApplicationConfig config) {
		this.config = Objects.requireNonNull(config, "config");
		database = new SqliteDatabase(config.databasePath());
		stager = new WorkAssignmentArchiveStager(config);
		journal = new WorkAssignmentPublicationJournal(config);
		sessions = new SqliteContributorAssignmentSessionRepository(database);
	}

	/**
	 * Installs or safely reactivates a validated whole-Exam assignment.
	 *
	 * <p>
	 * New installations publish their verified graph and baseline through the
	 * existing managed-asset recovery protocol. Reimporting an unchanged,
	 * previously removed assignment reuses its existing graph and evidence.
	 *
	 * <p>
	 * Submitted assignments cannot be reopened for capture. Reimporting a
	 * previously installed package never overwrites locally captured work. A new
	 * assignment installs its complete authoritative baseline after any submitted
	 * or explicitly removed unchanged predecessor has been disposed; historical
	 * reconciliation is not consulted.
	 *
	 * @param incomingArchive coordinator-issued .examwork archive
	 * @return installation result, including replay and recovery information
	 * @throws IOException          if validation, managed-asset publication or
	 *                              recovery fails
	 * @throws SQLException         if installation or contributor state cannot be
	 *                              persisted
	 * @throws NullPointerException if incomingArchive is null
	 */
	public Result install(Path incomingArchive) throws IOException, SQLException {
		Objects.requireNonNull(incomingArchive, "incomingArchive");
		Path source = incomingArchive.toAbsolutePath().normalize();
		Path root = config.dataRoot().resolve(".assignment-install-staging");
		if (source.startsWith(root) || source.startsWith(config.dataRoot().resolve(".subject-import-staging"))) {
			throw new IOException("Cannot import directly from private assignment staging");
		}
		try (var lock = ManagedAssetPublicationLock.acquire(config.dataRoot())) {
			stagingRoot();
			ManagedAssetPublicationRecovery.recoverPendingForDisposal(config, lock);
			var inspection = new WorkAssignmentPackageInspector().inspect(source, ApplicationVersion.current(),
					SqliteDatabase.latestSchemaVersion());

			// Reject local Subject ownership before terminal-return disposal,
			// predecessor replacement or managed-file publication can begin.
			new WorkAssignmentInstallationAuthority(database).requireInstallable(inspection.manifest());
			UUID assignmentId = inspection.manifest().assignmentId();
			UUID packageId = inspection.manifest().packageId();
			if (new SqliteContributionReturnLedger(database).findLatest(assignmentId).isPresent()) {
				new ContributorAssignmentCorpusDisposalService(database, new ManagedDataLayout(config.dataRoot()))
						.releaseSubmitted(assignmentId, lock);
				throw new IOException("This assignment has already been submitted. "
						+ "It cannot be reopened by importing the original work package.");
			}
			var existing = sessions.find(assignmentId);
			if (existing.isPresent()) {
				ManagedAssetPublicationRecovery.recoverPending(config, lock);
				var installed = existing.orElseThrow();
				requireReplayMatch(installed.packageId(), installed.archiveSha256(), inspection);
				var state = new SqliteContributorAssignmentVisibilityRepository(database).find(assignmentId)
						.orElseThrow(() -> new SQLException("Installed assignment visibility is unavailable"));
				if (state == SqliteContributorAssignmentVisibilityRepository.State.SUBMITTED) {
					throw new IOException("This assignment has already been submitted. "
							+ "It cannot be reopened by importing the original work package.");
				}
				if (state == SqliteContributorAssignmentVisibilityRepository.State.REMOVED) {

					// Reuse the original installation and its assets. Do not overwrite
					// captured data or manufacture a new assignment identity.
					new ContributorAssignmentRemovalService(database).reactivate(assignmentId);
				}
				sessions.select(assignmentId);
				return new Result(assignmentId, packageId, true, false);
			}
			releaseSupersededAssignments(inspection, lock);
			ManagedAssetPublicationRecovery.recoverPending(config, lock);
			return installNew(source, inspection, lock);
		}
	}

	private void releaseSupersededAssignments(WorkAssignmentPackageInspector.Inspection incoming,
			ManagedAssetPublicationLock lock) throws SQLException, IOException {

		// Fail on ambiguous or wrong-origin identities before disposing any
		// predecessor.
		// The graph writer resolves again in its publication transaction.
		try (Connection connection = database.openConnection()) {
			AssignmentIdentityProjection projection = new AssignmentIdentityProjection(connection,
					incoming.manifest().originInstallationId(), incoming.baseline());
			projection.canonicalRecords(incoming.baseline());
			projection.canonicalAssets(incoming.assets());
		}
		UUID incomingAssignmentId = incoming.manifest().assignmentId();
		UUID incomingExamId = incoming.manifest().scope().examIds().getFirst();
		var visibility = new SqliteContributorAssignmentVisibilityRepository(database);
		var disposal = new ContributorAssignmentCorpusDisposalService(database,
				new ManagedDataLayout(config.dataRoot()));
		for (var session : sessions.findAll()) {
			if (session.assignmentId().equals(incomingAssignmentId)
					|| !session.masterInstallationId().equals(incoming.manifest().originInstallationId())
					|| !session.examPortableId().equals(incomingExamId)) {
				continue;
			}
			var state = visibility.find(session.assignmentId())
					.orElseThrow(() -> new SQLException("Installed predecessor visibility is unavailable"));
			switch (state) {
			case SUBMITTED -> disposal.releaseSubmitted(session.assignmentId(), lock);
			case REMOVED -> disposal.releaseRemovedUnchanged(session.assignmentId(), lock);
			case ACTIVE -> throw new PackageFormatException(
					"Another active assignment already owns this Exam. Submit or remove it before installing a replacement.");
			}
		}
	}

	private void deactivateForInstallation(Connection connection) throws SQLException {

		// Only the installer temporarily clears selection, under
		// the caller-owned write transaction. Other connections
		// continue to see the previously committed selection
		// until this transaction commits.
		try (PreparedStatement statement = connection.prepareStatement("""
				UPDATE contributor_assignment_selection
				SET assignment_id = NULL,
				    updated_at = ?
				WHERE singleton_id = 1
				""")) {
			statement.setString(1, Instant.now().toString());
			if (statement.executeUpdate() != 1) {
				throw new SQLException("Contributor selection singleton is missing");
			}
		}
	}

	private Result installNew(Path source, WorkAssignmentPackageInspector.Inspection original,
			ManagedAssetPublicationLock lock) throws IOException, SQLException {
		StagedAssignment staged = stager.stage(source);
		UUID packageId = original.manifest().packageId();
		UUID assignmentId = original.manifest().assignmentId();
		boolean committed = false;
		boolean prepared = false;
		try {
			if (!staged.inspection().archiveSha256().equals(original.archiveSha256())
					|| !staged.inspection().manifest().equals(original.manifest())) {
				throw new IOException("Incoming assignment changed during installation");
			}
			var extraction = new WorkAssignmentAssetExtractor(config).extract(staged);
			journal.prepare(extraction);
			prepared = true;
			try (Connection connection = database.openConnection()) {
				connection.setAutoCommit(false);
				try {
					reserveWriter(connection);
					new WorkAssignmentInstallationAuthority(database).requireInstallable(connection,
							staged.inspection().manifest());

					// Temporarily suspend the previous assignment
					// within this transaction only. A rollback
					// restores its selection automatically.
					deactivateForInstallation(connection);
					journal.publishFiles(packageId);
					Map<Key, Long> installed = new SubjectImportGraphWriter(database).installAssignment(connection,
							extraction);
					LocalIds localIds = localIds(installed, staged.inspection());
					sessions.registerInstalled(connection, staged.inspection(), localIds);
					requireForeignKeys(connection);
					journal.verifyPublished(packageId);

					// Activation commits atomically with the
					// complete graph and immutable session.
					selectInstalledInTransaction(connection, assignmentId);
					connection.commit();
					committed = true;
				} catch (SQLException | IOException | RuntimeException failure) {
					try {
						connection.rollback();
					} catch (SQLException rollbackFailure) {
						failure.addSuppressed(rollbackFailure);
					}
					throw failure;
				}
			}
			boolean cleanupPending = false;
			try {
				journal.recover(packageId, lock);
			} catch (SQLException | IOException cleanupFailure) {

				// The database and installed session already committed.
				// Retain staging for a later recovery attempt.
				cleanupPending = true;
			}
			return new Result(assignmentId, packageId, false, cleanupPending);
		} catch (SQLException | IOException | RuntimeException failure) {
			if (!committed) {
				try {
					Path journalPath = staged.directory().resolve("publication.properties");
					if (prepared || Files.exists(journalPath, LinkOption.NOFOLLOW_LINKS)) {
						journal.recover(packageId, lock);
					} else {
						stager.discard(staged);
					}
				} catch (SQLException | IOException cleanupFailure) {
					failure.addSuppressed(cleanupFailure);
				}
			}
			throw failure;
		}
	}

	private LocalIds localIds(Map<Key, Long> installed, WorkAssignmentPackageInspector.Inspection inspection)
			throws SQLException {
		UUID subject = inspection.manifest().subjectId();
		UUID exam = inspection.manifest().scope().examIds().getFirst();
		var values = inspection.context().values();
		UUID currentSyllabus = UUID.fromString(values.path("current_syllabus_id").asText());
		Long legacySyllabus = null;
		if (values.path("legacy_capture_enabled").asBoolean()) {
			UUID legacyPortableId = UUID.fromString(values.path("legacy_syllabus_id").asText());
			legacySyllabus = requiredLocalId(installed, EntityType.SYLLABUS_VERSION, legacyPortableId);
		}
		return new LocalIds(requiredLocalId(installed, EntityType.SUBJECT, subject),
				requiredLocalId(installed, EntityType.EXAM, exam),
				requiredLocalId(installed, EntityType.SYLLABUS_VERSION, currentSyllabus), legacySyllabus);
	}

	private long requiredLocalId(Map<Key, Long> installed, EntityType type, UUID portableId) throws SQLException {
		Key key = SubjectReconciliationReview.recordKey(type.name(), portableId);
		Long result = installed.get(key);
		if (result == null || result < 1) {
			throw new SQLException("Missing installed assignment identity: " + type + ":" + portableId);
		}
		return result;
	}

	private void requireForeignKeys(Connection connection) throws SQLException {
		try (var statement = connection.createStatement();
				ResultSet result = statement.executeQuery("PRAGMA foreign_key_check")) {
			if (result.next()) {
				throw new SQLException("Assignment installation would commit " + "broken foreign-key relationships");
			}
		}
	}

	private void requireReplayMatch(UUID installedPackageId, String installedArchiveSha256,
			WorkAssignmentPackageInspector.Inspection incoming) throws IOException {
		if (!installedPackageId.equals(incoming.manifest().packageId())
				|| !installedArchiveSha256.equals(incoming.archiveSha256())) {
			throw new IOException("Assignment identity is already installed " + "from a different package");
		}
	}

	private void reserveWriter(Connection connection) throws SQLException {

		// Reserve SQLite's writer before publishing files so that
		// another SQLite writer cannot interleave graph changes.
		try (PreparedStatement statement = connection.prepareStatement("""
				UPDATE installation_identity
				SET installation_id = installation_id
				WHERE singleton_id = 1
				""")) {
			if (statement.executeUpdate() != 1) {
				throw new SQLException("Cannot reserve contributor installation writer");
			}
		}
	}

	private void selectInstalledInTransaction(Connection connection, UUID assignmentId) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("""
				UPDATE contributor_assignment_selection
				SET assignment_id = ?,
				    updated_at = ?
				WHERE singleton_id = 1
				""")) {
			statement.setString(1, assignmentId.toString());
			statement.setString(2, Instant.now().toString());
			if (statement.executeUpdate() != 1) {
				throw new SQLException("Could not activate installed contributor assignment");
			}
		}
	}

	private Path stagingRoot() throws IOException {
		Path dataRoot = config.dataRoot();
		if (!Files.isDirectory(dataRoot, LinkOption.NOFOLLOW_LINKS)) {
			throw new IOException("Contributor data root is not an ordinary directory");
		}
		Path root = dataRoot.resolve(".assignment-install-staging");
		if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
			Files.createDirectory(root);
		}
		if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
			throw new IOException("Contributor assignment staging root is unsafe");
		}
		return root;
	}

	/**
	 * Outcome of a contributor assignment installation attempt.
	 *
	 * @param assignmentId   installed immutable assignment identity
	 * @param packageId      installed archive identity
	 * @param replay         true when an identical assignment was already installed
	 * @param cleanupPending true when the assignment committed but its private
	 *                       recovery evidence could not yet be removed
	 */
	public record Result(UUID assignmentId, UUID packageId, boolean replay, boolean cleanupPending) {

		/**
		 * Validates the required installation result identities.
		 *
		 * @throws NullPointerException if an identity is null
		 */
		public Result {
			Objects.requireNonNull(assignmentId, "assignmentId");
			Objects.requireNonNull(packageId, "packageId");
		}
	}
}
