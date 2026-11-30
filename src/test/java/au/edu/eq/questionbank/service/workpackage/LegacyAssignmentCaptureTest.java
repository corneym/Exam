package au.edu.eq.questionbank.service.workpackage;

import static au.edu.eq.questionbank.service.workpackage.LegacyAssignmentCaptureFixture.question;
import static au.edu.eq.questionbank.service.workpackage.LegacyAssignmentCaptureFixture.request;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.model.AnswerRegion;
import au.edu.eq.questionbank.repository.assessment.SqliteAnswerWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteContributorBaselineWriteGuard;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionCaptureService;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableContentRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.service.workpackage.MasterContributionDecisionLedger.Choice;
import au.edu.eq.questionbank.service.workpackage.MasterContributionDecisionLedger.RecordKey;

class LegacyAssignmentCaptureTest {

	@TempDir
	Path directory;

	@Test
	void completesImportedPhysicsQuestionsAndReturnsContentAndAnswersToOriginalCoordinatorRecords() throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory);
		var worker = fixture.contributorDatabase();
		var source = fixture.database();
		var workerSnapshots = new SqlitePortableContentRepository(worker);
		var sourceSnapshots = new SqlitePortableContentRepository(source);
		var service = new SqliteQuestionCaptureService(worker);
		var sessions = new SqliteContributorAssignmentSessionRepository(worker);
		var baseline = sessions.readBaseline(fixture.assignment());
		var assignments = new WorkAssignmentLedger(source);
		var issuedBaseline = assignments.readBaseline(fixture.assignment());
		var completed = new HashMap<String, ExchangeRecord>();
		var masterIds = new HashMap<String, Long>();
		for (String code : List.of("6", "6a")) {
			var existing = question(worker, code);
			var original = question(source, code);
			masterIds.put(code, original.getId());
			var before = workerSnapshots.snapshot(EntityType.QUESTION, existing.getId()).record();
			var saved = service.save(request(existing));
			var after = workerSnapshots.snapshot(EntityType.QUESTION, saved.getId()).record();
			completed.put(code, after);
			assertEquals(existing.getId(), saved.getId());
			assertEquals(sourceSnapshots.snapshot(EntityType.QUESTION, original.getId()).record().recordId(),
					after.recordId());
			assertTrue(AssignedQuestionCompletion.permits(before, after));
			assertEquals(2, saved.getRegions().size());
			for (int i = 0; i < saved.getRegions().size(); i++) {
				var expected = request(existing).regions().get(i);
				var actual = saved.getRegions().get(i);
				assertEquals(expected.booklet().getId(), actual.booklet().getId());
				assertEquals(
						List.of(expected.pageNumber(), expected.x(), expected.y(), expected.width(), expected.height()),
						List.of(actual.pageNumber(), actual.x(), actual.y(), actual.width(), actual.height()));
			}
			assertEquals(existing.getClassification().getId(), saved.getClassification().getId());
			assertEquals(existing.getResponseType(), saved.getResponseType());
			assertEquals(existing.hasSourceQuestion(), saved.hasSourceQuestion());
			if (existing.hasSourceQuestion()) {
				assertEquals(existing.getSourceQuestion().getId(), saved.getSourceQuestion().getId());
			}
			assertEquals("2019", saved.getClassification().getSyllabusVersion().getName());
			assertThrows(IllegalStateException.class, () -> service.save(request(existing)));
		}
		assertEquals(3, new SqliteQuestionRepository(worker).findAll().size());
		var captured = question(worker, "6");
		var answers = new SqliteAnswerWriter(worker, new SqliteExamWriter(worker));
		var answerFile = answers.findAnswerFile(captured.getBooklet());
		var answer = answers.insertAnswer(captured, "Physics answer",
				List.of(new AnswerRegion(answerFile, 1, .1, .2, .7, .3)));
		var answerIdentity = workerSnapshots.snapshot(EntityType.ANSWER, answer.getId()).record().recordId();
		Path returned = directory.resolve("physics-return.examwork");
		assertArrayEquals(baseline.records(), sessions.readBaseline(fixture.assignment()).records());
		assertArrayEquals(baseline.assets(), sessions.readBaseline(fixture.assignment()).assets());
		new ContributionExporter(worker, new ManagedDataLayout(fixture.contributor().dataRoot()))
				.export(fixture.assignment(), returned);
		assertThrows(IllegalStateException.class, () -> service.save(request(captured)));
		var intake = new MasterContributionIntake(source);
		var received = intake.receive(returned);
		var changes = intake.proposedChanges(received.received().packageId());
		assertEquals(3, changes.size());

		// An identical delivery can resume review while the assignment is active.
		var pendingRetry = intake.receive(returned);
		assertTrue(pendingRetry.duplicate());
		assertEquals(received.received(), pendingRetry.received());
		var choices = new HashMap<RecordKey, Choice>();
		for (var change : changes) {
			choices.put(new RecordKey(change.recordType(), change.recordId()), Choice.QUEUE_APPLY);
		}
		var review = new MasterContributionDecisionLedger(source).record(received.received().packageId(), choices,
				"Accept initial legacy content and Answer");
		var application = new MasterContributionApplicationCoordinator(source);
		var appliedResult = application.execute(review.reviewId(), returned,
				new ManagedDataLayout(fixture.coordinator().dataRoot()));
		assertFalse(appliedResult.duplicate());
		for (String code : List.of("6", "6a")) {
			var master = question(source, code);
			var applied = sourceSnapshots.snapshot(EntityType.QUESTION, master.getId()).record();
			assertEquals(masterIds.get(code).longValue(), master.getId());
			assertEquals(completed.get(code).recordId(), applied.recordId());
			assertEquals(completed.get(code).values(), applied.values());
		}
		assertEquals(3, new SqliteQuestionRepository(source).findAll().size());
		try (var connection = source.openConnection(); var statement = connection.prepareStatement("""
				SELECT canonical_record_id, local_id FROM contribution_application_entity_mappings
				WHERE review_id = ? AND record_type = 'ANSWER' AND record_id = ?
				""")) {
			statement.setString(1, review.reviewId().toString());
			statement.setString(2, answerIdentity.toString());
			try (var mapping = statement.executeQuery()) {
				assertTrue(mapping.next());
				var masterAnswer = question(source, "6").getAnswer();
				assertEquals(masterAnswer.getId(), mapping.getLong("local_id"));
				assertEquals(sourceSnapshots.snapshot(EntityType.ANSWER, masterAnswer.getId()).record().recordId()
						.toString(), mapping.getString("canonical_record_id"));
				assertEquals("Physics answer", masterAnswer.getAnswerText());
				assertEquals(1, masterAnswer.getRegions().size());
			}
		}
		assertEquals(WorkAssignmentLedger.State.COMPLETE, assignments.find(fixture.assignment()).orElseThrow().state());

		// A completed assignment cannot receive another delivery, even of the same
		// archive. Rejection must preserve its receipt, proposals and applied result.
		var rejected = assertThrows(PackageFormatException.class, () -> intake.receive(returned));
		assertEquals("Contribution requires an active locally issued assignment with its Exam lock",
				rejected.getMessage());
		assertEquals(received.received(), intake.find(received.received().packageId()).orElseThrow());
		assertEquals(changes, intake.proposedChanges(received.received().packageId()));
		assertEquals(appliedResult, application.find(review.reviewId()).orElseThrow());
		assertArrayEquals(issuedBaseline.records(), assignments.readBaseline(fixture.assignment()).records());
		assertArrayEquals(issuedBaseline.assets(), assignments.readBaseline(fixture.assignment()).assets());

		// Replaying an already committed application returns its recorded outcome;
		// it is distinct from accepting another incoming Contribution.
		var replay = application.execute(review.reviewId(), returned,
				new ManagedDataLayout(fixture.coordinator().dataRoot()));
		assertTrue(replay.duplicate());
		assertEquals(appliedResult.outcomes(), replay.outcomes());
		assertEquals(appliedResult.completedAt(), replay.completedAt());
		assertEquals(3, new SqliteQuestionRepository(source).findAll().size());
		source.verifyIntegrity();
		worker.verifyIntegrity();
	}

	@Test
	void completionCannotChangeIssuedMetadataOrBypassLockedCoordinator() throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory);
		var worker = fixture.contributorDatabase();
		var existing = question(worker, "6");
		var original = request(existing);
		var changedMarks = new SqliteQuestionCaptureService.Request(original.operation(), original.booklet(), existing,
				original.questionCode(), original.marks() + 1, original.regions(), original.classification(),
				original.responseType(), null, null, false);
		assertThrows(IllegalStateException.class, () -> new SqliteQuestionCaptureService(worker).save(changedMarks));
		assertTrue(question(worker, "6").getContentParts().isEmpty());
		assertEquals(4, question(worker, "6").getMarks());
		assertThrows(IllegalStateException.class, () -> new SqliteQuestionCaptureService(fixture.database())
				.save(request(question(fixture.database(), "6"))));
		new SqliteContributorAssignmentSessionRepository(worker).clearActive();
		assertThrows(IllegalStateException.class, () -> new SqliteQuestionCaptureService(worker).save(original));
	}

	@Test
	void failedContentInsertRollsBackWithoutGrantingGeneralEditAuthority() throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory);
		var worker = fixture.contributorDatabase();
		var existing = question(worker, "6");
		var snapshots = new SqlitePortableContentRepository(worker);
		var before = snapshots.snapshot(EntityType.QUESTION, existing.getId()).record();
		try (var connection = worker.openConnection(); var statement = connection.createStatement()) {
			statement.execute("""
					CREATE TRIGGER fail_second_region BEFORE INSERT ON question_regions
					WHEN NEW.region_order = 1 BEGIN SELECT RAISE(ABORT, 'Injected second region failure'); END
					""");
		}
		var failure = assertThrows(IllegalStateException.class,
				() -> new SqliteQuestionCaptureService(worker).save(request(existing)));
		assertTrue(failure.getCause().getMessage().contains("Injected second region failure"));
		assertEquals(before, snapshots.snapshot(EntityType.QUESTION, existing.getId()).record());
		try (var connection = worker.openConnection()) {
			assertThrows(IllegalStateException.class, () -> new SqliteContributorBaselineWriteGuard()
					.requireMutable(connection, EntityType.QUESTION, existing.getId()));
		}
		assertFalse(question(worker, "10").getContentParts().isEmpty());
		assertThrows(IllegalStateException.class,
				() -> new SqliteQuestionCaptureService(worker).save(request(question(worker, "10"))));
		worker.verifyIntegrity();
	}
}
