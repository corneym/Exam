package au.edu.eq.questionbank.repository.identity;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.EnumMap;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.identity.SqliteSubjectGraphReader.SubjectGraph;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;

class SqliteSubjectPortableRecordReaderTest {

	@TempDir
	Path directory;

	@Test
	void successfulRepeatedReadsLeaveSnapshotUnchangedAndReleaseFile() throws Exception {
		Path snapshot = snapshot();
		var graph = new SqliteSubjectGraphReader(snapshot).read(1);
		var reader = new SqliteSubjectPortableRecordReader(snapshot);
		byte[] before = Files.readAllBytes(snapshot);
		assertEquals(reader.read(graph), reader.read(graph));
		assertUnchangedAndReleased(snapshot, before);
	}

	@Test
	void incompleteGraphFailsClosureAndReleasesSnapshot() throws Exception {
		Path snapshot = snapshot();
		var graph = new SqliteSubjectGraphReader(snapshot).read(1);
		var incomplete = selections(graph, EntityType.SYLLABUS_VERSION, List.of());
		byte[] before = Files.readAllBytes(snapshot);
		var reader = new SqliteSubjectPortableRecordReader(snapshot);
		SQLException failure = assertThrows(SQLException.class, () -> reader.read(incomplete));
		assertTrue(failure.getMessage().startsWith("Incomplete Subject export:"));
		assertEquals(3, reader.read(graph).size());
		assertUnchangedAndReleased(snapshot, before);
	}

	@Test
	void missingIdentityRetainsFailureMessageAndReleasesSnapshot() throws Exception {
		Path snapshot = snapshot();
		var graph = new SqliteSubjectGraphReader(snapshot).read(1);
		var missing = selections(graph, EntityType.CURRICULUM_NODE, List.of(999L));
		byte[] before = Files.readAllBytes(snapshot);
		SQLException failure = assertThrows(SQLException.class,
				() -> new SqliteSubjectPortableRecordReader(snapshot).read(missing));
		assertEquals("Missing portable identity: CURRICULUM_NODE:999", failure.getMessage());
		assertUnchangedAndReleased(snapshot, before);
	}

	@Test
	void malformedIdentityFailsClosedAndReleasesSnapshot() throws Exception {
		Path snapshot = snapshot();
		var graph = new SqliteSubjectGraphReader(snapshot).read(1);

		// Deliberately corrupt only this disposable snapshot, bypassing schema
		// defences to exercise the reader's independent malformed-data check.
		mutate(snapshot, "PRAGMA ignore_check_constraints = ON", "DROP TRIGGER app_portable_identity_immutable",
				"DROP TRIGGER app_portable_revision_history_update", """
						UPDATE portable_entity_identities
						SET portable_id = 'xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx'
						WHERE entity_type = 'SUBJECT'
						""");
		byte[] before = Files.readAllBytes(snapshot);
		SQLException failure = assertThrows(SQLException.class,
				() -> new SqliteSubjectPortableRecordReader(snapshot).read(graph));
		assertEquals("Invalid persisted portable UUID", failure.getMessage());
		assertUnchangedAndReleased(snapshot, before);
	}

	@Test
	void missingContentTableFailsAfterIdentitySelectionAndReleasesSnapshot() throws Exception {
		Path snapshot = snapshot();
		var graph = new SqliteSubjectGraphReader(snapshot).read(1);
		mutate(snapshot, "DROP TABLE curriculum_nodes");
		byte[] before = Files.readAllBytes(snapshot);
		SQLException failure = assertThrows(SQLException.class,
				() -> new SqliteSubjectPortableRecordReader(snapshot).read(graph));
		assertTrue(failure.getMessage().contains("no such table"));
		assertUnchangedAndReleased(snapshot, before);
	}

	@Test
	void missingSnapshotIsNotCreatedAndNullGraphIsRejected() throws Exception {
		Path snapshot = snapshot();
		var graph = new SqliteSubjectGraphReader(snapshot).read(1);
		Path absent = directory.resolve("absent.db");
		var reader = new SqliteSubjectPortableRecordReader(absent);
		assertThrows(NullPointerException.class, () -> reader.read(null));
		assertThrows(SQLException.class, () -> reader.read(graph));
		assertFalse(Files.exists(absent));
	}

	private void assertUnchangedAndReleased(Path snapshot, byte[] before) throws Exception {
		assertArrayEquals(before, Files.readAllBytes(snapshot));
		assertFalse(Files.exists(Path.of(snapshot + "-journal")));
		assertFalse(Files.exists(Path.of(snapshot + "-wal")));
		assertFalse(Files.exists(Path.of(snapshot + "-shm")));

		// On Windows an outstanding SQLite file handle prevents this deletion.
		// This also exercises native resource release on the target desktop OS.
		Files.delete(snapshot);
		assertFalse(Files.exists(snapshot));
	}

	private void mutate(Path snapshot, String... sql) throws SQLException {
		try (var connection = new SqliteDatabase(snapshot).openConnection();
				var statement = connection.createStatement()) {
			for (String command : sql) {
				statement.execute(command);
			}
		}
	}

	private SubjectGraph selections(SubjectGraph graph, EntityType type, List<Long> ids) {
		var selections = new EnumMap<>(graph.localIds());
		selections.put(type, ids);
		return new SubjectGraph(graph.subjectId(), graph.subjectName(), selections);
	}

	private Path snapshot() throws Exception {
		Path live = directory.resolve("live.db");
		var database = new SqliteDatabase(live);
		database.initialiseSchema();
		mutate(live, "INSERT INTO subjects (id, subject_name) VALUES (1, 'Physics')",
				"INSERT INTO syllabus_versions (id, subject_id, syllabus_name, is_current) VALUES (1, 1, '2025', 1)",
				"""
						INSERT INTO curriculum_nodes (id, syllabus_version_id, parent_id, curriculum_code,
						    curriculum_name, curriculum_level, display_order)
						VALUES (1, 1, NULL, 'U1', 'Unit 1', 'UNIT', 0)
						""");
		Path snapshot = directory.resolve("snapshot.db");
		database.createConsistentSnapshot(snapshot);
		return snapshot;
	}
}
