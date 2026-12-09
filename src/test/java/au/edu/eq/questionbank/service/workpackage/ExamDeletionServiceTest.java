package au.edu.eq.questionbank.service.workpackage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.ManagedAssetPublicationLock;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.identity.SqlitePortableAliasRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.service.backup.BackupException;

class ExamDeletionServiceTest {

	@TempDir
	Path directory;

	@Test
	void populatedMultiBookletDeletionPreservesSubjectCurriculumSharedSourcesOtherExamsAndHistory() throws Exception {
		var config = source("populated");
		var db = database(config);
		execute(db, "INSERT INTO exam_booklets(id,exam_id,source_document_id,booklet_name) VALUES (62,31,51,'Paper 2')",
				"INSERT INTO questions(id,booklet_id,classification_node_id,question_code,question_text,marks,shared_context_capture_required) VALUES (82,62,103,'2','Second',2,0)",
				"INSERT INTO subjects VALUES (2,'Physics')",
				"INSERT INTO exams(id,subject_id,provider_id,exam_year,exam_name) VALUES (32,1,21,2026,'Other'),(33,2,21,2026,'Other')",
				"INSERT INTO exam_booklets(id,exam_id,source_document_id,booklet_name) VALUES (63,32,51,'Shared PDF')");
		Path syllabus = config.dataRoot().resolve("subjects/Biology/curriculum/Biology 2025/sources/syllabus.pdf");
		Path retained = config.dataRoot().resolve("subjects/Biology/legacy/retained.xlsx");
		Files.createDirectories(retained.getParent());
		Files.writeString(retained, "unrelated provenance");
		var service = new ExamDeletionService(config);
		var selected = service.inspect(1, 31);
		var result = service.delete(selected);
		assertFalse(result.cleanupPending());
		assertTrue(Files.isRegularFile(result.backupPath()));
		assertEquals(2, count(db, "subjects"));
		assertEquals(2, count(db, "exams"));
		assertEquals(1, count(db, "exam_providers"));
		assertEquals(1, count(db, "exam_booklets"));
		assertEquals(1, count(db, "source_documents"));
		for (String table : new String[] { "questions", "answers", "answer_regions", "question_regions",
				"source_questions", "shared_question_contexts", "shared_question_context_regions", "question_images",
				"question_content_parts", "answer_files" }) {
			assertEquals(0, count(db, table), table);
		}
		assertTrue(Files.exists(config.dataRoot().resolve("subjects/Biology/exams/questions.pdf")));
		assertFalse(Files.exists(config.dataRoot().resolve("subjects/Biology/exams/answers.pdf")));
		assertTrue(Files.exists(syllabus));
		assertEquals("unrelated provenance", Files.readString(retained));
		assertEquals(3, count(db, "curriculum_nodes"));
		assertEquals(1, count(db, "syllabus_versions"));
		assertTrue(count(db, "portable_entity_retirements") > 5);
		assertEquals("COMPLETE", scalar(db, "SELECT state FROM exam_deletions"));
		db.verifyIntegrity();
		db.verifySchema();
		database(config).initialiseSchema();
		assertEquals(2, count(database(config), "exams"));
		assertThrows(SQLException.class, () -> service.delete(selected));
	}

	@Test
	void emptyLastExamCanBeDeletedAndRecreatedWithFreshIdentity() throws Exception {
		var config = empty("empty");
		var db = database(config);
		execute(db, "INSERT INTO subjects VALUES (1,'Biology')", "INSERT INTO exam_providers VALUES (21,'QCAA')",
				"INSERT INTO exams(id,subject_id,provider_id,exam_year,exam_name) VALUES (31,1,21,2025,'External Assessment')");
		var service = new ExamDeletionService(config);
		var original = service.inspect(1, 31);
		assertFalse(service.delete(original).cleanupPending());
		assertEquals(1, count(db, "subjects"));
		assertEquals(0, count(db, "exams"));
		execute(db,
				"INSERT INTO exams(id,subject_id,provider_id,exam_year,exam_name) VALUES (31,1,21,2025,'External Assessment')");
		assertNotEquals(original.examPortableId(), service.inspect(1, 31).examPortableId());
		assertThrows(SQLException.class, () -> service.delete(original));
		assertEquals(1, count(db, "exams"));
	}

	@ParameterizedTest
	@EnumSource(value = ExamDeletionService.FaultPoint.class, names = { "AFTER_BACKUP", "AFTER_GRAPH_DELETE" })
	void precommitFailureRollsBackEveryRecordAndLeavesFilesUntouched(ExamDeletionService.FaultPoint point)
			throws Exception {
		var config = source("rollback");
		var db = database(config);
		var service = new ExamDeletionService(config, reached -> {
			if (reached == point)
				throw new IOException("injected");
		});
		assertThrows(IOException.class, () -> service.delete(service.inspect(1, 31)));
		assertEquals(1, count(db, "exams"));
		assertEquals(1, count(db, "questions"));
		assertEquals(0, count(db, "exam_deletions"));
		assertEquals(0, count(db, "portable_entity_retirements"));
		assertTrue(Files.exists(config.dataRoot().resolve("subjects/Biology/exams/answers.pdf")));
		database(config).verifyIntegrity();
	}

	@ParameterizedTest
	@EnumSource(value = ExamDeletionService.FaultPoint.class, names = { "AFTER_DATABASE_COMMIT", "AFTER_FILE_DELETE" })
	void interruptionResumesExactCleanupOnReopen(ExamDeletionService.FaultPoint point) throws Exception {
		var config = source("recovery");
		var db = database(config);
		var service = new ExamDeletionService(config, reached -> {
			if (reached == point)
				throw new IOException("injected");
		});
		assertTrue(service.delete(service.inspect(1, 31)).cleanupPending());
		assertEquals(0, count(db, "exams"));
		assertEquals("CLEANUP", scalar(db, "SELECT state FROM exam_deletions"));
		database(config).initialiseSchema();
		assertTrue(ManagedAssetPublicationRecovery.recoverPending(config).isEmpty());
		assertTrue(ManagedAssetPublicationRecovery.recoverPending(config).isEmpty());
		assertEquals("COMPLETE", scalar(db, "SELECT state FROM exam_deletions"));
		assertFalse(Files.exists(config.dataRoot().resolve("subjects/Biology/exams/questions.pdf")));
		db.verifyIntegrity();
	}

	@Test
	void databaseFailureAfterDeletingChildrenRollsBackGraphAndRetirements() throws Exception {
		var config = source("sql-failure");
		var db = database(config);
		execute(db, "CREATE TRIGGER fail_exam_delete BEFORE DELETE ON exams BEGIN SELECT RAISE(ABORT,'injected'); END");
		var service = new ExamDeletionService(config);
		assertThrows(SQLException.class, () -> service.delete(service.inspect(1, 31)));
		assertEquals(1, count(db, "questions"));
		assertEquals(1, count(db, "answers"));
		assertEquals(0, count(db, "exam_deletions"));
		assertEquals(0, count(db, "portable_entity_retirements"));
		db.verifyIntegrity();
	}

	@Test
	void failedBackupAndTamperedBackupNeverDeleteData() throws Exception {
		var config = source("backup");
		Files.writeString(config.dataRoot().resolve("backups"), "blocked");
		var ordinary = new ExamDeletionService(config);
		assertThrows(BackupException.class, () -> ordinary.delete(ordinary.inspect(1, 31)));
		Files.delete(config.dataRoot().resolve("backups"));
		var service = new ExamDeletionService(config, point -> {
			if (point == ExamDeletionService.FaultPoint.AFTER_BACKUP) {
				try (var paths = Files.walk(config.dataRoot().resolve("backups"))) {
					Files.writeString(paths.filter(Files::isRegularFile).findFirst().orElseThrow(), "tampered");
				}
			}
		});
		assertThrows(IOException.class, () -> service.delete(service.inspect(1, 31)));
		assertEquals(1, count(database(config), "exams"));
		assertEquals(0, count(database(config), "exam_deletions"));
	}

	@Test
	void modifiedCleanupFileIsPreservedUntilResolved() throws Exception {
		var config = source("changed");
		var service = new ExamDeletionService(config, point -> {
			if (point == ExamDeletionService.FaultPoint.AFTER_DATABASE_COMMIT)
				throw new IOException("stop");
		});
		assertTrue(service.delete(service.inspect(1, 31)).cleanupPending());
		Path file = config.dataRoot().resolve("subjects/Biology/exams/questions.pdf");
		Files.writeString(file, "replacement");
		assertEquals(1, ManagedAssetPublicationRecovery.recoverPending(config).size());
		assertEquals("replacement", Files.readString(file));
		Files.move(file, directory.resolve("preserved.pdf"));
		assertTrue(ManagedAssetPublicationRecovery.recoverPending(config).isEmpty());
	}

	@Test
	void canonicalDirectoryCleanupPreservesSharedPathAndExternalOriginal() throws Exception {
		var config = source("directory");
		var db = database(config);
		Path root = new ManagedDataLayout(config.dataRoot()).examDirectory("Biology", "QCAA", 2025,
				"External Assessment");
		Files.createDirectories(root.resolve("nested"));
		Files.writeString(root.resolve("nested/owned.txt"), "owned");
		Path original = directory.resolve("original.pdf");
		Files.writeString(original, "external original");
		Path shared = root.resolve("shared.pdf");
		Files.writeString(shared, "curriculum also refers to this");
		execute(db,
				"UPDATE syllabus_versions SET source_pdf_path = 'subjects/Biology/exams/QCAA/2025/External Assessment/shared.pdf'");
		var service = new ExamDeletionService(config);
		assertFalse(service.delete(service.inspect(1, 31)).cleanupPending());
		assertTrue(Files.exists(shared));
		assertFalse(Files.exists(root.resolve("nested")));
		assertEquals("external original", Files.readString(original));
	}

	@Test
	void staleMetadataCompletedExamAndWrongSubjectAreRefused() throws Exception {
		var config = source("stale");
		var db = database(config);
		var service = new ExamDeletionService(config);
		var selected = service.inspect(1, 31);
		execute(db, "UPDATE exams SET exam_name = 'Renamed'");
		assertThrows(SQLException.class, () -> service.delete(selected));
		assertThrows(SQLException.class, () -> service.inspect(2, 31));
		execute(db, "UPDATE exams SET capture_state = 'COMPLETE'");
		assertThrows(SQLException.class, () -> service.inspect(1, 31));
		assertEquals(0, count(db, "exam_deletions"));
	}

	@Test
	void malformedPersistedPathIsRefusedWithoutTouchingExternalFile() throws Exception {
		var config = source("path");
		var db = database(config);
		Path outside = directory.resolve("outside.pdf");
		Files.writeString(outside, "safe");
		execute(db, "UPDATE source_documents SET relative_path = '../outside.pdf' WHERE id=51");
		var service = new ExamDeletionService(config);
		assertThrows(IOException.class, () -> service.delete(service.inspect(1, 31)));
		assertEquals("safe", Files.readString(outside));
		assertEquals(1, count(db, "exams"));
	}

	@Test
	void backupAndDeletionHoldWriterAndManagedPublicationLock() throws Exception {
		var config = source("locks");
		var db = database(config);
		var service = new ExamDeletionService(config, point -> {
			if (point == ExamDeletionService.FaultPoint.AFTER_BACKUP) {
				assertThrows(IOException.class, () -> {
					try (var lock = ManagedAssetPublicationLock.acquire(config.dataRoot())) {
					}
				});
				assertThrows(SQLException.class, () -> {
					try (var connection = db.openConnection(); var statement = connection.createStatement()) {
						statement.execute("PRAGMA busy_timeout=1");
						statement.execute("UPDATE questions SET question_text='concurrent'");
					}
				});
			}
		});
		assertFalse(service.delete(service.inspect(1, 31)).cleanupPending());
	}

	@Test
	void activeAssignmentBlocksDeletionAndClosedHistoricalEvidenceSurvives() throws Exception {
		var config = source("assignment");
		var db = database(config);
		execute(db, "UPDATE exams SET expected_question_booklet_count=1, expected_answer_file_count=1");
		try (var paths = Files.walk(config.dataRoot().resolve("subjects"))) {
			for (Path path : paths.filter(p -> p.toString().endsWith(".pdf")).toList()) {
				try (var document = new PDDocument()) {
					document.addPage(new PDPage());
					document.save(path.toFile());
				}
			}
		}
		var exam = new SqliteExamWriter(db).findExamsForSubject(new Subject(1, "Biology")).getFirst();
		var service = new ExamDeletionService(config);
		var beforeAssignment = service.inspect(1, 31);
		UUID assignment = UUID.randomUUID();
		new WorkAssignmentIssuanceService(db, new ManagedDataLayout(config.dataRoot()))
				.issue(new WorkAssignmentExporter.Request(exam, assignment, UUID.randomUUID(), "Contributor", false,
						directory.resolve("issued.examwork")));
		assertThrows(SQLException.class, () -> service.inspect(1, 31));
		assertThrows(SQLException.class, () -> service.delete(beforeAssignment));
		var contributor = empty("contributor");
		new WorkAssignmentInstallationCoordinator(contributor).install(directory.resolve("issued.examwork"));
		var contributorDb = database(contributor);
		long contributorSubject = Long.parseLong(scalar(contributorDb, "SELECT id FROM subjects"));
		long contributorExam = Long.parseLong(scalar(contributorDb, "SELECT id FROM exams"));
		assertThrows(SQLException.class,
				() -> new ExamDeletionService(contributor).inspect(contributorSubject, contributorExam));
		assertEquals(0, count(contributorDb, "exam_deletions"));
		new WorkAssignmentLedger(db).closeWithoutReturn(assignment, "Cancelled");
		assertFalse(service.delete(service.inspect(1, 31)).cleanupPending());
		assertEquals(1, count(db, "exam_work_assignments"));
		assertEquals(1, count(db, "exam_work_assignment_closures"));
		db.verifySchema();
	}

	@Test
	void importedReadOnlyExamIsRefusedInService() throws Exception {
		var origin = source("origin");
		Path archive = directory.resolve("snapshot.examwork");
		new SubjectSnapshotExporter(database(origin), new ManagedDataLayout(origin.dataRoot())).export(1, archive);
		var target = empty("target");
		var preview = new SubjectSnapshotIntakePreview(database(target)).inspect(archive);
		assertTrue(new SubjectImportCoordinator(target).executeNewSubject(preview, archive).applied());
		var db = database(target);
		long subject = Long.parseLong(scalar(db, "SELECT id FROM subjects"));
		long exam = Long.parseLong(scalar(db, "SELECT id FROM exams"));
		assertThrows(SQLException.class, () -> new ExamDeletionService(target).inspect(subject, exam));
		assertEquals(0, count(db, "exam_deletions"));
	}

	@Test
	void draftMockExaminationBlocksDeletionUntilItsSelectionsAreRemoved() throws Exception {
		var config = source("mock");
		var db = database(config);
		String subject = scalar(db, "SELECT portable_id FROM portable_entity_identities WHERE entity_type='SUBJECT'");
		String question = scalar(db, "SELECT portable_id FROM portable_entity_identities WHERE entity_type='QUESTION'");
		String mock = UUID.randomUUID().toString();
		execute(db,
				"INSERT INTO mock_examinations(exam_id,subject_portable_id,subject_name,cohort_year,paper_one_perusal_minutes,paper_one_working_minutes,paper_two_perusal_minutes,paper_two_working_minutes) VALUES ('"
						+ mock + "','" + subject + "','Biology',2026,10,90,10,90)",
				"INSERT INTO mock_exam_selections(exam_id,section,position,question_portable_id,question_code,marks) VALUES ('"
						+ mock + "','PAPER_ONE_WRITTEN',0,'" + question + "','1',2)");
		var service = new ExamDeletionService(config);
		assertThrows(SQLException.class, () -> service.inspect(1, 31));
		execute(db, "DELETE FROM mock_exam_selections WHERE exam_id='" + mock + "'");
		assertFalse(service.delete(service.inspect(1, 31)).cleanupPending());
		assertEquals(1, count(db, "mock_examinations"));
	}

	@Test
	void cleanupNeverRemovesFilesAdoptedByAReplacementExam() throws Exception {
		var config = source("adopted");
		var db = database(config);
		var layout = new ManagedDataLayout(config.dataRoot());
		Path root = layout.examDirectory("Biology", "QCAA", 2025, "External Assessment");
		Files.createDirectories(root);
		Path orphan = Files.writeString(root.resolve("retained.txt"), "old bytes");
		var service = new ExamDeletionService(config, point -> {
			if (point == ExamDeletionService.FaultPoint.AFTER_DATABASE_COMMIT)
				throw new IOException("stop");
		});
		assertTrue(service.delete(service.inspect(1, 31)).cleanupPending());
		execute(db,
				"INSERT INTO exams(id,subject_id,provider_id,exam_year,exam_name) VALUES (31,1,21,2025,'External Assessment')");
		assertEquals(1, ManagedAssetPublicationRecovery.recoverPending(config).size());
		assertEquals("old bytes", Files.readString(orphan));
		assertEquals("CLEANUP", scalar(db, "SELECT state FROM exam_deletions"));
	}

	@Test
	void differentSourceRecordsSharingOnePathPreserveTheLiveFile() throws Exception {
		var config = source("shared-path");
		var db = database(config);
		execute(db, "UPDATE syllabus_versions SET source_pdf_path='subjects/Biology/exams/answers.pdf'");
		var service = new ExamDeletionService(config);
		assertFalse(service.delete(service.inspect(1, 31)).cleanupPending());
		assertEquals(0, count(db, "source_documents"));
		assertTrue(Files.exists(config.dataRoot().resolve("subjects/Biology/exams/answers.pdf")));
	}

	@Test
	void journalEvidenceCannotBeChangedAfterCommit() throws Exception {
		var config = source("sealed");
		var service = new ExamDeletionService(config);
		service.delete(service.inspect(1, 31));
		var db = database(config);
		assertThrows(SQLException.class, () -> execute(db, "DELETE FROM exam_deletion_assets"));
		assertThrows(SQLException.class, () -> execute(db, "UPDATE exam_deletion_entities SET portable_id='changed'"));
		assertThrows(SQLException.class, () -> execute(db, "UPDATE exam_deletions SET state='CLEANUP'"));
		assertTrue(count(db, "portable_entity_retirements") > 0);
		db.verifySchema();
	}

	@Test
	void finalisedMockHistoryAndAliasesSurvivePermanentRetirement() throws Exception {
		var config = source("history");
		var db = database(config);
		var service = new ExamDeletionService(config);
		var selected = service.inspect(1, 31);
		UUID origin = UUID.randomUUID();
		UUID alias = UUID.randomUUID();
		var aliases = new SqlitePortableAliasRepository(db);
		aliases.approveAlias(origin, EntityType.EXAM, alias, selected.examPortableId(), "Approved synthetic alias");
		String question = scalar(db, "SELECT portable_id FROM portable_entity_identities WHERE entity_type='QUESTION'");
		String mock = UUID.randomUUID().toString();
		execute(db,
				"INSERT INTO mock_examinations(exam_id,subject_portable_id,subject_name,cohort_year,paper_one_perusal_minutes,paper_one_working_minutes,paper_two_perusal_minutes,paper_two_working_minutes) VALUES ('"
						+ mock + "','" + selected.subjectPortableId() + "','Biology',2026,10,90,10,90)",
				"INSERT INTO mock_exam_selections(exam_id,section,position,question_portable_id,question_code,marks) VALUES ('"
						+ mock + "','PAPER_ONE_WRITTEN',0,'" + question + "','1',2)",
				"UPDATE mock_examinations SET finalised_at='2026-12-09T00:00:00Z'");
		assertThrows(SQLException.class, () -> service.inspect(1, 31));
		execute(db, "UPDATE mock_exam_reservations SET released_at='2026-12-09T01:00:00Z'");
		assertFalse(service.delete(service.inspect(1, 31)).cleanupPending());
		assertEquals(1, count(db, "mock_examinations"));
		assertEquals(1, count(db, "mock_exam_selections"));
		assertEquals(1, count(db, "mock_exam_reservations"));
		assertEquals(selected.examPortableId(), aliases.findAlias(origin, EntityType.EXAM, alias).orElseThrow());
		try (var connection = db.openConnection()) {
			assertThrows(SQLException.class,
					() -> SqlitePortableAliasRepository.resolveCanonicalId(connection, origin, EntityType.EXAM, alias));
			assertEquals(selected.examPortableId(), SqlitePortableAliasRepository.resolveRecordedCanonicalId(connection,
					origin, EntityType.EXAM, alias));
		}
		db.verifyIntegrity();
	}

	@Test
	void sourceChangedAfterBackupAbortsBeforePublishingDeletion() throws Exception {
		var config = source("changed-after-backup");
		Path file = config.dataRoot().resolve("subjects/Biology/exams/questions.pdf");
		var service = new ExamDeletionService(config, point -> {
			if (point == ExamDeletionService.FaultPoint.AFTER_BACKUP)
				Files.writeString(file, "replacement after backup");
		});
		assertThrows(IOException.class, () -> service.delete(service.inspect(1, 31)));
		assertEquals(1, count(database(config), "exams"));
		assertEquals(0, count(database(config), "exam_deletions"));
		assertEquals("replacement after backup", Files.readString(file));
	}

	private ApplicationConfig source(String name) throws Exception {
		var config = empty(name);
		SubjectImportCoordinatorIntegrationTest.seedSource(database(config), config, "Biology");
		return config;
	}

	private ApplicationConfig empty(String name) throws Exception {
		var config = ApplicationConfig.fromDataRoot(directory.resolve(name));
		Files.createDirectories(config.dataRoot());
		database(config).initialiseSchema();
		return config;
	}

	private static SqliteDatabase database(ApplicationConfig config) {
		return new SqliteDatabase(config.databasePath());
	}

	private static int count(SqliteDatabase db, String table) throws Exception {
		return Integer.parseInt(scalar(db, "SELECT COUNT(*) FROM " + table));
	}

	private static String scalar(SqliteDatabase db, String sql) throws Exception {
		try (var connection = db.openConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery(sql)) {
			assertTrue(rows.next());
			return rows.getString(1);
		}
	}

	private static void execute(SqliteDatabase db, String... sql) throws Exception {
		try (var connection = db.openConnection(); var statement = connection.createStatement()) {
			for (String command : sql)
				statement.execute(command);
		}
	}
}
