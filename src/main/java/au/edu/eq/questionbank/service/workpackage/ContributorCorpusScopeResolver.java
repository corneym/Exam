package au.edu.eq.questionbank.service.workpackage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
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

	/**
	 * Tests existing import or coordinator-issuance evidence for one portable
	 * entity. This method does not infer authority from shared files or curriculum.
	 *
	 * @param connection caller-owned consistent database connection
	 * @param type       portable entity type
	 * @param portableId canonical portable entity UUID text
	 * @return true when existing persistence establishes independent authority
	 * @throws SQLException         if authority evidence cannot be read
	 * @throws NullPointerException if an argument is null
	 */
	public static boolean hasIndependentEvidence(Connection connection, EntityType type, String portableId)
			throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(type, "type");
		Objects.requireNonNull(portableId, "portableId");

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
				""", type.name() + ":%", portableId) || exists(connection, """
				SELECT 1 FROM exam_work_assignments issued
				JOIN installation_identity local ON local.installation_id = issued.master_installation_id
				WHERE local.singleton_id = 1
				  AND ((? = 'SUBJECT' AND issued.subject_portable_id = ?)
				    OR (? = 'EXAM' AND issued.exam_portable_id = ?))
				""", type.name(), portableId, type.name(), portableId);
	}

	/**
	 * Finds the earliest installed assignment that claimed one local Exam,
	 * including detached terminal return evidence after physical session disposal.
	 *
	 * @param connection caller-owned consistent database connection
	 * @param examId     positive local Exam identity
	 * @return earliest installation time, or empty when the Exam has never belonged
	 *         to an installed assignment
	 * @throws SQLException             if evidence cannot be read
	 * @throws IllegalArgumentException if examId is not positive
	 * @throws NullPointerException     if connection is null
	 */
	public static Optional<Instant> findFirstAssignmentInstallation(Connection connection, long examId)
			throws SQLException {
		Objects.requireNonNull(connection, "connection");
		if (examId < 1) {
			throw new IllegalArgumentException("examId must be positive");
		}
		Instant first = null;
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT session.installed_at
				FROM contributor_assignment_sessions session
				WHERE session.exam_local_id = ?
				UNION ALL
				SELECT packet.installed_at
				FROM contributor_return_packages packet
				JOIN portable_entity_identities identity
				  ON identity.entity_type = 'EXAM'
				 AND identity.portable_id = packet.exam_portable_id
				 AND identity.retired = 0
				WHERE identity.local_id = ?
				""")) {
			statement.setLong(1, examId);
			statement.setLong(2, examId);
			try (ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					Instant installedAt = Instant.parse(rows.getString(1));
					if (first == null || installedAt.isBefore(first)) {
						first = installedAt;
					}
				}
			}
		}
		return Optional.ofNullable(first);
	}

	/**
	 * Tests whether one local entity has authority independent of an assignment
	 * boundary. Pre-existing revision history or explicit accepted authority
	 * evidence is sufficient.
	 *
	 * @param connection caller-owned consistent database connection
	 * @param type       portable entity type
	 * @param localId    positive local entity identity
	 * @param boundary   earliest assignment installation for the owning Exam
	 * @return true when the entity is independently authoritative
	 * @throws SQLException             if identity or revision evidence is invalid
	 * @throws IllegalArgumentException if localId is not positive
	 * @throws NullPointerException     if an argument is null
	 */
	public static boolean hasIndependentRecordAuthority(Connection connection, EntityType type, long localId,
			Instant boundary) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(type, "type");
		Objects.requireNonNull(boundary, "boundary");
		if (localId < 1) {
			throw new IllegalArgumentException("localId must be positive");
		}
		String portableId;
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT portable_id
				FROM portable_entity_identities
				WHERE entity_type = ? AND local_id = ? AND retired = 0
				""")) {
			statement.setString(1, type.name());
			statement.setLong(2, localId);
			try (ResultSet row = statement.executeQuery()) {
				if (!row.next()) {
					throw new SQLException("Corpus authority identity is missing: " + type + ":" + localId);
				}
				portableId = row.getString(1);
				if (row.next()) {
					throw new SQLException("Duplicate corpus authority identity: " + type + ":" + localId);
				}
			}
		}
		return !firstObservedAfter(connection, type, portableId, boundary)
				|| hasIndependentEvidence(connection, type, portableId);
	}

	private static boolean exists(Connection connection, String sql, Object... values) throws SQLException {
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

	private Map<Long, Instant> assignmentBoundaries(Connection connection, long subjectId, String subjectIdentity)
			throws SQLException {
		Map<Long, Instant> boundaries = new HashMap<>();
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT session.exam_local_id, session.installed_at
				FROM contributor_assignment_sessions session
				WHERE session.subject_local_id = ?
				UNION ALL
				SELECT identity.local_id, packet.installed_at
				FROM contributor_return_packages packet
				JOIN portable_entity_identities identity
				  ON identity.entity_type = 'EXAM'
				 AND identity.portable_id = packet.exam_portable_id
				 AND identity.retired = 0
				WHERE packet.subject_portable_id = ?
				""")) {
			statement.setLong(1, subjectId);
			statement.setString(2, subjectIdentity);
			try (ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					long examId = rows.getLong(1);
					Instant installedAt = Instant.parse(rows.getString(2));
					boundaries.merge(examId, installedAt, (first, second) -> first.isBefore(second) ? first : second);
				}
			}
		}
		return Map.copyOf(boundaries);
	}

	private Set<Long> hiddenAnswers(Connection connection, Set<Long> visibleExamIds,
			Map<Long, Instant> assignmentBoundaries) throws SQLException {
		Set<Long> hidden = new HashSet<>();
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT answer.id, exam.id
				FROM answers answer
				JOIN questions question ON question.id = answer.question_id
				JOIN exam_booklets booklet ON booklet.id = question.booklet_id
				JOIN exams exam ON exam.id = booklet.exam_id
				ORDER BY answer.id
				"""); ResultSet rows = statement.executeQuery()) {
			while (rows.next()) {
				long examId = rows.getLong(2);
				Instant boundary = assignmentBoundaries.get(examId);
				if (boundary != null && visibleExamIds.contains(examId)
						&& !hasIndependentRecordAuthority(connection, EntityType.ANSWER, rows.getLong(1), boundary)) {
					hidden.add(rows.getLong(1));
				}
			}
		}
		return Set.copyOf(hidden);
	}

	private Set<Long> hiddenQuestions(Connection connection, Set<Long> visibleExamIds,
			Map<Long, Instant> assignmentBoundaries) throws SQLException {
		Set<Long> hidden = new HashSet<>();
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT question.id, exam.id
				FROM questions question
				JOIN exam_booklets booklet ON booklet.id = question.booklet_id
				JOIN exams exam ON exam.id = booklet.exam_id
				ORDER BY question.id
				"""); ResultSet rows = statement.executeQuery()) {
			while (rows.next()) {
				long examId = rows.getLong(2);
				Instant boundary = assignmentBoundaries.get(examId);
				if (boundary != null && visibleExamIds.contains(examId)
						&& !hasIndependentRecordAuthority(connection, EntityType.QUESTION, rows.getLong(1), boundary)) {
					hidden.add(rows.getLong(1));
				}
			}
		}
		return Set.copyOf(hidden);
	}

	private static boolean firstObservedAfter(Connection connection, EntityType type, String portableId,
			Instant boundary) throws SQLException {
		Instant first = null;
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT first_observed_at
				FROM portable_revision_history
				WHERE entity_type = ? AND portable_id = ?
				""")) {
			statement.setString(1, type.name());
			statement.setString(2, portableId);
			try (ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					Instant observed = Instant.parse(rows.getString(1));
					if (first == null || observed.isBefore(first)) {
						first = observed;
					}
				}
			}
		}
		if (first == null) {
			throw new SQLException("Corpus authority revision history is missing: " + type + ":" + portableId);
		}
		return first.isAfter(boundary);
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
		Map<Long, Instant> assignmentBoundaries = assignmentBoundaries(connection, subjectId, subjectIdentity);
		Set<Long> assignedExams = new HashSet<>(assignmentBoundaries.keySet());
		for (Session session : installed) {
			requireSessionRelationships(connection, session);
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
				|| hasIndependentEvidence(connection, EntityType.SUBJECT, subjectIdentity)) {
			context = Context.COORDINATOR;
		}
		Set<Long> hiddenQuestions = hiddenQuestions(connection, visible, assignmentBoundaries);
		Set<Long> hiddenAnswers = hiddenAnswers(connection, visible, assignmentBoundaries);
		return new ContributorCorpusScope(subjectId, context, null, visible, hiddenQuestions, hiddenAnswers);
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
					if (!assignmentOwned || hasIndependentEvidence(connection, EntityType.EXAM, portableId)) {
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
