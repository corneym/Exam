package au.edu.eq.questionbank.service.workpackage;

import static au.edu.eq.questionbank.service.workpackage.SubjectDeletionStore.execute;
import static au.edu.eq.questionbank.service.workpackage.SubjectDeletionStore.exists;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import au.edu.eq.questionbank.repository.identity.SqliteExamAssignmentGraphReader;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;

/**
 * Exact Exam ownership inventory; shared Subject definitions are never
 * selected.
 */
final class ExamDeletionStore {

	private static final Map<EntityType, String> TABLES = Map.ofEntries(Map.entry(EntityType.EXAM, "exams"),
			Map.entry(EntityType.EXAM_BOOKLET, "exam_booklets"), Map.entry(EntityType.ANSWER_FILE, "answer_files"),
			Map.entry(EntityType.SOURCE_DOCUMENT, "source_documents"),
			Map.entry(EntityType.SOURCE_QUESTION, "source_questions"), Map.entry(EntityType.QUESTION, "questions"),
			Map.entry(EntityType.ANSWER, "answers"), Map.entry(EntityType.QUESTION_IMAGE, "question_images"),
			Map.entry(EntityType.SHARED_QUESTION_CONTEXT, "shared_question_contexts"));

	private ExamDeletionStore() {
	}

	static Map<EntityType, List<Long>> inventory(Connection connection, long subjectId, long examId)
			throws SQLException {
		var graph = SqliteExamAssignmentGraphReader.readInTransaction(connection, subjectId, examId);
		Map<EntityType, List<Long>> ids = new EnumMap<>(EntityType.class);
		for (EntityType type : TABLES.keySet()) {
			ids.put(type, graph.ids(type));
		}
		List<Long> documents = new ArrayList<>();
		for (long id : graph.ids(EntityType.SOURCE_DOCUMENT)) {
			if (!exists(connection, """
					SELECT 1 FROM exam_booklets WHERE source_document_id = ? AND exam_id <> ?
					UNION ALL SELECT 1 FROM answer_files WHERE source_document_id = ? AND exam_id <> ?
					""", id, examId, id, examId)) {
				documents.add(id);
			}
		}
		ids.put(EntityType.SOURCE_DOCUMENT, List.copyOf(documents));
		return Map.copyOf(ids);
	}

	static void requireNoLiveDependencies(Connection connection, long examId, UUID portableId) throws SQLException {
		if (exists(connection, """
				SELECT 1 FROM exam_work_assignments a JOIN exam_work_assignment_states s USING (assignment_id)
				WHERE a.exam_portable_id = ? AND s.state = 'ACTIVE'
				UNION ALL SELECT 1 FROM exam_work_assignment_exam_locks WHERE exam_portable_id = ?
				""", portableId.toString(), portableId.toString())
				|| exists(connection, "SELECT 1 FROM contributor_assignment_sessions WHERE exam_local_id = ?", examId)
				|| exists(connection,
						"SELECT 1 FROM contributor_assignment_selection WHERE assignment_id IS NOT NULL")) {
			throw new SQLException("Finish or cancel the relevant Work Assignment before deleting this Exam.");
		}
		if (exists(connection,
				"""
						SELECT 1 FROM mock_exam_selections s JOIN mock_examinations m ON m.exam_id = s.exam_id
						JOIN portable_entity_identities i ON i.entity_type = 'QUESTION' AND i.portable_id = s.question_portable_id
						JOIN questions q ON q.id = i.local_id JOIN exam_booklets b ON b.id = q.booklet_id
						WHERE b.exam_id = ? AND m.finalised_at IS NULL
						UNION ALL
						SELECT 1 FROM mock_exam_reservations r JOIN portable_entity_identities i
						ON i.entity_type = r.entity_type AND i.portable_id = r.entity_portable_id
						WHERE r.released_at IS NULL AND (
						 (i.entity_type = 'QUESTION' AND i.local_id IN
						  (SELECT q.id FROM questions q JOIN exam_booklets b ON b.id = q.booklet_id WHERE b.exam_id = ?))
						 OR (i.entity_type = 'SOURCE_QUESTION' AND i.local_id IN
						  (SELECT q.id FROM source_questions q JOIN exam_booklets b ON b.id = q.booklet_id WHERE b.exam_id = ?)))
						""",
				examId, examId, examId)) {
			throw new SQLException(
					"Remove this Exam's Questions from draft mock examinations and release their reservations first.");
		}
	}

	static void recordInventory(Connection connection, UUID operation, Map<EntityType, List<Long>> graph)
			throws SQLException {
		for (var entry : graph.entrySet()) {
			for (long id : entry.getValue()) {
				if (execute(connection, """
						INSERT INTO exam_deletion_entities
						SELECT ?, entity_type, local_id, portable_id, revision_id FROM portable_entity_identities
						WHERE entity_type = ? AND local_id = ? AND retired = 0
						""", operation.toString(), entry.getKey().name(), id) != 1) {
					throw new SQLException("Missing Exam deletion identity: " + entry.getKey() + ":" + id);
				}
			}
		}
	}

	static void deleteGraph(Connection connection, UUID operation) throws SQLException {
		deleteChildren(connection, operation, "booklet_applicability_reviews", "booklet_id", EntityType.EXAM_BOOKLET);
		deleteChildren(connection, operation, "answer_regions", "answer_id", EntityType.ANSWER);
		deleteChildren(connection, operation, "question_output_exclusions", "question_id", EntityType.QUESTION);
		deleteChildren(connection, operation, "question_content_parts", "question_id", EntityType.QUESTION);
		deleteChildren(connection, operation, "question_regions", "question_id", EntityType.QUESTION);
		deleteChildren(connection, operation, "shared_question_context_content_parts", "shared_context_id",
				EntityType.SHARED_QUESTION_CONTEXT);
		deleteChildren(connection, operation, "shared_question_context_images", "shared_context_id",
				EntityType.SHARED_QUESTION_CONTEXT);
		deleteChildren(connection, operation, "shared_question_context_regions", "shared_context_id",
				EntityType.SHARED_QUESTION_CONTEXT);
		for (EntityType type : List.of(EntityType.QUESTION_IMAGE, EntityType.ANSWER, EntityType.QUESTION,
				EntityType.SHARED_QUESTION_CONTEXT, EntityType.SOURCE_QUESTION, EntityType.EXAM_BOOKLET,
				EntityType.ANSWER_FILE, EntityType.EXAM, EntityType.SOURCE_DOCUMENT)) {
			deleteChildren(connection, operation, TABLES.get(type), "id", type);
		}
	}

	private static void deleteChildren(Connection connection, UUID operation, String table, String column,
			EntityType type) throws SQLException {
		execute(connection, "DELETE FROM " + table + " WHERE " + column
				+ " IN (SELECT local_id FROM exam_deletion_entities WHERE operation_id = ? AND entity_type = ?)",
				operation.toString(), type.name());
	}
}
