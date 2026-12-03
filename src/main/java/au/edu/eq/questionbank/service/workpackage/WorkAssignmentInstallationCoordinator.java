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
import java.util.List;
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
import au.edu.eq.questionbank.service.workpackage.SubjectImportApprovalPlan.Key;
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
 * Changed curriculum may replace retained caches only after every affected
 * assignment has been removed unchanged and no independent Subject data relies
 * on it. Existing disposal recovery retains their immutable baselines and
 * replay evidence; disposed assignments require a newly issued package to
 * resume work.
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
	 * Newly discovered shared-provider equivalences require explicit approval
	 * before installation can proceed.
	 *
	 * @param incomingArchive coordinator-issued .examwork archive
	 * @return installation result, including replay and recovery information
	 * @throws ProviderApprovalRequiredException if a new provider equivalence
	 *                                           requires explicit approval
	 * @throws IOException                       if validation, publication or
	 *                                           recovery fails
	 * @throws SQLException                      if installation or contributor
	 *                                           state cannot be persisted
	 * @throws NullPointerException              if incomingArchive is null
	 */
	public Result install(Path incomingArchive) throws IOException, SQLException {
		return install(incomingArchive, null);
	}

	/**
	 * Installs or safely reactivates a validated whole-Exam assignment using
	 * explicitly approved shared-provider reconciliation evidence.
	 *
	 * <p>
	 * Approval is bound to the exact reviewed archive and provider identities and
	 * revisions. Provider conflicts are checked before predecessor disposal and
	 * revalidated in the installation transaction.
	 *
	 * <p>
	 * Reimporting an unchanged installed package does not overwrite captured
	 * contributor work. Submitted assignments cannot be reopened.
	 *
	 * @param incomingArchive coordinator-issued .examwork archive
	 * @param approval        explicitly reviewed provider equivalences, or null
	 *                        when no new approval has been granted
	 * @return installation result, including replay and recovery information
	 * @throws ProviderApprovalRequiredException if a new provider equivalence
	 *                                           requires explicit approval
	 * @throws IOException                       if validation, approval,
	 *                                           publication or recovery fails
	 * @throws SQLException                      if installation or contributor
	 *                                           state cannot be persisted
	 * @throws NullPointerException              if incomingArchive is null
	 */
	public Result install(Path incomingArchive, ProviderApproval approval) throws IOException, SQLException {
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

			// Preserve the authoritative Subject boundary before any
			// disposal or publication.
			new WorkAssignmentInstallationAuthority(database).requireInstallable(inspection.manifest());
			UUID assignmentId = inspection.manifest().assignmentId();
			UUID packageId = inspection.manifest().packageId();
			if (new SqliteContributionReturnLedger(database).findLatest(assignmentId).isPresent()) {
				new ContributorAssignmentCorpusDisposalService(database, new ManagedDataLayout(config.dataRoot()))
						.releaseSubmitted(assignmentId, lock);
				throw new IOException("This assignment has already been submitted. "
						+ "It cannot be reopened by importing " + "the original work package.");
			}
			requireNotDisposed(assignmentId);
			var existing = sessions.find(assignmentId);
			if (existing.isPresent()) {
				ManagedAssetPublicationRecovery.recoverPending(config, lock);
				var installed = existing.orElseThrow();
				requireReplayMatch(installed.packageId(), installed.archiveSha256(), inspection);
				var state = new SqliteContributorAssignmentVisibilityRepository(database).find(assignmentId)
						.orElseThrow(() -> new SQLException("Installed assignment visibility is unavailable"));
				if (state == SqliteContributorAssignmentVisibilityRepository.State.SUBMITTED) {
					throw new IOException("This assignment has already been submitted. "
							+ "It cannot be reopened by importing " + "the original work package.");
				}
				if (state == SqliteContributorAssignmentVisibilityRepository.State.REMOVED) {

					// Reuse the original graph and immutable evidence.
					new ContributorAssignmentRemovalService(database).reactivate(assignmentId);
				}
				sessions.select(assignmentId);
				return new Result(assignmentId, packageId, true, false);
			}
			ProviderApproval required;

			// Inspect the complete proposed identity mapping before disposing
			// any predecessor or publishing incoming managed files.
			try (Connection connection = database.openConnection()) {
				connection.setAutoCommit(false);
				required = AssignmentProviderReconciliation.prepare(connection, inspection);
				connection.rollback();
			}
			if (approval == null && !required.providers().isEmpty()) {
				throw new ProviderApprovalRequiredException(required);
			}
			if (approval != null && !approval.equals(required)) {
				throw new PackageFormatException(
						"Exam Provider reconciliation changed after review. " + "Review the assignment again.");
			}
			new RemovedAssignmentCurriculumRelease(config, database).releaseIfRequired(inspection, required, lock);
			releaseSupersededAssignments(inspection, lock);
			ManagedAssetPublicationRecovery.recoverPending(config, lock);
			return installNew(source, inspection, required, lock);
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
			ProviderApproval approval, ManagedAssetPublicationLock lock) throws IOException, SQLException {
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

					// Revalidate the approval under the writer reservation.
					// Alias and revision evidence must commit or roll back
					// together with the complete assignment installation.
					AssignmentProviderReconciliation.persist(connection, database, staged.inspection(), approval);

					// Temporarily suspend the previous assignment within this
					// transaction only. Rollback restores its selection.
					deactivateForInstallation(connection);
					journal.publishFiles(packageId);
					Map<Key, Long> installed = new SubjectImportGraphWriter(database).installAssignment(connection,
							extraction);
					LocalIds localIds = localIds(installed, staged.inspection());
					sessions.registerInstalled(connection, staged.inspection(), localIds);
					requireForeignKeys(connection);
					journal.verifyPublished(packageId);

					// Activation commits atomically with the graph, immutable
					// session and approved identity reconciliation.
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

	private void requireNotDisposed(UUID assignmentId) throws SQLException, PackageFormatException {
		try (Connection connection = database.openConnection();
				PreparedStatement statement = connection.prepareStatement("""
						SELECT 1 FROM corpus_disposal_operations
						WHERE policy = 'CONTRIBUTOR_ASSIGNMENT' AND scope_id = ?
						  AND state IN ('DATABASE_RELEASED', 'VERIFIED')
						""")) {
			statement.setString(1, assignmentId.toString());
			try (ResultSet rows = statement.executeQuery()) {
				if (rows.next()) {
					throw new PackageFormatException("This removed assignment has been superseded and its working "
							+ "corpus disposed. Import a newly issued assignment from the coordinator.");
				}
			}
		}
	}

	private void releaseSupersededAssignments(WorkAssignmentPackageInspector.Inspection incoming,
			ManagedAssetPublicationLock lock) throws SQLException, IOException {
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
			case ACTIVE -> throw new PackageFormatException("Another active assignment already owns this Exam. "
					+ "Submit or remove it before installing " + "a replacement.");
			}
		}
	}

	private long requiredLocalId(Map<Key, Long> installed, EntityType type, UUID portableId) throws SQLException {
		Key key = SubjectImportApprovalPlan.recordKey(type.name(), portableId);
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
	 * Reports that installation requires explicit review of compatible shared Exam
	 * Provider identities before it can proceed.
	 */
	public static final class ProviderApprovalRequiredException extends IOException {

		private static final long serialVersionUID = 1L;
		private final transient ProviderApproval approval;

		private ProviderApprovalRequiredException(ProviderApproval approval) {
			super("Exam Provider reconciliation requires explicit approval: "
					+ approval.providers().stream().map(ProviderReconciliation::providerName).toList());
			this.approval = approval;
		}

		/**
		 * Returns the exact archive-bound reconciliation evidence requiring explicit
		 * review.
		 *
		 * @return immutable provider approval request
		 */
		public ProviderApproval approval() {
			return approval;
		}
	}

	/**
	 * Exact content and revision evidence for two independently identified
	 * representations of the same shared Exam Provider.
	 *
	 * @param providerName         exact matching provider name
	 * @param originInstallationId issuing Coordinator installation
	 * @param issuedPortableId     originating provider identity
	 * @param issuedRevisionId     originating provider revision
	 * @param canonicalPortableId  existing local canonical provider identity
	 * @param canonicalRevisionId  existing local canonical provider revision
	 * @param contentSha256        versioned provider content fingerprint
	 */
	public record ProviderReconciliation(String providerName, UUID originInstallationId, UUID issuedPortableId,
			UUID issuedRevisionId, UUID canonicalPortableId, UUID canonicalRevisionId, String contentSha256) {

		/**
		 * Validates the required reconciliation identities and evidence.
		 *
		 * @throws IllegalArgumentException if the name, identities or fingerprint are
		 *                                  invalid
		 * @throws NullPointerException     if a required UUID is null
		 */
		public ProviderReconciliation {
			if (providerName == null || providerName.isBlank()) {
				throw new IllegalArgumentException("Exam Provider name is required");
			}
			Objects.requireNonNull(originInstallationId, "originInstallationId");
			Objects.requireNonNull(issuedPortableId, "issuedPortableId");
			Objects.requireNonNull(issuedRevisionId, "issuedRevisionId");
			Objects.requireNonNull(canonicalPortableId, "canonicalPortableId");
			Objects.requireNonNull(canonicalRevisionId, "canonicalRevisionId");
			if (issuedPortableId.equals(canonicalPortableId)) {
				throw new IllegalArgumentException("Provider reconciliation requires distinct identities");
			}
			if (contentSha256 == null || !contentSha256.matches("[0-9a-f]{64}")) {
				throw new IllegalArgumentException("Invalid provider content SHA-256");
			}
		}
	}

	/**
	 * Exact shared-provider approval request for a reviewed assignment archive.
	 *
	 * @param archiveSha256 SHA-256 digest of the reviewed assignment archive
	 * @param providers     immutable list of provider equivalences requiring
	 *                      explicit approval
	 */
	public record ProviderApproval(String archiveSha256, List<ProviderReconciliation> providers) {

		/**
		 * Validates the archive digest and defensively copies the equivalences.
		 *
		 * @throws IllegalArgumentException if the archive digest is invalid
		 * @throws NullPointerException     if the provider list or an entry is null
		 */
		public ProviderApproval {
			if (archiveSha256 == null || !archiveSha256.matches("[0-9a-f]{64}")) {
				throw new IllegalArgumentException("Invalid assignment archive SHA-256");
			}
			providers = List.copyOf(Objects.requireNonNull(providers, "providers"));
		}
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
