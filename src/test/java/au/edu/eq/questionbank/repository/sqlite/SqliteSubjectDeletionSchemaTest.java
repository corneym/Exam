package au.edu.eq.questionbank.repository.sqlite;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqliteSubjectDeletionSchemaTest {

	@TempDir
	Path directory;

	@Test
	void deletionPermissionCannotBeCommittedAndMissingGuardIsDetected() throws Exception {
		var database = new SqliteDatabase(directory.resolve("guards.db"));
		database.initialiseSchema();
		try (var connection = database.openConnection(); var statement = connection.createStatement()) {
			statement.execute("INSERT INTO subjects VALUES (1, 'Biology')");
			connection.setAutoCommit(false);
			try (var insert = connection.prepareStatement(
					"""
							INSERT INTO subject_deletions
							SELECT ?, 1, portable_id, 'Biology', NULL, NULL, NULL, 'backup', ?, '2026-12-01T00:00:00Z', 'DELETING'
							FROM portable_entity_identities WHERE entity_type = 'SUBJECT' AND local_id = 1
							""")) {
				insert.setString(1, UUID.randomUUID().toString());
				insert.setString(2, "a".repeat(64));
				insert.executeUpdate();
			}
			assertThrows(SQLException.class, connection::commit);
			connection.rollback();
			connection.setAutoCommit(true);
			statement.execute("DROP TRIGGER trg_subject_deletion_entity_insert");
		}
		assertThrows(SQLException.class, database::verifySchema);
	}

	@Test
	void migrationFrom52IsAtomicRetryableAndPreservesIdentities() throws Exception {
		SqliteDatabase database = new SqliteDatabase(directory.resolve("migration.db"));
		database.initialiseSchema();
		try (var connection = database.openConnection(); var statement = connection.createStatement()) {
			statement.execute("INSERT INTO subjects(subject_name) VALUES ('Biology')");
			HistoricalSchemaFixture.removeVersion53Objects(statement);
			statement.execute("UPDATE schema_version SET version = 52");
			statement.execute(
					"CREATE TRIGGER fail53 BEFORE UPDATE ON schema_version WHEN NEW.version = 53 BEGIN SELECT RAISE(ABORT, 'injected'); END");
		}
		assertThrows(SQLException.class, database::initialiseSchema);
		assertEquals(52, database.schemaVersion());
		database.verifySchema();
		try (var connection = database.openConnection(); var statement = connection.createStatement()) {
			statement.execute("DROP TRIGGER fail53");
		}
		database.initialiseSchema();
		database.initialiseSchema();
		assertEquals(SqliteDatabase.latestSchemaVersion(), database.schemaVersion());
		database.verifySchema();
		database.verifyIntegrity();
		try (var connection = database.openConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT COUNT(*) FROM portable_entity_identities WHERE entity_type = 'SUBJECT'")) {
			rows.next();
			assertEquals(1, rows.getInt(1));
		}
	}
}
