package au.edu.eq.questionbank.service.workpackage;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.ManagedAssetPublicationLock;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.repository.identity.SqlitePortableContentRepository;
import au.edu.eq.questionbank.repository.identity.SqliteSubjectGraphReader;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.SqliteContributorAssignmentVisibilityRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteContributorAssignmentVisibilityRepository.State;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.repository.sqlite.SqliteImportedSubjectAuthorityRepository;
import au.edu.eq.questionbank.service.workpackage.SqliteContributorAssignmentSessionRepository.Session;
import au.edu.eq.questionbank.service.workpackage.WorkAssignmentInstallationCoordinator.ProviderApproval;
import au.edu.eq.questionbank.service.workpackage.WorkAssignmentPackageInspector.Inspection;

/**
 * Releases obsolete removed-assignment caches through the existing disposal
 * lifecycle.
 */
final class RemovedAssignmentCurriculumRelease {

	private static final Set<String> CURRICULUM = Set.of("SYLLABUS_VERSION", "CURRICULUM_NODE", "CURRICULUM_MAPPING");
	private final ApplicationConfig config;
	private final SqliteDatabase database;

	RemovedAssignmentCurriculumRelease(ApplicationConfig config, SqliteDatabase database) {
		this.config = config;
		this.database = database;
	}

	void releaseIfRequired(Inspection incoming, ProviderApproval approval, ManagedAssetPublicationLock lock)
			throws SQLException, IOException {
		List<Session> obsolete;
		try (Connection connection = database.openConnection()) {
			connection.setAutoCommit(false);
			try {

				// Use the approved mapping only in this rolled-back preview. The
				// installer still publishes it atomically with the incoming graph.
				AssignmentProviderReconciliation.persist(connection, database, incoming, approval);
				obsolete = requireDisposableCurriculum(connection, incoming);
			} finally {
				connection.rollback();
			}
		}
		var disposal = new ContributorAssignmentCorpusDisposalService(database,
				new ManagedDataLayout(config.dataRoot()));
		for (Session session : obsolete) {

			// Each release revalidates the unchanged baseline and retains immutable
			// history. Interrupted database/file cleanup uses existing recovery.
			disposal.releaseRemovedUnchanged(session.assignmentId(), lock);
		}
	}

	private List<Session> requireDisposableCurriculum(Connection connection, Inspection incoming)
			throws SQLException, IOException {
		var repository = new SqliteContributorAssignmentSessionRepository(database);
		List<Session> sessions = repository.findAll().stream()
				.filter(session -> session.masterInstallationId().equals(incoming.manifest().originInstallationId())
						&& session.subjectPortableId().equals(incoming.manifest().subjectId()))
				.toList();
		if (sessions.isEmpty()) {
			return List.of();
		}
		long subjectId = sessions.getFirst().subjectLocalId();
		var graph = SqliteSubjectGraphReader.readInTransaction(connection, subjectId);
		var content = new SqlitePortableContentRepository(database);
		List<ExchangeRecord> current = new ArrayList<>();
		for (String type : CURRICULUM) {
			for (long id : graph.ids(EntityType.valueOf(type))) {
				current.add(content.snapshot(connection, EntityType.valueOf(type), id).record());
			}
		}
		var projection = new AssignmentIdentityProjection(connection, incoming.manifest().originInstallationId(),
				incoming.baseline());
		List<ExchangeRecord> expected = projection.canonicalRecords(incoming.baseline()).stream()
				.filter(record -> CURRICULUM.contains(record.recordType())).toList();
		if (Set.copyOf(expected).equals(Set.copyOf(current))) {
			return List.of();
		}
		String mismatch = curriculumMismatch(expected, current);
		var visibility = new SqliteContributorAssignmentVisibilityRepository(database);
		for (Session session : sessions) {
			if (visibility.find(session.assignmentId()).orElseThrow() != State.REMOVED) {
				throw new PackageFormatException(mismatch + " Another assignment still uses this curriculum. "
						+ "Submit its saved work or remove it unchanged before importing the new assignment.");
			}
			if (!incoming.manifest().createdAt().isAfter(session.issuedAt())) {
				throw new PackageFormatException(mismatch + " The incoming assignment is not newer than the retained "
						+ "assignments. Ask the coordinator for a newly issued assignment.");
			}
		}
		Set<Long> assignedExams = sessions.stream().map(Session::examLocalId).collect(Collectors.toSet());
		if (new SqliteImportedSubjectAuthorityRepository(database).find(connection, subjectId).isPresent()
				|| !assignedExams.containsAll(graph.ids(EntityType.EXAM))) {
			throw new PackageFormatException(mismatch + " Independent Subject data uses this curriculum. "
					+ "Resolve its authoritative Subject version with the coordinator before importing.");
		}

		// Verify every removed graph before releasing any of them. This also
		// rejects unexpected local curriculum additions and captured work.
		for (Session session : sessions) {
			var stored = repository.readBaseline(session.assignmentId());
			try (var input = new ByteArrayInputStream(stored.records())) {
				var baseline = new ExamWorkJsonlCodec().readRecords(input);
				var canonical = new AssignmentIdentityProjection(connection, session.masterInstallationId(), baseline)
						.canonicalRecords(baseline);
				AssignmentBaselineVerifier.requireComplete(connection, database, subjectId, session.examLocalId(),
						canonical);
			}
			new ContributorAssignmentCorpusDisposalPlanner(database, new ManagedDataLayout(config.dataRoot())).plan(
					connection, session.assignmentId(),
					ContributorAssignmentCorpusDisposalPlanner.Reason.REMOVED_UNCHANGED);
		}
		return sessions;
	}

	private String curriculumMismatch(List<ExchangeRecord> expected, List<ExchangeRecord> current) {
		for (ExchangeRecord incoming : expected) {
			for (ExchangeRecord existing : current) {
				if (incoming.recordType().equals(existing.recordType())
						&& incoming.recordId().equals(existing.recordId()) && !incoming.equals(existing)) {
					return AssignmentBaselineVerifier.describeMismatch(incoming, existing);
				}
			}
		}
		return "The issued curriculum contains added or removed dependencies.";
	}
}
