package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import au.edu.eq.questionbank.service.workpackage.ExchangeRecord;
import au.edu.eq.questionbank.service.workpackage.MasterContributionDecisionLedger;
import au.edu.eq.questionbank.service.workpackage.MasterContributionIntake;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionCaptureService;
import au.edu.eq.questionbank.service.workpackage.ContributionExporter;
import au.edu.eq.questionbank.service.workpackage.ExamWorkJsonlCodec;
import au.edu.eq.questionbank.service.workpackage.LegacyAssignmentCaptureFixture;
import au.edu.eq.questionbank.service.workpackage.MasterContributionReviewPlanner;
import au.edu.eq.questionbank.service.workpackage.WorkAssignmentLedger;
import au.edu.eq.questionbank.service.workpackage.MasterContributionReviewPlanner.RecordAssessment;
import au.edu.eq.questionbank.service.workpackage.MasterContributionReviewPlanner.ReviewPlan;
import au.edu.eq.questionbank.service.workpackage.MasterContributionReviewPlanner.ReviewStatus;

class MasterContributionReviewDialogTest {

	@Test
	void completedQuestionRequiresUniqueRecordsAndExactIssuedAndReviewEvidence(@TempDir Path directory)
			throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory);
		new SqliteQuestionCaptureService(fixture.contributorDatabase()).save(LegacyAssignmentCaptureFixture
				.request(LegacyAssignmentCaptureFixture.question(fixture.contributorDatabase(), "6")));
		Path archive = directory.resolve("completed.examwork");
		new ContributionExporter(fixture.contributorDatabase(), new ManagedDataLayout(fixture.contributor().dataRoot()))
				.export(fixture.assignment(), archive);
		var intake = new MasterContributionIntake(fixture.database());
		var receipt = intake.receive(archive);
		var ledger = new WorkAssignmentLedger(fixture.database());
		var baseline = new ExamWorkJsonlCodec()
				.readRecords(new ByteArrayInputStream(ledger.readBaseline(fixture.assignment()).records()));
		var proposals = intake.proposedChanges(receipt.received().packageId());
		var plan = new MasterContributionReviewPlanner(fixture.database()).plan(receipt.received().packageId());
		var examId = ledger.find(fixture.assignment()).orElseThrow().examPortableId();
		var preview = MasterContributionReviewDialog.buildPreview(baseline, proposals, examId);
		assertEquals("Completed existing Question", preview.items().getFirst().description());
		assertEquals(1, preview.booklets().getFirst().questions());
		assertEquals(1, MasterContributionDecisionLedger.mergeSelections(plan, baseline, proposals).size());

		// An assessment alone must never authorise an existing-Question update.
		assertThrows(IllegalArgumentException.class, () -> MasterContributionDecisionLedger.mergeSelections(plan));
		var duplicateBaseline = new ArrayList<>(baseline);
		duplicateBaseline.add(baseline.getFirst());
		assertThrows(IllegalArgumentException.class,
				() -> MasterContributionReviewDialog.buildPreview(duplicateBaseline, proposals, examId));
		assertThrows(IllegalArgumentException.class,
				() -> MasterContributionDecisionLedger.mergeSelections(plan, duplicateBaseline, proposals));
		var duplicateProposals = List.of(proposals.getFirst(), proposals.getFirst());
		assertThrows(IllegalArgumentException.class,
				() -> MasterContributionReviewDialog.buildPreview(baseline, duplicateProposals, examId));
		assertThrows(IllegalArgumentException.class,
				() -> MasterContributionDecisionLedger.mergeSelections(plan, baseline, duplicateProposals));
		ExchangeRecord completed = proposals.getFirst();
		ObjectNode modified = (ObjectNode) completed.values();
		modified.put("marks", 999);
		var changedMetadata = new ExchangeRecord(1, "QUESTION", completed.recordId(), completed.revisionId(),
				completed.baselineRevisionId(), modified);
		var wrongLineage = new ExchangeRecord(1, "QUESTION", completed.recordId(), completed.revisionId(),
				UUID.randomUUID(), completed.values());
		var noLineage = new ExchangeRecord(1, "QUESTION", completed.recordId(), completed.revisionId(), null,
				completed.values());
		for (ExchangeRecord invalid : List.of(changedMetadata, wrongLineage, noLineage)) {
			assertThrows(IllegalArgumentException.class,
					() -> MasterContributionReviewDialog.buildPreview(baseline, List.of(invalid), examId));
			assertThrows(IllegalArgumentException.class,
					() -> MasterContributionDecisionLedger.mergeSelections(plan, baseline, List.of(invalid)));
		}
		var assessment = plan.assessments().getFirst();
		for (ReviewStatus status : List.of(ReviewStatus.SKIP_IDENTICAL, ReviewStatus.HELD_STALE_MASTER,
				ReviewStatus.HELD_MISSING_MASTER, ReviewStatus.HELD_ID_COLLISION, ReviewStatus.HELD_OUT_OF_SCOPE,
				ReviewStatus.HELD_LINEAGE)) {
			var held = new RecordAssessment(assessment.recordType(), assessment.recordId(),
					assessment.baselineRevisionId(), assessment.proposedRevisionId(), assessment.masterRevisionId(),
					assessment.masterRecordSha256(), status);
			assertThrows(IllegalArgumentException.class,
					() -> MasterContributionDecisionLedger.mergeSelections(plan(List.of(held)), baseline, proposals));
		}
		var stale = new RecordAssessment(assessment.recordType(), assessment.recordId(),
				assessment.baselineRevisionId(), assessment.proposedRevisionId(), UUID.randomUUID(),
				assessment.masterRecordSha256(), ReviewStatus.READY_UPDATE);
		assertThrows(IllegalArgumentException.class,
				() -> MasterContributionDecisionLedger.mergeSelections(plan(List.of(stale)), baseline, proposals));
		assertThrows(IllegalArgumentException.class,
				() -> MasterContributionDecisionLedger.mergeSelections(plan, List.of(), proposals));
		var original = baseline.stream().filter(record -> record.recordId().equals(completed.recordId())).findFirst()
				.orElseThrow();
		assertTrue(original.values().path("question_content_parts").isEmpty());
	}

	@Test
	void completeContributionMustBeEligibleForMerge() {
		RecordAssessment question = assessment("QUESTION", ReviewStatus.READY_NEW);
		RecordAssessment answer = assessment("ANSWER", ReviewStatus.READY_NEW);
		var permitted = MasterContributionDecisionLedger.mergeSelections(plan(List.of(question, answer)));
		assertEquals(2, permitted.size());
		assertTrue(permitted.values().stream()
				.allMatch(choice -> choice == MasterContributionDecisionLedger.Choice.QUEUE_APPLY));

		// One invalid proposal must prevent approval
		// of the entire contribution.
		for (ReviewStatus status : List.of(ReviewStatus.READY_UPDATE, ReviewStatus.SKIP_IDENTICAL,
				ReviewStatus.HELD_STALE_MASTER, ReviewStatus.HELD_MISSING_MASTER, ReviewStatus.HELD_ID_COLLISION,
				ReviewStatus.HELD_OUT_OF_SCOPE, ReviewStatus.HELD_LINEAGE)) {
			RecordAssessment invalid = assessment("QUESTION", status);
			assertThrows(IllegalArgumentException.class,
					() -> MasterContributionDecisionLedger.mergeSelections(plan(List.of(question, invalid))));
		}
		RecordAssessment unsupported = assessment("SYLLABUS_VERSION", ReviewStatus.READY_NEW);
		assertThrows(IllegalArgumentException.class,
				() -> MasterContributionDecisionLedger.mergeSelections(plan(List.of(question, unsupported))));
		assertThrows(IllegalArgumentException.class,
				() -> MasterContributionDecisionLedger.mergeSelections(plan(List.of())));
	}

	@Test
	void previewUsesActualBookletNamesAndQuestionCodes() {
		UUID subjectId = UUID.randomUUID();
		UUID providerId = UUID.randomUUID();
		UUID examId = UUID.randomUUID();
		UUID bookletId = UUID.randomUUID();
		UUID questionId = UUID.randomUUID();
		List<ExchangeRecord> baseline = List.of(record("SUBJECT", subjectId, Map.of("subject_name", "Chemistry")),
				record("EXAM_PROVIDER", providerId, Map.of("provider_name", "QCAA")),
				record("EXAM", examId,
						Map.of("subject_id", subjectId.toString(), "provider_id", providerId.toString(), "exam_year",
								2025, "exam_name", "External Examination")),
				record("EXAM_BOOKLET", bookletId, Map.of("exam_id", examId.toString(), "booklet_name", "Paper 1")));
		List<ExchangeRecord> proposals = List.of(
				record("QUESTION", questionId,
						Map.of("booklet_id", bookletId.toString(), "question_code", "12", "response_type",
								"MULTIPLE_CHOICE")),
				record("ANSWER", UUID.randomUUID(),
						Map.of("question_id", questionId.toString(), "answer_text", "C", "answer_regions",
								List.of(Map.of("region_order", 1)))),
				record("QUESTION_IMAGE", UUID.randomUUID(), Map.of("question_id", questionId.toString())),
				record("SOURCE_QUESTION", UUID.randomUUID(),
						Map.of("booklet_id", bookletId.toString(), "source_question_code", "12")),
				record("SHARED_QUESTION_CONTEXT", UUID.randomUUID(), Map.of("booklet_id", bookletId.toString())));
		var preview = MasterContributionReviewDialog.buildPreview(baseline, proposals, examId);
		assertEquals("Chemistry", preview.subjectName());
		assertEquals("QCAA 2025 External Examination", preview.examName());
		assertEquals(1, preview.booklets().size());
		var summary = preview.booklets().getFirst();
		assertEquals("Paper 1", summary.booklet());
		assertEquals(1L, summary.questions());
		assertEquals(1L, summary.answers());
		assertEquals(1L, summary.mcqExplanations());
		assertEquals(1L, summary.sharedContexts());

		// Supporting records must not inflate Question counts.
		assertEquals(5, preview.items().size());
		assertTrue(preview.items().stream().anyMatch(
				item -> item.item().equals("Question 12") && item.description().equals("Answer and MCQ Explanation")));
		assertTrue(preview.items().stream().allMatch(item -> item.booklet().equals("Paper 1")));
	}

	private RecordAssessment assessment(String type, ReviewStatus status) {
		boolean hasMaster = status == ReviewStatus.READY_UPDATE || status == ReviewStatus.SKIP_IDENTICAL
				|| status == ReviewStatus.HELD_STALE_MASTER;
		return new RecordAssessment(type, UUID.randomUUID(), null, UUID.randomUUID(),
				hasMaster ? UUID.randomUUID() : null, hasMaster ? "0".repeat(64) : null, status);
	}

	private ReviewPlan plan(List<RecordAssessment> assessments) {
		return new ReviewPlan(UUID.randomUUID(), UUID.randomUUID(),
				MasterContributionIntake.IntakeStatus.READY_FOR_REVIEW, Instant.now(), assessments);
	}

	private ExchangeRecord record(String type, UUID id, Map<String, ?> values) {
		return new ExchangeRecord(ExchangeRecord.CURRENT_RECORD_VERSION, type, id, UUID.randomUUID(), null,
				new ObjectMapper().valueToTree(values));
	}
}
