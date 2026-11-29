package au.edu.eq.questionbank.service.workpackage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DateTimeException;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.SqliteContributorAssignmentVisibilityRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.repository.sqlite.SqliteImportedSubjectAuthorityRepository;
import au.edu.eq.questionbank.service.workpackage.ContributorCorpusScope.Context;
import au.edu.eq.questionbank.service.workpackage.SqliteContributorAssignmentSessionRepository.Session;

/**
 * Resolves corpus visibility and operational permissions from existing
 * authority evidence in one read transaction. No ownership or visibility state
 * is stored.
 *
 * <p>
 * A selected assignment takes precedence over ordinary Subject authority. A
 * missing selection row or damaged/closed assignment reference raises an
 * exception; only an explicit no-selection state resolves ordinary authority.
 * Callers must discard obsolete asynchronous results and resolve again when
 * starting a subsequent operation.
 *
 * <p>
 * Retained sessions and detached return evidence identify assignment-origin
 * Exams. An overlapping Exam remains ordinarily visible only when accepted
 * Subject-import decisions or local coordinator issuance establish independent
 * authority. Shared files and curriculum alone never establish Exam authority.
 */
public final class ContributorCorpusScopeResolver {

	private final SqliteDatabase database;

	/**
	 * Creates a resolver without reading or changing application data.
	 *
	 * @param database initialised application database
	 * @throws NullPointerException if database is null
	 */
	public ContributorCorpusScopeResolver(SqliteDatabase database) {
		this.database = Objects.requireNonNull(database, "database");
	}

	/**
	 * Resolves a fresh operational scope for the requested Working Subject.
	 *
	 * @param subject persisted Working Subject
	 * @return immutable scope for this operation only
	 * @throws SQLException         if authority is unavailable, inconsistent, or
	 *                              the selected assignment belongs to a different
	 *                              Subject
	 * @throws NullPointerException if subject is null
	 */
	public ContributorCorpusScope resolve(Subject subject) throws SQLException {
		Objects.requireNonNull(subject, "subject");
		try (Connection connection = database.openConnection()) {
			connection.setAutoCommit(false);
			try {
				ContributorCorpusScope scope = resolve(connection, subject.getId());
				connection.rollback();
				return scope;
			} catch (IllegalArgumentException | DateTimeException failure) {
				throw new SQLException("Invalid persisted corpus authority", failure);
			}
		}
	}

	private boolean hasIndependentEvidence(Connection connection, String type, String portableId) throws SQLException {

		// Subject import approval and local coordinator issuance are independent
		// authority. A shared file, curriculum dependency or assignment baseline is
		// not.
		return exists(connection, """
				SELECT 1 FROM subject_import_decisions decision
				JOIN subject_import_packages packet ON packet.package_id = decision.package_id
				WHERE packet.outcome = 'APPLIED' AND decision.entry_kind = 'RECORD'
				  AND decision.coordinator_decision = 'ACCEPT'
				  AND decision.result IN ('INSERTED', 'ALIAS_LINKED', 'PRESERVED')
				  AND decision.entry_key LIKE ? AND decision.canonical_portable_id = ?
				""", type + ":%", portableId) || exists(connection, """
				SELECT 1 FROM exam_work_assignments issued
				JOIN installation_identity local ON local.installation_id = issued.master_installation_id
				WHERE local.singleton_id = 1
				  AND ((? = 'SUBJECT' AND issued.subject_portable_id = ?)
				    OR (? = 'EXAM' AND issued.exam_portable_id = ?))
				""", type, portableId, type, portableId);
	}

	private boolean exists(Connection connection, String sql, Object... values) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			for (int i = 0; i < values.length; i++) {
				statement.setObject(i + 1, values[i]);
			}
			try (ResultSet rows = statement.executeQuery()) {
				return rows.next();
			}
		}
	}

	private String identity(Connection connection, EntityType type, long localId) throws SQLException {
		return new SqlitePortableIdentityRepository(database).findByLocalId(connection, type, localId)
				.orElseThrow(() -> new SQLException("Corpus authority identity is missing: " + type + ":" + localId))
				.portableId().toString();
	}

	private ContributorCorpusScope resolve(Connection connection, long subjectId) throws SQLException {
		if (!exists(connection, "SELECT 1 FROM subjects WHERE id = ?", subjectId)) {
			throw new SQLException("Working Subject no longer exists");
		}
		String subjectIdentity = identity(connection, EntityType.SUBJECT, subjectId);
		var sessions = new SqliteContributorAssignmentSessionRepository(database);
		var selected = sessions.selected(connection);
		if (selected.isPresent()) {
			Session session = selected.orElseThrow();
			requireSessionRelationships(connection, session);
			var state = new SqliteContributorAssignmentVisibilityRepository(database)
					.find(connection, session.assignmentId())
					.orElseThrow(() -> new SQLException("Missing assignment state"));
			if (state != SqliteContributorAssignmentVisibilityRepository.State.ACTIVE
					|| session.subjectLocalId() != subjectId) {
				throw new SQLException("Selected assignment is closed, unresolved or outside the Working Subject");
			}
			return new ContributorCorpusScope(subjectId, Context.CONTRIBUTOR, session.assignmentId(),
					Set.of(session.examLocalId()));
		}
		List<Session> installed = sessions.findAll(connection).stream()
				.filter(session -> session.subjectLocalId() == subjectId).toList();
		if (exists(connection, """
				SELECT 1 FROM contribution_publication_attempts attempt
				JOIN contributor_assignment_sessions session ON session.assignment_id = attempt.assignment_id
				WHERE session.subject_local_id = ?
				""", subjectId)) {
			throw new SQLException("Contribution publication authority is unresolved");
		}
		Set<Long> assignedExams = new HashSet<>();
		for (Session session : installed) {
			requireSessionRelationships(connection, session);
			assignedExams.add(session.examLocalId());
		}
		boolean assignmentSubject = !installed.isEmpty() || exists(connection,
				"SELECT 1 FROM contributor_return_packages WHERE subject_portable_id = ?", subjectIdentity);
		Set<Long> visible = ordinaryExamIds(connection, subjectId, assignedExams);
		boolean imported = new SqliteImportedSubjectAuthorityRepository(database).find(connection, subjectId)
				.isPresent();
		Context context = Context.ASSIGNMENT_ONLY;
		if (imported) {
			context = Context.HOD;
		} else if (!assignmentSubject || !visible.isEmpty()
				|| hasIndependentEvidence(connection, "SUBJECT", subjectIdentity)) {
			context = Context.COORDINATOR;
		}
		return new ContributorCorpusScope(subjectId, context, null, visible);
	}

	private Set<Long> ordinaryExamIds(Connection connection, long subjectId, Set<Long> assignedExams)
			throws SQLException {
		Set<Long> visible = new HashSet<>();
		try (PreparedStatement statement = connection.prepareStatement("SELECT id FROM exams WHERE subject_id = ?")) {
			statement.setLong(1, subjectId);
			try (ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					long examId = rows.getLong(1);
					String portableId = identity(connection, EntityType.EXAM, examId);
					boolean assignmentOwned = assignedExams.contains(examId) || exists(connection,
							"SELECT 1 FROM contributor_return_packages WHERE exam_portable_id = ?", portableId);
					if (!assignmentOwned || hasIndependentEvidence(connection, "EXAM", portableId)) {
						visible.add(examId);
					}
				}
			}
		}
		return Set.copyOf(visible);
	}

	private void requireSessionRelationships(Connection connection, Session session) throws SQLException {
		if (!exists(connection, "SELECT 1 FROM exams WHERE id = ? AND subject_id = ?", session.examLocalId(),
				session.subjectLocalId())
				|| !identity(connection, EntityType.EXAM, session.examLocalId())
						.equals(session.examPortableId().toString())
				|| !identity(connection, EntityType.SUBJECT, session.subjectLocalId())
						.equals(session.subjectPortableId().toString())
				|| !exists(connection, "SELECT 1 FROM syllabus_versions WHERE id = ? AND subject_id = ?",
						session.currentSyllabusLocalId(), session.subjectLocalId())) {
			throw new SQLException("Installed assignment authority is inconsistent");
		}
	}
}
