package au.edu.eq.questionbank.service.workpackage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.UUID;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.ManagedAssetPublicationLock;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.sqlite.HistoricalSchemaFixture;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.service.backup.BackupException;

class SubjectDeletionServiceTest {

	@TempDir
	Path directory;

	private static int count(SqliteDatabase db, String table) throws Exception {
		return Integer.parseInt(scalar(db, "SELECT COUNT(*) FROM " + table));
	}

	private static void execute(SqliteDatabase db, String... sql) throws Exception {
		try (var connection = db.openConnection(); var statement = connection.createStatement()) {
			for (String command : sql) {
				statement.execute(command);
			}
		}
	}

	private static String scalar(SqliteDatabase db, String sql) throws Exception {
		try (var connection = db.openConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery(sql)) {
			assertTrue(rows.next());
			return rows.getString(1);
		}
	}

	@Test
	void authoritativeDeletionRetiresIdentitiesAndPreservesSharedSourcesAndOtherSubjects() throws Exception {
		var config = source("local");
		var db = new SqliteDatabase(config.databasePath());
		execute(db, "INSERT INTO subjects VALUES (2, 'Physics')",
				"INSERT INTO exams (id, subject_id, provider_id, exam_year, exam_name) VALUES (32, 2, 21, 2025, 'Other')",
				"INSERT INTO exam_booklets (id, exam_id, source_document_id, booklet_name) VALUES (62, 32, 51, 'Shared PDF')");
		var service = new SubjectDeletionService(config);
		var selected = service.inspect(1);
		var result = service.delete(selected);
		assertFalse(result.cleanupPending());
		assertTrue(Files.isRegularFile(result.backupPath()));
		assertEquals(1, count(db, "subjects"));
		assertEquals(1, count(db, "exam_providers"));
		assertEquals(1, count(db, "source_documents"));
		assertTrue(Files.exists(config.dataRoot().resolve("subjects/Biology/exams/questions.pdf")));
		assertFalse(Files.exists(config.dataRoot().resolve("subjects/Biology/exams/answers.pdf")));
		assertTrue(count(db, "portable_entity_retirements") > 5);
		assertEquals(0, count(db, "questions"));
		db.verifyIntegrity();
		db.verifySchema();
	}

	@Test
	void backupAndDeletionHoldBothDatabaseWriterAndPublicationLock() throws Exception {
		var config = source("concurrent");
		var database = new SqliteDatabase(config.databasePath());
		var service = new SubjectDeletionService(config, point -> {
			if (point == SubjectDeletionService.FaultPoint.AFTER_BACKUP) {
				assertThrows(IOException.class, () -> {
					try (var _ = ManagedAssetPublicationLock.acquire(config.dataRoot())) {
					}
				});
				assertThrows(SQLException.class, () -> {
					try (var connection = database.openConnection(); var statement = connection.createStatement()) {
						statement.execute("PRAGMA busy_timeout = 1");
						statement.execute("UPDATE questions SET question_text = 'concurrent replacement'");
					}
				});
			}
		});
		assertFalse(service.delete(service.inspect(1)).cleanupPending());
	}

	@Test
	void changedCleanupFileIsNeverDeletedOnRecovery() throws Exception {
		var config = source("changed-file");
		var database = new SqliteDatabase(config.databasePath());
		execute(database, "INSERT INTO subjects VALUES (2, 'Physics')");
		var service = new SubjectDeletionService(config, point -> {
			if (point == SubjectDeletionService.FaultPoint.AFTER_DATABASE_COMMIT) {
				throw new IOException("interrupted");
			}
		});
		assertTrue(service.delete(service.inspect(1)).cleanupPending());
		Path file = config.dataRoot().resolve("subjects/Biology/exams/questions.pdf");
		Files.writeString(file, "changed since deletion plan");
		var pending = ManagedAssetPublicationRecovery.recoverPending(config);
		assertEquals(1, pending.size());
		assertEquals("Biology", pending.getFirst().subjectName());
		assertTrue(pending.getFirst().problem().contains(file.toString()));
		assertTrue(Files.exists(pending.getFirst().backupPath()));
		assertEquals("changed since deletion plan", Files.readString(file));
		assertEquals("CLEANUP",
				scalar(new SqliteDatabase(config.databasePath()), "SELECT state FROM subject_deletions"));
		assertEquals("Physics", scalar(database, "SELECT subject_name FROM subjects"));

		// Pending cleanup neither blocks unrelated writes nor another Subject's
		// deletion.
		execute(database, "INSERT INTO subjects VALUES (3, 'Chemistry')");
		var ordinary = new SubjectDeletionService(config);
		assertFalse(ordinary.delete(ordinary.inspect(3)).cleanupPending());
		Path preserved = directory.resolve("preserved-changed-file.pdf");
		Files.move(file, preserved);
		assertTrue(ManagedAssetPublicationRecovery.recoverPending(config).isEmpty());
		assertEquals("changed since deletion plan", Files.readString(preserved));
		assertEquals(0,
				Integer.parseInt(scalar(database, "SELECT COUNT(*) FROM subject_deletions WHERE state <> 'COMPLETE'")));
		database.verifyIntegrity();
	}

	@Test
	void coordinatorActiveAssignmentBlocksDeletionAndClosedHistorySurvives() throws Exception {
		var config = source("coordinator");
		var db = new SqliteDatabase(config.databasePath());
		execute(db,
				"UPDATE exams SET expected_question_booklet_count = 1, expected_answer_file_count = 1 WHERE id = 31");
		try (var files = Files.walk(config.dataRoot().resolve("subjects"))) {
			for (Path file : files.filter(path -> path.toString().endsWith(".pdf")).toList()) {
				try (var document = new PDDocument()) {
					document.addPage(new PDPage());
					document.save(file.toFile());
				}
			}
		}
		var subject = new Subject(1, "Biology");
		var exam = new SqliteExamWriter(db).findExamsForSubject(subject).getFirst();
		UUID assignmentId = UUID.randomUUID();
		var request = new WorkAssignmentExporter.Request(exam, assignmentId, UUID.randomUUID(), "Contributor", false,
				directory.resolve("issued.examwork"));
		new WorkAssignmentIssuanceService(db, new ManagedDataLayout(config.dataRoot())).issue(request);
		assertThrows(SQLException.class, () -> new SubjectDeletionService(config).inspect(1));
		new WorkAssignmentLedger(db).closeWithoutReturn(assignmentId, "Cancelled for Subject removal");
		var service = new SubjectDeletionService(config);
		service.delete(service.inspect(1));
		assertEquals(1, count(db, "exam_work_assignments"));
		assertEquals(1, count(db, "exam_work_assignment_closures"));
		assertEquals("CANCELLED", scalar(db, "SELECT state FROM exam_work_assignment_states"));
		db.verifySchema();
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void deletionPreservesAnotherSubjectsDirectoryWithDifferentWindowsCase() throws Exception {
		assertDeletionPreservesSharedSubjectDirectory("biology");
	}

	@Test
	void deletionPreservesAnotherSubjectsDirectoryWithHistoricallyUntrimmedName() throws Exception {
		assertDeletionPreservesSharedSubjectDirectory(" Biology ");
	}

	@Test
	void failedBackupDoesNotDeleteAnything() throws Exception {
		var config = source("backup-failure");
		Files.writeString(config.dataRoot().resolve("backups"), "blocked backup destination");
		var service = new SubjectDeletionService(config);
		assertThrows(BackupException.class, () -> service.delete(service.inspect(1)));
		assertEquals(1, count(new SqliteDatabase(config.databasePath()), "subjects"));
	}

	@ParameterizedTest
	@EnumSource(value = SubjectDeletionService.FaultPoint.class, names = { "AFTER_BACKUP", "AFTER_GRAPH_DELETE" })
	void failuresBeforeCommitLeaveEntireSubjectAndAssetsIntact(SubjectDeletionService.FaultPoint point)
			throws Exception {
		var config = source("rollback");
		var db = new SqliteDatabase(config.databasePath());
		var service = new SubjectDeletionService(config, reached -> {
			if (reached == point) {
				throw new IOException("injected");
			}
		});
		assertThrows(IOException.class, () -> service.delete(service.inspect(1)));
		assertEquals(1, count(db, "subjects"));
		assertEquals(1, count(db, "questions"));
		assertEquals(0, count(db, "subject_deletions"));
		assertEquals(0, count(db, "portable_entity_retirements"));
		assertTrue(Files.exists(config.dataRoot().resolve("subjects/Biology/exams/questions.pdf")));
		db.verifyIntegrity();
	}

	@Test
	void fileChangedAfterBackupIsNotDeletedOrPublishedAsBackedUp() throws Exception {
		var config = source("backup-race");
		Path file = config.dataRoot().resolve("subjects/Biology/exams/questions.pdf");
		var service = new SubjectDeletionService(config, point -> {
			if (point == SubjectDeletionService.FaultPoint.AFTER_BACKUP) {
				Files.writeString(file, "new external bytes");
			}
		});
		assertThrows(IOException.class, () -> service.delete(service.inspect(1)));
		assertEquals("new external bytes", Files.readString(file));
		var db = new SqliteDatabase(config.databasePath());
		assertEquals(1, count(db, "subjects"));
		assertEquals(0, count(db, "subject_deletions"));
	}

	@Test
	void finalisedMockHistorySurvivesAndReservationsAreReleasedWhileDraftsDisappear() throws Exception {
		var config = source("mocks");
		var db = new SqliteDatabase(config.databasePath());
		String subject = scalar(db, "SELECT portable_id FROM portable_entity_identities WHERE entity_type = 'SUBJECT'");
		String question = scalar(db,
				"SELECT portable_id FROM portable_entity_identities WHERE entity_type = 'QUESTION'");
		String exam = UUID.randomUUID().toString();
		execute(db,
				"INSERT INTO mock_examinations VALUES ('" + exam + "', '" + subject
						+ "', 'Biology', 2026, 0, 90, 0, 90, 1, NULL)",
				"INSERT INTO mock_exam_selections VALUES ('" + exam + "', 'MULTIPLE_CHOICE', 0, '" + question
						+ "', NULL, '1', 2)",
				"UPDATE mock_examinations SET finalised_at = '2026-12-01T00:00:00Z'",
				"INSERT INTO mock_examinations VALUES ('" + UUID.randomUUID() + "', '" + subject
						+ "', 'Biology', 2026, 0, 90, 0, 90, 1, NULL)");
		var service = new SubjectDeletionService(config);
		service.delete(service.inspect(1));
		assertEquals(1, count(db, "mock_examinations"));
		assertEquals(1, count(db, "mock_exam_selections"));
		assertEquals(1, count(db, "mock_exam_reservations"));
		assertNotNull(scalar(db, "SELECT released_at FROM mock_exam_reservations"));
	}

	@Test
	void importedCopyReinstallsUnchangedNewerSnapshotWithSameCanonicalIdentitiesAndHistory() throws Exception {
		var source = source("source");
		var target = empty("target");
		var db = new SqliteDatabase(target.databasePath());
		Path first = export(source, "first");
		install(target, first);
		String subjectIdentity = scalar(db,
				"SELECT portable_id FROM portable_entity_identities WHERE entity_type = 'SUBJECT'");
		int aliases = count(db, "portable_identity_aliases");
		var service = new SubjectDeletionService(target);
		long id = Long.parseLong(scalar(db, "SELECT id FROM subjects"));
		assertFalse(service.delete(service.inspect(id)).cleanupPending());
		assertEquals(0, count(db, "subjects"));
		assertEquals(0, count(db, "portable_entity_retirements"));
		assertEquals(aliases, count(db, "portable_identity_aliases"));
		assertThrows(PackageFormatException.class, () -> new SubjectSnapshotIntakePreview(db).inspect(first));
		Path second = export(source, "second");
		var before = new SubjectImportSnapshotFingerprint().inspect(first);
		var after = new SubjectImportSnapshotFingerprint().inspect(second);
		assertEquals(before.contentSha256(), after.contentSha256());
		assertNotEquals(before.packageId(), after.packageId());
		install(target, second);
		assertEquals(subjectIdentity,
				scalar(db, "SELECT portable_id FROM portable_entity_identities WHERE entity_type = 'SUBJECT'"));
		assertEquals(1, count(db, "questions"));
		assertEquals(2, count(db, "subject_import_packages"));
		assertEquals(1, count(db, "subject_reinstallations"));
		assertEquals(aliases, count(db, "portable_identity_aliases"));
		assertEquals(1, count(new SqliteDatabase(source.databasePath()), "subjects"));

		// A second removal uses the latest accepted snapshot as its freshness floor.
		service.delete(service.inspect(Long.parseLong(scalar(db, "SELECT id FROM subjects"))));
		execute(new SqliteDatabase(source.databasePath()),
				"UPDATE questions SET question_text = 'New authoritative content'");
		install(target, export(source, "third"));
		assertEquals("New authoritative content", scalar(db, "SELECT question_text FROM questions"));
		assertEquals(subjectIdentity,
				scalar(db, "SELECT portable_id FROM portable_entity_identities WHERE entity_type = 'SUBJECT'"));
		assertEquals(2, count(db, "subject_reinstallations"));
		assertEquals(aliases, count(db, "portable_identity_aliases"));
		assertThrows(SQLException.class, () -> execute(db, "DELETE FROM subject_deletions"));
		assertThrows(SQLException.class,
				() -> execute(db, "UPDATE subject_deletion_entities SET portable_id = 'changed'"));
		assertThrows(SQLException.class, () -> execute(db, "DELETE FROM subject_reinstallations"));
		db.verifyIntegrity();
		db.verifySchema();
	}

	@Test
	void installedContributorAssignmentPreventsDeletionWithoutChangingHistory() throws Exception {
		var config = empty("contributor");
		Path archive = WorkAssignmentArchiveFixture.write(directory.resolve("assignment.examwork"));
		new WorkAssignmentInstallationCoordinator(config).install(archive);
		var db = new SqliteDatabase(config.databasePath());
		long subject = Long.parseLong(scalar(db, "SELECT id FROM subjects"));
		assertThrows(SQLException.class, () -> new SubjectDeletionService(config).inspect(subject));
		assertEquals(1, count(db, "contributor_assignment_sessions"));
		assertEquals(0, count(db, "subject_deletions"));
	}

	@Test
	void legacyImportRequiresExactAcceptedArchiveAndPreservesUnknownLedgerHistory() throws Exception {
		var origin = source("legacy-origin");
		var target = empty("legacy-target");
		Path original = export(origin, "legacy-original");
		install(target, original);
		var db = new SqliteDatabase(target.databasePath());
		try (var connection = db.openConnection(); var statement = connection.createStatement()) {
			HistoricalSchemaFixture.removeVersion49Objects(statement);
			statement.execute("UPDATE schema_version SET version = 48");
		}
		db.verifySchema();
		db.initialiseSchema();
		var service = new SubjectDeletionService(target);
		var selected = service.inspect(Long.parseLong(scalar(db, "SELECT id FROM subjects")));
		assertTrue(selected.requiresOriginalSnapshot());
		assertThrows(PackageFormatException.class, () -> service.delete(selected));
		Path newer = export(origin, "legacy-newer");
		assertThrows(PackageFormatException.class, () -> service.delete(selected, newer));
		assertEquals(1, count(db, "subjects"));
		assertEquals(0, count(db, "subject_deletions"));
		assertFalse(service.delete(selected, original).cleanupPending());
		assertEquals(1, count(db, "subject_deletion_snapshot_evidence"));
		assertEquals(1, Integer.parseInt(scalar(db,
				"SELECT COUNT(*) FROM subject_import_packages WHERE originating_snapshot_created_at IS NULL")));
		assertThrows(PackageFormatException.class, () -> new SubjectSnapshotIntakePreview(db).inspect(original));
		install(target, newer);
		assertEquals(1, count(db, "subjects"));
		assertFalse(service.inspect(Long.parseLong(scalar(db, "SELECT id FROM subjects"))).requiresOriginalSnapshot());
		assertThrows(SQLException.class, () -> execute(db, "DELETE FROM subject_deletion_snapshot_evidence"));
		db.verifySchema();
		db.verifyIntegrity();
	}

	@Test
	void pendingCleanupPreservesFilesInAReplacementSubjectsDirectory() throws Exception {
		var config = source("replacement-directory");
		var db = new SqliteDatabase(config.databasePath());
		Path retained = config.dataRoot().resolve("subjects/Biology/legacy/retained.xlsx");
		Files.createDirectories(retained.getParent());
		Files.writeString(retained, "synthetic retained workbook");
		var service = new SubjectDeletionService(config, point -> {
			if (point == SubjectDeletionService.FaultPoint.AFTER_DATABASE_COMMIT) {
				throw new IOException("interrupted");
			}
		});
		assertTrue(service.delete(service.inspect(1)).cleanupPending());
		execute(db, "INSERT INTO subjects VALUES (2, 'Biology')");
		var pending = ManagedAssetPublicationRecovery.recoverPending(config);
		assertEquals(1, pending.size());
		assertTrue(pending.getFirst().problem().contains("live Subject directory"));
		assertEquals("synthetic retained workbook", Files.readString(retained));
		assertEquals(1, count(db, "subjects"));
		assertTrue(Files.exists(config.dataRoot().resolve("subjects/Biology/exams/questions.pdf")));
		db.verifyIntegrity();
	}

	@Test
	void previouslyRetiredRecordIsNotRevivedBySubjectReinstallation() throws Exception {
		var origin = source("retired-source");
		var target = empty("retired-target");
		install(target, export(origin, "retired-first"));
		var db = new SqliteDatabase(target.databasePath());
		execute(db, "DELETE FROM question_content_parts WHERE image_id IS NOT NULL", "DELETE FROM question_images");
		assertEquals(1, count(db, "portable_entity_retirements"));
		var service = new SubjectDeletionService(target);
		service.delete(service.inspect(Long.parseLong(scalar(db, "SELECT id FROM subjects"))));
		Path candidate = export(origin, "retired-newer");
		var preview = new SubjectSnapshotIntakePreview(db).inspect(candidate);
		assertThrows(SQLException.class,
				() -> new SubjectImportCoordinator(target).executeNewSubject(preview, candidate));
		assertEquals(0, count(db, "subjects"));
		assertEquals(1, count(db, "portable_entity_retirements"));
		assertEquals(1, count(db, "subject_import_packages"));
		db.verifyIntegrity();
	}

	@ParameterizedTest
	@EnumSource(value = SubjectDeletionService.FaultPoint.class, names = { "AFTER_DATABASE_COMMIT",
			"AFTER_FILE_DELETE" })
	void restartResumesCommittedCleanupIdempotently(SubjectDeletionService.FaultPoint point) throws Exception {
		var config = source("recovery");
		var db = new SqliteDatabase(config.databasePath());
		var service = new SubjectDeletionService(config, reached -> {
			if (reached == point) {
				throw new IOException("interruption");
			}
		});
		assertTrue(service.delete(service.inspect(1)).cleanupPending());
		assertEquals(0, count(db, "subjects"));
		assertEquals("CLEANUP", scalar(db, "SELECT state FROM subject_deletions"));
		ManagedAssetPublicationRecovery.recoverPending(config);
		ManagedAssetPublicationRecovery.recoverPending(config);
		assertEquals("COMPLETE", scalar(db, "SELECT state FROM subject_deletions"));
		assertFalse(Files.exists(config.dataRoot().resolve("subjects/Biology/exams/questions.pdf")));
		db.verifyIntegrity();
	}

	@Test
	void staleSelectionCannotDeleteAReplacementSubject() throws Exception {
		var config = source("stale");
		var service = new SubjectDeletionService(config);
		var selection = service.inspect(1);
		service.delete(selection);
		execute(new SqliteDatabase(config.databasePath()), "INSERT INTO subjects VALUES (1, 'Biology')");
		assertThrows(SQLException.class, () -> service.delete(selection));
		assertEquals(1, count(new SqliteDatabase(config.databasePath()), "subjects"));
	}

	@Test
	void staleSnapshotAndDifferentAuthorityCannotReinstallDeletedCopy() throws Exception {
		var origin = source("chronology");
		Path older = export(origin, "older");
		Path accepted = export(origin, "accepted");
		var target = empty("chronology-target");
		install(target, accepted);
		var db = new SqliteDatabase(target.databasePath());
		var service = new SubjectDeletionService(target);
		service.delete(service.inspect(Long.parseLong(scalar(db, "SELECT id FROM subjects"))));
		assertThrows(PackageFormatException.class, () -> new SubjectSnapshotIntakePreview(db).inspect(older));
		Path impostor = export(source("other-authority"), "impostor");
		assertThrows(PackageFormatException.class, () -> new SubjectSnapshotIntakePreview(db).inspect(impostor));
		assertEquals(0, count(db, "subjects"));
		assertEquals(1, count(db, "subject_import_packages"));
	}

	@Test
	void verifiedBackupTamperingPreventsDeletion() throws Exception {
		var config = source("tamper");
		var service = new SubjectDeletionService(config, point -> {
			if (point == SubjectDeletionService.FaultPoint.AFTER_BACKUP) {
				try (var paths = Files.walk(config.dataRoot().resolve("backups"))) {
					Path archive = paths.filter(Files::isRegularFile).findFirst().orElseThrow();
					Files.writeString(archive, "tampered");
				}
			}
		});
		assertThrows(IOException.class, () -> service.delete(service.inspect(1)));
		assertEquals(1, count(new SqliteDatabase(config.databasePath()), "subjects"));
	}

	private void assertDeletionPreservesSharedSubjectDirectory(String otherSubjectName) throws Exception {
		var config = source("shared-directory");
		var db = new SqliteDatabase(config.databasePath());
		execute(db, "INSERT INTO subjects VALUES (2, '" + otherSubjectName + "')");
		var layout = new ManagedDataLayout(config.dataRoot());
		assertTrue(Files.isSameFile(layout.subjectDirectory("Biology"), layout.subjectDirectory(otherSubjectName)));
		Path retained = layout.subjectDirectory("Biology").resolve("legacy/retained.xlsx");
		Files.createDirectories(retained.getParent());
		Files.writeString(retained, "synthetic retained workbook without a database file reference");
		var service = new SubjectDeletionService(config);
		var result = service.delete(service.inspect(1));
		assertFalse(result.cleanupPending());
		assertEquals(0, count(db, "subject_deletion_assets"));
		assertEquals("COMPLETE", scalar(db, "SELECT state FROM subject_deletions"));
		assertEquals(otherSubjectName, scalar(db, "SELECT subject_name FROM subjects"));
		assertTrue(ManagedAssetPublicationRecovery.recoverPending(config).isEmpty());
		assertEquals("synthetic retained workbook without a database file reference", Files.readString(retained));
		assertTrue(Files.isRegularFile(layout.subjectDirectory(otherSubjectName).resolve("exams/questions.pdf")));
		db.verifyIntegrity();
	}

	private ApplicationConfig empty(String name) throws Exception {
		var config = ApplicationConfig.fromDataRoot(directory.resolve(name));
		Files.createDirectories(config.dataRoot());
		new SqliteDatabase(config.databasePath()).initialiseSchema();
		return config;
	}

	private Path export(ApplicationConfig config, String name) throws Exception {
		Path path = directory.resolve(name + ".examwork");
		new SubjectSnapshotExporter(new SqliteDatabase(config.databasePath()), new ManagedDataLayout(config.dataRoot()))
				.export(1, path);
		return path;
	}

	private void install(ApplicationConfig config, Path archive) throws Exception {
		var inspection = new SubjectSnapshotIntakePreview(new SqliteDatabase(config.databasePath())).inspect(archive);
		assertTrue(new SubjectImportCoordinator(config).executeNewSubject(inspection, archive).applied());
	}

	private ApplicationConfig source(String name) throws Exception {
		var config = empty(name);
		SubjectImportCoordinatorIntegrationTest.seedSource(new SqliteDatabase(config.databasePath()), config,
				"Biology");
		return config;
	}
}
