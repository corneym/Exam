package au.edu.eq.questionbank.service.workpackage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import java.util.List;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.ApplicationVersion;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.repository.sqlite.HistoricalSchemaFixture;
import au.edu.eq.questionbank.repository.sqlite.SqliteImportedSubjectAuthorityRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteSubjectImportLedger;
import au.edu.eq.questionbank.repository.sqlite.SqliteSubjectImportLedger.PackageEntry;
import au.edu.eq.questionbank.repository.sqlite.SqliteSubjectImportLedger.PackageOutcome;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionCaptureService;

class SuccessivePhysicsAssignmentTest {

	@TempDir
	Path directory;

	@ParameterizedTest
	@CsvSource({ "unchanged,false", "content,false", "content,true", "revision,false" })
	void removedAssignmentsDoNotBlockSuccessiveCurriculum(String change, boolean sameExam) throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory);
		var worker = fixture.contributorDatabase();
		var installer = new WorkAssignmentInstallationCoordinator(fixture.contributor());
		var removal = new ContributorAssignmentRemovalService(worker);
		var sessions = new SqliteContributorAssignmentSessionRepository(worker);
		Exam original = LegacyAssignmentCaptureFixture.question(fixture.database(), "6").getBooklet().getExam();
		removal.removeUnchanged(fixture.assignment());
		assertTrue(installer.install(directory.resolve("physics.examwork")).replay());
		removal.removeUnchanged(fixture.assignment());
		Exam second = anotherExam(fixture.database(), original, 900, 2021);
		UUID secondAssignment = UUID.randomUUID();
		installer.install(export(fixture, second, secondAssignment));
		removal.removeUnchanged(secondAssignment);
		assertTrue(sessions.active().isEmpty());
		byte[] originalBaseline = sessions.readBaseline(fixture.assignment()).records();

		// Reconstruct the released 1.3.4 schema with its retained removed sessions.
		for (SqliteDatabase database : List.of(worker, fixture.database())) {
			try (var connection = database.openConnection(); var statement = connection.createStatement()) {
				HistoricalSchemaFixture.removeVersion53Objects(statement);
				statement.executeUpdate("UPDATE schema_version SET version = 52");
			}
		}
		worker.initialiseSchema();
		assertArrayEquals(originalBaseline, sessions.readBaseline(fixture.assignment()).records());
		new WorkAssignmentLedger(fixture.database()).closeWithoutReturn(fixture.assignment(), "Reissue regression");
		if (!change.equals("unchanged")) {
			execute(fixture.database(), "UPDATE curriculum_nodes SET curriculum_name = 'Corrected Physics descriptor' "
					+ "WHERE curriculum_code = '3.2.2.7'");
			if (change.equals("revision")) {
				execute(fixture.database(), "UPDATE curriculum_nodes SET curriculum_name = 'Physics descriptor' "
						+ "WHERE curriculum_code = '3.2.2.7'");
			}
		}
		UUID incoming = UUID.randomUUID();
		Exam next = sameExam ? original : anotherExam(fixture.database(), original, 901, 2022);
		var result = installer.install(export(fixture, next, incoming));
		assertEquals(52,
				new WorkAssignmentPackageInspector().inspect(directory.resolve(incoming + ".examwork"),
						ApplicationVersion.current(), SqliteDatabase.latestSchemaVersion()).manifest()
						.producerSchemaVersion());
		assertFalse(result.replay());
		assertEquals(incoming, sessions.active().orElseThrow().assignmentId());
		assertTrue(new SqliteContributionReturnLedger(worker).findLatest(fixture.assignment()).isEmpty());
		if (!change.equals("unchanged")) {
			assertArrayEquals(originalBaseline, disposedBaseline(worker, fixture.assignment()));
			assertThrows(PackageFormatException.class, () -> installer.install(directory.resolve("physics.examwork")));
		} else {
			assertArrayEquals(originalBaseline, sessions.readBaseline(fixture.assignment()).records());
		}
		try (Connection connection = worker.openConnection()) {
			connection.setAutoCommit(false);
			var baseline = new WorkAssignmentPackageInspector().inspect(directory.resolve(incoming + ".examwork"),
					ApplicationVersion.current(), SqliteDatabase.latestSchemaVersion()).baseline();
			var session = sessions.active().orElseThrow();
			AssignmentBaselineVerifier.requireComplete(connection, worker, session.subjectLocalId(),
					session.examLocalId(), baseline);
			connection.rollback();
		}
		worker.verifyIntegrity();
	}

	@ParameterizedTest
	@ValueSource(strings = { "active", "independent", "local-change" })
	void conflictingCurriculumPreservesProtectedDataAndSelection(String protection) throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory);
		var worker = fixture.contributorDatabase();
		var sessions = new SqliteContributorAssignmentSessionRepository(worker);
		var originalSession = sessions.active().orElseThrow();
		byte[] baseline = sessions.readBaseline(fixture.assignment()).records();
		if (protection.equals("active")) {
			new SqliteQuestionCaptureService(worker)
					.save(LegacyAssignmentCaptureFixture.request(LegacyAssignmentCaptureFixture.question(worker, "6")));
		} else {
			new ContributorAssignmentRemovalService(worker).removeUnchanged(fixture.assignment());
			if (protection.equals("independent")) {
				var packet = new PackageEntry(UUID.randomUUID(), "a".repeat(64), originalSession.masterInstallationId(),
						originalSession.subjectPortableId(), "b".repeat(64), "c".repeat(64), PackageOutcome.APPLIED,
						directory.resolve("import-backup.zip").toString(), "Independent imported Subject fixture");
				try (var connection = worker.openConnection()) {
					connection.setAutoCommit(false);
					new SqliteSubjectImportLedger(worker).recordPackage(connection, packet);
					new SqliteImportedSubjectAuthorityRepository(worker).recordImported(connection,
							originalSession.subjectLocalId(), packet.packageId());
					connection.commit();
				}
			} else {
				execute(worker, "UPDATE curriculum_nodes SET curriculum_name = 'Locally changed descriptor' "
						+ "WHERE curriculum_code = '3.2.2.7'");
			}
		}
		new WorkAssignmentLedger(fixture.database()).closeWithoutReturn(fixture.assignment(), "Correction regression");
		execute(fixture.database(), "UPDATE curriculum_nodes SET curriculum_name = 'Corrected Physics descriptor' "
				+ "WHERE curriculum_code = '3.2.2.7'");
		Exam original = LegacyAssignmentCaptureFixture.question(fixture.database(), "6").getBooklet().getExam();
		Path archive = export(fixture, anotherExam(fixture.database(), original, 900, 2021), UUID.randomUUID());
		var installer = new WorkAssignmentInstallationCoordinator(fixture.contributor());
		if (protection.equals("local-change")) {
			assertThrows(SQLException.class, () -> installer.install(archive));
		} else {
			var failure = assertThrows(PackageFormatException.class, () -> installer.install(archive));
			assertTrue(failure.getMessage().contains("curriculum_name"));
			assertTrue(failure.getMessage().contains("local revision:"));
			assertFalse(failure.getMessage().contains("Corrected Physics descriptor"));
		}
		assertArrayEquals(baseline, sessions.readBaseline(fixture.assignment()).records());
		assertEquals(0, count(worker, "corpus_disposal_operations"));
		assertEquals(1, sessions.findAll().size());
		if (protection.equals("active")) {
			assertEquals(originalSession, sessions.active().orElseThrow());
			assertEquals(2, LegacyAssignmentCaptureFixture.question(worker, "6").getRegions().size());
		} else {
			assertTrue(sessions.active().isEmpty());
		}
		worker.verifyIntegrity();
	}

	@Test
	void failedInstallationAfterReleaseRetainsHistoryAndRecoversForRetry() throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory);
		var worker = fixture.contributorDatabase();
		var sessions = new SqliteContributorAssignmentSessionRepository(worker);
		byte[] baseline = sessions.readBaseline(fixture.assignment()).records();
		new ContributorAssignmentRemovalService(worker).removeUnchanged(fixture.assignment());
		new WorkAssignmentLedger(fixture.database()).closeWithoutReturn(fixture.assignment(), "Correction regression");
		execute(fixture.database(), "UPDATE curriculum_nodes SET curriculum_name = 'Corrected Physics descriptor' "
				+ "WHERE curriculum_code = '3.2.2.7'");
		Exam exam = LegacyAssignmentCaptureFixture.question(fixture.database(), "6").getBooklet().getExam();
		UUID incoming = UUID.randomUUID();
		Path archive = export(fixture, exam, incoming);
		execute(worker, "INSERT INTO subjects(subject_name) VALUES ('Independent Biology')");
		execute(worker, """
				CREATE TRIGGER fail_assignment BEFORE INSERT ON questions
				BEGIN SELECT RAISE(ABORT, 'injected installation failure'); END
				""");
		assertThrows(SQLException.class,
				() -> new WorkAssignmentInstallationCoordinator(fixture.contributor()).install(archive));
		assertArrayEquals(baseline, disposedBaseline(worker, fixture.assignment()));
		assertTrue(sessions.findAll().isEmpty());
		assertTrue(sessions.active().isEmpty());
		assertEquals(0, count(worker, "questions"));
		assertEquals(2, count(worker, "subjects"));
		try (var files = Files.walk(fixture.contributor().dataRoot().resolve("subjects"))) {
			assertEquals(0, files.filter(path -> path.toString().endsWith(".pdf")).count());
		}
		execute(worker, "DROP TRIGGER fail_assignment");
		worker.initialiseSchema();
		assertFalse(new WorkAssignmentInstallationCoordinator(fixture.contributor()).install(archive).replay());
		assertEquals(incoming, sessions.active().orElseThrow().assignmentId());
		assertArrayEquals(baseline, disposedBaseline(worker, fixture.assignment()));
		assertThrows(SQLException.class, () -> execute(worker, "DELETE FROM disposed_assignment_baselines"));
		assertThrows(SQLException.class,
				() -> execute(worker, "UPDATE disposed_assignment_baselines SET baseline_records = x'01'"));
		worker.verifyIntegrity();
	}

	private int count(SqliteDatabase database, String table) throws Exception {
		try (var connection = database.openConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
			assertTrue(rows.next());
			return rows.getInt(1);
		}
	}

	private byte[] disposedBaseline(SqliteDatabase database, UUID assignment) throws Exception {
		try (var connection = database.openConnection(); var statement = connection.prepareStatement("""
				SELECT baseline_records FROM disposed_assignment_baselines
				JOIN corpus_disposal_operations USING (operation_id) WHERE scope_id = ?
				""")) {
			statement.setString(1, assignment.toString());
			try (var rows = statement.executeQuery()) {
				assertTrue(rows.next());
				return rows.getBytes(1);
			}
		}
	}

	private Exam anotherExam(SqliteDatabase database, Exam original, long id, int year) throws Exception {
		execute(database, """
				INSERT INTO exams (id, subject_id, provider_id, exam_year, exam_name,
				    expected_question_booklet_count, expected_answer_file_count)
				SELECT %d, subject_id, provider_id, %d, 'Practice Assessment', 1, 1 FROM exams WHERE id = %d
				""".formatted(id, year, original.getId()));
		execute(database, """
				INSERT INTO answer_files (id, exam_id, source_document_id, answer_file_name)
				SELECT %d, %d, source_document_id, 'Marking guide' FROM answer_files WHERE exam_id = %d LIMIT 1
				""".formatted(id, id, original.getId()));
		execute(database, """
				INSERT INTO exam_booklets (id, exam_id, source_document_id, answer_file_id, booklet_name)
				SELECT %d, %d, source_document_id, %d, 'Paper 2' FROM exam_booklets WHERE exam_id = %d LIMIT 1
				""".formatted(id, id, id, original.getId()));
		return new Exam(id, original.getSubject(), original.getProvider(), year, "Practice Assessment");
	}

	private void execute(SqliteDatabase database, String sql) throws Exception {
		try (var connection = database.openConnection(); var statement = connection.createStatement()) {
			statement.executeUpdate(sql);
		}
	}

	private Path export(LegacyAssignmentCaptureFixture fixture, Exam exam, UUID assignment) throws Exception {
		Path archive = directory.resolve(assignment + ".examwork");
		new WorkAssignmentExporter(fixture.database(), new ManagedDataLayout(fixture.coordinator().dataRoot()))
				.export(new WorkAssignmentExporter.Request(exam, assignment, UUID.randomUUID(), "Physics contributor",
						true, archive));
		return archive;
	}
}
