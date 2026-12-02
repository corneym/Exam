package au.edu.eq.questionbank.repository.assessment;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import au.edu.eq.questionbank.model.CurriculumLevel;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.service.workpackage.ContributorCorpusScope;
import au.edu.eq.questionbank.service.workpackage.ContributorCorpusScopeResolver;
import au.edu.eq.questionbank.ui.model.SqliteMockExamStore;

/**
 * SQLite persistence for explicit Question-specific output exclusions.
 */
public final class SqliteQuestionOutputApplicabilityRepository implements QuestionOutputApplicabilityRepository {

	private static final int BULK_EXCLUSION_BATCH_SIZE = 400;
	private final SqliteDatabase database;
	private final SqliteMockExamStore mockExamStore;

	/**
	 * Creates an output-applicability repository backed by the supplied database
	 * using the local calendar.
	 *
	 * @param database initialised Question Bank database
	 * @throws NullPointerException if database is null
	 */
	public SqliteQuestionOutputApplicabilityRepository(SqliteDatabase database) {
		this(database, Clock.systemDefaultZone());
	}

	/**
	 * Creates an output-applicability repository using a supplied clock for annual
	 * mock examination reservation checks.
	 *
	 * @param database initialised Question Bank database
	 * @param clock    clock defining the current cohort calendar year
	 * @throws NullPointerException if either argument is null
	 */
	public SqliteQuestionOutputApplicabilityRepository(SqliteDatabase database, Clock clock) {
		this.database = Objects.requireNonNull(database, "database");
		this.mockExamStore = new SqliteMockExamStore(database, Objects.requireNonNull(clock, "clock"));
	}

	@Override
	public Set<Long> findExcludedCurrentNodeIds(Question question) {
		validateQuestion(question);
		Set<Long> excludedNodeIds = new TreeSet<>();
		try (Connection connection = database.openConnection();
				PreparedStatement statement = connection.prepareStatement("""
						SELECT current_curriculum_node_id
						FROM question_output_exclusions
						WHERE question_id = ?
						ORDER BY current_curriculum_node_id
						""")) {
			statement.setLong(1, question.getId());
			try (ResultSet result = statement.executeQuery()) {
				while (result.next()) {

					// Persist only node identifiers here. Curriculum reconstruction
					// remains the responsibility of the curriculum repository.
					excludedNodeIds.add(result.getLong("current_curriculum_node_id"));
				}
			}
			return Set.copyOf(excludedNodeIds);
		} catch (SQLException exception) {
			throw new IllegalStateException("Could not read Question output exclusions", exception);
		}
	}

	@Override
	public Map<Long, Set<Long>> findExcludedCurrentNodeIdsForQuestions(List<Question> questions) {
		Objects.requireNonNull(questions, "questions");

		// Remove duplicate Question identities before constructing
		// bounded SQL IN clauses.
		List<Long> questionIds = questions.stream().map(question -> {
			validateQuestion(question);
			return question.getId();
		}).distinct().toList();
		if (questionIds.isEmpty()) {
			return Map.of();
		}
		Map<Long, Set<Long>> exclusions = new HashMap<>();
		try (Connection connection = database.openConnection()) {
			for (int start = 0; start < questionIds.size(); start += BULK_EXCLUSION_BATCH_SIZE) {
				int end = Math.min(start + BULK_EXCLUSION_BATCH_SIZE, questionIds.size());
				int count = end - start;

				// Use parameter placeholders, never interpolated IDs.
				// A conservative batch size accommodates SQLite
				// installations with older parameter-count limits.
				String placeholders = String.join(", ", Collections.nCopies(count, "?"));
				String sql = """
						SELECT question_id,
						       current_curriculum_node_id
						FROM question_output_exclusions
						WHERE question_id IN (%s)
						ORDER BY question_id,
						         current_curriculum_node_id
						""".formatted(placeholders);
				try (PreparedStatement statement = connection.prepareStatement(sql)) {
					for (int index = start; index < end; index++) {
						statement.setLong(index - start + 1, questionIds.get(index));
					}
					try (ResultSet result = statement.executeQuery()) {
						while (result.next()) {
							long questionId = result.getLong("question_id");
							long nodeId = result.getLong("current_curriculum_node_id");
							exclusions.computeIfAbsent(questionId, _ -> new HashSet<>()).add(nodeId);
						}
					}
				}
			}
		} catch (SQLException exception) {
			throw new IllegalStateException("Could not bulk-read Question output exclusions", exception);
		}
		Map<Long, Set<Long>> immutable = new HashMap<>();
		exclusions.forEach((questionId, nodeIds) -> immutable.put(questionId, Set.copyOf(nodeIds)));
		return Map.copyOf(immutable);
	}

	/**
	 * Resolves Questions withheld from revision output because of active mock
	 * examination reservations in the current cohort year.
	 *
	 * Multipart Questions and Questions sharing protected context are withheld
	 * together. No Question data or reservation records are modified.
	 *
	 * @param subject Working Subject
	 * @return immutable set of withheld Question identifiers
	 * @throws IllegalStateException if reservations cannot be resolved
	 * @throws NullPointerException  if subject is null
	 */
	public Set<Long> findMockReservedQuestionIds(Subject subject) {
		Objects.requireNonNull(subject, "subject");
		try {
			Set<Long> withheld = new HashSet<>(mockExamStore.lockedQuestionIds(subject, mockExamStore.currentYear()));
			if (withheld.isEmpty()) {
				return Set.of();
			}
			record QuestionLinks(long questionId, long sourceId, long contextId) {
			}
			List<QuestionLinks> links = new ArrayList<>();

			// Read relationship identifiers without reconstructing the Question
			// corpus or loading captured image content.
			try (Connection connection = database.openConnection();
					PreparedStatement statement = connection.prepareStatement("""
							SELECT q.id,
							       q.source_question_id,
							       q.shared_context_id
							FROM questions q
							JOIN exam_booklets b ON b.id = q.booklet_id
							JOIN exams e ON e.id = b.exam_id
							WHERE e.subject_id = ?
							""")) {
				statement.setLong(1, subject.getId());
				try (ResultSet rows = statement.executeQuery()) {
					while (rows.next()) {
						links.add(new QuestionLinks(rows.getLong(1), rows.getLong(2), rows.getLong(3)));
					}
				}
			}

			// Extend protection through actual SourceQuestion and Shared Context
			// relationships. SQLite NULL identifiers are represented here by zero.
			int previousSize;
			do {
				previousSize = withheld.size();
				Set<Long> protectedSources = new HashSet<>();
				Set<Long> protectedContexts = new HashSet<>();
				for (QuestionLinks link : links) {
					if (!withheld.contains(link.questionId())) {
						continue;
					}
					if (link.sourceId() > 0) {
						protectedSources.add(link.sourceId());
					}
					if (link.contextId() > 0) {
						protectedContexts.add(link.contextId());
					}
				}
				for (QuestionLinks link : links) {
					if (protectedSources.contains(link.sourceId()) || protectedContexts.contains(link.contextId())) {
						withheld.add(link.questionId());
					}
				}
			} while (withheld.size() != previousSize);
			return Set.copyOf(withheld);
		} catch (SQLException exception) {
			throw new IllegalStateException("Could not read annual mock examination reservations", exception);
		}
	}

	/**
	 * Resolves operational output scope from the same database as applicability.
	 *
	 * @param subject requested Subject
	 * @return fresh permitted output scope
	 * @throws IllegalStateException if authority is unavailable or output is
	 *                               prohibited
	 */
	public ContributorCorpusScope resolveCorpusScope(Subject subject) {
		return new ContributorCorpusScopeResolver(database).requireOutput(subject);
	}

	@Override
	public void setExcluded(Question question, CurriculumNode currentNode, boolean excluded) {
		validateQuestion(question);
		validateCurrentNode(question, currentNode);
		try (Connection connection = database.openConnection()) {
			connection.setAutoCommit(false);
			try {
				requireActiveExam(connection, question.getId());
				new SqliteContributorBaselineWriteGuard().requireMutable(connection, EntityType.QUESTION,
						question.getId());
				if (excluded) {
					insertExclusion(connection, question, currentNode);
				} else {
					deleteExclusion(connection, question, currentNode);
				}
				connection.commit();
			} catch (SQLException | RuntimeException failure) {
				connection.rollback();
				throw failure;
			}
		} catch (SQLException exception) {
			throw new IllegalStateException("Could not update Question output exclusion", exception);
		}
	}

	private void deleteExclusion(Connection connection, Question question, CurriculumNode currentNode)
			throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("""
				DELETE FROM question_output_exclusions
				WHERE question_id = ?
				  AND current_curriculum_node_id = ?
				""")) {
			statement.setLong(1, question.getId());
			statement.setLong(2, currentNode.getId());

			// Deleting an exclusion that is already absent is deliberately harmless.
			statement.executeUpdate();
		}
	}

	private void insertExclusion(Connection connection, Question question, CurriculumNode currentNode)
			throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("""
				INSERT OR IGNORE INTO question_output_exclusions
				    (question_id, current_curriculum_node_id)
				VALUES (?, ?)
				""")) {
			statement.setLong(1, question.getId());
			statement.setLong(2, currentNode.getId());

			// The composite primary key makes repeated exclusion requests idempotent.
			statement.executeUpdate();
		}
	}

	private void requireActiveExam(Connection connection, long questionId) throws SQLException {

		// The Question object may have been loaded before its
		// Exam was marked complete. Use persisted Exam state.
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT e.capture_state
				FROM questions q
				JOIN exam_booklets b ON b.id = q.booklet_id
				JOIN exams e ON e.id = b.exam_id
				WHERE q.id = ?
				""")) {
			statement.setLong(1, questionId);
			try (ResultSet result = statement.executeQuery()) {
				if (!result.next()) {
					throw new IllegalStateException("Question does not exist: " + questionId);
				}
				if ("COMPLETE".equals(result.getString("capture_state"))) {
					throw new IllegalStateException(
							"Exam is complete; reactivate it before " + "changing revision output applicability.");
				}
			}
		}
	}

	private void validateCurrentNode(Question question, CurriculumNode currentNode) {
		if (currentNode == null) {
			throw new NullPointerException("currentNode");
		}
		if (currentNode.getId() < 1) {
			throw new IllegalArgumentException("currentNode must have a persistent identifier");
		}
		if (!currentNode.getSyllabusVersion().isCurrent()) {
			throw new IllegalArgumentException("Output exclusion requires a current curriculum node");
		}
		CurriculumLevel level = currentNode.getLevel();
		if (level != CurriculumLevel.SUBTOPIC && level != CurriculumLevel.DESCRIPTOR) {
			throw new IllegalArgumentException("Output exclusion requires a Subtopic or Descriptor");
		}
		if (!question.getExam().getSubject().equals(currentNode.getSyllabusVersion().getSubject())) {
			throw new IllegalArgumentException("Question and current curriculum node must belong to the same Subject");
		}
	}

	private void validateQuestion(Question question) {
		if (question == null) {
			throw new NullPointerException("question");
		}
		if (question.getId() < 1) {
			throw new IllegalArgumentException("question must have a persistent identifier");
		}
	}
}
