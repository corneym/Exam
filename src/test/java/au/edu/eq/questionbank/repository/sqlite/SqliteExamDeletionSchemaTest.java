package au.edu.eq.questionbank.repository.sqlite;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.sql.SQLException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqliteExamDeletionSchemaTest {

	@TempDir
	Path directory;

	@Test
	void upgradeIsAtomicRetryableAndPreservesIdentity() throws Exception {
		var database = new SqliteDatabase(directory.resolve("upgrade.db"));
		database.initialiseSchema();
		String identity;
		try (var connection = database.openConnection(); var statement = connection.createStatement()) {
			statement.execute("INSERT INTO subjects VALUES (1, 'Physics')");
			try (var rows = statement
					.executeQuery("SELECT portable_id FROM portable_entity_identities WHERE entity_type = 'SUBJECT'")) {
				rows.next();
				identity = rows.getString(1);
			}
			HistoricalSchemaFixture.removeVersion55Objects(statement);
			statement.execute("UPDATE schema_version SET version = 54");
			statement.execute(
					"CREATE TRIGGER fail55 BEFORE UPDATE ON schema_version WHEN NEW.version = 55 BEGIN SELECT RAISE(ABORT, 'injected'); END");
		}
		assertThrows(SQLException.class, database::initialiseSchema);
		assertEquals(54, database.schemaVersion());
		database.verifySchema();
		try (var connection = database.openConnection(); var statement = connection.createStatement()) {
			assertThrows(SQLException.class, () -> statement.executeQuery("SELECT * FROM exam_deletions"));
			statement.execute("DROP TRIGGER fail55");
		}
		database.initialiseSchema();
		database.initialiseSchema();
		assertEquals(SqliteDatabase.latestSchemaVersion(), database.schemaVersion());
		database.verifyIntegrity();
		database.verifySchema();
		try (var connection = database.openConnection(); var statement = connection.createStatement()) {
			try (var rows = statement
					.executeQuery("SELECT portable_id FROM portable_entity_identities WHERE entity_type = 'SUBJECT'")) {
				rows.next();
				assertEquals(identity, rows.getString(1));
			}
			statement.execute("DROP TRIGGER trg_exam_deletion_entity_insert");
		}
		assertThrows(SQLException.class, database::verifySchema);
	}

	@Test
	void deletionIntentCannotEscapeItsTransaction() throws Exception {
		var database = new SqliteDatabase(directory.resolve("fresh.db"));
		database.initialiseSchema();
		try (var connection = database.openConnection(); var statement = connection.createStatement()) {
			statement.execute("INSERT INTO subjects VALUES (1, 'Physics')");
			statement.execute("INSERT INTO exam_providers VALUES (1, 'Provider')");
			statement.execute(
					"INSERT INTO exams(id,subject_id,provider_id,exam_year,exam_name) VALUES (1,1,1,2026,'Exam')");
			connection.setAutoCommit(false);
			statement.execute("""
					INSERT INTO exam_deletions
					SELECT '00000000-0000-0000-0000-000000000001',1,s.portable_id,'Physics',1,e.portable_id,
					'subjects/Physics/exams/Provider/2026/Exam','backup',
					'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa','now','DELETING'
					FROM portable_entity_identities s, portable_entity_identities e
					WHERE s.entity_type='SUBJECT' AND s.local_id=1 AND e.entity_type='EXAM' AND e.local_id=1
					""");
			assertThrows(SQLException.class, connection::commit);
			connection.rollback();
		}
		database.verifySchema();
	}
}
