package au.edu.eq.questionbank.service.workpackage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.identity.SqliteSubjectGraphReader;
import au.edu.eq.questionbank.repository.identity.SqliteSubjectGraphReader.SubjectGraph;
import au.edu.eq.questionbank.repository.sqlite.SqliteDirectChanges;

/**
 * Transaction-scoped ownership inventory and explicit whole-Subject deletion.
 */
final class SubjectDeletionStore {

	private static final Map<EntityType, String> TABLES = Map.ofEntries(Map.entry(EntityType.SUBJECT, "subjects"),
			Map.entry(EntityType.SYLLABUS_VERSION, "syllabus_versions"),
			Map.entry(EntityType.CURRICULUM_NODE, "curriculum_nodes"),
			Map.entry(EntityType.CURRICULUM_MAPPING, "curriculum_mappings"), Map.entry(EntityType.EXAM, "exams"),
			Map.entry(EntityType.EXAM_BOOKLET, "exam_booklets"), Map.entry(EntityType.ANSWER_FILE, "answer_files"),
			Map.entry(EntityType.SOURCE_DOCUMENT, "source_documents"),
			Map.entry(EntityType.SOURCE_QUESTION, "source_questions"), Map.entry(EntityType.QUESTION, "questions"),
			Map.entry(EntityType.ANSWER, "answers"), Map.entry(EntityType.QUESTION_IMAGE, "question_images"),
			Map.entry(EntityType.SHARED_QUESTION_CONTEXT, "shared_question_contexts"));

	private SubjectDeletionStore() {
	}

	static SubjectGraph inventory(Connection connection, long subjectId) throws SQLException {
		SubjectGraph graph = SqliteSubjectGraphReader.readInTransaction(connection, subjectId);
		Map<EntityType, List<Long>> ids = new EnumMap<>(graph.localIds());
		ids.put(EntityType.EXAM_PROVIDER, List.of());
		List<Long> exclusiveDocuments = new ArrayList<>();
		for (long id : graph.ids(EntityType.SOURCE_DOCUMENT)) {
			if (!exists(connection, """
					SELECT 1 FROM exam_booklets b JOIN exams e ON e.id = b.exam_id
					WHERE b.source_document_id = ? AND e.subject_id <> ?
					UNION ALL
					SELECT 1 FROM answer_files f JOIN exams e ON e.id = f.exam_id
					WHERE f.source_document_id = ? AND e.subject_id <> ?
					""", id, subjectId, id, subjectId)) {
				exclusiveDocuments.add(id);
			}
		}
		ids.put(EntityType.SOURCE_DOCUMENT, exclusiveDocuments);
		return new SubjectGraph(subjectId, graph.subjectName(), ids);
	}

	static void requireNoAssignments(Connection connection, long subjectId, UUID portableId) throws SQLException {
		if (exists(connection, """
				SELECT 1 FROM exam_work_assignments a JOIN exam_work_assignment_states s USING (assignment_id)
				WHERE a.subject_portable_id = ? AND s.state = 'ACTIVE'
				""", portableId.toString()) || exists(connection, """
				SELECT 1 FROM exams e JOIN portable_entity_identities i ON i.entity_type = 'EXAM' AND i.local_id = e.id
				JOIN exam_work_assignment_exam_locks l ON l.exam_portable_id = i.portable_id WHERE e.subject_id = ?
				""", subjectId)) {
			throw new SQLException("Finish or cancel the Subject's active Work Assignments before deleting it.");
		}
		if (exists(connection, "SELECT 1 FROM contributor_assignment_sessions WHERE subject_local_id = ?", subjectId)) {
			throw new SQLException("Submit or remove the Subject's installed Work Assignments before deleting it.");
		}
		if (exists(connection, "SELECT 1 FROM contributor_assignment_selection WHERE assignment_id IS NOT NULL")) {
			throw new SQLException("Leave the active contributor assignment before deleting a Subject.");
		}
	}

	static void recordInventory(Connection connection, UUID operationId, SubjectGraph graph) throws SQLException {
		for (EntityType type : EntityType.values()) {
			for (long id : graph.ids(type)) {
				int count = execute(connection,
						"""
								INSERT INTO subject_deletion_entities(operation_id, entity_type, local_id, portable_id, revision_id)
								SELECT ?, entity_type, local_id, portable_id, revision_id FROM portable_entity_identities
								WHERE entity_type = ? AND local_id = ? AND retired = 0
								""",
						operationId.toString(), type.name(), id);
				if (count != 1) {
					throw new SQLException("Missing identity in Subject deletion inventory: " + type + ":" + id);
				}
			}
		}
	}

	static void deleteGraph(Connection connection, UUID operationId, UUID subjectPortableId) throws SQLException {
		String operation = operationId.toString();

		// Finalised definitions, selections and usage remain immutable historical
		// evidence. Release reservations explicitly; only unfinished drafts disappear.
		execute(connection,
				"UPDATE mock_exam_reservations SET released_at = strftime('%Y-%m-%dT%H:%M:%fZ', 'now') WHERE subject_portable_id = ? AND released_at IS NULL",
				subjectPortableId.toString());
		execute(connection, "DELETE FROM mock_examinations WHERE subject_portable_id = ? AND finalised_at IS NULL",
				subjectPortableId.toString());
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
		deleteChildren(connection, operation, "curriculum_mapping_reviews", "source_node_id",
				EntityType.CURRICULUM_NODE);
		deleteChildren(connection, operation, "curriculum_mapping_reviews", "target_syllabus_version_id",
				EntityType.SYLLABUS_VERSION);
		deleteChildren(connection, operation, "imported_subject_authorities", "subject_local_id", EntityType.SUBJECT);
		for (EntityType type : List.of(EntityType.QUESTION_IMAGE, EntityType.ANSWER, EntityType.QUESTION,
				EntityType.SHARED_QUESTION_CONTEXT, EntityType.SOURCE_QUESTION, EntityType.EXAM_BOOKLET,
				EntityType.ANSWER_FILE, EntityType.EXAM, EntityType.SOURCE_DOCUMENT, EntityType.CURRICULUM_MAPPING,
				EntityType.CURRICULUM_NODE, EntityType.SYLLABUS_VERSION, EntityType.SUBJECT)) {
			deleteChildren(connection, operation, TABLES.get(type), "id", type);
		}
	}

	private static void deleteChildren(Connection connection, String operation, String table, String column,
			EntityType type) throws SQLException {
		execute(connection, "DELETE FROM " + table + " WHERE " + column
				+ " IN (SELECT local_id FROM subject_deletion_entities WHERE operation_id = ? AND entity_type = ?)",
				operation, type.name());
	}

	static boolean exists(Connection connection, String sql, Object... arguments) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			bind(statement, arguments);
			try (var rows = statement.executeQuery()) {
				return rows.next();
			}
		}
	}

	static int execute(Connection connection, String sql, Object... arguments) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			bind(statement, arguments);
			return SqliteDirectChanges.executeUpdate(statement);
		}
	}

	private static void bind(PreparedStatement statement, Object... arguments) throws SQLException {
		for (int index = 0; index < arguments.length; index++) {
			statement.setObject(index + 1, arguments[index]);
		}
	}
}
