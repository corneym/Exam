package au.edu.eq.questionbank.repository.sqlite;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.sql.SQLException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqliteDisposedAssignmentBaselineSchemaTest {

	@TempDir
	Path directory;

	@Test
	void version53UpgradeRollsBackRetriesAndReopensWithoutChangingIdentity() throws Exception {
		var database = new SqliteDatabase(directory.resolve("v53.db"));
		database.initialiseSchema();
		String identity;
		try (var connection = database.openConnection(); var statement = connection.createStatement()) {
			statement.execute("INSERT INTO subjects(subject_name) VALUES ('Physics')");
			try (var rows = statement
					.executeQuery("SELECT portable_id FROM portable_entity_identities WHERE entity_type = 'SUBJECT'")) {
				rows.next();
				identity = rows.getString(1);
			}
			HistoricalSchemaFixture.removeVersion54Objects(statement);
			statement.execute("UPDATE schema_version SET version = 53");
			statement.execute("""
					CREATE TRIGGER fail54 BEFORE UPDATE ON schema_version WHEN NEW.version = 54
					BEGIN SELECT RAISE(ABORT, 'injected'); END
					""");
		}
		assertThrows(SQLException.class, database::initialiseSchema);
		assertEquals(53, database.schemaVersion());
		database.verifySchema();
		try (var connection = database.openConnection(); var statement = connection.createStatement()) {
			assertThrows(SQLException.class,
					() -> statement.executeQuery("SELECT * FROM disposed_assignment_baselines"));
			statement.execute("DROP TRIGGER fail54");
		}
		database.initialiseSchema();
		database.initialiseSchema();
		assertEquals(SqliteDatabase.latestSchemaVersion(), database.schemaVersion());
		database.verifyIntegrity();
		try (var connection = database.openConnection(); var statement = connection.createStatement()) {
			try (var rows = statement
					.executeQuery("SELECT portable_id FROM portable_entity_identities WHERE entity_type = 'SUBJECT'")) {
				rows.next();
				assertEquals(identity, rows.getString(1));
			}
			statement.execute("DROP TRIGGER trg_disposed_assignment_preserve_session");
		}
		assertThrows(SQLException.class, database::verifySchema);
	}
}
