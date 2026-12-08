package au.edu.eq.questionbank.service.workpackage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.node.ObjectNode;

import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.model.AnswerRegion;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamProvider;
import au.edu.eq.questionbank.model.QuestionRegion;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.SharedContextStatus;
import au.edu.eq.questionbank.model.SharedQuestionContextRegion;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.repository.assessment.SqliteAnswerWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionCaptureService;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableContentRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;

class ContributionApplicationTest extends ContributionArchiveFixture {

	@Test
	void incorporationRejectsHodAuthorityAtIntakeReviewApprovalAndApplication() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Permission test", "permission-return.examwork");
		var intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		var review = new MasterContributionDecisionLedger(fixture.master()).recordMerge(packageId);
		markImportedForPermissionTest(fixture.master(), 1);
		assertThrows(SQLException.class, () -> intake.receive(archive));
		assertThrows(SQLException.class, () -> new MasterContributionReviewPlanner(fixture.master()).plan(packageId));
		assertThrows(SQLException.class,
				() -> new MasterContributionDecisionLedger(fixture.master()).recordMerge(packageId));
		var coordinator = new MasterContributionApplicationCoordinator(fixture.master());
		assertThrows(SQLException.class, () -> coordinator.execute(review.reviewId()));
		assertThrows(SQLException.class, () -> coordinator.execute(review.reviewId(), archive,
				new ManagedDataLayout(directory.resolve("coordinator"))));
		assertTrue(coordinator.find(review.reviewId()).isEmpty());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
	}

	@Test
	void incorporationRollsBackWhenWorkspaceChangesBeforeCommit() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Must roll back", "stale-workspace.examwork");
		UUID packageId = new MasterContributionIntake(fixture.master()).receive(archive).received().packageId();
		var review = new MasterContributionDecisionLedger(fixture.master()).recordMerge(packageId);
		var checks = new AtomicInteger();
		var coordinator = new MasterContributionApplicationCoordinator(fixture.master(), () -> {
			if (checks.incrementAndGet() == 2) {
				throw new IllegalStateException("Workspace changed before commit");
			}
		});
		assertThrows(IllegalStateException.class, () -> coordinator.execute(review.reviewId()));
		assertEquals(2, checks.get());
		assertTrue(coordinator.find(review.reviewId()).isEmpty());
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		assertFalse(
				new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId()).duplicate());
	}

	@Test
	void masterApplicationAllowsFreshAssignmentAfterReconciliation() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Accepted partial work", "partial-return.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		ExchangeRecord proposed = intake.proposedChanges(packageId).getFirst();
		var key = new MasterContributionDecisionLedger.RecordKey(proposed.recordType(), proposed.recordId());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId,
				Map.of(key, MasterContributionDecisionLedger.Choice.QUEUE_APPLY), "Accept partial work");
		new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId());
		WorkAssignmentLedger ledger = new WorkAssignmentLedger(fixture.master());
		assertEquals(WorkAssignmentLedger.State.COMPLETE, ledger.find(fixture.assignmentId()).orElseThrow().state());
		Exam exam = new Exam(31, new Subject(1, "Biology"), new ExamProvider(21, "QCAA"), 2025, "External Assessment");
		UUID newAssignmentId = UUID.randomUUID();
		Path newArchive = directory.resolve("fresh-assignment.examwork");
		var request = new WorkAssignmentExporter.Request(exam, newAssignmentId, UUID.randomUUID(), "Next Contributor",
				false, newArchive);
		var newAssignment = new WorkAssignmentIssuanceService(fixture.master(),
				new ManagedDataLayout(directory.resolve("coordinator"))).issue(request);
		assertEquals(newAssignmentId, newAssignment.assignmentId());
		assertEquals(WorkAssignmentLedger.State.ACTIVE, newAssignment.state());
		assertFalse(newAssignment.assignmentId().equals(fixture.assignmentId()));

		// The new baseline contains the accepted master content.
		String baselineText = new String(ledger.readBaseline(newAssignmentId).records(), StandardCharsets.UTF_8);
		assertTrue(baselineText.contains("Accepted partial work"));
		assertEquals(newAssignmentId,
				ledger.findActiveForExam(newAssignment.examPortableId()).orElseThrow().assignmentId());
	}

	@Test
	void masterApplicationHistoryIsImmutable() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Rejected content", "apply-immutable.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		ExchangeRecord proposal = intake.proposedChanges(packageId).getFirst();
		var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId,
				Map.of(key, MasterContributionDecisionLedger.Choice.REJECT), "Immutable application history");
		var coordinator = new MasterContributionApplicationCoordinator(fixture.master());
		var result = coordinator.execute(review.reviewId());
		String reviewId = result.reviewId().toString();
		assertThrows(SQLException.class, () -> execute(fixture.master(), """
				UPDATE contribution_application_results
				SET outcome = 'APPLIED'
				WHERE review_id = '%s'
				""".formatted(reviewId)));
		assertThrows(SQLException.class, () -> execute(fixture.master(), """
				DELETE FROM contribution_application_results
				WHERE review_id = '%s'
				""".formatted(reviewId)));
		assertThrows(SQLException.class, () -> execute(fixture.master(), """
				UPDATE contribution_application_batches
				SET completed_at = 'changed'
				WHERE review_id = '%s'
				""".formatted(reviewId)));
		assertThrows(SQLException.class, () -> execute(fixture.master(), """
				DELETE FROM contribution_application_batches
				WHERE review_id = '%s'
				""".formatted(reviewId)));
		assertEquals(result, coordinator.find(review.reviewId()).orElseThrow());
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterApplicationImportsNewImageWithCanonicalMapping() throws Exception {
		Fixture fixture = fixture();
		Path archive = publishNewContributorImage(fixture, "approved-new-image-application.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		Map<MasterContributionDecisionLedger.RecordKey, MasterContributionDecisionLedger.Choice> choices = new HashMap<>();
		ExchangeRecord contributorImage = null;
		for (ExchangeRecord proposal : intake.proposedChanges(packageId)) {
			var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());
			choices.put(key, MasterContributionDecisionLedger.Choice.QUEUE_APPLY);
			if ("QUESTION_IMAGE".equals(proposal.recordType())) {
				contributorImage = proposal;
			}
		}
		assertNotNull(contributorImage);
		assertEquals(2, choices.size());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId, choices,
				"Apply approved Question and new PNG");
		var applied = new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId(), archive,
				new ManagedDataLayout(directory.resolve("coordinator")));
		assertEquals(2, applied.outcomes().size());
		for (var outcome : applied.outcomes()) {
			assertEquals(MasterContributionApplicationCoordinator.Outcome.APPLIED, outcome.outcome());
			assertNotNull(outcome.resultingRevisionId());
		}
		long masterImageLocalId;
		UUID canonicalImageId;
		try (Connection connection = fixture.master().openConnection();
				PreparedStatement statement = connection.prepareStatement("""
						SELECT canonical_record_id, local_id
						FROM contribution_application_entity_mappings
						WHERE review_id = ?
						  AND record_type = 'QUESTION_IMAGE'
						  AND record_id = ?
						""")) {
			statement.setString(1, review.reviewId().toString());
			statement.setString(2, contributorImage.recordId().toString());
			try (ResultSet result = statement.executeQuery()) {
				assertTrue(result.next());
				canonicalImageId = UUID.fromString(result.getString("canonical_record_id"));
				masterImageLocalId = result.getLong("local_id");
				assertTrue(masterImageLocalId > 0);
				assertFalse(result.next());
			}
		}
		var canonicalIdentity = new SqlitePortableIdentityRepository(fixture.master())
				.findByLocalId(EntityType.QUESTION_IMAGE, masterImageLocalId).orElseThrow();
		assertEquals(canonicalImageId, canonicalIdentity.portableId());
		assertTrue(new SqlitePortableIdentityRepository(fixture.contributor())
				.findByPortableId(EntityType.QUESTION_IMAGE, contributorImage.recordId()).isEmpty());
		assertEquals(1, count(fixture.contributor(), """
				SELECT COUNT(*)
				FROM portable_revision_history
				WHERE revision_id = '%s'
				  AND portable_id = '%s'
				  AND entity_type = 'QUESTION_IMAGE'
				""".formatted(contributorImage.revisionId(), contributorImage.recordId())));
		try (Connection connection = fixture.master().openConnection();
				PreparedStatement statement = connection.prepareStatement("""
						SELECT image.image_png,
						       part.image_id
						FROM question_images image
						JOIN question_content_parts part
						  ON part.image_id = image.id
						JOIN questions question
						  ON question.id = image.question_id
						WHERE question.question_code = '2'
						""");
				ResultSet result = statement.executeQuery()) {
			assertTrue(result.next());
			byte[] expected = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwC"
					+ "AAAAC0lEQVR42mP8/x8AAwMCAO3Ry8UAAAAASUVORK5CYII=");
			assertArrayEquals(expected, result.getBytes("image_png"));
			assertEquals(masterImageLocalId, result.getLong("image_id"));
			assertFalse(result.next());
		}
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());

		// Replaying a committed image review must not insert a
		// second image and must not require the source archive.
		var replay = new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId());
		assertTrue(replay.duplicate());
		assertEquals(applied.outcomes(), replay.outcomes());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
		fixture.contributor().verifyIntegrity();
	}

	@Test
	void masterApplicationImportsNewQuestionAndAnswer() throws Exception {
		Fixture fixture = fixture();
		addNewContributorQuestionAndAnswer(fixture);
		Path archive = directory.resolve("new-question-answer.examwork");
		new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), archive);
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		List<ExchangeRecord> proposed = intake.proposedChanges(packageId);
		assertEquals(2, proposed.size());
		var review = new MasterContributionDecisionLedger(fixture.master()).recordMerge(packageId);
		assertEquals(2, review.decisions().size());
		assertTrue(review.decisions().stream()
				.allMatch(decision -> decision.choice() == MasterContributionDecisionLedger.Choice.QUEUE_APPLY));
		for (var decision : review.decisions()) {
			assertEquals(MasterContributionReviewPlanner.ReviewStatus.READY_NEW, decision.preliminaryStatus());
		}
		var coordinator = new MasterContributionApplicationCoordinator(fixture.master());
		var result = coordinator.execute(review.reviewId());
		assertFalse(result.duplicate());
		assertEquals(2, result.outcomes().size());
		for (var outcome : result.outcomes()) {
			assertEquals(MasterContributionApplicationCoordinator.Outcome.APPLIED, outcome.outcome());
			assertNotNull(outcome.resultingRevisionId());
		}
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT question.question_text,
						       answer.answer_text
						FROM questions question
						JOIN answers answer
						  ON answer.question_id = question.id
						WHERE question.question_code = '2'
						""")) {
			assertTrue(rows.next());
			assertEquals("New contributor question", rows.getString("question_text"));
			assertEquals("New contributor answer", rows.getString("answer_text"));
			assertFalse(rows.next());
		}
		try (Connection connection = fixture.master().openConnection();
				PreparedStatement statement = connection.prepareStatement("""
						SELECT COUNT(*)
						FROM contribution_application_entity_mappings
						WHERE review_id = ?
						""")) {
			statement.setString(1, review.reviewId().toString());
			try (ResultSet rows = statement.executeQuery()) {
				assertTrue(rows.next());
				assertEquals(2, rows.getInt(1));
			}
		}
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		assertEquals(result.outcomes(), coordinator.execute(review.reviewId()).outcomes());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterApplicationImportsOrderedMixedQuestionContent() throws Exception {
		Fixture fixture = fixture(true);

		// The coordinator's Question 1 already has an image.
		// Build a separate new Question 2 with its own PDF region
		// and a new image containing the same valid PNG bytes.
		execute(fixture.contributor(), """
				INSERT INTO questions (
				    booklet_id, classification_node_id,
				    question_code, question_text, marks,
				    shared_context_capture_required,
				    response_type, source_capture_required
				)
				SELECT booklet_id, classification_node_id,
				       '2', 'Accepted mixed Question content', marks,
				       shared_context_capture_required,
				       response_type, source_capture_required
				FROM questions
				WHERE question_code = '1'
				""");
		execute(fixture.contributor(), """
				INSERT INTO question_regions (
				    question_id, region_order, booklet_id,
				    page_number, x, y, width, height
				)
				SELECT id, 0, booklet_id, 1,
				       0.1, 0.1, 0.3, 0.3
				FROM questions
				WHERE question_code = '2'
				""");
		execute(fixture.contributor(), """
				INSERT INTO question_images (question_id, image_png)
				SELECT target.id, source_image.image_png
				FROM questions target
				CROSS JOIN question_images source_image
				JOIN questions source_question
				  ON source_question.id = source_image.question_id
				WHERE target.question_code = '2'
				  AND source_question.question_code = '1'
				""");
		execute(fixture.contributor(), """
				INSERT INTO question_content_parts (
				    question_id, content_order,
				    content_type, region_order, image_id
				)
				SELECT id, 0, 'PDF_REGION', 0, NULL
				FROM questions
				WHERE question_code = '2'
				""");
		execute(fixture.contributor(), """
				INSERT INTO question_content_parts (
				    question_id, content_order,
				    content_type, region_order, image_id
				)
				SELECT question.id, 1, 'IMAGE', NULL, image.id
				FROM questions question
				JOIN question_images image
				  ON image.question_id = question.id
				WHERE question.question_code = '2'
				""");
		Path archive = directory.resolve("mixed-content-return.examwork");
		new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), archive);
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		Map<MasterContributionDecisionLedger.RecordKey, MasterContributionDecisionLedger.Choice> choices = new HashMap<>();
		for (ExchangeRecord record : intake.proposedChanges(packageId)) {
			choices.put(new MasterContributionDecisionLedger.RecordKey(record.recordType(), record.recordId()),
					MasterContributionDecisionLedger.Choice.QUEUE_APPLY);
		}
		assertEquals(2, choices.size(), "The new Question and new Image are separate proposals");
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId, choices,
				"Accept ordered new Question content");
		var applied = new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId(), archive,
				new ManagedDataLayout(directory.resolve("coordinator")));
		assertEquals(2, applied.outcomes().size());
		assertTrue(applied.outcomes().stream()
				.allMatch(outcome -> outcome.outcome() == MasterContributionApplicationCoordinator.Outcome.APPLIED));
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertEquals("Accepted mixed Question content", questionTextForCode(fixture.master(), "2"));
		try (Connection connection = fixture.master().openConnection();
				PreparedStatement statement = connection.prepareStatement("""
						SELECT part.content_type,
						       part.content_order,
						       part.region_order,
						       part.image_id
						FROM question_content_parts part
						JOIN questions question
						  ON question.id = part.question_id
						WHERE question.question_code = '2'
						ORDER BY part.content_order
						""");
				ResultSet rows = statement.executeQuery()) {
			assertTrue(rows.next());
			assertEquals("PDF_REGION", rows.getString("content_type"));
			assertEquals(0, rows.getInt("content_order"));
			assertEquals(0, rows.getInt("region_order"));
			assertNull(rows.getObject("image_id"));
			assertTrue(rows.next());
			assertEquals("IMAGE", rows.getString("content_type"));
			assertEquals(1, rows.getInt("content_order"));
			assertNull(rows.getObject("region_order"));
			assertNotNull(rows.getObject("image_id"));
			assertFalse(rows.next());
		}

		// The master retains the issued image identity. The contributor's live cache
		// is evicted after return, while its immutable portable history remains.
		var masterIdentities = new SqlitePortableIdentityRepository(fixture.master());
		var contributorIdentities = new SqlitePortableIdentityRepository(fixture.contributor());
		var originalImage = masterIdentities.findByLocalId(EntityType.QUESTION_IMAGE, 151L).orElseThrow();
		assertTrue(contributorIdentities.findByPortableId(EntityType.QUESTION_IMAGE, originalImage.portableId())
				.isEmpty());
		assertEquals(1, count(fixture.contributor(), """
				SELECT COUNT(*)
				FROM portable_revision_history
				WHERE revision_id = '%s'
				  AND portable_id = '%s'
				  AND entity_type = 'QUESTION_IMAGE'
				""".formatted(originalImage.revisionId(), originalImage.portableId())));
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
		fixture.contributor().verifyIntegrity();
	}

	@Test
	void masterApplicationImportsVerifiedAnswerRegion() throws Exception {
		Fixture fixture = fixture();

		// Capture a new contributor-owned Question and Answer.
		addNewContributorQuestionAndAnswer(fixture);
		execute(fixture.contributor(), """
				INSERT INTO answer_regions (
				    answer_id,
				    region_order,
				    answer_file_id,
				    page_number,
				    x, y, width, height
				)
				SELECT
				    answer.id,
				    0,
				    booklet.answer_file_id,
				    1,
				    0.15, 0.25, 0.35, 0.45
				FROM answers answer
				JOIN questions question
				  ON question.id = answer.question_id
				JOIN exam_booklets booklet
				  ON booklet.id = question.booklet_id
				WHERE question.question_code = '2'
				""");
		Path archive = directory.resolve("answer-region-return.examwork");
		new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), archive);
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		Map<MasterContributionDecisionLedger.RecordKey, MasterContributionDecisionLedger.Choice> choices = new HashMap<>();
		for (ExchangeRecord proposed : intake.proposedChanges(packageId)) {
			choices.put(new MasterContributionDecisionLedger.RecordKey(proposed.recordType(), proposed.recordId()),
					MasterContributionDecisionLedger.Choice.QUEUE_APPLY);
		}
		assertEquals(2, choices.size());
		assertTrue(choices.keySet().stream().anyMatch(key -> "QUESTION".equals(key.recordType())));
		assertTrue(choices.keySet().stream().anyMatch(key -> "ANSWER".equals(key.recordType())));
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId, choices,
				"Accept verified new Answer PDF region");
		var coordinator = new MasterContributionApplicationCoordinator(fixture.master());

		// The archive-free path cannot apply the PDF region.
		assertThrows(SQLException.class, () -> coordinator.execute(review.reviewId()));
		assertTrue(coordinator.find(review.reviewId()).isEmpty());
		assertNull(questionTextForCode(fixture.master(), "2"));
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		var result = coordinator.execute(review.reviewId(), archive,
				new ManagedDataLayout(directory.resolve("coordinator")));
		assertFalse(result.duplicate());
		assertEquals(2, result.outcomes().size());
		assertTrue(result.outcomes().stream()
				.allMatch(outcome -> outcome.outcome() == MasterContributionApplicationCoordinator.Outcome.APPLIED));

		// Resolve the imported Answer through its Question rather
		// than assuming contributor and coordinator local IDs agree.
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT
						    question.question_code,
						    answer.answer_text,
						    region.region_order,
						    region.answer_file_id,
						    region.page_number,
						    region.x,
						    region.y,
						    region.width,
						    region.height
						FROM answer_regions region
						JOIN answers answer
						  ON answer.id = region.answer_id
						JOIN questions question
						  ON question.id = answer.question_id
						""")) {
			assertTrue(rows.next());
			assertEquals("2", rows.getString("question_code"));
			assertEquals("New contributor answer", rows.getString("answer_text"));
			assertEquals(0, rows.getInt("region_order"));
			assertEquals(71, rows.getLong("answer_file_id"));
			assertEquals(1, rows.getInt("page_number"));
			assertEquals(0.15, rows.getDouble("x"), 0.000001);
			assertEquals(0.25, rows.getDouble("y"), 0.000001);
			assertEquals(0.35, rows.getDouble("width"), 0.000001);
			assertEquals(0.45, rows.getDouble("height"), 0.000001);

			// No region was added to the original issued Answer.
			assertFalse(rows.next());
		}
		assertEquals("Biology question", questionTextForCode(fixture.master(), "1"));
		assertEquals("New contributor question", questionTextForCode(fixture.master(), "2"));
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
		fixture.contributor().verifyIntegrity();
	}

	@Test
	void masterApplicationImportsVerifiedQuestionRegion() throws Exception {
		Fixture fixture = fixture();

		// Create a new Question without changing the issued Question.
		execute(fixture.contributor(), """
				INSERT INTO questions (
				    booklet_id,
				    classification_node_id,
				    question_code,
				    question_text,
				    marks,
				    shared_context_capture_required,
				    response_type,
				    source_capture_required
				)
				SELECT
				    booklet_id,
				    classification_node_id,
				    '2',
				    'New Question with PDF region',
				    marks,
				    shared_context_capture_required,
				    response_type,
				    source_capture_required
				FROM questions
				WHERE question_code = '1'
				""");
		execute(fixture.contributor(), """
				INSERT INTO question_regions (
				    question_id,
				    region_order,
				    booklet_id,
				    page_number,
				    x, y, width, height
				)
				SELECT
				    id,
				    0,
				    booklet_id,
				    1,
				    0.1, 0.2, 0.3, 0.4
				FROM questions
				WHERE question_code = '2'
				""");

		// Include explicit ordered content referencing the new region.
		execute(fixture.contributor(), """
				INSERT INTO question_content_parts (
				    question_id,
				    content_order,
				    content_type,
				    region_order,
				    image_id
				)
				SELECT
				    id,
				    0,
				    'PDF_REGION',
				    0,
				    NULL
				FROM questions
				WHERE question_code = '2'
				""");
		Path archive = directory.resolve("question-region-return.examwork");
		new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), archive);
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		List<ExchangeRecord> proposals = intake.proposedChanges(packageId);
		assertEquals(1, proposals.size());
		ExchangeRecord proposed = proposals.getFirst();
		assertEquals("QUESTION", proposed.recordType());
		assertNull(proposed.baselineRevisionId());
		var key = new MasterContributionDecisionLedger.RecordKey(proposed.recordType(), proposed.recordId());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId,
				Map.of(key, MasterContributionDecisionLedger.Choice.QUEUE_APPLY),
				"Accept verified new Question PDF region");
		MasterContributionApplicationCoordinator coordinator = new MasterContributionApplicationCoordinator(
				fixture.master());

		// Archive verification is mandatory before PDF regions
		// and their content parts may be imported.
		assertThrows(SQLException.class, () -> coordinator.execute(review.reviewId()));
		assertTrue(coordinator.find(review.reviewId()).isEmpty());
		assertNull(questionTextForCode(fixture.master(), "2"));
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		var applied = coordinator.execute(review.reviewId(), archive,
				new ManagedDataLayout(directory.resolve("coordinator")));
		assertFalse(applied.duplicate());
		assertEquals(MasterContributionApplicationCoordinator.Outcome.APPLIED, applied.outcomes().getFirst().outcome());
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT
						    question.question_code,
						    region.region_order,
						    region.booklet_id,
						    region.page_number,
						    region.x,
						    region.y,
						    region.width,
						    region.height
						FROM question_regions region
						JOIN questions question
						  ON question.id = region.question_id
						""")) {
			assertTrue(rows.next());
			assertEquals("2", rows.getString("question_code"));
			assertEquals(0, rows.getInt("region_order"));
			assertEquals(61, rows.getLong("booklet_id"));
			assertEquals(1, rows.getInt("page_number"));
			assertEquals(0.1, rows.getDouble("x"), 0.000001);
			assertEquals(0.2, rows.getDouble("y"), 0.000001);
			assertEquals(0.3, rows.getDouble("width"), 0.000001);
			assertEquals(0.4, rows.getDouble("height"), 0.000001);
			assertFalse(rows.next());
		}
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT
						    question.question_code,
						    part.content_order,
						    part.content_type,
						    part.region_order,
						    part.image_id
						FROM question_content_parts part
						JOIN questions question
						  ON question.id = part.question_id
						""")) {
			assertTrue(rows.next());
			assertEquals("2", rows.getString("question_code"));
			assertEquals(0, rows.getInt("content_order"));
			assertEquals("PDF_REGION", rows.getString("content_type"));
			assertEquals(0, rows.getInt("region_order"));
			assertNull(rows.getObject("image_id"));
			assertFalse(rows.next());
		}
		assertEquals("Biology question", questionTextForCode(fixture.master(), "1"));
		assertEquals("New Question with PDF region", questionTextForCode(fixture.master(), "2"));
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		var replay = coordinator.execute(review.reviewId());
		assertTrue(replay.duplicate());
		assertEquals(applied.outcomes(), replay.outcomes());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
		fixture.contributor().verifyIntegrity();
	}

	@Test
	void masterApplicationInsertsNewContributorQuestionAndClosesAssignment() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Applied contributor text", "apply-new-question.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		ExchangeRecord proposal = intake.proposedChanges(packageId).getFirst();
		assertEquals("QUESTION", proposal.recordType());
		assertNull(proposal.baselineRevisionId());
		var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId,
				Map.of(key, MasterContributionDecisionLedger.Choice.QUEUE_APPLY), "Accept new contributor Question");
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		MasterContributionApplicationCoordinator coordinator = new MasterContributionApplicationCoordinator(
				fixture.master());
		var applied = coordinator.execute(review.reviewId());
		assertFalse(applied.duplicate());
		assertEquals(packageId, applied.packageId());
		assertEquals(1, applied.outcomes().size());
		var outcome = applied.outcomes().getFirst();
		assertEquals(MasterContributionApplicationCoordinator.Outcome.APPLIED, outcome.outcome());
		assertNotNull(outcome.resultingRevisionId());

		// Coordinator-owned Question 1 is unchanged. New Question 2 is inserted.
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertEquals("Applied contributor text", questionTextForCode(fixture.master(), "2"));
		WorkAssignmentLedger ledger = new WorkAssignmentLedger(fixture.master());
		var assignment = ledger.find(fixture.assignmentId()).orElseThrow();
		assertEquals(WorkAssignmentLedger.State.COMPLETE, assignment.state());
		assertTrue(ledger.findActiveForExam(assignment.examPortableId()).isEmpty());
		assertEquals(applied, coordinator.find(review.reviewId()).orElseThrow());

		// Replaying an approved application must be idempotent.
		var replay = coordinator.execute(review.reviewId());
		assertTrue(replay.duplicate());
		assertEquals(applied.outcomes(), replay.outcomes());
		assertEquals(applied.completedAt(), replay.completedAt());
		assertEquals("Applied contributor text", questionTextForCode(fixture.master(), "2"));
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterApplicationInsertsReviewedAnswerForNewQuestion() throws Exception {
		Fixture fixture = fixture();
		addNewContributorQuestionAndAnswer(fixture);

		// Correct the contributor's own new Answer before final submission.
		execute(fixture.contributor(), """
				UPDATE answers
				SET answer_text = 'Reviewed contributor answer'
				WHERE question_id IN (
				    SELECT id
				    FROM questions
				    WHERE question_code = '2'
				)
				""");
		Path archive = directory.resolve("reviewed-new-answer.examwork");
		new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), archive);
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		List<ExchangeRecord> proposed = intake.proposedChanges(packageId);
		assertEquals(2, proposed.size());
		Map<MasterContributionDecisionLedger.RecordKey, MasterContributionDecisionLedger.Choice> choices = new HashMap<>();
		for (ExchangeRecord record : proposed) {
			choices.put(new MasterContributionDecisionLedger.RecordKey(record.recordType(), record.recordId()),
					MasterContributionDecisionLedger.Choice.QUEUE_APPLY);
		}
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId, choices,
				"Approve new Question and Answer");
		var result = new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId());
		assertEquals(2, result.outcomes().size());
		assertTrue(result.outcomes().stream()
				.allMatch(outcome -> outcome.outcome() == MasterContributionApplicationCoordinator.Outcome.APPLIED));
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT question.question_code, answer.answer_text
						FROM questions question
						JOIN answers answer ON answer.question_id = question.id
						ORDER BY question.question_code
						""")) {
			assertTrue(rows.next());
			assertEquals("1", rows.getString("question_code"));
			assertEquals("Biology answer", rows.getString("answer_text"));
			assertTrue(rows.next());
			assertEquals("2", rows.getString("question_code"));
			assertEquals("Reviewed contributor answer", rows.getString("answer_text"));
			assertFalse(rows.next());
		}
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterApplicationPreservesIssuedClassificationAndImportsNewClassification() throws Exception {
		Fixture fixture = fixture();

		// Create the worker's own Question with the classification selected
		// before submitting it. The issued Question remains unchanged.
		execute(fixture.contributor(), """
				INSERT INTO questions (
				    booklet_id, classification_node_id,
				    question_code, question_text, marks,
				    shared_context_capture_required,
				    response_type, source_capture_required
				)
				SELECT booklet_id,
				       (SELECT id
				        FROM curriculum_nodes
				        WHERE curriculum_code = 'B25U1T1D2'),
				       '2', 'Newly classified Question', marks,
				       shared_context_capture_required,
				       response_type, source_capture_required
				FROM questions
				WHERE question_code = '1'
				""");
		Path archive = directory.resolve("new-classification.examwork");
		new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), archive);
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		ExchangeRecord proposed = intake.proposedChanges(packageId).getFirst();
		assertEquals("QUESTION", proposed.recordType());
		assertNull(proposed.baselineRevisionId());
		var key = new MasterContributionDecisionLedger.RecordKey(proposed.recordType(), proposed.recordId());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId,
				Map.of(key, MasterContributionDecisionLedger.Choice.QUEUE_APPLY), "Accept new classified Question");
		var result = new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId());
		assertEquals(MasterContributionApplicationCoordinator.Outcome.APPLIED, result.outcomes().getFirst().outcome());
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT question_code, classification_node_id
						FROM questions
						ORDER BY question_code
						""")) {
			assertTrue(rows.next());
			assertEquals("1", rows.getString("question_code"));
			assertEquals(103, rows.getLong("classification_node_id"));
			assertTrue(rows.next());
			assertEquals("2", rows.getString("question_code"));
			assertEquals(104, rows.getLong("classification_node_id"));
			assertFalse(rows.next());
		}
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void masterApplicationPreservesMultipartSourceQuestionStatus(boolean withSharedContext) throws Exception {
		Fixture fixture = fixture();
		var worker = fixture.contributor();
		var master = fixture.master();
		var existing = new SqliteQuestionRepository(worker).findAll().stream()
				.filter(question -> "1".equals(question.getQuestionCode())).findFirst().orElseThrow();
		var booklet = existing.getBooklet();
		var capture = new SqliteQuestionCaptureService(worker);
		var expectedStatus = withSharedContext ? SharedContextStatus.PRESENT : SharedContextStatus.NONE;
		var pendingContext = withSharedContext
				? new SqliteQuestionCaptureService.PendingSharedContext("Shared multipart context",
						List.of(new SharedQuestionContextRegion(1, 0.1, 0.1, 0.7, 0.1)))
				: null;

		// Capture both parts through the normal contributor workflow.
		var partA = capture.save(new SqliteQuestionCaptureService.Request(SqliteQuestionCaptureService.Operation.NEW,
				booklet, null, "2a", 2, List.of(new QuestionRegion(booklet, 1, 0.1, 0.3, 0.7, 0.2)),
				existing.getClassification(), QuestionResponseType.WRITTEN_RESPONSE, null, pendingContext, false));
		var partB = capture.save(new SqliteQuestionCaptureService.Request(SqliteQuestionCaptureService.Operation.NEW,
				booklet, null, "2b", 3, List.of(new QuestionRegion(booklet, 1, 0.1, 0.6, 0.7, 0.2)),
				existing.getClassification(), QuestionResponseType.WRITTEN_RESPONSE, null, null, false));
		assertTrue(partA.hasSourceQuestion());
		assertTrue(partB.hasSourceQuestion());
		assertEquals(partA.getSourceQuestion().getId(), partB.getSourceQuestion().getId());
		assertEquals(expectedStatus, partA.getSourceQuestion().getSharedContextStatus());
		assertEquals(expectedStatus, partB.getSourceQuestion().getSharedContextStatus());
		assertEquals(withSharedContext, partA.hasSharedContext());
		assertEquals(withSharedContext, partB.hasSharedContext());
		if (withSharedContext) {
			assertEquals(partA.getSharedContext().getId(), partB.getSharedContext().getId());
		}

		// Include an Answer to verify dependency resolution beyond
		// the Source Question and its constituent Questions.
		var answers = new SqliteAnswerWriter(worker, new SqliteExamWriter(worker));
		var answerFile = answers.findAnswerFile(booklet);
		answers.insertAnswer(partA, "Multipart contributor answer",
				List.of(new AnswerRegion(answerFile, 1, 0.1, 0.2, 0.7, 0.3)));
		var workerSnapshots = new SqlitePortableContentRepository(worker);
		var expectedSource = workerSnapshots.snapshot(EntityType.SOURCE_QUESTION, partA.getSourceQuestion().getId())
				.record();
		assertEquals(expectedStatus.name(), expectedSource.values().path("shared_context_status").asText());
		Path archive = directory.resolve("multipart-" + expectedStatus.name() + ".examwork");
		new ContributionExporter(worker, new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), archive);
		var intake = new MasterContributionIntake(master);
		UUID packageId = intake.receive(archive).received().packageId();
		var proposals = intake.proposedChanges(packageId);
		var sourceProposal = proposals.stream().filter(record -> "SOURCE_QUESTION".equals(record.recordType()))
				.findFirst().orElseThrow();
		assertEquals(expectedSource.recordId(), sourceProposal.recordId());
		assertEquals(expectedSource.values(), sourceProposal.values());
		assertEquals(withSharedContext ? 5 : 4, proposals.size());
		var review = new MasterContributionDecisionLedger(master).recordMerge(packageId);
		var coordinator = new MasterContributionApplicationCoordinator(master);
		var layout = new ManagedDataLayout(directory.resolve("coordinator"));

		// This is the operation that previously failed because
		// the Source Question was persisted with UNKNOWN.
		var result = coordinator.execute(review.reviewId(), archive, layout);
		assertFalse(result.duplicate());
		assertEquals(proposals.size(), result.outcomes().size());
		assertTrue(result.outcomes().stream()
				.allMatch(outcome -> outcome.outcome() == MasterContributionApplicationCoordinator.Outcome.APPLIED));
		var questions = new SqliteQuestionRepository(master).findAll();
		var appliedA = questions.stream().filter(question -> "2a".equals(question.getQuestionCode())).findFirst()
				.orElseThrow();
		var appliedB = questions.stream().filter(question -> "2b".equals(question.getQuestionCode())).findFirst()
				.orElseThrow();
		assertTrue(appliedA.hasSourceQuestion());
		assertTrue(appliedB.hasSourceQuestion());
		assertEquals(appliedA.getSourceQuestion().getId(), appliedB.getSourceQuestion().getId());
		assertEquals(expectedStatus, appliedA.getSourceQuestion().getSharedContextStatus());
		assertEquals(expectedStatus, appliedB.getSourceQuestion().getSharedContextStatus());
		var actualSource = new SqlitePortableContentRepository(master)
				.snapshot(EntityType.SOURCE_QUESTION, appliedA.getSourceQuestion().getId()).record();
		assertEquals(expectedSource.values(), actualSource.values());
		assertEquals(withSharedContext, appliedA.hasSharedContext());
		assertEquals(withSharedContext, appliedB.hasSharedContext());
		if (withSharedContext) {
			assertEquals(appliedA.getSharedContext().getId(), appliedB.getSharedContext().getId());
		}
		assertNotNull(appliedA.getAnswer());
		assertEquals("Multipart contributor answer", appliedA.getAnswer().getAnswerText());
		assertEquals(1, appliedA.getAnswer().getRegions().size());
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(master).find(fixture.assignmentId()).orElseThrow().state());

		// Replaying the completed application must not duplicate
		// the Source Question, its constituent Questions or Answer.
		var replay = coordinator.execute(review.reviewId());
		assertTrue(replay.duplicate());
		assertEquals(result.outcomes(), replay.outcomes());
		assertEquals(questions.size(), new SqliteQuestionRepository(master).findAll().size());
		master.verifySchema();
		master.verifyIntegrity();
	}

	@Test
	void masterApplicationPreventsCoordinatorEditBetweenReviewAndApply() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Contributor proposal", "apply-stale.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		ExchangeRecord proposal = intake.proposedChanges(packageId).getFirst();
		var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId,
				Map.of(key, MasterContributionDecisionLedger.Choice.QUEUE_APPLY),
				"Review before attempted coordinator edit");

		// A later ordinary coordinator edit cannot invalidate the
		// outstanding baseline or override the approved contribution.
		assertThrows(SQLException.class, () -> execute(fixture.master(), """
				UPDATE questions
				SET question_text = 'Later coordinator correction'
				WHERE id = 81
				"""));
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		MasterContributionApplicationCoordinator coordinator = new MasterContributionApplicationCoordinator(
				fixture.master());
		var result = coordinator.execute(review.reviewId());
		assertFalse(result.duplicate());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertEquals("Contributor proposal", questionTextForCode(fixture.master(), "2"));
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterApplicationRecordsRejectionWithoutMasterMutation() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Unwanted contributor content", "apply-reject.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		ExchangeRecord proposal = intake.proposedChanges(packageId).getFirst();
		var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId,
				Map.of(key, MasterContributionDecisionLedger.Choice.REJECT), "Content is not required");
		MasterContributionApplicationCoordinator coordinator = new MasterContributionApplicationCoordinator(
				fixture.master());
		var result = coordinator.execute(review.reviewId());
		var outcome = result.outcomes().getFirst();
		assertEquals(MasterContributionApplicationCoordinator.Outcome.REJECTED, outcome.outcome());
		assertNull(outcome.resultingRevisionId());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertEquals(1, intake.proposedChanges(packageId).size());
		assertEquals(result, coordinator.find(review.reviewId()).orElseThrow());
	}

	@Test
	void masterApplicationRefusesSecondContributorSubmission() throws Exception {
		Fixture fixture = fixture();
		Path firstArchive = publish(fixture, "One final contributor submission", "competing-first.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(firstArchive).received().packageId();
		ExchangeRecord proposed = intake.proposedChanges(packageId).getFirst();
		var key = new MasterContributionDecisionLedger.RecordKey(proposed.recordType(), proposed.recordId());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId,
				Map.of(key, MasterContributionDecisionLedger.Choice.QUEUE_APPLY), "Accept the only valid contribution");

		// An additional contribution cannot be published for this assignment.
		assertThrows(IllegalStateException.class,
				() -> new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
						.export(fixture.assignmentId(), directory.resolve("competing-second.examwork")));
		assertEquals(MasterContributionIntake.IntakeStatus.READY_FOR_REVIEW,
				intake.find(packageId).orElseThrow().status());
		var applied = new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId());
		assertEquals(MasterContributionApplicationCoordinator.Outcome.APPLIED, applied.outcomes().getFirst().outcome());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertEquals("One final contributor submission", questionTextForCode(fixture.master(), "2"));
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterApplicationRejectsUnjustifiedIdenticalSkip() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Already accepted content", "apply-identical.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		assertThrows(SQLException.class, () -> execute(fixture.master(), """
				UPDATE questions
				SET question_text = 'Already accepted content'
				WHERE id = 81
				"""));
		ExchangeRecord proposal = intake.proposedChanges(packageId).getFirst();
		var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());

		// A skip is valid only when the current master content
		// genuinely matches the proposal. The locked baseline does not.
		assertThrows(IllegalArgumentException.class,
				() -> new MasterContributionDecisionLedger(fixture.master()).record(packageId,
						Map.of(key, MasterContributionDecisionLedger.Choice.SKIP_IDENTICAL),
						"Claiming content was already accepted"));
		assertEquals("Biology question", masterQuestionText(fixture.master()));
	}

	@Test
	void masterApplicationRequiresVerifiedArchiveForContentParts() throws Exception {
		Fixture fixture = fixture();
		Path archive = publishNewContributorImage(fixture, "verified-new-content-parts.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		Map<MasterContributionDecisionLedger.RecordKey, MasterContributionDecisionLedger.Choice> choices = new HashMap<>();
		for (ExchangeRecord proposal : intake.proposedChanges(packageId)) {
			choices.put(new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId()),
					MasterContributionDecisionLedger.Choice.QUEUE_APPLY);
		}
		assertEquals(2, choices.size());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId, choices,
				"Approve new Question with ordered image content");
		var coordinator = new MasterContributionApplicationCoordinator(fixture.master());

		// The scalar-only path cannot apply image content without
		// verified binary evidence from the received archive.
		SQLException failure = assertThrows(SQLException.class, () -> coordinator.execute(review.reviewId()));
		assertTrue(failure.getMessage().contains("Prepared Question image set differs from review"),
				failure.getMessage());
		assertTrue(coordinator.find(review.reviewId()).isEmpty());
		assertNull(questionTextForCode(fixture.master(), "2"));
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());

		// The same review can succeed with its verified archive.
		var result = coordinator.execute(review.reviewId(), archive,
				new ManagedDataLayout(directory.resolve("coordinator")));
		assertFalse(result.duplicate());
		assertEquals(2, result.outcomes().size());
		assertTrue(result.outcomes().stream()
				.allMatch(outcome -> outcome.outcome() == MasterContributionApplicationCoordinator.Outcome.APPLIED));
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT
						    question.question_code,
						    part.content_order,
						    part.content_type,
						    part.region_order,
						    part.image_id
						FROM question_content_parts part
						JOIN questions question
						  ON question.id = part.question_id
						""")) {
			assertTrue(rows.next());
			assertEquals("2", rows.getString("question_code"));
			assertEquals(0, rows.getInt("content_order"));
			assertEquals("IMAGE", rows.getString("content_type"));
			assertNull(rows.getObject("region_order"));
			assertNotNull(rows.getObject("image_id"));
			assertFalse(rows.next());
		}
		assertEquals("Biology question", questionTextForCode(fixture.master(), "1"));
		assertEquals("Contributor Question with image", questionTextForCode(fixture.master(), "2"));
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterApplicationRollsBackDependentInsertFailure() throws Exception {
		Fixture fixture = fixture();
		addNewContributorQuestionAndAnswer(fixture);
		Path archive = directory.resolve("rollback-question-answer.examwork");
		new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), archive);
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		var review = new MasterContributionDecisionLedger(fixture.master()).recordMerge(packageId);

		// Force failure only when the newly approved Answer reaches
		// the actual master INSERT. This tests transactional rollback
		// rather than archive-preflight rejection.
		execute(fixture.master(), """
				CREATE TRIGGER trg_test_reject_new_answer
				BEFORE INSERT ON answers
				BEGIN
				    SELECT RAISE(
				        ABORT,
				        'Injected Answer insert failure'
				    );
				END;
				""");
		MasterContributionApplicationCoordinator coordinator = new MasterContributionApplicationCoordinator(
				fixture.master());
		assertThrows(SQLException.class, () -> coordinator.execute(review.reviewId()));
		assertTrue(coordinator.find(review.reviewId()).isEmpty());
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT COUNT(*)
						FROM questions
						WHERE question_code = '2'
						""")) {
			assertTrue(rows.next());
			assertEquals(0, rows.getInt(1));
		}
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT COUNT(*)
						FROM master_contribution_write_permits
						""")) {
			assertTrue(rows.next());
			assertEquals(0, rows.getInt(1));
		}
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterApplicationRollsBackMixedContentInsertionFailure() throws Exception {
		Fixture fixture = fixture();

		// Create a new contributor-owned Question 2.
		// The issued Question 1 must remain unchanged.
		execute(fixture.contributor(), """
				INSERT INTO questions (
				    booklet_id,
				    classification_node_id,
				    question_code,
				    question_text,
				    marks,
				    shared_context_capture_required,
				    response_type,
				    source_capture_required
				)
				SELECT
				    booklet_id,
				    classification_node_id,
				    '2',
				    'Content that must roll back',
				    marks,
				    shared_context_capture_required,
				    response_type,
				    source_capture_required
				FROM questions
				WHERE question_code = '1'
				""");

		// Add the PDF region to Question 2, never Question 1.
		execute(fixture.contributor(), """
				INSERT INTO question_regions (
				    question_id,
				    region_order,
				    booklet_id,
				    page_number,
				    x, y, width, height
				)
				SELECT
				    id, 0, booklet_id, 1,
				    0.1, 0.1, 0.4, 0.4
				FROM questions
				WHERE question_code = '2'
				""");
		execute(fixture.contributor(), """
				INSERT INTO question_content_parts (
				    question_id,
				    content_order,
				    content_type,
				    region_order,
				    image_id
				)
				SELECT
				    id, 0, 'PDF_REGION', 0, NULL
				FROM questions
				WHERE question_code = '2'
				""");
		assertEquals("Biology question", masterQuestionText(fixture.contributor()));
		Path archive = directory.resolve("mixed-content-rollback.examwork");

		// Export directly. The old publish() helper must not be used.
		new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), archive);
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		List<ExchangeRecord> proposed = intake.proposedChanges(packageId);
		assertEquals(1, proposed.size());
		assertEquals("QUESTION", proposed.getFirst().recordType());
		assertNull(proposed.getFirst().baselineRevisionId());
		ExchangeRecord proposal = proposed.getFirst();
		var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId,
				Map.of(key, MasterContributionDecisionLedger.Choice.QUEUE_APPLY),
				"Test atomic rollback of new Question content");

		// Inject a failure during the new Question's content insertion.
		execute(fixture.master(), """
				CREATE TRIGGER test_reject_contribution_content_part
				BEFORE INSERT ON question_content_parts
				BEGIN
				    SELECT RAISE(
				        ABORT,
				        'Injected mixed-content insertion failure'
				    );
				END
				""");
		assertThrows(SQLException.class, () -> new MasterContributionApplicationCoordinator(fixture.master())
				.execute(review.reviewId(), archive, new ManagedDataLayout(directory.resolve("coordinator"))));

		// The original coordinator-owned Question is unchanged.
		assertEquals("Biology question", masterQuestionText(fixture.master()));

		// The new Question and its content must not be partially committed.
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT
						    (SELECT COUNT(*)
						     FROM questions
						     WHERE question_code = '2'),
						    (SELECT COUNT(*)
						     FROM question_regions),
						    (SELECT COUNT(*)
						     FROM question_content_parts),
						    (SELECT COUNT(*)
						     FROM contribution_application_results)
						""")) {
			assertTrue(rows.next());
			assertEquals(0, rows.getInt(1));
			assertEquals(0, rows.getInt(2));
			assertEquals(0, rows.getInt(3));
			assertEquals(0, rows.getInt(4));
		}
		assertTrue(new MasterContributionApplicationCoordinator(fixture.master()).find(review.reviewId()).isEmpty());

		// Failed application must not close or unlock the assignment.
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterApplicationRollsBackNewImageAndQuestionOnContentFailure() throws Exception {
		Fixture fixture = fixture();
		Path archive = publishNewContributorImage(fixture, "new-image-rollback.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		Map<MasterContributionDecisionLedger.RecordKey, MasterContributionDecisionLedger.Choice> choices = new HashMap<>();
		for (ExchangeRecord proposal : intake.proposedChanges(packageId)) {
			choices.put(new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId()),
					MasterContributionDecisionLedger.Choice.QUEUE_APPLY);
		}
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId, choices,
				"Rollback an approved PNG import on failure");

		// The image has already been inserted by the time the
		// Question content part is written. This forces an error
		// after the binary database mutation has begun.
		execute(fixture.master(), """
				CREATE TRIGGER test_reject_new_image_content_part
				BEFORE INSERT ON question_content_parts
				BEGIN
				    SELECT RAISE(
				        ABORT,
				        'Injected image content-part failure'
				    );
				END
				""");
		SQLException failure = assertThrows(SQLException.class,
				() -> new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId(), archive,
						new ManagedDataLayout(directory.resolve("coordinator"))));
		assertTrue(failure.getMessage().contains("Injected image content-part failure"), failure.getMessage());
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet result = statement.executeQuery("""
						SELECT
						    (SELECT COUNT(*) FROM question_images),
						    (SELECT COUNT(*) FROM question_content_parts),
						    (SELECT COUNT(*)
						     FROM contribution_application_results),
						    (SELECT COUNT(*)
						     FROM contribution_application_entity_mappings)
						""")) {
			assertTrue(result.next());
			assertEquals(0, result.getInt(1));
			assertEquals(0, result.getInt(2));
			assertEquals(0, result.getInt(3));
			assertEquals(0, result.getInt(4));
		}
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertTrue(new MasterContributionApplicationCoordinator(fixture.master()).find(review.reviewId()).isEmpty());
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterApplicationValidatesSourceQuestionAndRetriesAfterRollback() throws Exception {
		Fixture fixture = fixture();
		var worker = fixture.contributor();
		var master = fixture.master();
		var existing = new SqliteQuestionRepository(worker).findAll().stream()
				.filter(question -> "1".equals(question.getQuestionCode())).findFirst().orElseThrow();
		var booklet = existing.getBooklet();
		var captured = new SqliteQuestionCaptureService(worker)
				.save(new SqliteQuestionCaptureService.Request(SqliteQuestionCaptureService.Operation.NEW, booklet,
						null, "2a", 2, List.of(new QuestionRegion(booklet, 1, 0.1, 0.2, 0.7, 0.3)),
						existing.getClassification(), QuestionResponseType.WRITTEN_RESPONSE, null, null, false));
		assertEquals(SharedContextStatus.NONE, captured.getSourceQuestion().getSharedContextStatus());
		Path archive = directory.resolve("multipart-retry.examwork");
		new ContributionExporter(worker, new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), archive);
		var intake = new MasterContributionIntake(master);
		UUID packageId = intake.receive(archive).received().packageId();
		var proposal = intake.proposedChanges(packageId).stream()
				.filter(record -> "SOURCE_QUESTION".equals(record.recordType())).findFirst().orElseThrow();
		var review = new MasterContributionDecisionLedger(master).recordMerge(packageId);
		var decision = review.decisions().stream()
				.filter(candidate -> candidate.key().recordId().equals(proposal.recordId())).findFirst().orElseThrow();
		var writer = new MasterContributionGraphWriter(master);
		long examId = new SqliteQuestionRepository(master).findAll().getFirst().getExam().getId();
		try (Connection connection = master.openConnection()) {
			connection.setAutoCommit(false);
			try {

				// Reproduce the application transaction prerequisite
				// normally established by the application coordinator.
				try (PreparedStatement statement = connection.prepareStatement("""
						INSERT INTO contribution_application_batches (
						    review_id,
						    package_id,
						    completed_at
						) VALUES (?, ?, ?)
						""")) {
					statement.setString(1, review.reviewId().toString());
					statement.setString(2, packageId.toString());
					statement.setString(3, Instant.now().toString());
					assertEquals(1, statement.executeUpdate());
				}

				// Exercise invalid values without modifying the genuine
				// contribution archive or recorded review evidence.
				for (String invalid : List.of("missing", "null", "number", "blank", "invalid")) {
					ObjectNode values = (ObjectNode) proposal.values();
					switch (invalid) {
					case "missing" -> values.remove("shared_context_status");
					case "null" -> values.putNull("shared_context_status");
					case "number" -> values.put("shared_context_status", 1);
					case "blank" -> values.put("shared_context_status", "");
					case "invalid" -> values.put("shared_context_status", "INVALID");
					}
					var malformed = new ExchangeRecord(proposal.recordVersion(), proposal.recordType(),
							proposal.recordId(), proposal.revisionId(), proposal.baselineRevisionId(), values);
					SQLException failure = assertThrows(SQLException.class,
							() -> writer.apply(connection, review.reviewId(), examId, decision, malformed, Map.of()));
					assertTrue(failure.getMessage().contains("shared_context_status"), failure.getMessage());
				}

				// Explicit null must not compare equal to an absent field.
				ObjectNode values = (ObjectNode) proposal.values();
				values.putNull("unexpected_field");
				var mismatched = new ExchangeRecord(proposal.recordVersion(), proposal.recordType(),
						proposal.recordId(), proposal.revisionId(), proposal.baselineRevisionId(), values);
				SQLException failure = assertThrows(SQLException.class,
						() -> writer.apply(connection, review.reviewId(), examId, decision, mismatched, Map.of()));
				String message = failure.getMessage();
				assertTrue(message.contains("Applied graph differs from approved portable content"), message);
				assertTrue(message.contains("Record type: SOURCE_QUESTION"), message);
				assertTrue(message.contains(proposal.recordId().toString()), message);
				assertTrue(message.contains("Differing fields: unexpected_field"), message);
			} finally {

				// Roll back both the test application batch and any
				// graph mutations before testing the real coordinator.
				connection.rollback();
			}
		}
		assertEquals(0, count(master, "SELECT COUNT(*) FROM source_questions"));
		assertEquals(0, count(master, "SELECT COUNT(*) FROM contribution_application_batches"));

		// Force failure after the Source Question has been inserted,
		// when its dependent Question is about to be persisted.
		execute(master, """
				CREATE TRIGGER trg_test_reject_multipart_question
				BEFORE INSERT ON questions
				WHEN NEW.question_code = '2a'
				    AND EXISTS (
				        SELECT 1
				        FROM source_questions
				        WHERE id = NEW.source_question_id
				    )
				BEGIN
				    SELECT RAISE(
				        ABORT,
				        'Injected multipart Question insert failure'
				    );
				END;
				""");
		var coordinator = new MasterContributionApplicationCoordinator(master);
		var layout = new ManagedDataLayout(directory.resolve("coordinator"));
		byte[] originalArchive = Files.readAllBytes(archive);
		try {
			SQLException failure = assertThrows(SQLException.class,
					() -> coordinator.execute(review.reviewId(), archive, layout));
			assertTrue(failure.getMessage().contains("Injected multipart Question insert failure"),
					failure.getMessage());
			assertTrue(coordinator.find(review.reviewId()).isEmpty());
			assertEquals(0, count(master, "SELECT COUNT(*) FROM source_questions"));
			assertEquals(0, count(master, """
					SELECT COUNT(*)
					FROM questions
					WHERE question_code = '2a'
					"""));
			assertEquals(0, count(master, """
					SELECT COUNT(*)
					FROM contribution_application_batches
					"""));
			assertEquals(0, count(master, """
					SELECT COUNT(*)
					FROM contribution_application_results
					"""));
			assertEquals(0, count(master, """
					SELECT COUNT(*)
					FROM master_contribution_graph_permits
					"""));
			assertEquals(0, count(master, """
					SELECT COUNT(*)
					FROM master_contribution_write_permits
					"""));
			assertEquals(0, count(master, """
					SELECT COUNT(*)
					FROM master_contribution_region_permits
					"""));
			assertEquals(WorkAssignmentLedger.State.ACTIVE,
					new WorkAssignmentLedger(master).find(fixture.assignmentId()).orElseThrow().state());
			assertEquals(1, count(master, """
					SELECT COUNT(*)
					FROM exam_work_assignment_exam_locks
					"""));
			assertArrayEquals(originalArchive, Files.readAllBytes(archive));
		} finally {
			execute(master, "DROP TRIGGER trg_test_reject_multipart_question");
		}

		// Retry the original contribution after removing only
		// the deliberately injected test failure.
		assertTrue(intake.receive(archive).duplicate());
		var result = coordinator.execute(review.reviewId(), archive, layout);
		assertFalse(result.duplicate());
		assertTrue(result.outcomes().stream()
				.allMatch(outcome -> outcome.outcome() == MasterContributionApplicationCoordinator.Outcome.APPLIED));
		assertEquals(1, count(master, "SELECT COUNT(*) FROM source_questions"));
		assertEquals(1, count(master, """
				SELECT COUNT(*)
				FROM source_questions
				WHERE shared_context_status = 'NONE'
				"""));
		assertEquals(1, count(master, """
				SELECT COUNT(*)
				FROM questions
				WHERE question_code = '2a'
				"""));
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(master).find(fixture.assignmentId()).orElseThrow().state());
		assertEquals(0, count(master, """
				SELECT COUNT(*)
				FROM exam_work_assignment_exam_locks
				"""));
		assertTrue(coordinator.execute(review.reviewId()).duplicate());
		assertEquals(1, count(master, "SELECT COUNT(*) FROM source_questions"));
		assertArrayEquals(originalArchive, Files.readAllBytes(archive));
		master.verifySchema();
		master.verifyIntegrity();
	}

	@Test
	void masterApplicationWithChangedPdfRollsBackAndStaysLocked() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Contributor PDF-dependent work", "pdf-conflict.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		ExchangeRecord proposal = intake.proposedChanges(packageId).getFirst();
		var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId,
				Map.of(key, MasterContributionDecisionLedger.Choice.QUEUE_APPLY), "Reviewed before PDF conflict");
		Files.writeString(directory.resolve("coordinator").resolve("subjects/Biology/exams/answers.pdf"),
				"Externally changed Answer source");
		MasterContributionApplicationCoordinator coordinator = new MasterContributionApplicationCoordinator(
				fixture.master());
		assertThrows(IOException.class, () -> coordinator.execute(review.reviewId(), archive,
				new ManagedDataLayout(directory.resolve("coordinator"))));
		assertTrue(coordinator.find(review.reviewId()).isEmpty());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterApplicationWithVerifiedArchiveCommitsAndUnlocks() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Verified contributor change", "verified-application.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		var review = new MasterContributionDecisionLedger(fixture.master()).recordMerge(packageId);
		MasterContributionApplicationCoordinator coordinator = new MasterContributionApplicationCoordinator(
				fixture.master());
		var result = coordinator.execute(review.reviewId(), archive,
				new ManagedDataLayout(directory.resolve("coordinator")));
		assertFalse(result.duplicate());
		assertEquals(MasterContributionApplicationCoordinator.Outcome.APPLIED, result.outcomes().getFirst().outcome());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertEquals("Verified contributor change", questionTextForCode(fixture.master(), "2"));
		WorkAssignmentLedger ledger = new WorkAssignmentLedger(fixture.master());
		var assignment = ledger.find(fixture.assignmentId()).orElseThrow();
		assertEquals(WorkAssignmentLedger.State.COMPLETE, assignment.state());
		assertTrue(ledger.findActiveForExam(assignment.examPortableId()).isEmpty());

		// Replay does not require the received archive once a
		// complete application and closure have been committed.
		Files.delete(archive);
		var replay = coordinator.execute(review.reviewId());
		assertTrue(replay.duplicate());
		assertEquals(result.outcomes(), replay.outcomes());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterAppliesReviewedSharedContextAndQuestionReference() throws Exception {
		Fixture fixture = fixture();
		Path archive = publishNewContributorContext(fixture, "applied-context-return.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		Map<MasterContributionDecisionLedger.RecordKey, MasterContributionDecisionLedger.Choice> choices = new HashMap<>();
		for (ExchangeRecord proposal : intake.proposedChanges(packageId)) {
			choices.put(new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId()),
					MasterContributionDecisionLedger.Choice.QUEUE_APPLY);
		}
		assertEquals(2, choices.size());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId, choices,
				"Approve Shared Context and linked Question");
		var result = new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId(), archive,
				new ManagedDataLayout(directory.resolve("coordinator")));
		assertFalse(result.duplicate());
		assertEquals(2, result.outcomes().size());
		assertTrue(result.outcomes().stream()
				.allMatch(outcome -> outcome.outcome() == MasterContributionApplicationCoordinator.Outcome.APPLIED));
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT context.context_label,
						       question.shared_context_id,
						       image.image_png
						FROM questions question
						JOIN shared_question_contexts context
						  ON context.id = question.shared_context_id
						JOIN shared_question_context_images image
						  ON image.shared_context_id = context.id
						 AND image.image_order = 0
						WHERE question.question_code = '2'
						""")) {
			assertTrue(rows.next());
			assertEquals("Imported shared image", rows.getString("context_label"));
			assertTrue(rows.getLong("shared_context_id") > 0);
			assertNotNull(rows.getBytes("image_png"));
			assertFalse(rows.next());
		}
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		var replay = new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId());
		assertTrue(replay.duplicate());
		assertEquals(result.outcomes(), replay.outcomes());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterImportsNewImageWithoutChangingIssuedImageIdentity() throws Exception {
		Fixture fixture = fixture(true);
		byte[] originalPng = Base64.getDecoder().decode(
				"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwC" + "AAAAC0lEQVR42mP8/x8AAwMCAO3Ry8UAAAAASUVORK5CYII=");
		byte[] newPng = Base64.getDecoder().decode(
				"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1Pe" + "AAAADElEQVR4nGOQ67kEAAJIAX1YW9a6AAAAAElFTkSuQmCC");
		var identities = new SqlitePortableIdentityRepository(fixture.master());
		var originalIdentity = identities.findByLocalId(EntityType.QUESTION_IMAGE, 151L).orElseThrow();
		Path archive = publishNewContributorImage(fixture, "new-image-with-issued-image-preserved.examwork", newPng);
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		Map<MasterContributionDecisionLedger.RecordKey, MasterContributionDecisionLedger.Choice> choices = new HashMap<>();
		for (ExchangeRecord proposal : intake.proposedChanges(packageId)) {
			assertNull(proposal.baselineRevisionId());
			choices.put(new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId()),
					MasterContributionDecisionLedger.Choice.QUEUE_APPLY);
		}
		assertEquals(2, choices.size());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId, choices,
				"Approve new image without modifying issued image");
		var result = new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId(), archive,
				new ManagedDataLayout(directory.resolve("coordinator")));
		assertFalse(result.duplicate());
		assertEquals(2, result.outcomes().size());
		assertTrue(result.outcomes().stream()
				.allMatch(outcome -> outcome.outcome() == MasterContributionApplicationCoordinator.Outcome.APPLIED));
		long newImageId;
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT
						    question.question_code,
						    image.id,
						    image.image_png
						FROM question_images image
						JOIN questions question
						  ON question.id = image.question_id
						ORDER BY question.question_code
						""")) {

			// Question 1 retains its original image.
			assertTrue(rows.next());
			assertEquals("1", rows.getString("question_code"));
			assertEquals(151L, rows.getLong("id"));
			assertArrayEquals(originalPng, rows.getBytes("image_png"));

			// Question 2 receives its own newly captured image.
			assertTrue(rows.next());
			assertEquals("2", rows.getString("question_code"));
			newImageId = rows.getLong("id");
			assertNotEquals(151L, newImageId);
			assertArrayEquals(newPng, rows.getBytes("image_png"));
			assertFalse(rows.next());
		}
		var retainedIdentity = identities.findByLocalId(EntityType.QUESTION_IMAGE, 151L).orElseThrow();
		var newIdentity = identities.findByLocalId(EntityType.QUESTION_IMAGE, newImageId).orElseThrow();

		// The issued image must retain both its identity and revision.
		assertEquals(originalIdentity.portableId(), retainedIdentity.portableId());
		assertEquals(originalIdentity.revisionId(), retainedIdentity.revisionId());
		assertNotEquals(originalIdentity.portableId(), newIdentity.portableId());
		assertEquals("Biology question", questionTextForCode(fixture.master(), "1"));
		assertEquals("Contributor Question with image", questionTextForCode(fixture.master(), "2"));
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
		fixture.contributor().verifyIntegrity();
	}

	@Test
	void masterRegionImportRollsBackOnInsertionFailure() throws Exception {
		Fixture fixture = fixture();

		// Create contributor-owned Question 2 and its Answer.
		// Issued Question 1 and its Answer must remain immutable.
		addNewContributorQuestionAndAnswer(fixture);
		execute(fixture.contributor(), """
				INSERT INTO answer_regions (
				    answer_id,
				    region_order,
				    answer_file_id,
				    page_number,
				    x, y, width, height
				)
				SELECT
				    answer.id,
				    0,
				    booklet.answer_file_id,
				    1,
				    0.1, 0.1, 0.4, 0.4
				FROM answers answer
				JOIN questions question
				  ON question.id = answer.question_id
				JOIN exam_booklets booklet
				  ON booklet.id = question.booklet_id
				WHERE question.question_code = '2'
				""");
		Path archive = directory.resolve("rollback-region-return.examwork");
		new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), archive);
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		Map<MasterContributionDecisionLedger.RecordKey, MasterContributionDecisionLedger.Choice> choices = new HashMap<>();
		for (ExchangeRecord proposed : intake.proposedChanges(packageId)) {
			choices.put(new MasterContributionDecisionLedger.RecordKey(proposed.recordType(), proposed.recordId()),
					MasterContributionDecisionLedger.Choice.QUEUE_APPLY);
		}
		assertEquals(2, choices.size());
		assertTrue(choices.keySet().stream().anyMatch(key -> "QUESTION".equals(key.recordType())));
		assertTrue(choices.keySet().stream().anyMatch(key -> "ANSWER".equals(key.recordType())));
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId, choices,
				"Test atomic new Answer PDF-region rollback");

		// Fail during insertion of the approved new Answer region.
		// The earlier Question and Answer inserts must roll back.
		execute(fixture.master(), """
				CREATE TRIGGER trg_test_fail_answer_region
				BEFORE INSERT ON answer_regions
				BEGIN
				    SELECT RAISE(
				        ABORT,
				        'Injected PDF-region insertion failure'
				    );
				END;
				""");
		MasterContributionApplicationCoordinator coordinator = new MasterContributionApplicationCoordinator(
				fixture.master());
		SQLException failure = assertThrows(SQLException.class, () -> coordinator.execute(review.reviewId(), archive,
				new ManagedDataLayout(directory.resolve("coordinator"))));
		assertTrue(failure.getMessage().contains("Injected PDF-region insertion failure"), failure.getMessage());
		assertTrue(coordinator.find(review.reviewId()).isEmpty());

		// No part of Question 2 or its Answer may survive.
		assertNull(questionTextForCode(fixture.master(), "2"));
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT COUNT(*)
						FROM answers
						""")) {
			assertTrue(rows.next());
			assertEquals(1, rows.getInt(1));
		}
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT COUNT(*)
						FROM answer_regions
						""")) {
			assertTrue(rows.next());
			assertEquals(0, rows.getInt(1));
		}

		// Transaction-scoped mutation permits must also roll back.
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT
						    (SELECT COUNT(*)
						     FROM master_contribution_write_permits)
						  + (SELECT COUNT(*)
						     FROM master_contribution_region_permits)
						""")) {
			assertTrue(rows.next());
			assertEquals(0, rows.getInt(1));
		}
		assertEquals("Biology question", questionTextForCode(fixture.master(), "1"));
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@Test
	void reviewedQuestionChangeInvalidatesOnlyAffectedBookletReview() throws Exception {
		Fixture fixture = fixture(false, true);

		// Neither reviewed Booklet may be changed by ordinary master SQL.
		assertThrows(SQLException.class, () -> execute(fixture.master(), """
				DELETE FROM booklet_applicability_reviews
				WHERE booklet_id = 62
				"""));
		Path contribution = publish(fixture, "Changed Question requiring a fresh applicability review",
				"booklet-review-invalidation.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(contribution).received().packageId();
		Map<MasterContributionDecisionLedger.RecordKey, MasterContributionDecisionLedger.Choice> choices = new HashMap<>();
		for (ExchangeRecord proposal : intake.proposedChanges(packageId)) {
			var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());
			choices.put(key,
					"QUESTION".equals(proposal.recordType()) ? MasterContributionDecisionLedger.Choice.QUEUE_APPLY
							: MasterContributionDecisionLedger.Choice.REJECT);
		}
		assertTrue(choices.keySet().stream().anyMatch(key -> "QUESTION".equals(key.recordType())));
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId, choices,
				"Apply Question and invalidate stale Booklet review");
		var result = new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId());
		assertFalse(result.duplicate());
		assertTrue(result.outcomes().stream().anyMatch(outcome -> "QUESTION".equals(outcome.key().recordType())
				&& outcome.outcome() == MasterContributionApplicationCoordinator.Outcome.APPLIED));
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT booklet_id
						FROM booklet_applicability_reviews
						ORDER BY booklet_id
						""")) {

			// Paper 1 was materially changed. Its earlier review is stale.
			// Paper 2 remains reviewed because its content was unchanged.
			assertTrue(rows.next());
			assertEquals(62, rows.getLong(1));
			assertFalse(rows.next());
		}
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}
}
