package au.edu.eq.questionbank.service.workpackage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.service.workpackage.SubjectImportAssetStager.StagedPackage;

/**
 * Exercises additive mappings through real independently exported Subject
 * packages.
 */
class SubjectImportCurriculumMappingsTest {

	@TempDir
	Path directory;

	@Test
	void importsCompleteMappingAndReplaysWithoutDuplicates() throws Exception {
		Fixture fixture = fixture();
		var inspection = new SubjectSnapshotIntakePreview(fixture.masterDb()).inspect(fixture.incomingArchive());
		UUID incomingMapping = inspection.records().stream()
				.filter(record -> record.recordType().equals("CURRICULUM_MAPPING")).findFirst().orElseThrow()
				.recordId();
		Map<String, List<String>> unrelatedBefore = unrelated(fixture);
		var coordinator = new SubjectImportCoordinator(fixture.master());
		var result = coordinator.executeNewSubject(inspection, fixture.incomingArchive());
		assertTrue(result.applied());
		assertFalse(result.replay());
		assertBiologyMapping(fixture);
		assertEquals(unrelatedBefore, unrelated(fixture));
		assertNotEquals(incomingMapping, new SqlitePortableIdentityRepository(fixture.masterDb())
				.requireByLocalId(EntityType.CURRICULUM_MAPPING, mappingId(fixture)).portableId());
		assertEquals(1,
				rows(fixture.masterDb(),
						"SELECT * FROM portable_identity_aliases " + "WHERE entity_type = 'CURRICULUM_MAPPING'")
						.size());
		Map<String, List<String>> after = databaseState(fixture.masterDb());
		assertTrue(coordinator.executeNewSubject(inspection, fixture.incomingArchive()).replay());
		assertEquals(after, databaseState(fixture.masterDb()));
	}

	@Test
	void rollingBackAfterMappingInsertionRemovesNodesMappingsAndAliasesTogether() throws Exception {
		Fixture fixture = fixture();
		var inspection = new SubjectSnapshotIntakePreview(fixture.masterDb()).inspect(fixture.incomingArchive());
		SubjectImportApprovalPlan plan = SubjectImportApprovalPlan.prepareNewSubject(inspection, Map.of());

		// This package has no assets. Decode a private archive copy, then exercise
		// the writer's caller-owned transaction after every graph row is inserted.
		Path stagedArchive = Files.copy(fixture.incomingArchive(), directory.resolve("private.examwork"));
		StagedPackage staged = new StagedPackage(plan.reviewedIncoming().packageId(), plan.approvalSha256(), directory,
				stagedArchive, List.of());
		SubjectImportGraphWriter writer = new SubjectImportGraphWriter(fixture.masterDb());
		var decoded = writer.decode(staged, plan);
		Map<String, List<String>> before = databaseState(fixture.masterDb());
		try (Connection connection = fixture.masterDb().openConnection()) {
			connection.setAutoCommit(false);
			try {
				writer.apply(connection, plan, staged, decoded, "Reviewed additive mapping");
				try (Statement statement = connection.createStatement();
						ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM curriculum_mappings")) {
					assertTrue(result.next());
					assertEquals(2, result.getInt(1), "Both the unrelated and new mappings must exist before rollback");
				}
			} finally {
				connection.rollback();
			}
		}
		assertEquals(before, databaseState(fixture.masterDb()));
	}

	private Fixture fixture() throws Exception {
		ApplicationConfig source = initialise("source");
		ApplicationConfig master = initialise("master");
		SqliteDatabase sourceDb = new SqliteDatabase(source.databasePath());
		SqliteDatabase masterDb = new SqliteDatabase(master.databasePath());
		for (int version = 11; version <= 12; version++) {
			addVersion(sourceDb, version, 1);
		}
		addMapping(sourceDb);
		execute(masterDb, "INSERT INTO subjects (id, subject_name) VALUES (2, 'Chemistry')");
		addVersion(masterDb, 21, 2);
		addVersion(masterDb, 22, 2);
		execute(masterDb, "INSERT INTO curriculum_mappings (id, source_node_id, target_node_id, mapping_status) "
				+ "VALUES (999, 213, 223, 'SUGGESTED')");
		execute(masterDb, "DELETE FROM subjects WHERE id = 1");
		Path incomingArchive = directory.resolve("incoming.examwork");
		export(source, incomingArchive);
		return new Fixture(master, masterDb, incomingArchive);
	}

	private ApplicationConfig initialise(String name) throws Exception {
		ApplicationConfig config = ApplicationConfig.fromDataRoot(directory.resolve(name));
		Files.createDirectories(config.dataRoot());
		SqliteDatabase database = new SqliteDatabase(config.databasePath());
		database.initialiseSchema();
		execute(database, "INSERT INTO subjects (id, subject_name) VALUES (1, 'Biology')");
		return config;
	}

	private void addVersion(SqliteDatabase database, int version, int subject) throws Exception {
		execute(database,
				"INSERT INTO syllabus_versions (id, subject_id, syllabus_name, is_current) VALUES (" + version + ", "
						+ subject + ", '" + (version % 10 == 1 ? "2019" : "2025") + "', 0)",
				"INSERT INTO curriculum_nodes (id, syllabus_version_id, parent_id, curriculum_code, "
						+ "curriculum_name, curriculum_level, display_order) VALUES " + "(" + (version * 10 + 1) + ", "
						+ version + ", NULL, 'U1', 'Unit', 'UNIT', 0)," + "(" + (version * 10 + 2) + ", " + version
						+ ", " + (version * 10 + 1) + ", 'T1', 'Topic', 'TOPIC', 0)," + "(" + (version * 10 + 3) + ", "
						+ version + ", " + (version * 10 + 2) + ", 'S1', 'Subtopic', 'SUBTOPIC', 0)");
	}

	private void addMapping(SqliteDatabase database) throws Exception {
		execute(database, "INSERT INTO curriculum_mappings (id, source_node_id, target_node_id, mapping_status) "
				+ "VALUES (1, 113, 123, 'CONFIRMED')");
	}

	private void export(ApplicationConfig config, Path archive) throws Exception {

		// Export deliberately creates a fresh package for each subsequent review.
		Files.deleteIfExists(archive);
		new SubjectSnapshotExporter(new SqliteDatabase(config.databasePath()), new ManagedDataLayout(config.dataRoot()))
				.export(1, archive);
	}

	private void assertBiologyMapping(Fixture fixture) throws Exception {
		assertEquals(List.of("2019|2025|S1|S1|CONFIRMED"), biologyMappings(fixture));
		fixture.masterDb().verifyIntegrity();
	}

	private List<String> biologyMappings(Fixture fixture) throws Exception {
		return rows(fixture.masterDb(), """
				SELECT sv.syllabus_name, tv.syllabus_name, s.curriculum_code, t.curriculum_code, m.mapping_status
				FROM curriculum_mappings m JOIN curriculum_nodes s ON s.id = m.source_node_id
				JOIN curriculum_nodes t ON t.id = m.target_node_id
				JOIN syllabus_versions sv ON sv.id = s.syllabus_version_id
				JOIN syllabus_versions tv ON tv.id = t.syllabus_version_id
				WHERE sv.subject_id = (SELECT id FROM subjects WHERE subject_name = 'Biology')
				  AND tv.subject_id = sv.subject_id
				""");
	}

	private long mappingId(Fixture fixture) throws Exception {
		return Long
				.parseLong(rows(fixture.masterDb(), "SELECT id FROM curriculum_mappings WHERE id <> 999").getFirst());
	}

	private Map<String, List<String>> unrelated(Fixture fixture) throws Exception {
		return Map.of("subject", rows(fixture.masterDb(), "SELECT * FROM subjects WHERE id = 2"), "versions",
				rows(fixture.masterDb(), "SELECT * FROM syllabus_versions WHERE subject_id = 2"), "nodes",
				rows(fixture.masterDb(), "SELECT * FROM curriculum_nodes WHERE syllabus_version_id IN (21, 22)"),
				"mappings", rows(fixture.masterDb(), "SELECT * FROM curriculum_mappings WHERE id = 999"));
	}

	private Map<String, List<String>> databaseState(SqliteDatabase database) throws Exception {
		Map<String, List<String>> state = new TreeMap<>();
		for (String table : rows(database, "SELECT name FROM sqlite_master WHERE type = 'table'")) {
			state.put(table, rows(database, "SELECT * FROM \"" + table.replace("\"", "\"\"") + "\""));
		}
		return state;
	}

	private List<String> rows(SqliteDatabase database, String sql) throws Exception {
		try (Connection connection = database.openConnection();
				Statement statement = connection.createStatement();
				ResultSet result = statement.executeQuery(sql)) {
			List<String> rows = new ArrayList<>();
			while (result.next()) {
				List<String> fields = new ArrayList<>();
				for (int i = 1; i <= result.getMetaData().getColumnCount(); i++) {
					fields.add(String.valueOf(result.getString(i)));
				}
				rows.add(String.join("|", fields));
			}
			return rows.stream().sorted().toList();
		}
	}

	private void execute(SqliteDatabase database, String... sql) throws Exception {
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			for (String command : sql) {
				statement.execute(command);
			}
		}
	}

	private record Fixture(ApplicationConfig master, SqliteDatabase masterDb, Path incomingArchive) {
	}
}
