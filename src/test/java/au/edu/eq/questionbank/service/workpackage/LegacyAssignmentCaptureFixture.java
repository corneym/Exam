package au.edu.eq.questionbank.service.workpackage;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.TestPdf;
import au.edu.eq.questionbank.importer.legacy.LegacyQuestionMetadataImporter;
import au.edu.eq.questionbank.model.ExamBookletQuestionFormat;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionRegion;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.SharedContextStatus;
import au.edu.eq.questionbank.model.SharedQuestionContextRegion;
import au.edu.eq.questionbank.repository.assessment.SqliteAnswerWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteExamImporter;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionCaptureService;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteSharedQuestionContextRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteSourceQuestionRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumWriter;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.service.document.SourceDocumentHashService;

public record LegacyAssignmentCaptureFixture(ApplicationConfig coordinator, SqliteDatabase database,
		ApplicationConfig contributor, SqliteDatabase contributorDatabase, UUID assignment) {

	public static LegacyAssignmentCaptureFixture create(Path directory) throws Exception {
		return create(directory, false);
	}

	public static Question question(SqliteDatabase database, String code) {
		return new SqliteQuestionRepository(database).findAll().stream()
				.filter(question -> question.getQuestionCode().equals(code)).findFirst().orElseThrow();
	}

	public static LegacyAssignmentCaptureFixture create(Path directory, boolean unresolvedMultipartResponseType)
			throws Exception {
		var coordinator = ApplicationConfig.fromDataRoot(directory.resolve("coordinator"));
		Files.createDirectories(coordinator.dataRoot());
		var database = new SqliteDatabase(coordinator.databasePath());
		database.initialiseSchema();
		var curriculum = new SqliteCurriculumWriter(database);
		var physics = curriculum.insertSubject("Physics");
		var syllabus = curriculum.insertSyllabusVersion(physics, "2019", false);
		var unit = curriculum.insertUnit(syllabus, "3", "Unit 3", 1);
		var topic = curriculum.insertTopic(unit, "3.2", "Topic 2", 1);
		var subtopic = curriculum.insertSubtopic(topic, "3.2.2", "Subtopic 2", 1);
		curriculum.insertDescriptor(subtopic, "3.2.2.7", "Physics descriptor", 1);
		var current = curriculum.insertSyllabusVersion(physics, "2025", true);
		var currentUnit = curriculum.insertUnit(current, "3", "Unit 3", 1);
		var currentTopic = curriculum.insertTopic(currentUnit, "3.2", "Topic 2", 1);
		curriculum.insertDescriptor(currentTopic, "3.2.1", "Current Physics descriptor", 1);
		var layout = new ManagedDataLayout(coordinator.dataRoot());
		Path pdf = layout.examDirectory("Physics", "QCAA", 2020, "External Assessment").resolve("questions.pdf");
		Files.createDirectories(pdf.getParent());
		Files.write(pdf, TestPdf.bytes("Synthetic Physics Question"));
		var exams = new SqliteExamWriter(database);
		var booklet = new SqliteExamImporter(database, exams).importExam(physics, "QCAA", 2020, "External Assessment",
				"Paper 2", coordinator.dataRoot().relativize(pdf).toString().replace('\\', '/'),
				ExamBookletQuestionFormat.WRITTEN_RESPONSE, 2, new SourceDocumentHashService().sha256(pdf));
		Path answerPdf = pdf.resolveSibling("answers.pdf");
		Files.write(answerPdf, TestPdf.bytes("Synthetic Physics Answer"));
		new SqliteAnswerWriter(database, exams).findOrCreateAnswerFile(booklet, "Marking guide",
				coordinator.dataRoot().relativize(answerPdf).toString().replace('\\', '/'),
				new SourceDocumentHashService().sha256(answerPdf));
		try (var connection = database.openConnection(); var statement = connection.createStatement()) {
			statement.executeUpdate(
					"UPDATE exams SET " + "expected_question_booklet_count = 1, " + "expected_answer_file_count = 1");
		}
		Path workbook = directory.resolve("legacy.xlsx");
		try (var book = new XSSFWorkbook()) {
			var sheet = book.createSheet("QCAA");
			var header = sheet.createRow(0);
			String[] headings = { "Year", "Paper", "Question", "Marks", "Topic", "Answer", "Preamble" };
			for (int i = 0; i < headings.length; i++) {
				header.createCell(i).setCellValue(headings[i]);
			}
			String[] codes = { "6", "6a", "10" };
			for (int i = 0; i < codes.length; i++) {
				var row = sheet.createRow(i + 1);
				row.createCell(0).setCellValue(2020);
				row.createCell(1).setCellValue("2");
				row.createCell(2).setCellValue(codes[i]);
				row.createCell(3).setCellValue(4);
				row.createCell(4).setCellValue("3.2.2.7");
			}
			try (var output = Files.newOutputStream(workbook)) {
				book.write(output);
			}
		}
		new LegacyQuestionMetadataImporter(database).importWorkbook(workbook, "Physics", "2019");
		new SqliteQuestionCaptureService(database).save(request(question(database, "10")));
		if (unresolvedMultipartResponseType) {

			// Establish deliberately unresolved coordinator metadata
			// in this disposable fixture before issuing the assignment.
			// The worker database and immutable baseline are never altered.
			try (var connection = database.openConnection(); var statement = connection.prepareStatement("""
					UPDATE questions
					SET response_type = 'UNKNOWN'
					WHERE id = ?
					""")) {
				statement.setLong(1, question(database, "6a").getId());
				if (statement.executeUpdate() != 1) {
					throw new IllegalStateException("Could not prepare unresolved Question fixture");
				}
			}
		}
		UUID assignment = UUID.randomUUID();
		Path archive = directory.resolve("physics.examwork");
		new WorkAssignmentIssuanceService(database, layout).issue(new WorkAssignmentExporter.Request(booklet.getExam(),
				assignment, UUID.randomUUID(), "Physics contributor", true, archive));
		var contributor = ApplicationConfig.fromDataRoot(directory.resolve("contributor"));
		Files.createDirectories(contributor.dataRoot());
		var contributorDatabase = new SqliteDatabase(contributor.databasePath());
		contributorDatabase.initialiseSchema();
		assertTrue(new SqliteQuestionRepository(contributorDatabase).findAll().isEmpty());
		new WorkAssignmentInstallationCoordinator(contributor).install(archive);
		if (unresolvedMultipartResponseType) {
			assertTrue(question(contributorDatabase, "6a").getResponseType() == QuestionResponseType.UNKNOWN);
		}
		return new LegacyAssignmentCaptureFixture(coordinator, database, contributor, contributorDatabase, assignment);
	}

	public static LegacyAssignmentCaptureFixture createWithIncompleteRelationships(Path directory) throws Exception {
		var initial = create(directory.resolve("initial"));
		var database = initial.database();

// Release the initial disposable assignment through the
// normal coordinator lifecycle before preparing new metadata.
		new WorkAssignmentLedger(database).closeWithoutReturn(initial.assignment(),
				"Prepare incomplete relationship regression fixture");
		Question original = question(database, "6a");
		assertTrue(original.hasSourceQuestion());
		var booklet = original.getBooklet();
		var sourceQuestion = original.getSourceQuestion();
		var contextRepository = new SqliteSharedQuestionContextRepository(database);
		var context = contextRepository.save(booklet, "Question 6 assigned context",
				List.of(new SharedQuestionContextRegion(1, .1, .05, .7, .1)));
		var writer = new SqliteQuestionWriter(database);

// Question 6a has no context, but another part of its
// SourceQuestion already has an established context.
		writer.insertQuestion(booklet, "6b", "", 4, List.of(), original.getClassification(), false, sourceQuestion,
				context, QuestionResponseType.WRITTEN_RESPONSE);

// Question 6c deliberately lacks the derived SourceQuestion
// relationship that ordinary imported-queue repair would create.
		writer.insertQuestion(booklet, "6c", "", 4, List.of(), original.getClassification(), false, null, null,
				QuestionResponseType.WRITTEN_RESPONSE);

// Question 6d explicitly requires missing Shared Context.
// This defect belongs to the coordinator and must not
// be resolved by the contributor.
		writer.insertQuestion(booklet, "6d", "", 4, List.of(), original.getClassification(), true, sourceQuestion, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		new SqliteSourceQuestionRepository(database).updateSharedContextStatus(sourceQuestion,
				SharedContextStatus.PRESENT);
		UUID assignment = UUID.randomUUID();
		Path archive = directory.resolve("incomplete-relationships.examwork");
		new WorkAssignmentIssuanceService(database, new ManagedDataLayout(initial.coordinator().dataRoot()))
				.issue(new WorkAssignmentExporter.Request(booklet.getExam(), assignment, UUID.randomUUID(),
						"Relationship regression contributor", true, archive));
		var contributor = ApplicationConfig.fromDataRoot(directory.resolve("relationship-contributor"));
		Files.createDirectories(contributor.dataRoot());
		var contributorDatabase = new SqliteDatabase(contributor.databasePath());
		contributorDatabase.initialiseSchema();
		assertTrue(new SqliteQuestionRepository(contributorDatabase).findAll().isEmpty());
		new WorkAssignmentInstallationCoordinator(contributor).install(archive);
		return new LegacyAssignmentCaptureFixture(initial.coordinator(), database, contributor, contributorDatabase,
				assignment);
	}

	public static LegacyAssignmentCaptureFixture createWithTwoUncapturedParts(Path directory) throws Exception {
		var initial = create(directory.resolve("initial"));
		var database = initial.database();

		// Release the disposable initial assignment before preparing
		// additional coordinator-owned Question metadata.
		new WorkAssignmentLedger(database).closeWithoutReturn(initial.assignment(),
				"Prepare multipart coordinator correction fixture");
		Question original = question(database, "6a");
		assertTrue(original.hasSourceQuestion());
		var booklet = original.getBooklet();
		var sourceQuestion = original.getSourceQuestion();

		// Both parts are issued without Shared Context.
		// The worker must capture their bodies independently.
		new SqliteQuestionWriter(database).insertQuestion(booklet, "6b", "", original.getMarks(), List.of(),
				original.getClassification(), false, sourceQuestion, null, QuestionResponseType.WRITTEN_RESPONSE);
		UUID assignment = UUID.randomUUID();
		Path archive = directory.resolve("multipart-correction.examwork");
		new WorkAssignmentIssuanceService(database, new ManagedDataLayout(initial.coordinator().dataRoot()))
				.issue(new WorkAssignmentExporter.Request(booklet.getExam(), assignment, UUID.randomUUID(),
						"Multipart regression contributor", true, archive));
		var contributor = ApplicationConfig.fromDataRoot(directory.resolve("multipart-contributor"));
		Files.createDirectories(contributor.dataRoot());
		var contributorDatabase = new SqliteDatabase(contributor.databasePath());
		contributorDatabase.initialiseSchema();
		assertTrue(new SqliteQuestionRepository(contributorDatabase).findAll().isEmpty());
		new WorkAssignmentInstallationCoordinator(contributor).install(archive);
		return new LegacyAssignmentCaptureFixture(initial.coordinator(), database, contributor, contributorDatabase,
				assignment);
	}

	public static SqliteQuestionCaptureService.Request request(Question question) {
		return new SqliteQuestionCaptureService.Request(SqliteQuestionCaptureService.Operation.IMPORTED,
				question.getBooklet(), question, question.getQuestionCode(), question.getMarks(),
				List.of(new QuestionRegion(question.getBooklet(), 1, .1, .2, .7, .3),
						new QuestionRegion(question.getBooklet(), 1, .1, .6, .7, .2)),
				question.getClassification(), question.getResponseType(), null, null, false);
	}
}
