package au.edu.eq.questionbank.repository.curriculum;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import au.edu.eq.questionbank.model.Descriptor;
import au.edu.eq.questionbank.model.MappingStatus;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.Subtopic;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.model.Topic;
import au.edu.eq.questionbank.model.Unit;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;

class SqliteCurriculumMappingReviewWriterTest {

	// Test environment and collaborators.
	private SqliteDatabase database;
	@TempDir
	Path tempDir;

	// Curriculum and assessment fixtures.
	private SyllabusVersion otherTargetVersion;
	private Descriptor otherVersionTarget;
	private Descriptor source;
	private Subtopic sourceSubtopic;
	private SyllabusVersion sourceVersion;
	private Descriptor targetOne;
	private Subtopic targetSubtopicOne;
	private Subtopic targetSubtopicTwo;
	private Descriptor targetTwo;
	private SyllabusVersion targetVersion;

	@Test
	void confirmsMultipleMappingsAndMarksReviewMatched() throws Exception {
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		writer.confirmMappings(source, targetVersion, List.of(targetOne, targetTwo));
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			try (ResultSet result = statement.executeQuery("""
					SELECT target_node_id, mapping_status
					FROM curriculum_mappings
					WHERE source_node_id = 12
					ORDER BY target_node_id
					""")) {
				assertTrue(result.next());
				assertEquals(22, result.getLong("target_node_id"));
				assertEquals("CONFIRMED", result.getString("mapping_status"));
				assertTrue(result.next());
				assertEquals(23, result.getLong("target_node_id"));
				assertEquals("CONFIRMED", result.getString("mapping_status"));
				assertFalse(result.next());
			}
			try (ResultSet result = statement.executeQuery("""
					SELECT review_outcome
					FROM curriculum_mapping_reviews
					WHERE source_node_id = 12
					  AND target_syllabus_version_id = 2
					""")) {
				assertTrue(result.next());
				assertEquals("MATCHED", result.getString("review_outcome"));
				assertFalse(result.next());
			}
		}
	}

	@Test
	void confirmsMultipleSubtopicMappingsAndMarksReviewMatched() throws Exception {
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		writer.confirmMappings(sourceSubtopic, targetVersion, List.of(targetSubtopicOne, targetSubtopicTwo));
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			try (ResultSet result = statement.executeQuery("""
					SELECT target_node_id, mapping_status
					FROM curriculum_mappings
					WHERE source_node_id = 13
					ORDER BY target_node_id
					""")) {
				assertTrue(result.next());
				assertEquals(24, result.getLong("target_node_id"));
				assertEquals("CONFIRMED", result.getString("mapping_status"));
				assertTrue(result.next());
				assertEquals(25, result.getLong("target_node_id"));
				assertEquals("CONFIRMED", result.getString("mapping_status"));
				assertFalse(result.next());
			}
			try (ResultSet result = statement.executeQuery("""
					SELECT review_outcome
					FROM curriculum_mapping_reviews
					WHERE source_node_id = 13
					  AND target_syllabus_version_id = 2
					""")) {
				assertTrue(result.next());
				assertEquals("MATCHED", result.getString("review_outcome"));
				assertFalse(result.next());
			}
		}
	}

	@Test
	void confirmsNoMatchForSubtopic() throws Exception {
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		writer.confirmNoMatch(sourceSubtopic, targetVersion);
		try (Connection connection = database.openConnection();
				Statement statement = connection.createStatement();
				ResultSet result = statement.executeQuery("""
						SELECT review_outcome
						FROM curriculum_mapping_reviews
						WHERE source_node_id = 13
						  AND target_syllabus_version_id = 2
						""")) {
			assertTrue(result.next());
			assertEquals("NO_MATCH", result.getString("review_outcome"));
			assertFalse(result.next());
		}
	}

	@Test
	void confirmsNoMatchWithoutCreatingMapping() throws Exception {
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		writer.confirmNoMatch(source, targetVersion);
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			try (ResultSet result = statement.executeQuery("""
					SELECT COUNT(*) AS mapping_count
					FROM curriculum_mappings
					WHERE source_node_id = 12
					""")) {
				assertTrue(result.next());
				assertEquals(0, result.getInt("mapping_count"));
			}
			try (ResultSet result = statement.executeQuery("""
					SELECT review_outcome
					FROM curriculum_mapping_reviews
					WHERE source_node_id = 12
					  AND target_syllabus_version_id = 2
					""")) {
				assertTrue(result.next());
				assertEquals("NO_MATCH", result.getString("review_outcome"));
				assertFalse(result.next());
			}
		}
	}

	@Test
	void editingOneTargetVersionPreservesMappingsAndReviewForAnotherVersion() throws Exception {
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		writer.confirmMappings(source, targetVersion, List.of(targetOne));
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			statement.execute("""
					INSERT INTO curriculum_mappings
					    (source_node_id, target_node_id, mapping_status)
					VALUES (12, 32, 'CONFIRMED')
					""");
			statement.execute("""
					INSERT INTO curriculum_mapping_reviews
					    (source_node_id, target_syllabus_version_id, review_outcome)
					VALUES (12, 3, 'MATCHED')
					""");
		}
		writer.replaceMappings(source, targetVersion, List.of(targetTwo));
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			try (ResultSet result = statement.executeQuery("""
					SELECT target_node_id
					FROM curriculum_mappings
					WHERE source_node_id = 12
					ORDER BY target_node_id
					""")) {
				assertTrue(result.next());
				assertEquals(23, result.getLong("target_node_id"));
				assertTrue(result.next());
				assertEquals(32, result.getLong("target_node_id"));
				assertFalse(result.next());
			}
			try (ResultSet result = statement.executeQuery("""
					SELECT target_syllabus_version_id, review_outcome
					FROM curriculum_mapping_reviews
					WHERE source_node_id = 12
					ORDER BY target_syllabus_version_id
					""")) {
				assertTrue(result.next());
				assertEquals(2, result.getLong("target_syllabus_version_id"));
				assertEquals("MATCHED", result.getString("review_outcome"));
				assertTrue(result.next());
				assertEquals(3, result.getLong("target_syllabus_version_id"));
				assertEquals("MATCHED", result.getString("review_outcome"));
				assertFalse(result.next());
			}
		}
	}

	@Test
	void rejectsReviewsThatAreNotDirectedFromNonCurrentToCurrent() throws Exception {
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		assertThrows(IllegalArgumentException.class,
				() -> writer.confirmMappings(targetOne, sourceVersion, List.of(source)));
		assertThrows(IllegalArgumentException.class,
				() -> writer.confirmMappings(source, otherTargetVersion, List.of(otherVersionTarget)));
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			try (ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM curriculum_mappings")) {
				assertTrue(result.next());
				assertEquals(0, result.getInt(1));
			}
			try (ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM curriculum_mapping_reviews")) {
				assertTrue(result.next());
				assertEquals(0, result.getInt(1));
			}
		}
	}

	@Test
	void rejectsWhenPersistedCurrentFlagsNoLongerMatchTheReviewEndpoints() throws Exception {
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			statement.execute("UPDATE syllabus_versions SET is_current = 0 WHERE id = 2");
			statement.execute("UPDATE syllabus_versions SET is_current = 1 WHERE id = 1");
		}
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		assertThrows(IllegalArgumentException.class,
				() -> writer.confirmMappings(source, targetVersion, List.of(targetOne)));
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			try (ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM curriculum_mappings")) {
				assertTrue(result.next());
				assertEquals(0, result.getInt(1));
			}
			try (ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM curriculum_mapping_reviews")) {
				assertTrue(result.next());
				assertEquals(0, result.getInt(1));
			}
		}
	}

	@Test
	void promotesExistingSuggestedMappingWhenReviewIsConfirmed() throws Exception {
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			statement.execute("""
					INSERT INTO curriculum_mappings
					    (source_node_id, target_node_id, mapping_status)
					VALUES (12, 22, 'SUGGESTED')
					""");
		}
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		writer.confirmMappings(source, targetVersion, List.of(targetOne, targetTwo));
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			try (ResultSet result = statement.executeQuery("""
					SELECT target_node_id, mapping_status
					FROM curriculum_mappings
					WHERE source_node_id = 12
					ORDER BY target_node_id
					""")) {
				assertTrue(result.next());
				assertEquals(22, result.getLong("target_node_id"));
				assertEquals("CONFIRMED", result.getString("mapping_status"));
				assertTrue(result.next());
				assertEquals(23, result.getLong("target_node_id"));
				assertEquals("CONFIRMED", result.getString("mapping_status"));
				assertFalse(result.next());
			}
			try (ResultSet result = statement.executeQuery("""
					SELECT review_outcome
					FROM curriculum_mapping_reviews
					WHERE source_node_id = 12
					  AND target_syllabus_version_id = 2
					""")) {
				assertTrue(result.next());
				assertEquals("MATCHED", result.getString("review_outcome"));
				assertFalse(result.next());
			}
		}
	}

	@Test
	void refusesNoMatchWhenConfirmedMappingExistsWithoutReview() throws Exception {
		var historicalMapping = HistoricalCurriculumMappingFixture.insertWithoutReview(database, source, targetOne,
				MappingStatus.CONFIRMED);
		assertTrue(new SqliteCurriculumMappingReviewRepository(database).findOutcome(source, targetVersion).isEmpty());
		SqliteCurriculumMappingReviewWriter reviewWriter = new SqliteCurriculumMappingReviewWriter(database);
		assertThrows(IllegalStateException.class, () -> reviewWriter.confirmNoMatch(source, targetVersion));
		var retainedMapping = new SqliteCurriculumMappingRepository(database).findTargets(source).getFirst();
		assertEquals(historicalMapping.getId(), retainedMapping.getId());
		assertEquals(MappingStatus.CONFIRMED, retainedMapping.getStatus());
		try (Connection connection = database.openConnection();
				Statement statement = connection.createStatement();
				ResultSet result = statement.executeQuery("""
						SELECT COUNT(*) AS review_count
						FROM curriculum_mapping_reviews
						WHERE source_node_id = 12
						  AND target_syllabus_version_id = 2
						""")) {
			assertTrue(result.next());
			assertEquals(0, result.getInt("review_count"));
		}
	}

	@Test
	void rejectsMappingBetweenDifferentCurriculumLevels() {
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		assertThrows(IllegalArgumentException.class,
				() -> writer.confirmMappings(sourceSubtopic, targetVersion, List.of(targetOne)));
	}

	@Test
	void rejectsTargetThatMisrepresentsItsPersistedSyllabusAndRollsBackReview() throws Exception {
		Topic claimedParent = (Topic) targetOne.getParent();
		Descriptor fabricatedTarget = new Descriptor(32, targetVersion, claimedParent, "1.1.9", "Fabricated target", 9);
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		assertThrows(IllegalArgumentException.class,
				() -> writer.confirmMappings(source, targetVersion, List.of(targetOne, fabricatedTarget)));
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			try (ResultSet result = statement.executeQuery("""
					SELECT COUNT(*)
					FROM curriculum_mappings
					WHERE source_node_id = 12
					""")) {
				assertTrue(result.next());
				assertEquals(0, result.getInt(1));
			}
			try (ResultSet result = statement.executeQuery("""
					SELECT COUNT(*)
					FROM curriculum_mapping_reviews
					WHERE source_node_id = 12
					""")) {
				assertTrue(result.next());
				assertEquals(0, result.getInt(1));
			}
		}
	}

	@Test
	void rejectsTargetThatMisrepresentsThePersistedCurrentFlag() throws Exception {
		SyllabusVersion fabricatedVersion = new SyllabusVersion(targetVersion.getId(), targetVersion.getSubject(),
				targetVersion.getName(), false);
		Unit fabricatedUnit = new Unit(20, fabricatedVersion, "1", "New unit", 0);
		Topic fabricatedTopic = new Topic(21, fabricatedVersion, fabricatedUnit, "1.1", "New topic", 0);
		Descriptor fabricatedTarget = new Descriptor(targetOne.getId(), fabricatedVersion, fabricatedTopic,
				targetOne.getCode(), targetOne.getName(), targetOne.getDisplayOrder());
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		assertThrows(IllegalArgumentException.class,
				() -> writer.confirmMappings(source, targetVersion, List.of(fabricatedTarget)));
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			try (ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM curriculum_mappings")) {
				assertTrue(result.next());
				assertEquals(0, result.getInt(1));
			}
			try (ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM curriculum_mapping_reviews")) {
				assertTrue(result.next());
				assertEquals(0, result.getInt(1));
			}
		}
	}

	@Test
	void replacesMatchedReviewWithNoMatch() throws Exception {
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		writer.confirmMappings(source, targetVersion, List.of(targetOne, targetTwo));
		writer.replaceWithNoMatch(source, targetVersion);
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			try (ResultSet result = statement.executeQuery("""
					SELECT COUNT(*) AS mapping_count
					FROM curriculum_mappings
					WHERE source_node_id = 12
					""")) {
				assertTrue(result.next());
				assertEquals(0, result.getInt("mapping_count"));
			}
			try (ResultSet result = statement.executeQuery("""
					SELECT review_outcome
					FROM curriculum_mapping_reviews
					WHERE source_node_id = 12
					  AND target_syllabus_version_id = 2
					""")) {
				assertTrue(result.next());
				assertEquals("NO_MATCH", result.getString("review_outcome"));
			}
		}
	}

	@Test
	void replacesNoMatchReviewWithMultipleMappings() throws Exception {
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		writer.confirmNoMatch(source, targetVersion);
		writer.replaceMappings(source, targetVersion, List.of(targetOne, targetTwo));
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			try (ResultSet result = statement.executeQuery("""
					SELECT target_node_id
					FROM curriculum_mappings
					WHERE source_node_id = 12
					ORDER BY target_node_id
					""")) {
				assertTrue(result.next());
				assertEquals(22, result.getLong("target_node_id"));
				assertTrue(result.next());
				assertEquals(23, result.getLong("target_node_id"));
				assertFalse(result.next());
			}
			try (ResultSet result = statement.executeQuery("""
					SELECT review_outcome
					FROM curriculum_mapping_reviews
					WHERE source_node_id = 12
					  AND target_syllabus_version_id = 2
					""")) {
				assertTrue(result.next());
				assertEquals("MATCHED", result.getString("review_outcome"));
			}
		}
	}

	@Test
	void rollsBackDeletedMappingsWhenEditedReplacementCannotBeInserted() throws Exception {
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		writer.confirmMappings(source, targetVersion, List.of(targetOne));
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			statement.execute("""
					CREATE TRIGGER reject_second_review_mapping
					BEFORE INSERT ON curriculum_mappings
					WHEN NEW.target_node_id = 23
					BEGIN
					    SELECT RAISE(ABORT, 'replacement rejected');
					END
					""");
		}
		assertThrows(SQLException.class,
				() -> writer.replaceMappings(source, targetVersion, List.of(targetOne, targetTwo)));
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			try (ResultSet result = statement.executeQuery("""
					SELECT target_node_id, mapping_status
					FROM curriculum_mappings
					WHERE source_node_id = 12
					ORDER BY target_node_id
					""")) {
				assertTrue(result.next());
				assertEquals(22, result.getLong("target_node_id"));
				assertEquals("CONFIRMED", result.getString("mapping_status"));
				assertFalse(result.next());
			}
			try (ResultSet result = statement.executeQuery("""
					SELECT review_outcome
					FROM curriculum_mapping_reviews
					WHERE source_node_id = 12
					  AND target_syllabus_version_id = 2
					""")) {
				assertTrue(result.next());
				assertEquals("MATCHED", result.getString("review_outcome"));
				assertFalse(result.next());
			}
		}
	}

	@Test
	void rollsBackSuggestedPromotionWhenLaterMappingCannotBeConfirmed() throws Exception {
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			statement.execute("""
					INSERT INTO curriculum_mappings
					    (source_node_id, target_node_id, mapping_status)
					VALUES (12, 22, 'SUGGESTED')
					""");
			statement.execute("""
					CREATE TRIGGER reject_second_mapping
					BEFORE INSERT ON curriculum_mappings
					WHEN NEW.target_node_id = 23
					BEGIN
					    SELECT RAISE(ABORT, 'forced mapping failure');
					END
					""");
		}
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		assertThrows(SQLException.class,
				() -> writer.confirmMappings(source, targetVersion, List.of(targetOne, targetTwo)));
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			try (ResultSet result = statement.executeQuery("""
					SELECT target_node_id, mapping_status
					FROM curriculum_mappings
					WHERE source_node_id = 12
					""")) {
				assertTrue(result.next());
				assertEquals(22, result.getLong("target_node_id"));
				assertEquals("SUGGESTED", result.getString("mapping_status"));
				assertFalse(result.next());
			}
			try (ResultSet result = statement.executeQuery("""
					SELECT COUNT(*) AS review_count
					FROM curriculum_mapping_reviews
					WHERE source_node_id = 12
					  AND target_syllabus_version_id = 2
					""")) {
				assertTrue(result.next());
				assertEquals(0, result.getInt("review_count"));
			}
		}
	}

	@ParameterizedTest
	@CsvSource({ "true,missing", "false,missing", "true,version", "false,version", "true,level", "false,level",
			"true,subject", "false,subject" })
	void rejectsForgedPersistentEndpointsWithoutChangingExistingReview(boolean forgeSource, String corruption)
			throws Exception {
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		writer.confirmMappings(source, targetVersion, List.of(targetOne));
		var originalMappings = new SqliteCurriculumMappingRepository(database).findAll();
		Descriptor endpoint = forgeSource ? source : targetOne;
		long forgedId = switch (corruption) {
		case "missing" -> 999999;
		case "version" -> otherVersionTarget.getId();
		case "level" -> forgeSource ? sourceSubtopic.getId() : targetSubtopicOne.getId();
		case "subject" -> endpoint.getId();
		default -> throw new AssertionError(corruption);
		};
		if ("subject".equals(corruption)) {

			// Keep the supplied identity plausible while changing its persisted ownership.
			try (Connection connection = database.openConnection();
					Statement statement = connection.createStatement()) {
				statement.execute("INSERT INTO subjects (id, subject_name) VALUES (2, 'Physics')");
				statement.execute("UPDATE syllabus_versions SET subject_id = 2 WHERE id = "
						+ endpoint.getSyllabusVersion().getId());
			}
		}
		Descriptor forged = new Descriptor(forgedId, endpoint.getSyllabusVersion(), (Topic) endpoint.getParent(),
				endpoint.getCode(), endpoint.getName(), endpoint.getDisplayOrder());
		Descriptor suppliedSource = forgeSource ? forged : source;
		Descriptor suppliedTarget = forgeSource ? targetOne : forged;
		assertThrows(IllegalArgumentException.class,
				() -> writer.confirmMappings(suppliedSource, targetVersion, List.of(suppliedTarget)));
		assertThrows(IllegalArgumentException.class,
				() -> writer.replaceMappings(suppliedSource, targetVersion, List.of(suppliedTarget)));

		// Read raw identities: the subject-corruption cases intentionally cannot be
		// reconstructed.
		assertStoredReviewState(originalMappings.getFirst().getId(), "CONFIRMED", "MATCHED");
	}

	@Test
	void duplicateReviewRollsBackNewMappingsAndPreservesExistingReview() throws Exception {
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		writer.confirmMappings(source, targetVersion, List.of(targetOne));
		long mappingId = new SqliteCurriculumMappingRepository(database).findAll().getFirst().getId();
		assertThrows(SQLException.class, () -> writer.confirmMappings(source, targetVersion, List.of(targetTwo)));
		assertStoredReviewState(mappingId, "CONFIRMED", "MATCHED");
	}

	@Test
	void missingReviewCannotBeReplacedEvenWhenHistoricalMappingExists() throws Exception {
		var mapping = HistoricalCurriculumMappingFixture.insertWithoutReview(database, source, targetOne,
				MappingStatus.SUGGESTED);
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		assertThrows(IllegalStateException.class,
				() -> writer.replaceMappings(source, targetVersion, List.of(targetTwo)));
		assertThrows(IllegalStateException.class, () -> writer.replaceWithNoMatch(source, targetVersion));
		assertStoredReviewState(mapping.getId(), "SUGGESTED", null);
	}

	@Test
	void nullReviewArgumentsDoNotChangePersistentState() throws Exception {
		assertThrows(NullPointerException.class, () -> new SqliteCurriculumMappingReviewWriter(null));
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		assertThrows(NullPointerException.class, () -> writer.confirmMappings(null, targetVersion, List.of(targetOne)));
		assertThrows(NullPointerException.class, () -> writer.confirmMappings(source, null, List.of(targetOne)));
		assertThrows(NullPointerException.class, () -> writer.confirmMappings(source, targetVersion, null));
		assertThrows(NullPointerException.class,
				() -> writer.confirmMappings(source, targetVersion, Arrays.asList(targetOne, null)));
		assertTrue(new SqliteCurriculumMappingRepository(database).findAll().isEmpty());
		assertTrue(new SqliteCurriculumMappingReviewRepository(database).findOutcome(source, targetVersion).isEmpty());
	}

	@ParameterizedTest
	@CsvSource({ "curriculum_mappings,INSERT", "curriculum_mappings,UPDATE", "curriculum_mapping_reviews,INSERT",
			"curriculum_mapping_reviews,UPDATE" })
	void rollsBackMappingAndReviewWhenSqlFailsAfterRowChange(String table, String operation) throws Exception {
		SqliteCurriculumMappingReviewWriter writer = new SqliteCurriculumMappingReviewWriter(database);
		boolean replacement = table.equals("curriculum_mapping_reviews") && operation.equals("UPDATE");
		long mappingId;
		if (replacement) {
			writer.confirmMappings(source, targetVersion, List.of(targetOne));
			mappingId = new SqliteCurriculumMappingRepository(database).findAll().getFirst().getId();
		} else {
			mappingId = HistoricalCurriculumMappingFixture
					.insertWithoutReview(database, source, targetOne, MappingStatus.SUGGESTED).getId();
		}
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {

			// FAIL retains the triggering statement's changes until the writer rolls back.
			statement.execute("""
					CREATE TRIGGER fail_review_write AFTER %s ON %s
					BEGIN
					    SELECT RAISE(FAIL, 'Injected failure after row change');
					END
					""".formatted(operation, table));
		}
		if (replacement) {
			assertThrows(SQLException.class, () -> writer.replaceWithNoMatch(source, targetVersion));
		} else {
			assertThrows(SQLException.class,
					() -> writer.confirmMappings(source, targetVersion, List.of(targetOne, targetTwo)));
		}
		assertStoredReviewState(mappingId, replacement ? "CONFIRMED" : "SUGGESTED", replacement ? "MATCHED" : null);
	}

	private void assertStoredReviewState(long mappingId, String status, String outcome) throws Exception {
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			try (ResultSet result = statement.executeQuery(
					"SELECT id, source_node_id, target_node_id, mapping_status FROM curriculum_mappings")) {
				assertTrue(result.next());
				assertEquals(mappingId, result.getLong("id"));
				assertEquals(source.getId(), result.getLong("source_node_id"));
				assertEquals(targetOne.getId(), result.getLong("target_node_id"));
				assertEquals(status, result.getString("mapping_status"));
				assertFalse(result.next());
			}
			try (ResultSet result = statement.executeQuery(
					"SELECT source_node_id, target_syllabus_version_id, review_outcome FROM curriculum_mapping_reviews")) {
				if (outcome != null) {
					assertTrue(result.next());
					assertEquals(source.getId(), result.getLong("source_node_id"));
					assertEquals(targetVersion.getId(), result.getLong("target_syllabus_version_id"));
					assertEquals(outcome, result.getString("review_outcome"));
				}
				assertFalse(result.next());
			}
		}
	}

	@BeforeEach
	void setUp() throws Exception {
		database = new SqliteDatabase(tempDir.resolve("questionbank.db"));
		database.initialiseSchema();
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			statement.execute("INSERT INTO subjects (id, subject_name) VALUES (1, 'Chemistry')");
			statement.execute("""
					INSERT INTO syllabus_versions
					    (id, subject_id, syllabus_name, is_current)
					VALUES
					    (1, 1, 'Old syllabus', 0),
					    (2, 1, 'New syllabus', 1),
					    (3, 1, 'Other target syllabus', 0)
					""");
			statement.execute("""
					INSERT INTO curriculum_nodes
					    (id, syllabus_version_id, parent_id, curriculum_code,
					     curriculum_name, curriculum_level, display_order)
					VALUES
					    (10, 1, NULL, '1', 'Old unit', 'UNIT', 0),
					    (11, 1, 10, '1.1', 'Old topic', 'TOPIC', 0),
					    (12, 1, 11, '1.1.1', 'Old descriptor', 'DESCRIPTOR', 0),
					    (13, 1, 11, '1.1.9', 'Old subtopic', 'SUBTOPIC', 1),
					    (20, 2, NULL, '1', 'New unit', 'UNIT', 0),
					    (21, 2, 20, '1.1', 'New topic', 'TOPIC', 0),
					    (22, 2, 21, '1.1.1', 'First new descriptor', 'DESCRIPTOR', 0),
					    (23, 2, 21, '1.1.2', 'Second new descriptor', 'DESCRIPTOR', 1),
					    (24, 2, 21, '1.1.8', 'First new subtopic', 'SUBTOPIC', 2),
					    (25, 2, 21, '1.1.9', 'Second new subtopic', 'SUBTOPIC', 3),
					    (30, 3, NULL, '1', 'Other target unit', 'UNIT', 0),
					    (31, 3, 30, '1.1', 'Other target topic', 'TOPIC', 0),
					    (32, 3, 31, '1.1.1', 'Other target descriptor', 'DESCRIPTOR', 0)
					""");
		}
		Subject subject = new Subject(1, "Chemistry");
		sourceVersion = new SyllabusVersion(1, subject, "Old syllabus", false);
		targetVersion = new SyllabusVersion(2, subject, "New syllabus", true);
		otherTargetVersion = new SyllabusVersion(3, subject, "Other target syllabus", false);
		Unit sourceUnit = new Unit(10, sourceVersion, "1", "Old unit", 0);
		Topic sourceTopic = new Topic(11, sourceVersion, sourceUnit, "1.1", "Old topic", 0);
		sourceSubtopic = new Subtopic(13, sourceVersion, sourceTopic, "1.1.9", "Old subtopic", 1);
		source = new Descriptor(12, sourceVersion, sourceTopic, "1.1.1", "Old descriptor", 0);
		Unit targetUnit = new Unit(20, targetVersion, "1", "New unit", 0);
		Topic targetTopic = new Topic(21, targetVersion, targetUnit, "1.1", "New topic", 0);
		targetSubtopicOne = new Subtopic(24, targetVersion, targetTopic, "1.1.8", "First new subtopic", 2);
		targetSubtopicTwo = new Subtopic(25, targetVersion, targetTopic, "1.1.9", "Second new subtopic", 3);
		targetOne = new Descriptor(22, targetVersion, targetTopic, "1.1.1", "First new descriptor", 0);
		targetTwo = new Descriptor(23, targetVersion, targetTopic, "1.1.2", "Second new descriptor", 1);
		Unit otherTargetUnit = new Unit(30, otherTargetVersion, "1", "Other target unit", 0);
		Topic otherTargetTopic = new Topic(31, otherTargetVersion, otherTargetUnit, "1.1", "Other target topic", 0);
		otherVersionTarget = new Descriptor(32, otherTargetVersion, otherTargetTopic, "1.1.1",
				"Other target descriptor", 0);
	}
}
