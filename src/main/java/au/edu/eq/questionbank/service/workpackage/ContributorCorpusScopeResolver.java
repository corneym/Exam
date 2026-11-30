package au.edu.eq.questionbank.service.workpackage;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DateTimeException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.repository.identity.SqlitePortableAliasRepository;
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
	 * Tests whether an installed session or detached terminal return claims one
	 * local Exam.
	 *
	 * @param connection caller-owned consistent database connection
	 * @param examId     positive local Exam identity
	 * @return true when assignment evidence claims the Exam
	 * @throws SQLException             if evidence cannot be read
	 * @throws IllegalArgumentException if examId is not positive
	 * @throws NullPointerException     if connection is null
	 */
	public static boolean hasAssignmentEvidence(Connection connection, long examId) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		if (examId < 1) {
			throw new IllegalArgumentException("examId must be positive");
		}
		return exists(connection, "SELECT 1 FROM contributor_assignment_sessions WHERE exam_local_id = ?", examId)
				|| returnedAssignments(connection).values().stream().anyMatch(ids -> ids.contains(examId));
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
	 * Tests whether a Question or Answer is locally captured work outside every
	 * installed assignment baseline for its Exam.
	 *
	 * @param connection caller-owned consistent database connection
	 * @param type       {@link EntityType#QUESTION} or {@link EntityType#ANSWER}
	 * @param localId    positive local record identity
	 * @param examId     positive owning Exam identity
	 * @return true when installed baseline evidence identifies contributor-only
	 *         work
	 * @throws SQLException             if identity or baseline evidence is invalid
	 * @throws IllegalArgumentException if a supplied identity or type is
	 *                                  unsupported
	 * @throws NullPointerException     if an argument is null
	 */
	public static boolean isContributorAddition(Connection connection, EntityType type, long localId, long examId)
			throws SQLException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(type, "type");
		if (type != EntityType.QUESTION && type != EntityType.ANSWER) {
			throw new IllegalArgumentException("Only Question and Answer additions are scoped");
		}
		if (localId < 1 || examId < 1) {
			throw new IllegalArgumentException("Record and Exam IDs must be positive");
		}
		String portableId = portableId(connection, type, localId);
		AssignmentBaseline baseline = assignmentBaseline(connection, examId, type);
		return baseline.installed() && !baseline.portableIds().contains(portableId)
				&& !hasIndependentEvidence(connection, type, portableId);
	}

	private static AssignmentBaseline assignmentBaseline(Connection connection, long examId, EntityType type)
			throws SQLException {
		Set<String> ids = new HashSet<>();
		boolean installed = false;
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT baseline_records, records_sha256, master_installation_id
				FROM contributor_assignment_sessions
				WHERE exam_local_id = ?
				ORDER BY assignment_id
				""")) {
			statement.setLong(1, examId);
			try (ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					installed = true;
					byte[] records = rows.getBytes(1);
					if (records == null || !sha256(records).equals(rows.getString(2))) {
						throw new SQLException("Contributor assignment baseline failed integrity check");
					}
					try {
						for (ExchangeRecord record : new ExamWorkJsonlCodec()
								.readRecords(new ByteArrayInputStream(records))) {
							if (record.recordType().equals(type.name())) {
								ids.add(SqlitePortableAliasRepository.resolveCanonicalId(connection,
										UUID.fromString(rows.getString(3)), type, record.recordId()).toString());
							}
						}
					} catch (IOException failure) {
						throw new SQLException("Contributor assignment baseline cannot be decoded", failure);
					}
				}
			}
		}
		return new AssignmentBaseline(installed, Set.copyOf(ids));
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

	private static String portableId(Connection connection, EntityType type, long localId) throws SQLException {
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
				String result = row.getString(1);
				if (row.next()) {
					throw new SQLException("Duplicate corpus authority identity: " + type + ":" + localId);
				}
				return result;
			}
		}
	}

	private static Map<String, Set<Long>> returnedAssignments(Connection connection) throws SQLException {
		Map<String, Set<Long>> returned = new HashMap<>();
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT DISTINCT master_installation_id, subject_portable_id, exam_portable_id
				FROM contributor_return_packages
				""")) {
			try (ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					UUID origin = UUID.fromString(rows.getString(1));
					UUID subject = SqlitePortableAliasRepository.resolveRecordedCanonicalId(connection, origin,
							EntityType.SUBJECT, UUID.fromString(rows.getString(2)));
					UUID exam = SqlitePortableAliasRepository.resolveRecordedCanonicalId(connection, origin,
							EntityType.EXAM, UUID.fromString(rows.getString(3)));
					Set<Long> ids = returned.computeIfAbsent(subject.toString(), _ -> new HashSet<>());
					try (PreparedStatement lookup = connection.prepareStatement("""
							SELECT local_id FROM portable_entity_identities
							WHERE entity_type = 'EXAM' AND portable_id = ? AND retired = 0
							""")) {
						lookup.setString(1, exam.toString());
						try (ResultSet identity = lookup.executeQuery()) {
							if (identity.next()) {
								ids.add(identity.getLong(1));
								if (identity.next()) {
									throw new SQLException("Ambiguous returned assignment Exam identity");
								}
							}
						}
					}
				}
			}
		}
		return returned;
	}

	private static String sha256(byte[] bytes) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
		} catch (NoSuchAlgorithmException failure) {
			throw new IllegalStateException("SHA-256 is unavailable", failure);
		}
	}

	/**
	 * Determines whether this installation has at least one outstanding locally
	 * authoritative coordinator assignment.
	 *
	 * <p>
	 * An eligible assignment must remain active, retain its Exam lock and belong to
	 * an independently authoritative local Subject. Previously received
	 * Contributions awaiting review do not remove eligibility.
	 *
	 * <p>
	 * Eligibility is resolved from persisted evidence in a single read transaction.
	 * A selected contributor assignment prevents coordinator incorporation.
	 *
	 * @return true if an outstanding coordinator assignment is available
	 * @throws SQLException if persisted authority or assignment evidence cannot be
	 *                      resolved
	 */
	public boolean hasOutstandingCoordinatorAssignments() throws SQLException {
		try (Connection connection = database.openConnection()) {
			connection.setAutoCommit(false);
			try {
				var sessions = new SqliteContributorAssignmentSessionRepository(database);
				if (sessions.selected(connection).isPresent()) {
					connection.rollback();
					return false;
				}

				// Collect active, locally issued assignments that retain
				// their exact Exam locks and live portable identities.
				Map<Long, Set<Long>> candidates = new HashMap<>();
				try (PreparedStatement statement = connection.prepareStatement("""
						SELECT subject_identity.local_id AS subject_id,
						       exam_identity.local_id AS exam_id
						FROM exam_work_assignments assignment
						JOIN exam_work_assignment_states states
						  ON states.assignment_id = assignment.assignment_id
						JOIN exam_work_assignment_exam_locks locks
						  ON locks.assignment_id = assignment.assignment_id
						 AND locks.exam_portable_id = assignment.exam_portable_id
						JOIN installation_identity local
						  ON local.installation_id = assignment.master_installation_id
						 AND local.singleton_id = 1
						JOIN portable_entity_identities subject_identity
						  ON subject_identity.entity_type = 'SUBJECT'
						 AND subject_identity.portable_id = assignment.subject_portable_id
						 AND subject_identity.retired = 0
						JOIN portable_entity_identities exam_identity
						  ON exam_identity.entity_type = 'EXAM'
						 AND exam_identity.portable_id = assignment.exam_portable_id
						 AND exam_identity.retired = 0
						JOIN exams exam
						  ON exam.id = exam_identity.local_id
						 AND exam.subject_id = subject_identity.local_id
						WHERE states.state = 'ACTIVE'
						"""); ResultSet rows = statement.executeQuery()) {
					while (rows.next()) {
						candidates.computeIfAbsent(rows.getLong("subject_id"), _ -> new HashSet<>())
								.add(rows.getLong("exam_id"));
					}
				}

				// Reuse the existing authority resolver instead of
				// inferring Coordinator authority from ledger rows alone.
				boolean eligible = false;
				for (var candidate : candidates.entrySet()) {
					ContributorCorpusScope scope = resolve(connection, candidate.getKey());
					if (scope.permitsContributionIncorporation()
							&& candidate.getValue().stream().anyMatch(scope.visibleExamIds()::contains)) {
						eligible = true;
						break;
					}
				}
				connection.rollback();
				return eligible;
			} catch (IllegalArgumentException | DateTimeException failure) {
				throw new SQLException("Invalid persisted coordinator assignment authority", failure);
			}
		}
	}

	/**
	 * Resolves fresh output authority, translating persistence failures for output
	 * APIs.
	 *
	 * @param subject requested Subject
	 * @return current Coordinator or HoD scope
	 * @throws IllegalStateException if authority is unavailable or output is
	 *                               prohibited
	 */
	public ContributorCorpusScope requireOutput(Subject subject) {
		try {
			ContributorCorpusScope scope = resolve(subject);
			if (!scope.permitsOutput()) {
				throw new IllegalStateException("Output is unavailable in " + scope.context() + " context.");
			}
			return scope;
		} catch (SQLException failure) {
			throw new IllegalStateException("Cannot establish output authority.", failure);
		}
	}

	/**
	 * Resolves authority in the caller's transaction without committing or closing
	 * it.
	 *
	 * @param connection consistent caller-owned connection
	 * @param subjectId  persisted Subject identity
	 * @return current immutable operational scope
	 * @throws SQLException if authority is missing or inconsistent
	 */
	public ContributorCorpusScope resolve(Connection connection, long subjectId) throws SQLException {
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
		Map<String, Set<Long>> returned = returnedAssignments(connection);
		Set<Long> assignedExams = new HashSet<>(returned.getOrDefault(subjectIdentity, Set.of()));
		for (Session session : installed) {
			requireSessionRelationships(connection, session);
			assignedExams.add(session.examLocalId());
		}
		boolean assignmentSubject = !installed.isEmpty() || returned.containsKey(subjectIdentity);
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
		Set<Long> hiddenQuestions = hiddenRecords(connection, visible, EntityType.QUESTION);
		Set<Long> hiddenAnswers = hiddenRecords(connection, visible, EntityType.ANSWER);
		return new ContributorCorpusScope(subjectId, context, null, visible, hiddenQuestions, hiddenAnswers);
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

	void requireContributionIncorporation(Connection connection, UUID assignmentId) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT identity.local_id
				FROM exam_work_assignments assignment
				JOIN portable_entity_identities identity
				  ON identity.entity_type = 'SUBJECT'
				 AND identity.portable_id = assignment.subject_portable_id AND identity.retired = 0
				JOIN installation_identity local ON local.installation_id = assignment.master_installation_id
				WHERE assignment.assignment_id = ? AND local.singleton_id = 1
				""")) {
			statement.setString(1, assignmentId.toString());
			try (ResultSet row = statement.executeQuery()) {
				if (!row.next() || !resolve(connection, row.getLong(1)).permitsContributionIncorporation()) {
					throw new SQLException("Contribution incorporation requires ordinary Coordinator authority.");
				}
			}
		}
	}

	void requireContributionPackage(Connection connection, UUID packageId) throws SQLException {
		try (PreparedStatement statement = connection
				.prepareStatement("SELECT assignment_id FROM contribution_intake_packages WHERE package_id = ?")) {
			statement.setString(1, packageId.toString());
			try (ResultSet row = statement.executeQuery()) {
				if (!row.next()) {
					throw new SQLException("Contribution has not been received.");
				}
				requireContributionIncorporation(connection, UUID.fromString(row.getString(1)));
			}
		}
	}

	private Set<Long> hiddenRecords(Connection connection, Set<Long> visibleExamIds, EntityType type)
			throws SQLException {
		String sql = type == EntityType.QUESTION ? """
				SELECT question.id, exam.id, identity.portable_id
				FROM questions question
				JOIN exam_booklets booklet ON booklet.id = question.booklet_id
				JOIN exams exam ON exam.id = booklet.exam_id
				JOIN portable_entity_identities identity
				  ON identity.entity_type = 'QUESTION' AND identity.local_id = question.id AND identity.retired = 0
				ORDER BY question.id
				""" : """
				SELECT answer.id, exam.id, identity.portable_id
				FROM answers answer
				JOIN questions question ON question.id = answer.question_id
				JOIN exam_booklets booklet ON booklet.id = question.booklet_id
				JOIN exams exam ON exam.id = booklet.exam_id
				JOIN portable_entity_identities identity
				  ON identity.entity_type = 'ANSWER' AND identity.local_id = answer.id AND identity.retired = 0
				ORDER BY answer.id
				""";
		Map<Long, AssignmentBaseline> baselines = new HashMap<>();
		for (long examId : visibleExamIds) {
			baselines.put(examId, assignmentBaseline(connection, examId, type));
		}
		Set<Long> hidden = new HashSet<>();
		try (PreparedStatement statement = connection.prepareStatement(sql);
				ResultSet rows = statement.executeQuery()) {
			while (rows.next()) {
				long examId = rows.getLong(2);
				AssignmentBaseline baseline = baselines.get(examId);
				String portableId = rows.getString(3);
				if (baseline != null && baseline.installed() && !baseline.portableIds().contains(portableId)
						&& !hasIndependentEvidence(connection, type, portableId)) {
					hidden.add(rows.getLong(1));
				}
			}
		}
		return Set.copyOf(hidden);
	}

	private String identity(Connection connection, EntityType type, long localId) throws SQLException {
		return new SqlitePortableIdentityRepository(database).findByLocalId(connection, type, localId)
				.orElseThrow(() -> new SQLException("Corpus authority identity is missing: " + type + ":" + localId))
				.portableId().toString();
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
					boolean assignmentOwned = assignedExams.contains(examId);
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
						.equals(SqlitePortableAliasRepository.resolveCanonicalId(connection,
								session.masterInstallationId(), EntityType.EXAM, session.examPortableId()).toString())
				|| !identity(connection, EntityType.SUBJECT, session.subjectLocalId()).equals(
						SqlitePortableAliasRepository.resolveCanonicalId(connection, session.masterInstallationId(),
								EntityType.SUBJECT, session.subjectPortableId()).toString())
				|| !exists(connection, "SELECT 1 FROM syllabus_versions WHERE id = ? AND subject_id = ?",
						session.currentSyllabusLocalId(), session.subjectLocalId())) {
			throw new SQLException("Installed assignment authority is inconsistent");
		}
	}

	private record AssignmentBaseline(boolean installed, Set<String> portableIds) {
	}
}
