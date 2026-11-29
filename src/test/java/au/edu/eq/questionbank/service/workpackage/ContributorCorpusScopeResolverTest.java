package au.edu.eq.questionbank.service.workpackage;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.model.Answer;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionRegion;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.SourceQuestion;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.output.revision.RevisionAnswerAssetRenderer;
import au.edu.eq.questionbank.output.revision.RevisionExportRequest;
import au.edu.eq.questionbank.output.revision.RevisionExportService;
import au.edu.eq.questionbank.output.revision.RevisionExportValidator;
import au.edu.eq.questionbank.output.revision.RevisionQuestionAssetRenderer;
import au.edu.eq.questionbank.output.revision.RevisionSharedContextAssetRenderer;
import au.edu.eq.questionbank.output.scorm.ScormExportRequest;
import au.edu.eq.questionbank.output.scorm.ScormExportService;
import au.edu.eq.questionbank.output.scorm.ScormManifestWriter;
import au.edu.eq.questionbank.output.scorm.ScormPackageValidator;
import au.edu.eq.questionbank.output.scorm.ScormSchemaSupport;
import au.edu.eq.questionbank.output.scorm.ScormZipWriter;
import au.edu.eq.questionbank.pdf.PdfStore;
import au.edu.eq.questionbank.pdf.PrintableAssessmentPlan;
import au.edu.eq.questionbank.pdf.PrintableAssessmentWriter;
import au.edu.eq.questionbank.pdf.PrintableExamFonts;
import au.edu.eq.questionbank.pdf.PrintableExamSettings;
import au.edu.eq.questionbank.pdf.QuestionExtractor;
import au.edu.eq.questionbank.repository.assessment.SqliteAnswerWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteContributorBaselineWriteGuard;
import au.edu.eq.questionbank.repository.assessment.SqliteExamImporter;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionOutputApplicabilityRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumWriter;
import au.edu.eq.questionbank.repository.identity.SqlitePortableAliasRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.repository.sqlite.SqliteImportedSubjectAuthorityRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteSubjectImportLedger;
import au.edu.eq.questionbank.repository.sqlite.SqliteSubjectImportLedger.PackageEntry;
import au.edu.eq.questionbank.repository.sqlite.SqliteSubjectImportLedger.PackageOutcome;
import au.edu.eq.questionbank.service.retrieval.CurriculumSearchNodeExpansionService;
import au.edu.eq.questionbank.service.retrieval.QuestionRetrievalService;
import au.edu.eq.questionbank.service.revision.RevisionCorpusBuilder;
import au.edu.eq.questionbank.service.revision.RevisionPresentationPlanner;
import au.edu.eq.questionbank.service.workpackage.ContributorCorpusScope.Context;
import au.edu.eq.questionbank.service.workpackage.SqliteContributorAssignmentSessionRepository.Session;
import au.edu.eq.questionbank.ui.model.ExamBuilderDraft;
import au.edu.eq.questionbank.ui.model.SqliteMockExamStore;

class ContributorCorpusScopeResolverTest {

	@TempDir
	Path directory;
	private ApplicationConfig config;
	private SqliteDatabase database;
	private SqliteContributorAssignmentSessionRepository sessions;
	private ContributorCorpusScopeResolver resolver;
	private Session assignment;
	private Subject subject;

	@Test
	void activeAssignmentOverridesImportedMutationAuthorityForNewWork() throws Exception {
		importAuthority(subject, assignment.examLocalId());
		execute("""
				INSERT INTO questions (booklet_id, classification_node_id, question_code, question_text,
				    marks, shared_context_capture_required, response_type)
				SELECT booklet_id, classification_node_id, '2', 'New contributor work', 1, 0, response_type
				FROM questions LIMIT 1
				""");
		long newQuestionId = new SqliteQuestionRepository(database).findAll().stream()
				.filter(question -> question.getQuestionCode().equals("2")).findFirst().orElseThrow().getId();
		try (Connection connection = database.openConnection()) {
			var guard = new SqliteContributorBaselineWriteGuard();
			assertDoesNotThrow(() -> guard.requireMutable(connection, EntityType.QUESTION, newQuestionId));
			long baselineQuestionId = new SqliteQuestionRepository(database).findAll().stream()
					.filter(question -> question.getQuestionCode().equals("1")).findFirst().orElseThrow().getId();
			assertThrows(IllegalStateException.class,
					() -> guard.requireMutable(connection, EntityType.QUESTION, baselineQuestionId));
		}
	}

	@Test
	void assignmentOnlyAndUnresolvedAuthorityCannotUseCompatibilityServiceEntryPoints() throws Exception {
		RevisionExportService html = revisionService();
		ScormExportService scorm = scormService(html);
		sessions.clearActive();
		assertOutputDenied(html, scorm);

		// Corrupt the selection singleton only in this disposable database.
		execute("DROP TRIGGER trg_contributor_assignment_selection_no_delete");
		execute("DELETE FROM contributor_assignment_selection");
		assertOutputDenied(html, scorm);
	}

	@Test
	void assignmentOnlySubjectIsEmptyAfterExplicitExitAndRestart() throws Exception {
		sessions.clearActive();
		var restarted = new ContributorCorpusScopeResolver(new SqliteDatabase(config.databasePath()));
		assertScope(restarted.resolve(subject), Context.ASSIGNMENT_ONLY, Set.of(), false, false, false);
		assertEquals(1, new SqliteQuestionRepository(database).findAll().size());
	}

	@Test
	void contributorContextOverridesImportedAuthorityAndExitRestoresHodScope() throws Exception {
		sessions.clearActive();
		importAuthority(subject, assignment.examLocalId());
		sessions.select(assignment.assignmentId());
		assertScope(resolver.resolve(subject), Context.CONTRIBUTOR, Set.of(assignment.examLocalId()), false, false,
				true);
		sessions.clearActive();
		assertScope(resolver.resolve(subject), Context.HOD, Set.of(assignment.examLocalId()), true, false, false);
	}

	@Test
	void danglingAndMalformedSelectionsFailClosed() throws Exception {
		try (Connection connection = database.openConnection(); var statement = connection.createStatement()) {
			statement.execute("PRAGMA foreign_keys = OFF");
			statement
					.execute("UPDATE contributor_assignment_selection SET assignment_id = '" + UUID.randomUUID() + "'");
			assertThrows(SQLException.class, () -> resolver.resolve(subject));
			statement.execute(
					"UPDATE contributor_assignment_selection SET assignment_id = 'xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx'");
			assertThrows(SQLException.class, () -> resolver.resolve(subject));
		}
	}

	@Test
	void disposedAssignmentDoesNotTurnRemainingSubjectIntoLocalAuthority() throws Exception {
		markSubmitted();
		new ContributorAssignmentCorpusDisposalService(database, new ManagedDataLayout(config.dataRoot()))
				.releaseSubmitted(assignment.assignmentId());
		assertTrue(sessions.findAll().isEmpty());
		assertScope(resolver.resolve(subject), Context.ASSIGNMENT_ONLY, Set.of(), false, false, false);
	}

	@Test
	void historicalReturnAliasDoesNotRequireAnEvictedExamToRemainActive() throws Exception {
		new SqlitePortableAliasRepository(database).approveAlias(assignment.masterInstallationId(), EntityType.EXAM,
				assignment.examPortableId(), assignment.examPortableId(), "Explicit originating Exam correspondence");
		markSubmitted();
		new ContributorAssignmentCorpusDisposalService(database, new ManagedDataLayout(config.dataRoot()))
				.releaseSubmitted(assignment.assignmentId());
		assertEquals(Context.ASSIGNMENT_ONLY, resolver.resolve(subject).context());
		Subject local = addSubject();
		assertEquals(Context.COORDINATOR, resolver.resolve(local).context());
		try (var connection = database.openConnection()) {
			assertThrows(SQLException.class, () -> SqlitePortableAliasRepository.resolveCanonicalId(connection,
					assignment.masterInstallationId(), EntityType.EXAM, assignment.examPortableId()));
		}
	}

	@Test
	void htmlPublicationRejectsAuthorityChangedDuringGenerationAndCleansStaging() throws Exception {
		sessions.clearActive();
		importAuthority(subject, assignment.examLocalId());
		Path destination = directory.resolve("stale-html");
		assertThrows(IllegalStateException.class,
				() -> revisionService().export(new RevisionExportRequest(subject, destination), (message, _, _) -> {
					if (message.equals("Publishing export...")) {
						selectAssignment();
					}
				}));
		assertFalse(Files.exists(destination));
		try (var files = Files.list(directory)) {
			assertFalse(files.anyMatch(path -> path.getFileName().toString().startsWith("stale-html.staging-")));
		}
	}

	@Test
	void importedSubjectMarkerAloneDoesNotExposeAssignmentOnlyExam() throws Exception {
		sessions.clearActive();
		importAuthority(subject, null);
		assertScope(resolver.resolve(subject), Context.HOD, Set.of(), true, false, false);
	}

	@Test
	void inactiveAssignmentDoesNotMakeUnrelatedLocalQuestionReadOnly() throws Exception {
		sessions.clearActive();
		long localExam = addExam(subject);
		execute("""
				INSERT INTO exam_booklets (id, exam_id, source_document_id, booklet_name)
				SELECT 200, ?, source_document_id, 'Local booklet' FROM exam_booklets LIMIT 1
				""", localExam);
		execute("""
				INSERT INTO questions (id, booklet_id, classification_node_id, question_code, question_text,
				    marks, shared_context_capture_required, response_type)
				SELECT 200, 200, classification_node_id, 'L1', 'Independent local Question', 1, 0, response_type
				FROM questions LIMIT 1
				""");
		try (Connection connection = database.openConnection()) {
			assertDoesNotThrow(() -> new SqliteContributorBaselineWriteGuard().requireMutable(connection,
					EntityType.QUESTION, 200));
		}
	}

	@BeforeEach
	void installDisposableAssignment() throws Exception {
		config = ApplicationConfig.fromDataRoot(directory.resolve("data"));
		Files.createDirectories(config.dataRoot());
		database = new SqliteDatabase(config.databasePath());
		database.initialiseSchema();
		new WorkAssignmentInstallationCoordinator(config)
				.install(WorkAssignmentArchiveFixture.write(directory.resolve("assignment.examwork")));
		sessions = new SqliteContributorAssignmentSessionRepository(database);
		assignment = sessions.active().orElseThrow();
		subject = new Subject(assignment.subjectLocalId(), "Biology");
		resolver = new ContributorCorpusScopeResolver(database);
	}

	@Test
	void localIssuanceEvidencePreservesSharedExamIdentityOutsideAssignment() throws Exception {
		sessions.clearActive();
		execute("""
				INSERT INTO exam_work_assignments (assignment_id, package_id, baseline_snapshot_id,
				    master_installation_id, subject_portable_id, exam_portable_id, contributor_id,
				    contributor_name, issued_at, archive_sha256, records_sha256, assets_sha256,
				    baseline_records, baseline_assets)
				SELECT ?, ?, ?, installation.installation_id, session.subject_portable_id,
				    session.exam_portable_id, session.contributor_id, session.contributor_name,
				    session.issued_at, session.archive_sha256, session.records_sha256,
				    session.assets_sha256, session.baseline_records, session.baseline_assets
				FROM contributor_assignment_sessions session CROSS JOIN installation_identity installation
				WHERE session.assignment_id = ? AND installation.singleton_id = 1
				""", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), assignment.assignmentId());
		assertScope(resolver.resolve(subject), Context.COORDINATOR, Set.of(assignment.examLocalId()), true, true,
				false);
		sessions.select(assignment.assignmentId());
		assertEquals(Context.CONTRIBUTOR, resolver.resolve(subject).context());
		sessions.clearActive();
		assertEquals(Context.COORDINATOR, resolver.resolve(subject).context());
	}

	@Test
	void missingAuthorityTableFailsRatherThanReturningUnrestrictedScope() throws Exception {
		sessions.clearActive();
		execute("DROP TABLE subject_import_decisions");
		assertThrows(SQLException.class, () -> resolver.resolve(subject));
	}

	@Test
	void missingSelectionSingletonFailsClosed() throws Exception {

		// Deliberate corruption in this disposable database only.
		execute("DROP TRIGGER trg_contributor_assignment_selection_no_delete");
		execute("DELETE FROM contributor_assignment_selection");
		assertThrows(SQLException.class, () -> resolver.resolve(subject));
	}

	@Test
	void missingWorkingSubjectAndRetiredIdentityFailClosed() throws Exception {
		assertThrows(SQLException.class, () -> resolver.resolve(new Subject(999, "Missing")));
		sessions.clearActive();
		execute("UPDATE portable_entity_identities SET retired = 1 WHERE entity_type = 'EXAM' AND local_id = ?",
				assignment.examLocalId());
		assertThrows(SQLException.class, () -> resolver.resolve(subject));
	}

	@Test
	void multipleAssignmentsInSameSubjectAreResolvedFreshWhenSwitching() throws Exception {
		sessions.clearActive();
		long secondExam = addExam(subject);
		UUID second = addSession(subject, secondExam, assignment.currentSyllabusLocalId());
		sessions.select(assignment.assignmentId());
		assertEquals(Set.of(assignment.examLocalId()), resolver.resolve(subject).visibleExamIds());
		sessions.select(second);
		assertEquals(Set.of(secondExam), resolver.resolve(subject).visibleExamIds());
		assertTrue(
				resolver.resolve(subject).selectQuestions(new SqliteQuestionRepository(database).findAll()).isEmpty());
		sessions.clearActive();
		assertEquals(Context.ASSIGNMENT_ONLY, resolver.resolve(subject).context());
	}

	@Test
	void ordinaryImportedSubjectAllowsOutputButNotIncorporation() throws Exception {
		sessions.clearActive();
		Subject imported = addSubject();
		long examId = addExam(imported);
		importAuthority(imported, examId);
		assertScope(resolver.resolve(imported), Context.HOD, Set.of(examId), true, false, false);
	}

	@Test
	void ordinaryLocalSubjectHasIndependentCorpusAndCoordinatorPermissions() throws Exception {
		markSubmitted();
		new ContributorAssignmentCorpusDisposalService(database, new ManagedDataLayout(config.dataRoot()))
				.releaseSubmitted(assignment.assignmentId());
		assertTrue(sessions.findAll().isEmpty());
		Subject local = addSubject();
		execute("""
				INSERT INTO exams (id, subject_id, provider_id, exam_year, exam_name)
				SELECT 200, ?, id, 2026, 'Independent Exam' FROM exam_providers LIMIT 1
				""", local.getId());
		long examId = 200;
		assertScope(resolver.resolve(local), Context.COORDINATOR, Set.of(examId), true, true, false);
	}

	@Test
	void outputAuthorityExcludesEntireMultipartQuestionWhenAnyConstituentIsProhibited() throws Exception {
		Question baseline = new SqliteQuestionRepository(database).findAll().getFirst();

		SourceQuestion source = new SourceQuestion(9000, baseline.getBooklet(), "21");

		Question first = new Question(9001, baseline.getBooklet(), "21a", "First part", 1, List.of(),
				baseline.getClassification(), false, source, null, QuestionResponseType.WRITTEN_RESPONSE);

		Question second = new Question(9002, baseline.getBooklet(), "21b", "Second part", 1, List.of(),
				baseline.getClassification(), false, source, null, QuestionResponseType.WRITTEN_RESPONSE);

		second.setAnswer(new Answer(9002, "Answer", List.of()));

		List<Question> corpus = List.of(first, baseline, second);

		Set<Long> visibleExams = Set.of(baseline.getExam().getId());

		ContributorCorpusScope permitted = new ContributorCorpusScope(subject.getId(), Context.HOD, null, visibleExams);

		assertEquals(corpus, permitted.selectWholeOutputQuestions(corpus));

		// A prohibited Question excludes its otherwise permitted sibling.
		ContributorCorpusScope hiddenQuestion = new ContributorCorpusScope(subject.getId(), Context.HOD, null,
				visibleExams, Set.of(second.getId()), Set.of());

		assertEquals(List.of(baseline), hiddenQuestion.selectWholeOutputQuestions(corpus));

		// A prohibited Answer has the same whole-Question consequence.
		ContributorCorpusScope hiddenAnswer = new ContributorCorpusScope(subject.getId(), Context.HOD, null,
				visibleExams, Set.of(), Set.of(second.getAnswer().getId()));

		assertEquals(List.of(baseline), hiddenAnswer.selectWholeOutputQuestions(corpus));

		// Assignment-only context cannot generate examination output.
		ContributorCorpusScope prohibited = new ContributorCorpusScope(subject.getId(), Context.ASSIGNMENT_ONLY, null,
				Set.of());

		assertThrows(IllegalStateException.class, () -> prohibited.selectWholeOutputQuestions(corpus));
	}

	@Test
	void permittedRevisionCorpusOmitsContributorQuestionsAndAnswersBeforeStatisticsAndExport() throws Exception {
		execute("""
				INSERT INTO questions (booklet_id, classification_node_id, question_code, question_text,
				marks, shared_context_capture_required, response_type)
				SELECT booklet_id, classification_node_id, '2', 'SECRET CONTRIBUTOR QUESTION', 1, 0, response_type
				FROM questions LIMIT 1
				""");
		execute("INSERT INTO answers (question_id, answer_text) SELECT id, 'SECRET CONTRIBUTOR ANSWER' FROM questions WHERE question_code = '1'");
		sessions.clearActive();
		importAuthority(subject, assignment.examLocalId());
		var corpus = revisionBuilder().build(subject);
		assertEquals(1, corpus.getStatistics().getUniqueApplicableQuestions());
		assertEquals(1, corpus.getStatistics().getQuestionsWithoutAnswers());
		assertTrue(
				new SqliteQuestionRepository(database).findAll().stream().anyMatch(question -> question.hasAnswer()));
		var html = revisionService();
		assertTrue(html.findExportableUnits(subject).isEmpty()); // baseline awaits capture
		var result = html.export(new RevisionExportRequest(subject, directory.resolve("scoped-html")));
		assertEquals(corpus.getStatistics().getUniqueApplicableQuestions(),
				result.getStatistics().getUniqueApplicableQuestions());
		try (var files = Files.walk(result.getDestination())) {
			for (Path file : files.filter(path -> path.toString().endsWith(".html")).toList()) {
				String content = Files.readString(file);
				assertFalse(content.contains("SECRET CONTRIBUTOR"));
			}
		}
	}

	@Test
	void persistedCoordinatorAndHodOutputWorksButContributorAndDeletedAnswerFailClosed() throws Exception {
		sessions.clearActive();
		Question question = createLocalOutputQuestion();
		Subject local = question.getExam().getSubject();
		var plan = new PrintableAssessmentPlan(List.of(question), List.of(), List.of());
		var writer = new PrintableAssessmentWriter(new PdfStore(new ManagedDataLayout(config.dataRoot())), database);
		var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
		var fonts = new PrintableExamFonts(font, font, font, font);
		try (PDDocument coordinatorPdf = new PDDocument()) {
			writer.appendMultipleChoiceBooklet(coordinatorPdf, fonts, local.getName(), 2027, plan);
			assertTrue(coordinatorPdf.getNumberOfPages() > 0);
		}
		var html = revisionService();
		assertEquals(1, html.findExportableUnits(local).size());
		assertEquals(1, html.export(new RevisionExportRequest(local, directory.resolve("coordinator-html")))
				.getStatistics().getRenderableQuestions());
		assertEquals(1, scormService(html).export(new ScormExportRequest(local, directory.resolve("coordinator.zip")))
				.getStatistics().getRenderableQuestions());
		importAuthority(local, question.getExam().getId());
		try (PDDocument hodPdf = new PDDocument()) {
			writer.appendMarkingGuide(hodPdf, fonts, local.getName(), 2027, plan);
			assertTrue(hodPdf.getNumberOfPages() > 0);
		}
		assertEquals(1, html.export(new RevisionExportRequest(local, directory.resolve("hod-rendered-html")))
				.getStatistics().getRenderableQuestions());
		assertEquals(1, scormService(html).export(new ScormExportRequest(local, directory.resolve("hod-rendered.zip")))
				.getStatistics().getRenderableQuestions());
		sessions.select(assignment.assignmentId());
		try (PDDocument blocked = new PDDocument()) {
			assertThrows(IllegalStateException.class,
					() -> writer.appendMarkingGuide(blocked, fonts, local.getName(), 2027, plan));
		}
		sessions.clearActive();
	}

	@Test
	void persistedWriterRejectsRetainedQuestionAfterItsAnswerIsRemoved() throws Exception {
		sessions.clearActive();
		Question question = createLocalOutputQuestion();
		var plan = new PrintableAssessmentPlan(List.of(question), List.of(), List.of());
		execute("DELETE FROM answers WHERE question_id = ?", question.getId());
		var writer = new PrintableAssessmentWriter(new PdfStore(new ManagedDataLayout(config.dataRoot())), database);
		try (PDDocument output = new PDDocument()) {
			assertThrows(IllegalStateException.class,
					() -> writer.appendMarkingGuide(output, null, "Physics", 2027, plan));
		}
	}

	@Test
	void productionRevisionServicesDenyContributorIncludingImportedHodAndAssignmentOnly() throws Exception {
		RevisionExportService html = revisionService();
		ScormExportService scorm = scormService(html);
		assertOutputDenied(html, scorm);
		importAuthority(subject, assignment.examLocalId());
		assertOutputDenied(html, scorm);
		sessions.clearActive();
		assertDoesNotThrow(() -> html.export(new RevisionExportRequest(subject, directory.resolve("hod-html"))));
		assertDoesNotThrow(() -> scorm.export(new ScormExportRequest(subject, directory.resolve("hod.zip"))));
		assertTrue(Files.exists(directory.resolve("hod-html/index.html")));
		assertTrue(Files.exists(directory.resolve("hod.zip")));
	}

	@Test
	void removedAssignmentRetainsPhysicalCorpusButNotOrdinaryVisibility() throws Exception {
		new ContributorAssignmentRemovalService(database).removeUnchanged(assignment.assignmentId());
		assertEquals(Context.ASSIGNMENT_ONLY, resolver.resolve(subject).context());
		assertEquals(1, new SqliteQuestionRepository(database).findAll().size());
	}

	@Test
	void savedExaminationAndAnnualReservationsSurviveAssignmentSelectionAndRemoval() throws Exception {
		sessions.clearActive();
		Question question = createLocalOutputQuestion();
		Subject local = question.getExam().getSubject();
		var store = new SqliteMockExamStore(database);
		var settings = new PrintableExamSettings(local.getName(), store.currentYear(), 5, 60, 5, 60);
		var draft = new ExamBuilderDraft(local);
		assertTrue(draft.add(ExamBuilderDraft.Section.MULTIPLE_CHOICE, question));
		store.finalise(draft, settings, false);
		Set<Long> reserved = store.lockedQuestionIds(local, store.currentYear());
		assertEquals(Set.of(question.getId()), reserved);
		sessions.select(assignment.assignmentId());
		assertThrows(SQLException.class, () -> store.findFinalised(draft.getExaminationId(), local));
		assertThrows(SQLException.class, () -> store.resetCurrentYear(local));
		new ContributorAssignmentRemovalService(database).removeUnchanged(assignment.assignmentId());
		assertTrue(store.findFinalised(draft.getExaminationId(), local).orElseThrow().draft().isFinalised());
		assertEquals(reserved, store.lockedQuestionIds(local, store.currentYear()));
	}

	@Test
	void scopeChecksBothExamAndSubjectIdentityAndPreservesInputOrder() throws Exception {
		var scope = resolver.resolve(subject);
		Exam exam = new SqliteExamWriter(database).findExamsForSubject(subject).getFirst();
		assertTrue(scope.includes(exam));
		assertFalse(scope.includes(
				new Exam(exam.getId(), new Subject(999, "Other"), exam.getProvider(), exam.getYear(), exam.getName())));
		var question = new SqliteQuestionRepository(database).findAll().getFirst();
		assertEquals(List.of(question, question), scope.selectQuestions(List.of(question, question)));
	}

	@Test
	void scormPublicationRejectsAuthorityChangedAfterRevisionGeneration() throws Exception {
		sessions.clearActive();
		importAuthority(subject, assignment.examLocalId());
		Path destination = directory.resolve("stale.zip");
		assertThrows(IllegalStateException.class, () -> scormService(revisionService())
				.export(new ScormExportRequest(subject, destination), (message, _, _) -> {
					if (message.equals("Creating SCORM ZIP...")) {
						selectAssignment();
					}
				}));
		assertFalse(Files.exists(destination));
		try (var files = Files.list(directory)) {
			assertFalse(files.anyMatch(path -> path.getFileName().toString().startsWith(".scorm-work-")));
		}
	}

	@Test
	void selectedAssignmentCannotResolveAnotherSubjectEvenWithIndependentAuthority() throws Exception {
		sessions.clearActive();
		Subject other = addSubject();
		long exam = addExam(other);
		UUID second = addSession(other, exam, 200);
		sessions.select(assignment.assignmentId());
		assertThrows(SQLException.class, () -> resolver.resolve(other));
		sessions.select(second);
		assertScope(resolver.resolve(other), Context.CONTRIBUTOR, Set.of(exam), false, false, true);
		assertThrows(SQLException.class, () -> resolver.resolve(subject));
	}

	@Test
	void selectedAssignmentIncludesBaselineAndNewWorkOnlyFromExactExam() throws Exception {
		execute("""
				INSERT INTO questions (booklet_id, classification_node_id, question_code, question_text,
				    marks, shared_context_capture_required, response_type)
				SELECT booklet_id, classification_node_id, '2', 'New work', 1, 0, response_type
				FROM questions LIMIT 1
				""");
		var scope = resolver.resolve(subject);
		assertScope(scope, Context.CONTRIBUTOR, Set.of(assignment.examLocalId()), false, false, true);
		assertEquals(assignment.assignmentId(), scope.assignmentId());
		var questions = new SqliteQuestionRepository(database).findAll();
		assertEquals(2, questions.size());
		assertEquals(questions, scope.selectQuestions(questions));
		assertThrows(UnsupportedOperationException.class, () -> scope.visibleExamIds().clear());
		assertThrows(UnsupportedOperationException.class, () -> scope.selectQuestions(questions).clear());
	}

	@Test
	void staleRemovedSelectionDoesNotFallBackToImportedAuthority() throws Exception {
		sessions.clearActive();
		importAuthority(subject, assignment.examLocalId());
		new ContributorAssignmentRemovalService(database).removeUnchanged(assignment.assignmentId());
		execute("UPDATE contributor_assignment_selection SET assignment_id = ?", assignment.assignmentId());
		assertThrows(SQLException.class, () -> resolver.resolve(subject));
	}

	@Test
	void staleSubmittedSelectionFailsClosed() throws Exception {
		markSubmitted();
		execute("UPDATE contributor_assignment_selection SET assignment_id = ?", assignment.assignmentId());
		assertThrows(SQLException.class, () -> resolver.resolve(subject));
	}

	@Test
	void submittedRetainedCorpusIsExcludedBeforeDisposal() throws Exception {
		markSubmitted();
		assertEquals(Context.ASSIGNMENT_ONLY, resolver.resolve(subject).context());
		assertEquals(1, new SqliteQuestionRepository(database).findAll().size());
	}

	@Test
	void submittedSharedExamDisposesContributorOnlyQuestionAndAnswerButPreservesBaseline() throws Exception {
		execute("""
				INSERT INTO questions (booklet_id, classification_node_id, question_code, question_text,
				    marks, shared_context_capture_required, response_type)
				SELECT booklet_id, classification_node_id, '2', 'Contributor-only Question', 1, 0, response_type
				FROM questions LIMIT 1
				""");
		execute("""
				INSERT INTO answers (question_id, answer_text)
				SELECT id, 'Contributor-only Answer' FROM questions WHERE question_code = '1'
				""");
		var activeQuestions = new SqliteQuestionRepository(database).findAll();
		assertEquals(2, resolver.resolve(subject).selectQuestions(activeQuestions).size());
		assertTrue(resolver.resolve(subject).includesAnswer(activeQuestions.stream()
				.filter(question -> question.getQuestionCode().equals("1")).findFirst().orElseThrow()));
		sessions.clearActive();
		importAuthority(subject, assignment.examLocalId());
		markSubmitted();
		var release = new ContributorAssignmentCorpusDisposalService(database, new ManagedDataLayout(config.dataRoot()))
				.releaseSubmitted(assignment.assignmentId());
		assertEquals(2, release.entityCount());
		assertTrue(sessions.findAll().isEmpty());
		assertEquals(1, new SqliteExamWriter(database).findExamsForSubject(subject).size());
		assertTrue(Files.exists(config.dataRoot().resolve(WorkAssignmentArchiveFixture.QUESTION_PATH)));
		var retainedQuestions = new SqliteQuestionRepository(database).findAll();
		assertEquals(1, retainedQuestions.size());
		var ordinary = resolver.resolve(subject);
		assertEquals(Context.HOD, ordinary.context());
		assertEquals(List.of("1"), ordinary.selectQuestions(retainedQuestions).stream()
				.map(question -> question.getQuestionCode()).toList());
		var baseline = retainedQuestions.getFirst();
		assertFalse(baseline.hasAnswer());
		assertTrue(ordinary.includesAnswer(baseline));
		assertTrue(ordinary.hiddenQuestionIds().isEmpty());
		assertTrue(ordinary.hiddenAnswerIds().isEmpty());
	}

	@Test
	void submittedSharedExamRemainsVisibleWithIndependentImportedEvidence() throws Exception {
		sessions.clearActive();
		importAuthority(subject, assignment.examLocalId());
		markSubmitted();
		assertScope(resolver.resolve(subject), Context.HOD, Set.of(assignment.examLocalId()), true, false, false);
		assertEquals(1,
				resolver.resolve(subject).selectQuestions(new SqliteQuestionRepository(database).findAll()).size());
	}

	@Test
	void submittedSharedPdfPreservesIndependentLocalExamNotAssignedExam() throws Exception {
		sessions.clearActive();
		long localExam = addExam(subject);
		execute("""
				INSERT INTO exam_booklets (exam_id, source_document_id, booklet_name)
				SELECT ?, source_document_id, 'Independent shared PDF' FROM exam_booklets LIMIT 1
				""", localExam);
		markSubmitted();
		new ContributorAssignmentCorpusDisposalService(database, new ManagedDataLayout(config.dataRoot()))
				.releaseSubmitted(assignment.assignmentId());
		assertScope(resolver.resolve(subject), Context.COORDINATOR, Set.of(localExam), true, true, false);
		assertTrue(Files.exists(config.dataRoot().resolve(WorkAssignmentArchiveFixture.QUESTION_PATH)));
	}

	@Test
	void unresolvedPublicationCannotGrantOrdinaryAuthority() throws Exception {
		execute("""
				INSERT INTO contribution_publication_attempts (assignment_id, package_id, archive_sha256,
				    contribution_created_at, destination_path, staging_path, state, selection_was_active,
				    prepared_at, updated_at)
				VALUES (?, ?, ?, ?, 'return.examwork', 'staging.examwork', 'PREPARED', 1, ?, ?)
				""", assignment.assignmentId(), UUID.randomUUID(), "a".repeat(64), Instant.now(), Instant.now(),
				Instant.now());
		assertThrows(SQLException.class, () -> resolver.resolve(subject));
		sessions.clearActive();
		assertThrows(SQLException.class, () -> resolver.resolve(subject));
	}

	private long addExam(Subject owner) throws SQLException {
		execute("""
				INSERT INTO exams (id, subject_id, provider_id, exam_year, exam_name)
				SELECT 200, ?, provider_id, 2026, 'Independent Exam' FROM exams LIMIT 1
				""", owner.getId());
		return 200;
	}

	private UUID addSession(Subject owner, long examId, long syllabusId) throws SQLException {
		UUID id = UUID.randomUUID();
		execute("""
				INSERT INTO contributor_assignment_sessions (assignment_id, package_id, baseline_snapshot_id,
				    master_installation_id, subject_portable_id, exam_portable_id, current_syllabus_portable_id,
				    contributor_id, contributor_name, subject_local_id, exam_local_id, current_syllabus_local_id,
				    issued_at, installed_at, archive_sha256, records_sha256, assets_sha256, baseline_records, baseline_assets)
				SELECT ?, ?, ?, master_installation_id, ?, ?, ?, contributor_id, contributor_name, ?, ?, ?,
				    issued_at, installed_at, archive_sha256, records_sha256, assets_sha256, baseline_records, baseline_assets
				FROM contributor_assignment_sessions WHERE assignment_id = ?
				""",
				id, UUID.randomUUID(), UUID.randomUUID(), identity(EntityType.SUBJECT, owner.getId()),
				identity(EntityType.EXAM, examId), identity(EntityType.SYLLABUS_VERSION, syllabusId), owner.getId(),
				examId, syllabusId, assignment.assignmentId());
		return id;
	}

	private Subject addSubject() throws SQLException {
		execute("INSERT INTO subjects (id, subject_name) VALUES (200, 'Physics')");
		execute("INSERT INTO syllabus_versions (id, subject_id, syllabus_name, is_current) VALUES (200, 200, 'Physics 2025', 1)");
		return new Subject(200, "Physics");
	}

	private void assertOutputDenied(RevisionExportService html, ScormExportService scorm) {
		assertThrows(IllegalStateException.class, () -> revisionBuilder().build(subject));
		assertThrows(IllegalStateException.class, () -> html.findExportableUnits(subject));
		assertThrows(IllegalStateException.class, () -> html.isDescriptorGroupingAvailable(subject));
		assertThrows(IllegalStateException.class, () -> scorm.findExportableUnits(subject));
		assertThrows(IllegalStateException.class,
				() -> html.export(new RevisionExportRequest(subject, directory.resolve("denied-html"))));
		assertThrows(IllegalStateException.class,
				() -> scorm.export(new ScormExportRequest(subject, directory.resolve("denied.zip"))));
		assertFalse(Files.exists(directory.resolve("denied-html")));
		assertFalse(Files.exists(directory.resolve("denied.zip")));
	}

	private void assertScope(ContributorCorpusScope scope, Context context, Set<Long> exams, boolean output,
			boolean incorporation, boolean contributionReturn) {
		assertEquals(context, scope.context());
		assertEquals(exams, scope.visibleExamIds());
		assertEquals(output, scope.permitsOutput());
		assertEquals(incorporation, scope.permitsContributionIncorporation());
		assertEquals(contributionReturn, scope.permitsContributionReturn());
	}

	private Question createLocalOutputQuestion() throws Exception {
		var curriculum = new SqliteCurriculumWriter(database);
		Subject local = curriculum.insertSubject("Physics");
		var version = curriculum.insertSyllabusVersion(local, "2025", true);
		var unit = curriculum.insertUnit(version, "1", "Unit", 1);
		var topic = curriculum.insertTopic(unit, "1.1", "Topic", 1);
		var classification = curriculum.insertSubtopic(topic, "1.1.1", "Subtopic", 1);
		var exams = new SqliteExamWriter(database);
		var booklet = new SqliteExamImporter(database, exams).importExam(local, "QCAA", 2026, "Independent", "Paper 1",
				WorkAssignmentArchiveFixture.QUESTION_PATH);
		var questions = new SqliteQuestionRepository(database);
		Question question = questions.save(booklet, "1", "Independent question", 1,
				List.of(new QuestionRegion(booklet, 1, 0, 0, 1, 1)), classification, false, null, null,
				QuestionResponseType.MULTIPLE_CHOICE);
		new SqliteAnswerWriter(database, exams).insertAnswer(question, "A", List.of());
		return questions.findById(question.getId()).orElseThrow();
	}

	private void execute(String sql, Object... values) throws SQLException {
		try (Connection connection = database.openConnection();
				PreparedStatement statement = connection.prepareStatement(sql)) {
			for (int index = 0; index < values.length; index++) {
				Object value = values[index];
				statement.setObject(index + 1,
						value instanceof UUID || value instanceof Instant ? value.toString() : value);
			}
			statement.executeUpdate();
		}
	}

	private UUID identity(EntityType type, long id) throws SQLException {
		return new SqlitePortableIdentityRepository(database).findByLocalId(type, id).orElseThrow().portableId();
	}

	private void importAuthority(Subject owner, Long examId) throws SQLException {
		UUID packageId = UUID.randomUUID();
		try (Connection connection = database.openConnection()) {
			connection.setAutoCommit(false);
			var ledger = new SqliteSubjectImportLedger(database);
			ledger.recordPackage(connection,
					new PackageEntry(packageId, "a".repeat(64), UUID.randomUUID(),
							identity(EntityType.SUBJECT, owner.getId()), "b".repeat(64), "c".repeat(64),
							PackageOutcome.APPLIED, "test-backup.zip", "Test imported authority"));
			new SqliteImportedSubjectAuthorityRepository(database).recordImported(connection, owner.getId(), packageId);
			connection.commit();
		}
		if (examId != null) {
			UUID examIdentity = identity(EntityType.EXAM, examId);
			execute("""
					INSERT INTO subject_import_decisions (package_id, entry_kind, entry_key, classification,
					    coordinator_decision, result, canonical_portable_id, explanation)
					VALUES (?, 'RECORD', ?, 'IDENTICAL', 'ACCEPT', 'PRESERVED', ?, 'Accepted exact Exam identity')
					""", packageId, "EXAM:" + examIdentity, examIdentity);
		}
	}

	private void markSubmitted() throws SQLException {
		execute("""
				INSERT INTO contributor_return_packages (package_id, assignment_id, return_number,
				    baseline_snapshot_id, master_installation_id, contributor_id, origin_installation_id,
				    archive_sha256, recorded_at, assignment_package_id, assignment_archive_sha256,
				    subject_portable_id, exam_portable_id, issued_at, installed_at, contribution_created_at)
				SELECT ?, session.assignment_id, 1, session.baseline_snapshot_id, session.master_installation_id,
				    session.contributor_id, installation.installation_id, ?, ?, session.package_id,
				    session.archive_sha256, session.subject_portable_id, session.exam_portable_id,
				    session.issued_at, session.installed_at, ?
				FROM contributor_assignment_sessions session CROSS JOIN installation_identity installation
				WHERE session.assignment_id = ? AND installation.singleton_id = 1
				""", UUID.randomUUID(), "f".repeat(64), Instant.now(), Instant.now(), assignment.assignmentId());
		sessions.clearActive();
	}

	private RevisionCorpusBuilder revisionBuilder() {
		var curriculum = new SqliteCurriculumRepository(database);
		var retrieval = new QuestionRetrievalService(new SqliteQuestionRepository(database),
				new CurriculumSearchNodeExpansionService(curriculum));
		return new RevisionCorpusBuilder(curriculum, retrieval,
				new SqliteQuestionOutputApplicabilityRepository(database));
	}

	private RevisionExportService revisionService() {
		PdfStore store = new PdfStore(new ManagedDataLayout(config.dataRoot()));
		QuestionExtractor extractor = new QuestionExtractor();
		return new RevisionExportService(revisionBuilder(), new RevisionPresentationPlanner(),
				new RevisionQuestionAssetRenderer(store, extractor),
				new RevisionSharedContextAssetRenderer(store, extractor),
				new RevisionAnswerAssetRenderer(store, extractor), new RevisionExportValidator());
	}

	private ScormExportService scormService(RevisionExportService html) {
		return new ScormExportService(html, new ScormManifestWriter(), new ScormSchemaSupport(),
				new ScormPackageValidator(), new ScormZipWriter());
	}

	private void selectAssignment() {
		try {
			sessions.select(assignment.assignmentId());
		} catch (SQLException failure) {
			throw new IllegalStateException(failure);
		}
	}
}
