package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import au.edu.eq.questionbank.repository.sqlite.SqliteImportedSubjectAuthorityRepository;
import au.edu.eq.questionbank.service.workpackage.ExamWorkAssetIndex;
import au.edu.eq.questionbank.service.workpackage.ExchangeRecord;
import au.edu.eq.questionbank.service.workpackage.SubjectImportSnapshotFingerprint;
import au.edu.eq.questionbank.service.workpackage.SubjectRefreshChangeClassifier;
import au.edu.eq.questionbank.service.workpackage.SubjectRefreshChangeClassifier.ChangeKind;
import au.edu.eq.questionbank.service.workpackage.SubjectRefreshPlan;
import au.edu.eq.questionbank.service.workpackage.SubjectSnapshotFreshness;
import au.edu.eq.questionbank.service.workpackage.SubjectSnapshotIntakePreview;

class SubjectRefreshReviewModelTest {

	static SubjectSnapshotIntakePreview.RefreshReview sampleReview() {
		UUID subjectId = UUID.randomUUID();
		UUID providerId = UUID.randomUUID();
		UUID examId = UUID.randomUUID();
		UUID bookletId = UUID.randomUUID();
		UUID documentId = UUID.randomUUID();
		UUID syllabusId = UUID.randomUUID();
		UUID descriptor1Id = UUID.randomUUID();
		UUID descriptor2Id = UUID.randomUUID();
		UUID correctedQuestionId = UUID.randomUUID();
		UUID removedQuestionId = UUID.randomUUID();
		UUID addedQuestionId = UUID.randomUUID();
		UUID imageId = UUID.randomUUID();
		String pdfPath = "subjects/Chemistry/exams/questions.pdf";
		String notesPath = "subjects/Chemistry/exams/notes.txt";
		String imagePath = "subjects/Chemistry/exams/_examwork_embedded/QUESTION_IMAGE/" + imageId + ".png";
		String oldHash = "a".repeat(64);
		String newHash = "b".repeat(64);
		String notesHash = "c".repeat(64);
		String imageHash = "d".repeat(64);
		ExchangeRecord subject = record("SUBJECT", subjectId, Map.of("subject_name", "Chemistry"));
		ExchangeRecord provider = record("EXAM_PROVIDER", providerId, Map.of("provider_name", "QCAA"));
		ExchangeRecord revisedProvider = record("EXAM_PROVIDER", providerId, Map.of("provider_name", "QCAA"));
		ExchangeRecord exam = record("EXAM", examId, Map.of("subject_id", subjectId.toString(), "provider_id",
				providerId.toString(), "exam_year", 2025, "exam_name", "External Assessment"));
		ExchangeRecord booklet = record("EXAM_BOOKLET", bookletId, Map.of("exam_id", examId.toString(),
				"source_document_id", documentId.toString(), "booklet_name", "Paper 1"));

		// Portable records deliberately do not contain managed file paths.
		ExchangeRecord document = record("SOURCE_DOCUMENT", documentId, Map.of("content_sha256", oldHash));
		ExchangeRecord revisedDocument = record("SOURCE_DOCUMENT", documentId, Map.of("content_sha256", newHash));
		ExchangeRecord syllabus = record("SYLLABUS_VERSION", syllabusId, Map.of("syllabus_name", "Chemistry 2025"));
		ExchangeRecord descriptor1 = record("CURRICULUM_NODE", descriptor1Id, Map.of("syllabus_version_id",
				syllabusId.toString(), "curriculum_code", "D1", "curriculum_name", "Original descriptor"));
		ExchangeRecord correctedDescriptor = record("CURRICULUM_NODE", descriptor1Id, Map.of("syllabus_version_id",
				syllabusId.toString(), "curriculum_code", "D1", "curriculum_name", "Corrected descriptor"));
		ExchangeRecord descriptor2 = record("CURRICULUM_NODE", descriptor2Id, Map.of("syllabus_version_id",
				syllabusId.toString(), "curriculum_code", "D2", "curriculum_name", "Alternative descriptor"));
		ExchangeRecord originalQuestion = record("QUESTION", correctedQuestionId,
				Map.of("booklet_id", bookletId.toString(), "question_code", "1", "marks", 2, "classification_node_id",
						descriptor1Id.toString()));
		ExchangeRecord correctedQuestion = record("QUESTION", correctedQuestionId,
				Map.of("booklet_id", bookletId.toString(), "question_code", "1", "marks", 5, "classification_node_id",
						descriptor2Id.toString()));
		ExchangeRecord removedQuestion = record("QUESTION", removedQuestionId,
				Map.of("booklet_id", bookletId.toString(), "question_code", "8"));
		ExchangeRecord removedAnswer = record("ANSWER", UUID.randomUUID(),
				Map.of("question_id", removedQuestionId.toString()));
		ExchangeRecord addedQuestion = record("QUESTION", addedQuestionId,
				Map.of("booklet_id", bookletId.toString(), "question_code", "12"));
		ExchangeRecord addedAnswer = record("ANSWER", UUID.randomUUID(),
				Map.of("question_id", addedQuestionId.toString()));
		ExchangeRecord addedImage = record("QUESTION_IMAGE", imageId,
				Map.of("question_id", addedQuestionId.toString()));
		List<ExchangeRecord> before = List.of(subject, provider, exam, booklet, document, syllabus, descriptor1,
				descriptor2, originalQuestion, removedQuestion, removedAnswer);
		List<ExchangeRecord> after = List.of(subject, revisedProvider, exam, booklet, revisedDocument, syllabus,
				correctedDescriptor, descriptor2, correctedQuestion, addedQuestion, addedAnswer, addedImage);
		var currentAssets = new ExamWorkAssetIndex(List.of(
				asset(pdfPath, oldHash, 100, "pdf", "application/pdf", "SOURCE_DOCUMENT", documentId, "SOURCE_PDF"),
				asset(notesPath, notesHash, 80, "txt", "text/plain", null, null, "INVENTORIED")));
		var incomingAssets = new ExamWorkAssetIndex(List.of(
				asset(pdfPath, newHash, 120, "pdf", "application/pdf", "SOURCE_DOCUMENT", documentId, "SOURCE_PDF"),
				asset(imagePath, imageHash, 200, "png", "image/png", "QUESTION_IMAGE", imageId,
						"EMBEDDED_QUESTION_PNG")));
		UUID origin = UUID.randomUUID();
		UUID acceptedPackage = UUID.randomUUID();
		UUID incomingPackage = UUID.randomUUID();
		Instant acceptedTime = Instant.parse("2026-11-20T01:00:00Z");
		Instant incomingTime = acceptedTime.plusSeconds(60);
		var accepted = new SubjectImportSnapshotFingerprint.Fingerprint(acceptedPackage, origin, subjectId, "Chemistry",
				"1".repeat(64), "2".repeat(64));
		var incoming = new SubjectImportSnapshotFingerprint.Fingerprint(incomingPackage, origin, subjectId, "Chemistry",
				"3".repeat(64), "4".repeat(64));
		var authority = new SqliteImportedSubjectAuthorityRepository.ImportedAuthority(1L, origin, subjectId,
				acceptedPackage, accepted.archiveSha256(), acceptedTime.plusSeconds(10));
		var evidence = new SubjectSnapshotIntakePreview.RefreshEvidence(authority,
				new SubjectImportSnapshotFingerprint.SnapshotEvidence(accepted, acceptedTime),
				new SubjectImportSnapshotFingerprint.SnapshotEvidence(incoming, incomingTime),
				SubjectSnapshotFreshness.Outcome.NEWER_CHANGED);
		var classifier = new SubjectRefreshChangeClassifier();
		var plan = new SubjectRefreshPlan(evidence, "a".repeat(64), Map.of(), classifier.compareRecords(before, after),
				classifier.compareAssets(currentAssets, incomingAssets));
		return new SubjectSnapshotIntakePreview.RefreshReview(plan, currentAssets, incomingAssets);
	}

	private static ExamWorkAssetIndex.Reference asset(String path, String hash, long size, String extension,
			String mediaType, String ownerType, UUID ownerId, String usage) {
		String archivePath = "assets/sha256/" + hash.substring(0, 2) + "/" + hash + "." + extension;
		return new ExamWorkAssetIndex.Reference(archivePath, hash, size, mediaType, path, ownerType, ownerId, usage);
	}

	private static ExchangeRecord record(String type, UUID id, Map<String, ?> values) {
		return new ExchangeRecord(ExchangeRecord.CURRENT_RECORD_VERSION, type, id, UUID.randomUUID(), null,
				new ObjectMapper().valueToTree(values));
	}

	@Test
	void emptyComparisonRetainsNoOpExplanation() {
		var original = sampleReview();
		List<ExchangeRecord> records = original.plan().recordChanges().stream().map(change -> change.current())
				.filter(Objects::nonNull).toList();
		var classifier = new SubjectRefreshChangeClassifier();
		var evidence = original.plan().evidence();
		var unchangedEvidence = new SubjectSnapshotIntakePreview.RefreshEvidence(evidence.authority(),
				evidence.accepted(), evidence.incoming(), SubjectSnapshotFreshness.Outcome.NEWER_UNCHANGED);
		var plan = new SubjectRefreshPlan(unchangedEvidence, original.plan().destinationContentSha256(), Map.of(),
				classifier.compareRecords(records, records),
				classifier.compareAssets(original.currentAssets(), original.currentAssets()));
		var review = new SubjectSnapshotIntakePreview.RefreshReview(plan, original.currentAssets(),
				original.currentAssets());
		var preview = SubjectRefreshReviewModel.build(review);
		assertTrue(preview.details().isEmpty());
		assertFalse(preview.hasRemovals());
		assertFalse(preview.hasRevisionOnlyChanges());
		assertEquals(List.of(new SubjectRefreshReviewModel.Summary("Total changes", 0, 0, 0, 0)), preview.summaries());
		assertTrue(preview.detailText().contains("No changes to Subject content."));
		assertTrue(preview.detailText().contains("without modifying existing records or asset bytes."));
	}

	@Test
	void previewUsesDomainIdentitiesAndAccurateChangeCounts() {
		var review = sampleReview();
		var plan = review.plan();
		var preview = SubjectRefreshReviewModel.build(review);
		String text = preview.detailText();
		assertTrue(text.contains("QCAA 2025 — External Assessment / Paper 1"));
		assertTrue(text.contains("Added: Question 12"));
		assertTrue(text.contains("Added: Question 12 — Answer"));
		assertTrue(text.contains("Corrected: Question 1"));
		assertTrue(text.contains("Marks: 2 → 5"));
		assertTrue(text.contains("Removed: Question 8"));
		assertTrue(text.contains("Removed: Question 8 — Answer"));
		assertTrue(text.contains("Descriptor classification: Chemistry 2025 / D1"));
		assertTrue(text.contains("Chemistry 2025 / D2"));
		assertTrue(text.contains("Corrected: D1 — Corrected descriptor"));
		assertTrue(text.contains("Corrected: Source PDF — questions.pdf"));
		assertTrue(text.contains("Added: Question 12 — Question image"));
		assertTrue(text.contains("Removed: File — subjects/Chemistry/exams/notes.txt"));
		assertTrue(text.contains("Revision updated: QCAA"));

		// Verify ownership of the actual asset row, not merely the
		// corresponding domain record change.
		assertTrue(preview.details().stream()
				.anyMatch(detail -> "Assets".equals(detail.category())
						&& "QCAA 2025 — External Assessment / Paper 1".equals(detail.context())
						&& "Source PDF — questions.pdf".equals(detail.item()) && detail.kind() == ChangeKind.UPDATE));
		assertTrue(preview.details().stream()
				.anyMatch(detail -> "Assets".equals(detail.category())
						&& "QCAA 2025 — External Assessment / Paper 1".equals(detail.context())
						&& "Question 12 — Question image".equals(detail.item()) && detail.kind() == ChangeKind.ADD));

		// Portable identifiers are used internally for relationship resolution.
		assertFalse(text.matches("(?s).*[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}.*"));
		assertTrue(preview.hasRemovals());
		assertTrue(preview.hasRevisionOnlyChanges());
		assertTrue(preview.summaries().contains(new SubjectRefreshReviewModel.Summary("Questions", 1, 1, 1, 0)));
		assertTrue(preview.summaries().contains(new SubjectRefreshReviewModel.Summary("Answers", 1, 0, 1, 0)));
		assertTrue(preview.summaries().contains(new SubjectRefreshReviewModel.Summary("Curriculum", 0, 1, 0, 0)));
		assertTrue(preview.summaries().contains(new SubjectRefreshReviewModel.Summary("Assets", 1, 1, 1, 0)));
		long changedRecords = plan.recordChanges().stream().filter(change -> change.kind() != ChangeKind.UNCHANGED)
				.count();
		long changedAssets = plan.assetChanges().stream().filter(change -> change.kind() != ChangeKind.UNCHANGED)
				.count();
		assertEquals(changedRecords + changedAssets, preview.details().size());
		var total = preview.summaries().getLast();
		assertEquals(plan.countRecords(ChangeKind.ADD) + plan.countAssets(ChangeKind.ADD), total.added());
		assertEquals(plan.countRecords(ChangeKind.UPDATE) + plan.countAssets(ChangeKind.UPDATE), total.corrected());
		assertEquals(plan.countRecords(ChangeKind.REMOVE) + plan.countAssets(ChangeKind.REMOVE), total.removed());
		assertEquals(plan.countRecords(ChangeKind.REVISION_ONLY), total.revisionOnly());
	}

	@Test
	void removedHierarchyUsesOriginalExamAndBookletIdentities() {
		var original = sampleReview();
		List<ExchangeRecord> before = original.plan().recordChanges().stream().map(change -> change.current())
				.filter(Objects::nonNull).toList();
		List<ExchangeRecord> after = before.stream().filter(record -> !List
				.of("EXAM", "EXAM_BOOKLET", "QUESTION", "ANSWER", "SOURCE_DOCUMENT").contains(record.recordType()))
				.toList();
		var classifier = new SubjectRefreshChangeClassifier();
		var emptyAssets = new ExamWorkAssetIndex(List.of());
		var plan = new SubjectRefreshPlan(original.plan().evidence(), original.plan().destinationContentSha256(),
				Map.of(), classifier.compareRecords(before, after),
				classifier.compareAssets(original.currentAssets(), emptyAssets));
		var review = new SubjectSnapshotIntakePreview.RefreshReview(plan, original.currentAssets(), emptyAssets);
		var preview = SubjectRefreshReviewModel.build(review);
		assertTrue(preview.details().stream()
				.anyMatch(detail -> "QCAA 2025 — External Assessment / Paper 1".equals(detail.context())
						&& "Question 8 — Answer".equals(detail.item()) && detail.kind() == ChangeKind.REMOVE));
		assertTrue(preview.details().stream()
				.anyMatch(detail -> "Assets".equals(detail.category())
						&& "QCAA 2025 — External Assessment / Paper 1".equals(detail.context())
						&& "Source PDF — questions.pdf".equals(detail.item()) && detail.kind() == ChangeKind.REMOVE));
	}
}
