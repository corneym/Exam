package au.edu.eq.questionbank.repository.sqlite;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipFile;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.model.AnswerFile;
import au.edu.eq.questionbank.model.AnswerRegion;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionRegion;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.SharedContextStatus;
import au.edu.eq.questionbank.model.SharedQuestionContext;
import au.edu.eq.questionbank.model.SharedQuestionContextRegion;
import au.edu.eq.questionbank.model.SourceQuestion;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.Subtopic;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.model.Topic;
import au.edu.eq.questionbank.model.Unit;
import au.edu.eq.questionbank.output.revision.RevisionAnswerAssetRenderer;
import au.edu.eq.questionbank.output.revision.RevisionExportRequest;
import au.edu.eq.questionbank.output.revision.RevisionExportResult;
import au.edu.eq.questionbank.output.revision.RevisionExportService;
import au.edu.eq.questionbank.output.revision.RevisionExportValidator;
import au.edu.eq.questionbank.output.revision.RevisionPdfExportRequest;
import au.edu.eq.questionbank.output.revision.RevisionPdfExportResult;
import au.edu.eq.questionbank.output.revision.RevisionPdfExportService;
import au.edu.eq.questionbank.output.revision.RevisionQuestionAssetRenderer;
import au.edu.eq.questionbank.output.revision.RevisionSharedContextAssetRenderer;
import au.edu.eq.questionbank.output.scorm.ScormExportRequest;
import au.edu.eq.questionbank.output.scorm.ScormExportResult;
import au.edu.eq.questionbank.output.scorm.ScormExportService;
import au.edu.eq.questionbank.output.scorm.ScormManifestWriter;
import au.edu.eq.questionbank.output.scorm.ScormPackageValidator;
import au.edu.eq.questionbank.output.scorm.ScormSchemaSupport;
import au.edu.eq.questionbank.output.scorm.ScormZipWriter;
import au.edu.eq.questionbank.pdf.PdfStore;
import au.edu.eq.questionbank.pdf.PrintableExamSettings;
import au.edu.eq.questionbank.pdf.PrintableRevisionWriter;
import au.edu.eq.questionbank.pdf.QuestionExtractor;
import au.edu.eq.questionbank.repository.assessment.QuestionApplicabilityMatch;
import au.edu.eq.questionbank.repository.assessment.SqliteAnswerWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteExamImporter;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionOutputApplicabilityRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteSharedQuestionContextRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteSourceQuestionRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumWriter;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.SqliteSubjectImportLedger.PackageEntry;
import au.edu.eq.questionbank.repository.sqlite.SqliteSubjectImportLedger.PackageOutcome;
import au.edu.eq.questionbank.service.retrieval.CurriculumSearchNodeExpansionService;
import au.edu.eq.questionbank.service.retrieval.QuestionRetrievalService;
import au.edu.eq.questionbank.service.revision.RevisionCorpus;
import au.edu.eq.questionbank.service.revision.RevisionCorpusBuilder;
import au.edu.eq.questionbank.service.revision.RevisionCorpusScope;
import au.edu.eq.questionbank.service.revision.RevisionCorpusStatistics;
import au.edu.eq.questionbank.service.revision.RevisionGroupingMode;
import au.edu.eq.questionbank.service.revision.RevisionPresentationPlanner;
import au.edu.eq.questionbank.ui.model.ExamBuilderDraft;
import au.edu.eq.questionbank.ui.model.ExamBuilderDraftFile;
import au.edu.eq.questionbank.ui.model.SqliteMockExamStore;

class SqliteMockExamStoreTest {

	private static final Clock CLOCK_2026 = Clock.fixed(Instant.parse("2026-12-31T01:00:00Z"),
			ZoneId.of("Australia/Brisbane"));
	private static final Clock CLOCK_2027 = Clock.fixed(Instant.parse("2027-01-01T01:00:00Z"),
			ZoneId.of("Australia/Brisbane"));
	@TempDir
	Path tempDirectory;

	@Test
	void draftDeletionDoesNotCreateReservations() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		var section = ExamBuilderDraft.Section.PAPER_ONE_WRITTEN;
		assertTrue(draft.addWholeQuestion(section, fixture.partB(), fixture.corpus()));
		store.saveDraft(draft, settings(2026), true);
		assertEquals(List.of(draft.getExaminationId()), store.findExaminationIds(fixture.subject()));
		assertTrue(store.lockedQuestionIds(fixture.subject(), 2026).isEmpty());
		assertTrue(store.deleteDraft(draft.getExaminationId(), fixture.subject()));
		assertTrue(store.find(draft.getExaminationId(), fixture.subject()).isEmpty());
		assertTrue(store.findExaminationIds(fixture.subject()).isEmpty());
		assertEquals(0, countReservations(fixture.database(), false));
	}

	@Test
	void examinationSummariesCountMultipartQuestionsOnce() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		var section = ExamBuilderDraft.Section.PAPER_ONE_WRITTEN;
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		assertTrue(draft.addWholeQuestion(section, fixture.partB(), fixture.corpus()));
		assertTrue(draft.addWholeQuestion(section, fixture.standalone(), fixture.corpus()));
		store.saveDraft(draft, settings(2026), true);
		var summary = store.findExaminationSummaries(fixture.subject()).getFirst();
		assertEquals(draft.getExaminationId(), summary.examinationId());
		assertEquals(2026, summary.cohortYear());
		assertEquals(2, summary.questionCount());
		assertEquals(9, summary.totalMarks());
		assertFalse(summary.isFinalised());
		assertNull(summary.finalisedAt());
		store.finalise(draft, settings(2026), true);
		summary = store.findExaminationSummaries(fixture.subject()).getFirst();
		assertTrue(summary.isFinalised());
		assertEquals(CLOCK_2026.instant(), summary.finalisedAt());
		assertEquals(2, summary.questionCount());
		assertEquals(9, summary.totalMarks());
		ExamBuilderDraft empty = new ExamBuilderDraft(fixture.subject());
		store.saveDraft(empty, settings(2027), true);
		var summaries = store.findExaminationSummaries(fixture.subject());
		assertEquals(2, summaries.size());
		assertEquals(empty.getExaminationId(), summaries.getFirst().examinationId());
		assertEquals(0, summaries.getFirst().questionCount());
		assertEquals(0, summaries.getFirst().totalMarks());
		assertEquals(draft.getExaminationId(), summaries.getLast().examinationId());
		assertTrue(summaries.getLast().isFinalised());
	}

	@Test
	void failedFinalisationRollsBackReservationsAndDraftChanges() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		var section = ExamBuilderDraft.Section.PAPER_ONE_WRITTEN;
		assertTrue(draft.addWholeQuestion(section, fixture.partA(), fixture.corpus()));
		store.saveDraft(draft, settings(2026), true);
		assertTrue(draft.addWholeQuestion(section, fixture.standalone(), fixture.corpus()));
		try (Connection connection = fixture.database().openConnection();
				Statement statement = connection.createStatement()) {
			statement.execute("""
					CREATE TRIGGER test_reject_source_reservation
					BEFORE INSERT ON mock_exam_reservations
					WHEN NEW.entity_type = 'SOURCE_QUESTION'
					BEGIN
					    SELECT RAISE(
					        ABORT,
					        'Injected SourceQuestion reservation failure'
					    );
					END
					""");
		}
		assertThrows(SQLException.class, () -> store.finalise(draft, settings(2026), true));
		assertFalse(draft.isFinalised());
		assertEquals(3, draft.getTotalSelectedCount());
		assertEquals(0, countReservations(fixture.database(), false));
		assertTrue(store.lockedQuestionIds(fixture.subject(), 2026).isEmpty());

		// The failed transaction must preserve the previously
		// saved draft rather than publishing its unsaved additions.
		var saved = store.find(draft.getExaminationId(), fixture.subject()).orElseThrow();
		assertFalse(saved.draft().isFinalised());
		assertEquals(List.of(fixture.partA().getId(), fixture.partB().getId()), selectedIds(saved.draft(), section));
		try (Connection connection = fixture.database().openConnection();
				Statement statement = connection.createStatement()) {
			statement.execute("DROP TRIGGER test_reject_source_reservation");
		}
		store.finalise(draft, settings(2026), true);
		assertTrue(draft.isFinalised());
		assertEquals(4, countReservations(fixture.database(), false));
		assertEquals(Set.of(fixture.partA().getId(), fixture.partB().getId(), fixture.standalone().getId()),
				store.lockedQuestionIds(fixture.subject(), 2026));
		fixture.database().verifySchema();
		fixture.database().verifyIntegrity();
	}

	@Test
	void finalisationRejectsPartialMultipartSelections() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		var section = ExamBuilderDraft.Section.PAPER_ONE_WRITTEN;

		// Simulate an incomplete corpus supplied by a caller.
		assertTrue(draft.addWholeQuestion(section, fixture.partA(), List.of(fixture.partA())));
		assertThrows(IllegalStateException.class, () -> store.finalise(draft, settings(2026), true));
		assertFalse(draft.isFinalised());
		assertTrue(store.find(draft.getExaminationId(), fixture.subject()).isEmpty());
		assertEquals(0, countReservations(fixture.database(), false));
	}

	@Test
	void finalisedDefinitionsAndSelectionsAreImmutable() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		var paperOne = ExamBuilderDraft.Section.PAPER_ONE_WRITTEN;
		var paperTwo = ExamBuilderDraft.Section.PAPER_TWO_WRITTEN;
		assertTrue(draft.addWholeQuestion(paperOne, fixture.partA(), fixture.corpus()));
		store.finalise(draft, settings(2026), true);
		assertTrue(draft.isFinalised());
		assertFalse(draft.remove(paperOne, fixture.partA().getId()));
		assertFalse(draft.transfer(paperOne, paperTwo, fixture.partB().getId()));
		assertFalse(draft.move(paperOne, fixture.partA().getId(), 1));
		assertFalse(draft.addWholeQuestion(paperOne, fixture.standalone(), fixture.corpus()));
		assertFalse(draft.add(paperOne, fixture.standalone()));
		assertFalse(draft.addSelections(paperOne, List.of(fixture.standalone()), fixture.corpus()));
		assertThrows(IllegalStateException.class, draft::clear);
		ExamBuilderDraft stale = new ExamBuilderDraft(fixture.subject(), draft.getExaminationId());
		assertTrue(stale.addWholeQuestion(paperOne, fixture.standalone(), fixture.corpus()));
		assertThrows(IllegalStateException.class, () -> draft.replaceWith(stale));
		assertThrows(IllegalStateException.class, () -> store.saveDraft(stale, settings(2026), true));
		assertThrows(IllegalStateException.class, () -> store.finalise(stale, settings(2026), true));
		assertThrows(IllegalStateException.class, () -> store.deleteDraft(draft.getExaminationId(), fixture.subject()));

		// Verify the database protections independently
		// of the Java lifecycle boundary.
		try (Connection connection = fixture.database().openConnection();
				Statement statement = connection.createStatement()) {
			assertThrows(SQLException.class, () -> statement.executeUpdate("""
					UPDATE mock_examinations
					SET cohort_year = 2027
					"""));
			assertThrows(SQLException.class, () -> statement.executeUpdate("""
					DELETE FROM mock_exam_selections
					"""));
			assertThrows(SQLException.class, () -> statement.executeUpdate("""
					DELETE FROM mock_exam_reservations
					"""));
			assertThrows(SQLException.class, () -> statement.executeUpdate("""
					DELETE FROM mock_examinations
					"""));
		}
		assertEquals(3, countReservations(fixture.database(), false));
		var persisted = store.find(draft.getExaminationId(), fixture.subject()).orElseThrow();
		assertTrue(persisted.draft().isFinalised());
		assertEquals(List.of(fixture.partA().getId(), fixture.partB().getId()),
				selectedIds(persisted.draft(), paperOne));
		fixture.database().verifyIntegrity();
	}

	@Test
	void futureConstituentOfReservedSourceQuestionIsAlsoLocked() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		var section = ExamBuilderDraft.Section.PAPER_ONE_WRITTEN;
		assertTrue(draft.addWholeQuestion(section, fixture.partA(), fixture.corpus()));
		store.finalise(draft, settings(2026), true);
		Question additionalPart = createWrittenQuestion(fixture.database(), fixture.booklet(), fixture.subtopic(),
				fixture.source(), fixture.answerFile(), "21c", 4);
		assertEquals(Set.of(fixture.partA().getId(), fixture.partB().getId(), additionalPart.getId()),
				store.lockedQuestionIds(fixture.subject(), 2026));
		List<Question> expandedCorpus = new ArrayList<>(fixture.corpus());
		expandedCorpus.add(additionalPart);
		ExamBuilderDraft later = new ExamBuilderDraft(fixture.subject());
		assertTrue(later.addWholeQuestion(section, additionalPart, expandedCorpus));
		assertThrows(IllegalStateException.class, () -> store.finalise(later, settings(2026), true));

		// Historical reopening must reproduce the original
		// two constituents without expanding the examination.
		var historical = store.find(draft.getExaminationId(), fixture.subject()).orElseThrow();
		assertTrue(historical.draft().isFinalised());
		assertEquals(List.of(fixture.partA().getId(), fixture.partB().getId()),
				selectedIds(historical.draft(), section));
		assertEquals(5, historical.draft().getTotalMarks(section));
		store.finalise(draft, settings(2026), true);
		assertEquals(3, countReservations(fixture.database(), false));
	}

	@Test
	void importedSubjectCannotCreateOrReleaseReservations() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		var section = ExamBuilderDraft.Section.PAPER_ONE_WRITTEN;
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		assertTrue(draft.addWholeQuestion(section, fixture.partA(), fixture.corpus()));
		var ledger = new SqliteSubjectImportLedger(fixture.database());
		var authority = new SqliteImportedSubjectAuthorityRepository(fixture.database());
		var entry = new PackageEntry(UUID.randomUUID(), "a".repeat(64), UUID.randomUUID(), UUID.randomUUID(),
				"b".repeat(64), "c".repeat(64), PackageOutcome.APPLIED,
				tempDirectory.resolve("pre-import.zip").toString(), "Imported Subject fixture");
		try (Connection connection = fixture.database().openConnection()) {
			connection.setAutoCommit(false);
			assertTrue(ledger.recordPackage(connection, entry));
			authority.recordImported(connection, fixture.subject().getId(), entry.packageId());
			connection.commit();
		}
		assertThrows(IllegalStateException.class, () -> store.saveDraft(draft, settings(2026), true));
		assertThrows(IllegalStateException.class, () -> store.finalise(draft, settings(2026), true));
		assertThrows(IllegalStateException.class, () -> store.resetCurrentYear(fixture.subject()));
		assertThrows(IllegalStateException.class, () -> store.resetAssessmentYear(fixture.subject(), 2027));
		assertThrows(IllegalStateException.class, () -> store.deleteDraft(draft.getExaminationId(), fixture.subject()));
		assertFalse(draft.isFinalised());
		assertEquals(0, countReservations(fixture.database(), false));
	}

	@Test
	void overlappingDraftsCanBeSavedButOnlyOneCanFinalise() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		ExamBuilderDraft first = new ExamBuilderDraft(fixture.subject());
		ExamBuilderDraft second = new ExamBuilderDraft(fixture.subject());
		var section = ExamBuilderDraft.Section.PAPER_ONE_WRITTEN;
		assertNotEquals(first.getExaminationId(), second.getExaminationId());
		assertTrue(first.addWholeQuestion(section, fixture.partB(), fixture.corpus()));

		// Select the unrelated Question first to detect
		// partial reservations if a later conflict occurs.
		assertTrue(second.addWholeQuestion(section, fixture.standalone(), fixture.corpus()));
		assertTrue(second.addWholeQuestion(section, fixture.partA(), fixture.corpus()));
		store.saveDraft(first, settings(2026), true);
		store.saveDraft(second, settings(2026), true);
		assertTrue(store.lockedQuestionIds(fixture.subject(), 2026).isEmpty());
		store.finalise(first, settings(2026), true);
		assertTrue(first.isFinalised());
		Set<Long> multipartIds = Set.of(fixture.partA().getId(), fixture.partB().getId());
		assertEquals(multipartIds, store.lockedQuestionIds(fixture.subject(), 2026));
		assertEquals(3, countReservations(fixture.database(), false));

		// Simulate reopening the application.
		SqliteMockExamStore reopened = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		var persistedFirst = reopened.find(first.getExaminationId(), fixture.subject()).orElseThrow();
		assertTrue(persistedFirst.draft().isFinalised());
		assertEquals(first.getExaminationId(), persistedFirst.draft().getExaminationId());
		assertEquals(settings(2026), persistedFirst.settings());
		assertEquals(CLOCK_2026.instant(), persistedFirst.finalisedAt());
		assertFalse(reopened.find(second.getExaminationId(), fixture.subject()).orElseThrow().draft().isFinalised());
		IllegalStateException conflict = assertThrows(IllegalStateException.class,
				() -> reopened.finalise(second, settings(2026), true));
		assertTrue(conflict.getMessage().contains("already reserved"));
		assertFalse(second.isFinalised());
		assertEquals(3, countReservations(fixture.database(), false));
		assertFalse(reopened.lockedQuestionIds(fixture.subject(), 2026).contains(fixture.standalone().getId()));

		// Bypass Java prevalidation to verify that SQLite
		// independently rejects conflicting finalisation.
		try (Connection connection = fixture.database().openConnection();
				PreparedStatement statement = connection.prepareStatement("""
						UPDATE mock_examinations
						SET finalised_at = ?
						WHERE exam_id = ?
						""")) {
			statement.setString(1, CLOCK_2026.instant().toString());
			statement.setString(2, second.getExaminationId().toString());
			assertThrows(SQLException.class, statement::executeUpdate);
		}
		assertEquals(3, countReservations(fixture.database(), false));
		assertFalse(reopened.find(second.getExaminationId(), fixture.subject()).orElseThrow().draft().isFinalised());
		assertTrue(second.remove(section, fixture.partB().getId()));
		reopened.finalise(second, settings(2026), true);
		assertTrue(second.isFinalised());
		assertEquals(Set.of(fixture.partA().getId(), fixture.partB().getId(), fixture.standalone().getId()),
				reopened.lockedQuestionIds(fixture.subject(), 2026));
		assertEquals(4, countReservations(fixture.database(), false));
		fixture.database().verifySchema();
		fixture.database().verifyIntegrity();
	}

	@Test
	void paperTwoExclusionRejectsExistingPaperTwoSelections() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		assertTrue(
				draft.addWholeQuestion(ExamBuilderDraft.Section.PAPER_TWO_WRITTEN, fixture.partA(), fixture.corpus()));
		assertThrows(IllegalArgumentException.class, () -> store.saveDraft(draft, settings(2026), false));
		assertThrows(IllegalArgumentException.class, () -> store.finalise(draft, settings(2026), false));
		assertTrue(store.find(draft.getExaminationId(), fixture.subject()).isEmpty());
		assertEquals(0, countReservations(fixture.database(), false));
	}

	@Test
	void reportsAllReservationConflictsWithSourceBookletAndGeneratedNumber() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		SqliteExamWriter examWriter = new SqliteExamWriter(fixture.database());
		ExamBooklet otherBooklet = new SqliteExamImporter(fixture.database(), examWriter).importExam(fixture.subject(),
				"QCAA", 2025, "External Assessment", "Paper 2", "questions-two.pdf");
		SqliteAnswerWriter answers = new SqliteAnswerWriter(fixture.database(), examWriter);
		AnswerFile otherAnswerFile = answers.findOrCreateAnswerFile(otherBooklet, "Paper 2 marking guide",
				"answers-two.pdf");

		// Deliberately duplicate the original Question code,
		// but use a different booklet and persistent identity.
		Question otherQuestion = createWrittenQuestion(fixture.database(), otherBooklet, fixture.subtopic(), null,
				otherAnswerFile, fixture.standalone().getQuestionCode(), 4);
		List<Question> corpus = new ArrayList<>(fixture.corpus());
		corpus.add(otherQuestion);
		var paperOne = ExamBuilderDraft.Section.PAPER_ONE_WRITTEN;
		var paperTwo = ExamBuilderDraft.Section.PAPER_TWO_WRITTEN;
		ExamBuilderDraft first = new ExamBuilderDraft(fixture.subject());
		ExamBuilderDraft second = new ExamBuilderDraft(fixture.subject());
		ExamBuilderDraft candidate = new ExamBuilderDraft(fixture.subject());
		assertTrue(first.addWholeQuestion(paperOne, fixture.standalone(), corpus));
		assertTrue(second.addWholeQuestion(paperTwo, otherQuestion, corpus));

		// Add an unreserved multipart Question first so the
		// original source code differs from generated numbering.
		assertTrue(candidate.addWholeQuestion(paperOne, fixture.partA(), corpus));
		assertTrue(candidate.addWholeQuestion(paperOne, fixture.standalone(), corpus));
		assertTrue(candidate.addWholeQuestion(paperTwo, otherQuestion, corpus));
		store.saveDraft(candidate, settings(2026), true);
		store.finalise(first, settings(2026), true);
		store.finalise(second, settings(2026), true);
		IllegalStateException conflict = assertThrows(IllegalStateException.class,
				() -> store.finalise(candidate, settings(2026), true));
		String message = conflict.getMessage();
		assertTrue(message.contains("2 selected Question records are already reserved for 2026"));
		assertTrue(message.contains("Paper 1 — Short response — generated Q2"));
		assertTrue(message.contains("Paper 2 — Short response — generated Q1"));
		assertTrue(message.contains("Source: QCAA 2025 — External Assessment"));
		assertTrue(message.contains("Booklet: Paper 1"));
		assertTrue(message.contains("Booklet: Paper 2"));
		assertTrue(message.contains("Original Question: Q22"));
		assertTrue(message.contains(first.getExaminationId().toString()));
		assertTrue(message.contains(second.getExaminationId().toString()));
		assertFalse(message.contains("Original Question: Q21a"));
		assertFalse(message.contains("Original Question: Q21b"));
		assertFalse(candidate.isFinalised());
		assertEquals(2, countReservations(fixture.database(), false));

		// Removing one conflict must leave only the other conflict
		// in the result of the next finalisation attempt.
		assertTrue(candidate.remove(paperOne, fixture.standalone().getId()));
		IllegalStateException remaining = assertThrows(IllegalStateException.class,
				() -> store.finalise(candidate, settings(2026), true));
		assertTrue(remaining.getMessage().contains("1 selected Question records are already reserved for 2026"));
		assertTrue(remaining.getMessage().contains("Booklet: Paper 2"));
		assertFalse(remaining.getMessage().contains("Booklet: Paper 1"));
		assertFalse(remaining.getMessage().contains(first.getExaminationId().toString()));
		assertTrue(remaining.getMessage().contains(second.getExaminationId().toString()));
		assertEquals(2, countReservations(fixture.database(), false));

		// Remove the remaining conflict and successfully finalise
		// the original, unreserved multipart Question.
		assertTrue(candidate.remove(paperTwo, otherQuestion.getId()));
		store.finalise(candidate, settings(2026), true);
		assertTrue(candidate.isFinalised());
		assertEquals(2, candidate.getTotalSelectedCount());
		assertEquals(5, countReservations(fixture.database(), false));
		assertEquals(Set.of(fixture.partA().getId(), fixture.partB().getId(), fixture.standalone().getId(),
				otherQuestion.getId()), store.lockedQuestionIds(fixture.subject(), 2026));
		fixture.database().verifyIntegrity();
	}

	@Test
	void reservationsAreIsolatedBySubject() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		Subject physics = new SqliteCurriculumWriter(fixture.database()).insertSubject("Physics");
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		assertTrue(
				draft.addWholeQuestion(ExamBuilderDraft.Section.PAPER_ONE_WRITTEN, fixture.partA(), fixture.corpus()));
		store.finalise(draft, settings(2026), true);
		assertTrue(store.lockedQuestionIds(physics, 2026).isEmpty());
		assertEquals(0, store.resetCurrentYear(physics));
		assertEquals(Set.of(fixture.partA().getId(), fixture.partB().getId()),
				store.lockedQuestionIds(fixture.subject(), 2026));
		assertThrows(IllegalStateException.class, () -> store.find(draft.getExaminationId(), physics));
	}

	@Test
	void resetAndYearRolloverPreserveHistoricalReservations() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store2026 = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		SqliteMockExamStore store2027 = new SqliteMockExamStore(fixture.database(), CLOCK_2027);
		var section = ExamBuilderDraft.Section.PAPER_ONE_WRITTEN;
		ExamBuilderDraft first = new ExamBuilderDraft(fixture.subject());
		assertTrue(first.addWholeQuestion(section, fixture.partA(), fixture.corpus()));
		store2026.finalise(first, settings(2026), true);
		Set<Long> multipartIds = Set.of(fixture.partA().getId(), fixture.partB().getId());
		assertEquals(multipartIds, store2026.lockedQuestionIds(fixture.subject(), 2026));
		assertTrue(store2027.lockedQuestionIds(fixture.subject(), 2027).isEmpty());
		ExamBuilderDraft second = new ExamBuilderDraft(fixture.subject());
		assertTrue(second.addWholeQuestion(section, fixture.partB(), fixture.corpus()));
		store2027.finalise(second, settings(2027), true);
		assertEquals(multipartIds, store2027.lockedQuestionIds(fixture.subject(), 2027));
		assertEquals(6, countReservations(fixture.database(), false));

		// Release only the current Subject and calendar year.
		assertEquals(3, store2027.resetCurrentYear(fixture.subject()));
		assertTrue(store2027.lockedQuestionIds(fixture.subject(), 2027).isEmpty());
		assertEquals(multipartIds, store2027.lockedQuestionIds(fixture.subject(), 2026));
		assertEquals(6, countReservations(fixture.database(), false));
		assertEquals(3, countReservations(fixture.database(), true));

		// Repeating finalisation must not reactivate released usage.
		store2027.finalise(second, settings(2027), true);
		assertTrue(store2027.lockedQuestionIds(fixture.subject(), 2027).isEmpty());
		assertEquals(0, store2027.resetCurrentYear(fixture.subject()));
		ExamBuilderDraft third = new ExamBuilderDraft(fixture.subject());
		assertTrue(third.addWholeQuestion(section, fixture.partA(), fixture.corpus()));
		store2027.finalise(third, settings(2027), true);
		assertEquals(multipartIds, store2027.lockedQuestionIds(fixture.subject(), 2027));
		assertEquals(9, countReservations(fixture.database(), false));
		assertEquals(3, countReservations(fixture.database(), true));
		assertTrue(store2027.find(second.getExaminationId(), fixture.subject()).orElseThrow().draft().isFinalised());
		fixture.database().verifyIntegrity();
	}

	@Test
	void resetAssessmentYearReleasesOnlyConfirmedCohort() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		var section = ExamBuilderDraft.Section.PAPER_ONE_WRITTEN;
		Set<Long> multipartIds = Set.of(fixture.partA().getId(), fixture.partB().getId());
		ExamBuilderDraft current = new ExamBuilderDraft(fixture.subject());
		assertTrue(current.addWholeQuestion(section, fixture.partA(), fixture.corpus()));
		store.finalise(current, settings(2026), true);
		ExamBuilderDraft future = new ExamBuilderDraft(fixture.subject());
		assertTrue(future.addWholeQuestion(section, fixture.partA(), fixture.corpus()));
		store.finalise(future, settings(2027), true);

		// Both assessment cohorts have reservations, although
		// the configured calendar remains in 2026.
		assertEquals(2026, store.currentYear());
		assertEquals(multipartIds, store.lockedQuestionIds(fixture.subject(), 2026));
		assertEquals(multipartIds, store.lockedQuestionIds(fixture.subject(), 2027));
		assertEquals(6, countReservations(fixture.database(), false));

		// Invalid years and unrelated Subjects must not release reservations.
		assertThrows(IllegalArgumentException.class, () -> store.resetAssessmentYear(fixture.subject(), 0));
		assertThrows(IllegalArgumentException.class, () -> store.resetAssessmentYear(fixture.subject(), -1));
		Subject physics = new SqliteCurriculumWriter(fixture.database()).insertSubject("Physics");
		assertEquals(0, store.resetAssessmentYear(physics, 2027));
		assertEquals(multipartIds, store.lockedQuestionIds(fixture.subject(), 2027));
		assertEquals(0, countReservations(fixture.database(), true));

		// Release the future assessment cohort without releasing
		// reservations for the current calendar year.
		assertEquals(3, store.resetAssessmentYear(fixture.subject(), 2027));
		assertTrue(store.lockedQuestionIds(fixture.subject(), 2027).isEmpty());
		assertEquals(multipartIds, store.lockedQuestionIds(fixture.subject(), 2026));
		assertEquals(6, countReservations(fixture.database(), false));
		assertEquals(3, countReservations(fixture.database(), true));
		assertEquals(0, store.resetAssessmentYear(fixture.subject(), 2027));

		// The original finalised examination and its history remain intact.
		var historical = store.find(future.getExaminationId(), fixture.subject()).orElseThrow();
		assertTrue(historical.draft().isFinalised());
		assertEquals(2027, historical.settings().year());

		// Repeating finalisation must not reactivate released reservations.
		store.finalise(future, settings(2027), true);
		assertTrue(store.lockedQuestionIds(fixture.subject(), 2027).isEmpty());

		// The same Questions can now be used in a new 2027 examination.
		ExamBuilderDraft replacement = new ExamBuilderDraft(fixture.subject());
		assertTrue(replacement.addWholeQuestion(section, fixture.partB(), fixture.corpus()));
		store.finalise(replacement, settings(2027), true);
		assertTrue(replacement.isFinalised());
		assertEquals(multipartIds, store.lockedQuestionIds(fixture.subject(), 2027));
		assertEquals(multipartIds, store.lockedQuestionIds(fixture.subject(), 2026));
		assertEquals(9, countReservations(fixture.database(), false));
		assertEquals(3, countReservations(fixture.database(), true));

		// Explicit assessment-year reset also supports an earlier cohort.
		SqliteMockExamStore nextYearStore = new SqliteMockExamStore(fixture.database(), CLOCK_2027);
		assertEquals(3, nextYearStore.resetAssessmentYear(fixture.subject(), 2026));
		assertTrue(nextYearStore.lockedQuestionIds(fixture.subject(), 2026).isEmpty());
		assertEquals(multipartIds, nextYearStore.lockedQuestionIds(fixture.subject(), 2027));
		fixture.database().verifyIntegrity();
	}

	@Test
	void resetRejectsConfirmationForAnEarlierCalendarYear() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2027);
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		assertTrue(
				draft.addWholeQuestion(ExamBuilderDraft.Section.PAPER_ONE_WRITTEN, fixture.partA(), fixture.corpus()));
		store.finalise(draft, settings(2027), true);
		assertEquals(2027, store.currentYear());
		IllegalStateException failure = assertThrows(IllegalStateException.class,
				() -> store.resetCurrentYear(fixture.subject(), 2026));
		assertTrue(failure.getMessage().contains("calendar year has changed"));
		assertEquals(Set.of(fixture.partA().getId(), fixture.partB().getId()),
				store.lockedQuestionIds(fixture.subject(), 2027));
		assertEquals(0, countReservations(fixture.database(), true));
		assertEquals(3, store.resetCurrentYear(fixture.subject(), 2027));
		assertTrue(store.lockedQuestionIds(fixture.subject(), 2027).isEmpty());
		assertEquals(3, countReservations(fixture.database(), true));
	}

	@Test
	void revisionExportsFailClosedWhenReservationLedgerUnavailable() throws Exception {
		Fixture fixture = createFixture();
		RevisionExportService htmlService = createRevisionTestExportService(fixture, CLOCK_2026);
		ScormExportService scormService = createRevisionTestScormService(htmlService);

		// Simulate an unavailable ledger in the disposable test database.
		try (Connection connection = fixture.database().openConnection();
				Statement statement = connection.createStatement()) {
			statement.execute("""
					ALTER TABLE mock_exam_reservations
					RENAME TO test_unavailable_mock_exam_reservations
					""");
		}
		Path htmlDestination = tempDirectory.resolve("unavailable-ledger-html");
		Path scormDestination = tempDirectory.resolve("unavailable-ledger-scorm.zip");
		assertThrows(IllegalStateException.class,
				() -> htmlService.export(new RevisionExportRequest(fixture.subject(), htmlDestination)));
		assertThrows(IllegalStateException.class,
				() -> scormService.export(new ScormExportRequest(fixture.subject(), scormDestination)));
		assertFalse(Files.exists(htmlDestination));
		assertFalse(Files.exists(scormDestination));
	}

	@Test
	void revisionOutputsWithholdFinalisedMockQuestions() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		SqliteQuestionRepository questions = new SqliteQuestionRepository(fixture.database());
		SqliteAnswerWriter answers = new SqliteAnswerWriter(fixture.database(),
				new SqliteExamWriter(fixture.database()));
		SharedQuestionContext context = new SqliteSharedQuestionContextRepository(fixture.database()).save(
				fixture.booklet(), "Shared stimulus", List.of(new SharedQuestionContextRegion(1, 0.1, 0.1, 0.8, 0.2)));
		Question firstMcq = questions.save(fixture.booklet(), "23", "", 1,
				List.of(new QuestionRegion(fixture.booklet(), 1, 0.1, 0.3, 0.8, 0.2)), fixture.subtopic(), false, null,
				context, QuestionResponseType.MULTIPLE_CHOICE);
		Question secondMcq = questions.save(fixture.booklet(), "24", "", 1,
				List.of(new QuestionRegion(fixture.booklet(), 1, 0.1, 0.5, 0.8, 0.2)), fixture.subtopic(), false, null,
				context, QuestionResponseType.MULTIPLE_CHOICE);
		answers.insertAnswer(firstMcq, "A", List.of());
		answers.insertAnswer(secondMcq, "B", List.of());
		firstMcq = questions.findById(firstMcq.getId()).orElseThrow();
		secondMcq = questions.findById(secondMcq.getId()).orElseThrow();
		List<Question> completeCorpus = questions.findAll();
		RevisionCorpusBuilder builder = createRevisionTestCorpusBuilder(fixture, CLOCK_2026);
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		assertTrue(draft.addWholeQuestion(ExamBuilderDraft.Section.PAPER_ONE_WRITTEN, fixture.partA(), completeCorpus));
		assertTrue(draft.addWholeQuestion(ExamBuilderDraft.Section.MULTIPLE_CHOICE, firstMcq, completeCorpus));

		// Draft selections do not affect revision eligibility.
		store.saveDraft(draft, settings(2026), true);
		RevisionCorpusStatistics beforeFinalisation = builder.build(fixture.subject()).getStatistics();
		assertEquals(5, beforeFinalisation.getUniqueApplicableQuestions());
		assertEquals(0, beforeFinalisation.getMockReservationWithheldQuestions());
		store.finalise(draft, settings(2026), true);
		RevisionCorpusStatistics afterFinalisation = builder.build(fixture.subject()).getStatistics();

		// Both multipart constituents and both Questions sharing the
		// protected stimulus must be withheld.
		assertEquals(4, afterFinalisation.getMockReservationWithheldQuestions());
		assertEquals(1, afterFinalisation.getUniqueApplicableQuestions());
		assertEquals(1, afterFinalisation.getApplicablePlacements());
		assertEquals(1, afterFinalisation.getRenderableQuestions());
		assertEquals(1, afterFinalisation.getQuestionsWithAnswers());
		RevisionExportService htmlService = createRevisionTestExportService(fixture, CLOCK_2026);
		Path htmlDestination = tempDirectory.resolve("protected-html");
		RevisionExportResult htmlResult = htmlService
				.export(new RevisionExportRequest(fixture.subject(), htmlDestination));
		assertEquals(4, htmlResult.getStatistics().getMockReservationWithheldQuestions());
		Set<Long> withheldIds = Set.of(fixture.partA().getId(), fixture.partB().getId(), firstMcq.getId(),
				secondMcq.getId());
		for (long questionId : withheldIds) {
			assertFalse(Files.exists(htmlDestination.resolve("assets/questions/question-" + questionId + ".png")));
			assertFalse(
					Files.exists(htmlDestination.resolve("assets/answers/question-" + questionId + "-answer-01.png")));
		}
		assertFalse(Files.exists(htmlDestination.resolve("assets/contexts/context-" + context.getId() + ".png")));
		assertTrue(Files
				.exists(htmlDestination.resolve("assets/questions/question-" + fixture.standalone().getId() + ".png")));
		ScormExportService scormService = createRevisionTestScormService(htmlService);
		Path scormDestination = tempDirectory.resolve("protected-scorm.zip");
		ScormExportResult scormResult = scormService
				.export(new ScormExportRequest(fixture.subject(), scormDestination));
		assertEquals(4, scormResult.getStatistics().getMockReservationWithheldQuestions());
		try (ZipFile zip = new ZipFile(scormDestination.toFile())) {
			for (long questionId : withheldIds) {
				assertNull(zip.getEntry("assets/questions/question-" + questionId + ".png"));
				assertNull(zip.getEntry("assets/answers/question-" + questionId + "-answer-01.png"));
			}
			assertNull(zip.getEntry("assets/contexts/context-" + context.getId() + ".png"));
			assertNotNull(zip.getEntry("assets/questions/question-" + fixture.standalone().getId() + ".png"));
		}

		// A new cohort year does not inherit previous-year exclusions.
		RevisionCorpusBuilder nextYearBuilder = createRevisionTestCorpusBuilder(fixture, CLOCK_2027);
		RevisionCorpusStatistics nextYear = nextYearBuilder.build(fixture.subject()).getStatistics();
		assertEquals(5, nextYear.getUniqueApplicableQuestions());
		assertEquals(0, nextYear.getMockReservationWithheldQuestions());

		// Releasing current-year reservations restores ordinary eligibility.
		store.resetCurrentYear(fixture.subject());
		RevisionCorpusStatistics afterReset = builder.build(fixture.subject()).getStatistics();
		assertEquals(5, afterReset.getUniqueApplicableQuestions());
		assertEquals(0, afterReset.getMockReservationWithheldQuestions());

		// Revision generation must not modify Question or Answer data.
		assertEquals(5, questions.findAll().size());
		assertTrue(questions.findAll().stream().allMatch(Question::hasAnswer));
		SqliteQuestionOutputApplicabilityRepository applicability = new SqliteQuestionOutputApplicabilityRepository(
				fixture.database());
		assertTrue(applicability.findExcludedCurrentNodeIds(fixture.partA()).isEmpty());
	}

	@Test
	void revisionPdfRejectsNewMockReservationsBeforePublication() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		writeRevisionTestPdf(tempDirectory.resolve("questions.pdf"));
		writeRevisionTestPdf(tempDirectory.resolve("answers.pdf"));
		RevisionPdfExportService service = new RevisionPdfExportService(
				createRevisionTestCorpusBuilder(fixture, CLOCK_2026), new PrintableRevisionWriter(
						new PdfStore(tempDirectory), new QuestionExtractor(QuestionExtractor.PRINTABLE_RENDER_DPI)));
		Path destination = tempDirectory.resolve("stale-reservations.pdf");
		RevisionPdfExportRequest request = new RevisionPdfExportRequest(fixture.subject(), destination,
				RevisionGroupingMode.SUBTOPIC, Set.of(fixture.subtopic().getId()));
		assertThrows(IllegalStateException.class, () -> service.export(request, (message, _, _) -> {
			if (message.equals("Publishing revision PDF...")) {
				finaliseRevisionTestDraft(fixture, store);
			}
		}));
		assertFalse(Files.exists(destination));
		try (var paths = Files.list(tempDirectory)) {
			assertFalse(paths.anyMatch(path -> path.getFileName().toString().endsWith(".staging.pdf")));
		}
	}

	@Test
	void revisionPdfWithholdsReservedMockParts() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		finaliseRevisionTestDraft(fixture, store);
		writeRevisionTestPdf(tempDirectory.resolve("questions.pdf"));
		writeRevisionTestPdf(tempDirectory.resolve("answers.pdf"));
		RevisionPdfExportService service = new RevisionPdfExportService(
				createRevisionTestCorpusBuilder(fixture, CLOCK_2026), new PrintableRevisionWriter(
						new PdfStore(tempDirectory), new QuestionExtractor(QuestionExtractor.PRINTABLE_RENDER_DPI)));
		Path destination = tempDirectory.resolve("protected-revision.pdf");
		RevisionPdfExportResult result = service.export(new RevisionPdfExportRequest(fixture.subject(), destination,
				RevisionGroupingMode.SUBTOPIC, Set.of(fixture.subtopic().getId())));
		assertEquals(2, result.statistics().getMockReservationWithheldQuestions());
		assertEquals(1, result.statistics().getRenderableQuestions());
		try (PDDocument document = Loader.loadPDF(destination.toFile())) {
			String text = new PDFTextStripper().getText(document);
			assertTrue(text.contains("Question 1 (4 marks)"));
			assertTrue(text.contains("Question 22"));
			assertFalse(text.contains("21a"));
			assertFalse(text.contains("21b"));
			assertFalse(text.contains("Question 2 ("));
		}
	}

	@Test
	void revisionPublicationRejectsNewReservations() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		RevisionExportService htmlService = createRevisionTestExportService(fixture, CLOCK_2026);
		Path htmlDestination = tempDirectory.resolve("stale-reservation-html");
		assertThrows(IllegalStateException.class, () -> htmlService
				.export(new RevisionExportRequest(fixture.subject(), htmlDestination), (message, _, _) -> {
					if (message.equals("Publishing export...")) {
						finaliseRevisionTestDraft(fixture, store);
					}
				}));
		assertFalse(Files.exists(htmlDestination));
		store.resetCurrentYear(fixture.subject());
		ScormExportService scormService = createRevisionTestScormService(htmlService);
		Path scormDestination = tempDirectory.resolve("stale-reservation-scorm.zip");
		assertThrows(IllegalStateException.class, () -> scormService
				.export(new ScormExportRequest(fixture.subject(), scormDestination), (message, _, _) -> {
					if (message.equals("Creating SCORM ZIP...")) {
						finaliseRevisionTestDraft(fixture, store);
					}
				}));
		assertFalse(Files.exists(scormDestination));

		// Both failed exports must remove their temporary output.
		try (var paths = Files.list(tempDirectory)) {
			assertFalse(paths.anyMatch(path -> {
				String name = path.getFileName().toString();
				return name.contains(".staging-") || name.startsWith(".scorm-work-") || name.endsWith(".staging.zip");
			}));
		}
	}

	@Test
	void revisionReservationStatisticsCountMultiplePlacementsOnce() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		assertTrue(
				draft.addWholeQuestion(ExamBuilderDraft.Section.PAPER_ONE_WRITTEN, fixture.partA(), fixture.corpus()));
		store.finalise(draft, settings(2026), true);
		SqliteCurriculumWriter writer = new SqliteCurriculumWriter(fixture.database());
		Unit secondUnit = writer.insertUnit(fixture.subtopic().getSyllabusVersion(), "4", "Unit 4", 2);
		Topic secondTopic = writer.insertTopic(secondUnit, "4.1", "Topic 4.1", 1);
		Subtopic secondSubtopic = writer.insertSubtopic(secondTopic, "4.1.1", "Subtopic 4.1.1", 1);
		Subtopic siblingSubtopic = writer.insertSubtopic(fixture.subtopic().getParent(), "3.1.2", "Sibling subtopic",
				2);
		SqliteCurriculumRepository curriculum = new SqliteCurriculumRepository(fixture.database());

		// Supply overlapping current applicability while retaining real
		// SQLite reservation and operational authority checks.
		QuestionRetrievalService retrieval = new QuestionRetrievalService(
				_ -> List.of(new QuestionApplicabilityMatch(fixture.partA(), fixture.subtopic()),
						new QuestionApplicabilityMatch(fixture.partA(), secondSubtopic),
						new QuestionApplicabilityMatch(fixture.partA(), siblingSubtopic),
						new QuestionApplicabilityMatch(fixture.partB(), fixture.subtopic()),
						new QuestionApplicabilityMatch(fixture.standalone(), fixture.subtopic())),
				new CurriculumSearchNodeExpansionService(curriculum));
		RevisionCorpusBuilder builder = new RevisionCorpusBuilder(curriculum, retrieval,
				new SqliteQuestionOutputApplicabilityRepository(fixture.database(), CLOCK_2026));
		RevisionCorpus corpus = builder.build(fixture.subject());
		assertEquals(2, corpus.getStatistics().getMockReservationWithheldQuestions());
		assertEquals(1, corpus.getStatistics().getApplicablePlacements());
		RevisionCorpusScope scope = new RevisionCorpusScope();
		RevisionCorpus selectedUnit = scope.selectUnits(corpus, Set.of(secondUnit.getId()));
		assertEquals(1, selectedUnit.getStatistics().getMockReservationWithheldQuestions());
		assertEquals(0, selectedUnit.getStatistics().getApplicablePlacements());
		builder.requireUnchangedMockReservations(fixture.subject(), selectedUnit.getStatistics());

		// A sibling within the original Unit must not inherit that Unit's
		// entire withheld-question count.
		RevisionCorpus selectedSibling = scope.selectCurriculumNodes(corpus, Set.of(siblingSubtopic.getId()));
		assertEquals(1, selectedSibling.getStatistics().getMockReservationWithheldQuestions());
		assertEquals(0, selectedSibling.getStatistics().getApplicablePlacements());
		builder.requireUnchangedMockReservations(fixture.subject(), selectedSibling.getStatistics());
		RevisionCorpus selectedOriginal = scope.selectCurriculumNodes(corpus, Set.of(fixture.subtopic().getId()));
		assertEquals(2, selectedOriginal.getStatistics().getMockReservationWithheldQuestions());
		assertEquals(1, selectedOriginal.getStatistics().getApplicablePlacements());
	}

	@Test
	void scopedRevisionOutputsWithholdReservedParts() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		finaliseRevisionTestDraft(fixture, store);
		RevisionExportService htmlService = createRevisionTestExportService(fixture, CLOCK_2026);
		ScormExportService scormService = createRevisionTestScormService(htmlService);
		Set<Long> selectedNodeIds = Set.of(fixture.subtopic().getId());
		Path htmlDestination = tempDirectory.resolve("scoped-protected-html");
		RevisionExportResult htmlResult = htmlService
				.export(new RevisionExportRequest(fixture.subject(), htmlDestination, null, selectedNodeIds));
		assertEquals(2, htmlResult.getStatistics().getMockReservationWithheldQuestions());
		assertEquals(1, htmlResult.getStatistics().getRenderableQuestions());
		for (Question question : List.of(fixture.partA(), fixture.partB())) {
			assertFalse(
					Files.exists(htmlDestination.resolve("assets/questions/question-" + question.getId() + ".png")));
			assertFalse(Files
					.exists(htmlDestination.resolve("assets/answers/question-" + question.getId() + "-answer-01.png")));
		}
		assertTrue(Files.isRegularFile(
				htmlDestination.resolve("assets/questions/question-" + fixture.standalone().getId() + ".png")));
		Path scormDestination = tempDirectory.resolve("scoped-protected-scorm.zip");
		ScormExportResult scormResult = scormService
				.export(new ScormExportRequest(fixture.subject(), scormDestination, null, selectedNodeIds));
		assertEquals(2, scormResult.getStatistics().getMockReservationWithheldQuestions());
		assertEquals(1, scormResult.getStatistics().getRenderableQuestions());
		try (ZipFile zip = new ZipFile(scormDestination.toFile())) {
			for (Question question : List.of(fixture.partA(), fixture.partB())) {
				assertNull(zip.getEntry("assets/questions/question-" + question.getId() + ".png"));
				assertNull(zip.getEntry("assets/answers/question-" + question.getId() + "-answer-01.png"));
			}
			assertNotNull(zip.getEntry("assets/questions/question-" + fixture.standalone().getId() + ".png"));
		}
	}

	@Test
	void staleExternalDraftReopensAsAuthoritativeFinalisedExam() throws Exception {
		Fixture fixture = createFixture();
		SqliteMockExamStore store = new SqliteMockExamStore(fixture.database(), CLOCK_2026);
		SqlitePortableIdentityRepository identities = new SqlitePortableIdentityRepository(fixture.database());
		SqliteQuestionRepository questions = new SqliteQuestionRepository(fixture.database());
		ExamBuilderDraftFile files = new ExamBuilderDraftFile(identities, questions, store);
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		var section = ExamBuilderDraft.Section.PAPER_ONE_WRITTEN;
		assertTrue(draft.addWholeQuestion(section, fixture.partA(), fixture.corpus()));
		Path staleFile = tempDirectory.resolve("before-finalisation.exam.json");
		files.save(staleFile, draft, settings(2025));
		var editable = files.load(staleFile, fixture.subject());
		assertEquals(draft.getExaminationId(), editable.draft().getExaminationId());
		assertFalse(editable.draft().isFinalised());
		store.finalise(draft, settings(2026), true);
		var loaded = files.load(staleFile, fixture.subject());
		assertTrue(loaded.draft().isFinalised());
		assertEquals(draft.getExaminationId(), loaded.draft().getExaminationId());
		assertEquals(2026, loaded.settings().year());
		assertEquals(List.of(fixture.partA().getId(), fixture.partB().getId()), selectedIds(loaded.draft(), section));
		Path committedFile = tempDirectory.resolve("finalised.exam.json");
		files.save(committedFile, draft, settings(2026));
		ExamBuilderDraftFile draftOnlyFiles = new ExamBuilderDraftFile(identities, questions);

		// The JSON marker alone is not authoritative.
		assertThrows(IOException.class, () -> draftOnlyFiles.load(committedFile, fixture.subject()));
		assertTrue(files.load(committedFile, fixture.subject()).draft().isFinalised());
	}

	@Test
	void version50UpgradePreservesCorpusAndPortableIdentities() throws Exception {
		Fixture fixture = createFixture();
		SqliteDatabase database = fixture.database();
		var identities = new SqlitePortableIdentityRepository(database);
		var subjectIdentity = identities.requireByLocalId(EntityType.SUBJECT, fixture.subject().getId());
		var sourceIdentity = identities.requireByLocalId(EntityType.SOURCE_QUESTION, fixture.source().getId());
		var firstIdentity = identities.requireByLocalId(EntityType.QUESTION, fixture.partA().getId());
		var secondIdentity = identities.requireByLocalId(EntityType.QUESTION, fixture.partB().getId());
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			HistoricalSchemaFixture.removeVersion51Objects(statement);
			assertEquals(1, statement.executeUpdate("""
					UPDATE schema_version
					SET version = 50
					WHERE version = %d
					""".formatted(SqliteDatabase.latestSchemaVersion())));
		}
		database.verifySchema();
		database.verifyMigrationCompatibility();

		// Compatibility checking must not modify the live database.
		assertEquals(50, database.schemaVersion());
		database.initialiseSchema();
		assertEquals(SqliteDatabase.latestSchemaVersion(), database.schemaVersion());
		assertEquals(subjectIdentity, identities.requireByLocalId(EntityType.SUBJECT, fixture.subject().getId()));
		assertEquals(sourceIdentity, identities.requireByLocalId(EntityType.SOURCE_QUESTION, fixture.source().getId()));
		assertEquals(firstIdentity, identities.requireByLocalId(EntityType.QUESTION, fixture.partA().getId()));
		assertEquals(secondIdentity, identities.requireByLocalId(EntityType.QUESTION, fixture.partB().getId()));
		var questions = new SqliteQuestionRepository(database);
		Question restoredA = questions.findById(fixture.partA().getId()).orElseThrow();
		Question restoredB = questions.findById(fixture.partB().getId()).orElseThrow();
		assertEquals(fixture.source().getId(), restoredA.getSourceQuestion().getId());
		assertEquals(fixture.source().getId(), restoredB.getSourceQuestion().getId());
		assertEquals(2, restoredA.getMarks());
		assertEquals(3, restoredB.getMarks());
		assertTrue(restoredA.hasAnswer());
		assertTrue(restoredB.hasAnswer());
		assertTrue(new SqliteMockExamStore(database, CLOCK_2026).lockedQuestionIds(fixture.subject(), 2026).isEmpty());
		database.verifySchema();
		database.verifyIntegrity();
	}

	private int countReservations(SqliteDatabase database, boolean releasedOnly) throws SQLException {
		String sql = releasedOnly ? """
				SELECT COUNT(*)
				FROM mock_exam_reservations
				WHERE released_at IS NOT NULL
				""" : "SELECT COUNT(*) FROM mock_exam_reservations";
		try (Connection connection = database.openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery(sql)) {
			assertTrue(rows.next());
			return rows.getInt(1);
		}
	}

	private Fixture createFixture() throws Exception {
		SqliteDatabase database = new SqliteDatabase(tempDirectory.resolve("mock-exams.db"));
		database.initialiseSchema();
		SqliteCurriculumWriter curriculum = new SqliteCurriculumWriter(database);
		Subject subject = curriculum.insertSubject("Chemistry");
		SyllabusVersion syllabus = curriculum.insertSyllabusVersion(subject, "2025", true);
		Unit unit = curriculum.insertUnit(syllabus, "3", "Unit 3", 1);
		Topic topic = curriculum.insertTopic(unit, "3.1", "Equilibrium", 1);
		Subtopic subtopic = curriculum.insertSubtopic(topic, "3.1.1", "Equilibrium", 1);
		SqliteExamWriter examWriter = new SqliteExamWriter(database);
		ExamBooklet booklet = new SqliteExamImporter(database, examWriter).importExam(subject, "QCAA", 2025,
				"External Assessment", "Paper 1", "questions.pdf");
		SqliteSourceQuestionRepository sources = new SqliteSourceQuestionRepository(database);
		SourceQuestion source = sources.save(booklet, "21");
		source = sources.updateSharedContextStatus(source, SharedContextStatus.NONE);
		SqliteAnswerWriter answers = new SqliteAnswerWriter(database, examWriter);
		AnswerFile answerFile = answers.findOrCreateAnswerFile(booklet, "Marking guide", "answers.pdf");
		Question partA = createWrittenQuestion(database, booklet, subtopic, source, answerFile, "21a", 2);
		Question partB = createWrittenQuestion(database, booklet, subtopic, source, answerFile, "21b", 3);
		Question standalone = createWrittenQuestion(database, booklet, subtopic, null, answerFile, "22", 4);
		return new Fixture(database, subject, booklet, subtopic, source, answerFile, partA, partB, standalone);
	}

	private RevisionCorpusBuilder createRevisionTestCorpusBuilder(Fixture fixture, Clock clock) {
		SqliteCurriculumRepository curriculum = new SqliteCurriculumRepository(fixture.database());
		return new RevisionCorpusBuilder(curriculum,
				new QuestionRetrievalService(new SqliteQuestionRepository(fixture.database()),
						new CurriculumSearchNodeExpansionService(curriculum)),
				new SqliteQuestionOutputApplicabilityRepository(fixture.database(), clock));
	}

	private RevisionExportService createRevisionTestExportService(Fixture fixture, Clock clock) throws IOException {
		writeRevisionTestPdf(tempDirectory.resolve("questions.pdf"));
		writeRevisionTestPdf(tempDirectory.resolve("answers.pdf"));
		PdfStore pdfStore = new PdfStore(tempDirectory);
		QuestionExtractor extractor = new QuestionExtractor();
		return new RevisionExportService(createRevisionTestCorpusBuilder(fixture, clock),
				new RevisionPresentationPlanner(), new RevisionQuestionAssetRenderer(pdfStore, extractor),
				new RevisionSharedContextAssetRenderer(pdfStore, extractor),
				new RevisionAnswerAssetRenderer(pdfStore, extractor), new RevisionExportValidator());
	}

	private ScormExportService createRevisionTestScormService(RevisionExportService htmlService) {
		return new ScormExportService(htmlService, new ScormManifestWriter(), new ScormSchemaSupport(),
				new ScormPackageValidator(), new ScormZipWriter());
	}

	private Question createWrittenQuestion(SqliteDatabase database, ExamBooklet booklet, Subtopic subtopic,
			SourceQuestion source, AnswerFile answerFile, String code, int marks) throws SQLException {
		SqliteQuestionRepository questions = new SqliteQuestionRepository(database);
		Question question = questions.save(booklet, code, "", marks,
				List.of(new QuestionRegion(booklet, 1, 0.1, 0.1, 0.8, 0.2)), subtopic, false, source, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		SqliteAnswerWriter answers = new SqliteAnswerWriter(database, new SqliteExamWriter(database));
		answers.insertAnswer(question, null, List.of(new AnswerRegion(answerFile, 1, 0.1, 0.1, 0.8, 0.2)));
		return questions.findById(question.getId()).orElseThrow();
	}

	private void finaliseRevisionTestDraft(Fixture fixture, SqliteMockExamStore store) {
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		assertTrue(
				draft.addWholeQuestion(ExamBuilderDraft.Section.PAPER_ONE_WRITTEN, fixture.partA(), fixture.corpus()));
		try {
			store.finalise(draft, settings(2026), true);
		} catch (SQLException exception) {
			throw new AssertionError(exception);
		}
	}

	private List<Long> selectedIds(ExamBuilderDraft draft, ExamBuilderDraft.Section section) {
		return draft.getQuestions(section).stream().map(Question::getId).toList();
	}

	private PrintableExamSettings settings(int year) {
		return new PrintableExamSettings("Chemistry", year, 5, 60, 5, 75);
	}

	private void writeRevisionTestPdf(Path destination) throws IOException {
		try (PDDocument document = new PDDocument()) {
			document.addPage(new PDPage());
			document.save(destination.toFile());
		}
	}

	private record Fixture(SqliteDatabase database, Subject subject, ExamBooklet booklet, Subtopic subtopic,
			SourceQuestion source, AnswerFile answerFile, Question partA, Question partB, Question standalone) {

		List<Question> corpus() {
			return List.of(partA, partB, standalone);
		}
	}
}
