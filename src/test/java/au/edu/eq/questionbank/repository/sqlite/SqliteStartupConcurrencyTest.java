package au.edu.eq.questionbank.repository.sqlite;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumWriter;

class SqliteStartupConcurrencyTest {

	@TempDir
	Path tempDirectory;

	@Test
	void waitsForAnExistingWriterBeforeReadingTheEmptySchema() throws Exception {
		Path path = tempDirectory.resolve("first-run.db");
		SqliteDatabase database = new SqliteDatabase(path);
		try (var executor = Executors.newSingleThreadExecutor();
				Connection writer = database.openConnection();
				Statement lock = writer.createStatement()) {
			lock.execute("BEGIN IMMEDIATE");
			CountDownLatch started = new CountDownLatch(1);
			var initialisation = executor.submit(() -> {
				started.countDown();
				new SqliteDatabase(path).initialiseSchema();
				return null;
			});
			try {
				assertTrue(started.await(10, TimeUnit.SECONDS));

				// The released code reads the empty schema and fails immediately when
				// upgrading its read lock. Correct startup waits at the write boundary.
				assertThrows(TimeoutException.class, () -> initialisation.get(250, TimeUnit.MILLISECONDS));
			} finally {
				lock.execute("ROLLBACK");
			}
			initialisation.get(20, TimeUnit.SECONDS);
		}
		assertSaveAndReopen(path);
	}

	@Test
	void concurrentFirstRunsBothCompleteAndPreserveSavedData() throws Exception {
		Path path = tempDirectory.resolve("concurrent.db");
		CountDownLatch ready = new CountDownLatch(2);
		CountDownLatch start = new CountDownLatch(1);
		try (var executor = Executors.newFixedThreadPool(2)) {
			var first = executor.submit(() -> {
				ready.countDown();
				assertTrue(start.await(10, TimeUnit.SECONDS));
				new SqliteDatabase(path).initialiseSchema();
				return null;
			});
			var second = executor.submit(() -> {
				ready.countDown();
				assertTrue(start.await(10, TimeUnit.SECONDS));
				new SqliteDatabase(path).initialiseSchema();
				return null;
			});
			try {
				assertTrue(ready.await(10, TimeUnit.SECONDS));
			} finally {
				start.countDown();
			}
			first.get(20, TimeUnit.SECONDS);
			second.get(20, TimeUnit.SECONDS);
		}
		assertSaveAndReopen(path);
	}

	@Test
	void reportsAnUnreleasedWriterAndAllowsLaterInitialisation() throws Exception {
		Path path = tempDirectory.resolve("locked.db");
		SqliteDatabase database = new SqliteDatabase(path);
		try (Connection writer = database.openConnection(); Statement lock = writer.createStatement()) {
			lock.execute("BEGIN IMMEDIATE");
			try {
				SQLException failure = assertThrows(SQLException.class, database::initialiseSchema);
				assertEquals(5, failure.getErrorCode());
				assertTrue(failure.getMessage().contains("SQLITE_BUSY"));
				assertEquals(0, database.schemaVersion());
			} finally {
				lock.execute("ROLLBACK");
			}
		}
		database.initialiseSchema();
		assertSaveAndReopen(path);
	}

	private void assertSaveAndReopen(Path path) throws Exception {
		SqliteDatabase database = new SqliteDatabase(path);
		var saved = new SqliteCurriculumWriter(database).insertSubject("Physics");
		SqliteDatabase reopened = new SqliteDatabase(path);
		reopened.initialiseSchema();
		assertEquals(SqliteDatabase.latestSchemaVersion(), reopened.schemaVersion());
		assertEquals(List.of(saved), new SqliteCurriculumRepository(reopened).findAllSubjects());
		reopened.verifySchema();
		reopened.verifyIntegrity();
	}
}
