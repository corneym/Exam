package au.edu.eq.questionbank.service.workpackage;

import static au.edu.eq.questionbank.service.workpackage.LegacyAssignmentCaptureFixture.question;
import static au.edu.eq.questionbank.service.workpackage.LegacyAssignmentCaptureFixture.request;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.node.ObjectNode;

import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.model.AnswerRegion;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.SharedContextStatus;
import au.edu.eq.questionbank.model.SharedQuestionContextRegion;
import au.edu.eq.questionbank.repository.assessment.SqliteAnswerWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteContributorBaselineWriteGuard;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionCaptureService;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteSharedContextCorrectionService;
import au.edu.eq.questionbank.repository.assessment.SqliteSharedQuestionContextRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableContentRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.SqliteCoordinatorExamLockRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.service.workpackage.MasterContributionDecisionLedger.Choice;
import au.edu.eq.questionbank.service.workpackage.MasterContributionDecisionLedger.RecordKey;

class LegacyAssignmentCaptureTest {

	@TempDir
	Path directory;

	@Test
	void automaticRelationshipRepairRespectsQuestionAuthorityAndCoordinatorLocks() throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory);
		var worker = fixture.contributorDatabase();
		var coordinator = fixture.database();
		var workerService = new SqliteQuestionCaptureService(worker);
		var coordinatorService = new SqliteQuestionCaptureService(coordinator);
		var issued = question(worker, "6a");
		var original = request(issued);
		assertFalse(workerService.canAutomaticallyRepairQuestionRelationships(issued));

		// The coordinator's copy is also protected while the
		// Exam remains assigned.
		assertFalse(coordinatorService.canAutomaticallyRepairQuestionRelationships(question(coordinator, "6a")));
		var newRequest = new SqliteQuestionCaptureService.Request(SqliteQuestionCaptureService.Operation.NEW,
				original.booklet(), null, "11", original.marks(), original.regions(), original.classification(),
				original.responseType(), null, null, false);
		var created = workerService.save(newRequest);
		assertTrue(workerService.canAutomaticallyRepairQuestionRelationships(created));

		// Completion of the issued body does not transfer metadata ownership.
		var completed = workerService.save(original);
		assertFalse(workerService.canAutomaticallyRepairQuestionRelationships(completed));

		// Closing the coordinator assignment restores ordinary
		// local correction authority.
		new WorkAssignmentLedger(coordinator).closeWithoutReturn(fixture.assignment(),
				"Verify restored coordinator repair authority");
		assertTrue(coordinatorService.canAutomaticallyRepairQuestionRelationships(question(coordinator, "6a")));

		// An inactive contributor cannot perform automatic repairs.
		new SqliteContributorAssignmentSessionRepository(worker).clearActive();
		assertFalse(workerService.canAutomaticallyRepairQuestionRelationships(completed));
		assertFalse(workerService.canAutomaticallyRepairQuestionRelationships(created));
		coordinator.verifyIntegrity();
		worker.verifyIntegrity();
	}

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
	void coordinatorCanCorrectOmittedSharedContextAfterContributionIncorporation() throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.createWithTwoUncapturedParts(directory);
		var worker = fixture.contributorDatabase();
		var coordinator = fixture.database();
		var workerSnapshots = new SqlitePortableContentRepository(worker);
		var coordinatorSnapshots = new SqlitePortableContentRepository(coordinator);
		var assignments = new WorkAssignmentLedger(coordinator);
		var issuedBaseline = assignments.readBaseline(fixture.assignment());
		var workerCapture = new SqliteQuestionCaptureService(worker);
		var originalA = question(worker, "6a");
		var originalB = question(worker, "6b");
		assertFalse(originalA.hasSharedContext());
		assertFalse(originalB.hasSharedContext());
		assertEquals(originalA.getSourceQuestion().getId(), originalB.getSourceQuestion().getId());
		var contextRegions = List.of(new SharedQuestionContextRegion(1, .1, .05, .7, .1));

		// Neither the worker nor the locked coordinator may
		// correct issued metadata while the assignment is active.
		assertThrows(IllegalStateException.class, () -> new SqliteSharedContextCorrectionService(worker)
				.captureNew(originalA.getId(), "Unauthorised worker context", contextRegions));
		assertThrows(IllegalStateException.class, () -> new SqliteSharedContextCorrectionService(coordinator)
				.captureNew(question(coordinator, "6a").getId(), "Premature coordinator correction", contextRegions));
		assertTrue(new SqliteSharedQuestionContextRepository(worker).findByBooklet(originalA.getBooklet()).isEmpty());
		assertTrue(new SqliteSharedQuestionContextRepository(coordinator)
				.findByBooklet(question(coordinator, "6a").getBooklet()).isEmpty());
		var completed = new HashMap<String, ExchangeRecord>();
		var coordinatorIds = new HashMap<String, Long>();

		// Complete only the issued Question bodies.
		for (String code : List.of("6a", "6b")) {
			var existing = question(worker, code);
			coordinatorIds.put(code, question(coordinator, code).getId());
			var before = workerSnapshots.snapshot(EntityType.QUESTION, existing.getId()).record();
			var saved = workerCapture.save(request(existing));
			var after = workerSnapshots.snapshot(EntityType.QUESTION, saved.getId()).record();
			assertTrue(AssignedQuestionCompletion.permits(before, after));
			assertEquals(existing.getId(), saved.getId());
			assertFalse(saved.hasSharedContext());
			completed.put(code, after);
		}

		// Capture an Answer independently of the missing context.
		var answers = new SqliteAnswerWriter(worker, new SqliteExamWriter(worker));
		var capturedA = question(worker, "6a");
		var answer = answers.insertAnswer(capturedA, "Multipart Physics answer",
				List.of(new AnswerRegion(answers.findAnswerFile(capturedA.getBooklet()), 1, .1, .2, .7, .3)));
		var returnedAnswer = workerSnapshots.snapshot(EntityType.ANSWER, answer.getId()).record();
		Path returned = directory.resolve("multipart-correction-return.examwork");
		var workerSessions = new SqliteContributorAssignmentSessionRepository(worker);
		var workerBaseline = workerSessions.readBaseline(fixture.assignment());

		// Verify the worker's issued metadata before export disposes
		// the submitted assignment's live working corpus.
		assertFalse(question(worker, "6a").hasSharedContext());
		assertFalse(question(worker, "6b").hasSharedContext());
		assertArrayEquals(issuedBaseline.records(), workerBaseline.records());
		assertArrayEquals(issuedBaseline.assets(), workerBaseline.assets());
		var manifest = new ContributionExporter(worker, new ManagedDataLayout(fixture.contributor().dataRoot()))
				.export(fixture.assignment(), returned);
		byte[] publishedArchive = Files.readAllBytes(returned);

		// Successful publication releases the live assignment corpus.
		// Detached return evidence and the published archive survive.
		assertTrue(workerSessions.find(fixture.assignment()).isEmpty());
		assertTrue(workerSessions.active().isEmpty());
		assertTrue(new SqliteQuestionRepository(worker).findAll().isEmpty());
		assertEquals(manifest.packageId(),
				new SqliteContributionReturnLedger(worker).findLatest(fixture.assignment()).orElseThrow().packageId());
		try (var connection = worker.openConnection(); var statement = connection.prepareStatement("""
				SELECT COUNT(*)
				FROM corpus_disposal_operations
				WHERE scope_id = ?
				  AND state = 'VERIFIED'
				""")) {
			statement.setString(1, fixture.assignment().toString());
			try (var result = statement.executeQuery()) {
				assertTrue(result.next());
				assertEquals(1, result.getInt(1));
			}
		}
		var intake = new MasterContributionIntake(coordinator);
		var received = intake.receive(returned);
		var changes = intake.proposedChanges(received.received().packageId());

		// Two completed issued Questions and one newly captured Answer.
		// No Shared Context or metadata changes may have been exported.
		assertEquals(3, changes.size());
		assertEquals(2, changes.stream().filter(change -> change.recordType().equals("QUESTION")).count());
		assertEquals(1, changes.stream().filter(change -> change.recordType().equals("ANSWER")).count());
		var choices = new HashMap<RecordKey, Choice>();
		for (var change : changes) {
			choices.put(new RecordKey(change.recordType(), change.recordId()), Choice.QUEUE_APPLY);
		}
		var review = new MasterContributionDecisionLedger(coordinator).record(received.received().packageId(), choices,
				"Accept body-only multipart Question capture");
		new MasterContributionApplicationCoordinator(coordinator).execute(review.reviewId(), returned,
				new ManagedDataLayout(fixture.coordinator().dataRoot()));
		assertEquals(WorkAssignmentLedger.State.COMPLETE, assignments.find(fixture.assignment()).orElseThrow().state());
		assertTrue(new SqliteCoordinatorExamLockRepository(coordinator)
				.find(question(coordinator, "6a").getExam().getId()).isEmpty());

		// Verify incorporation before the coordinator changes anything.
		for (String code : List.of("6a", "6b")) {
			var master = question(coordinator, code);
			var applied = coordinatorSnapshots.snapshot(EntityType.QUESTION, master.getId()).record();
			assertEquals(coordinatorIds.get(code).longValue(), master.getId());
			assertEquals(completed.get(code).recordId(), applied.recordId());
			assertEquals(completed.get(code).values(), applied.values());
			assertFalse(master.hasSharedContext());
		}
		var masterAnswer = question(coordinator, "6a").getAnswer();
		assertTrue(masterAnswer != null);
		var beforeAnswerCorrection = coordinatorSnapshots.snapshot(EntityType.ANSWER, masterAnswer.getId()).record();

		// Newly created contributor Answers can receive canonical
		// coordinator identities during incorporation.
		try (var connection = coordinator.openConnection(); var statement = connection.prepareStatement("""
				SELECT canonical_record_id, local_id
				FROM contribution_application_entity_mappings
				WHERE review_id = ?
				  AND record_type = 'ANSWER'
				  AND record_id = ?
				""")) {
			statement.setString(1, review.reviewId().toString());
			statement.setString(2, returnedAnswer.recordId().toString());
			try (var mapping = statement.executeQuery()) {
				assertTrue(mapping.next());
				assertEquals(masterAnswer.getId(), mapping.getLong("local_id"));
				assertEquals(beforeAnswerCorrection.recordId().toString(), mapping.getString("canonical_record_id"));
				assertFalse(mapping.next());
			}
		}
		assertEquals(returnedAnswer.values(), beforeAnswerCorrection.values());
		assertEquals("Multipart Physics answer", masterAnswer.getAnswerText());
		assertEquals(1, masterAnswer.getRegions().size());
		var unrelated = question(coordinator, "10");
		var unrelatedBefore = coordinatorSnapshots.snapshot(EntityType.QUESTION, unrelated.getId()).record();

		// The assignment is closed. The coordinator may now
		// establish the missing relationship through the normal
		// production correction service.
		var correctionService = new SqliteSharedContextCorrectionService(coordinator);
		var correction = correctionService.captureNew(question(coordinator, "6a").getId(), "Question 6 shared context",
				contextRegions);
		assertEquals(Set.copyOf(coordinatorIds.values()), Set.copyOf(correction.affectedQuestionIds()));
		long contextId = correction.context().getId();
		var portableContext = coordinatorSnapshots.snapshot(EntityType.SHARED_QUESTION_CONTEXT, contextId).record();
		for (String code : List.of("6a", "6b")) {
			var corrected = question(coordinator, code);
			assertEquals(coordinatorIds.get(code).longValue(), corrected.getId());
			assertTrue(corrected.hasSharedContext());
			assertEquals(contextId, corrected.getSharedContext().getId());
			assertEquals(SharedContextStatus.PRESENT, corrected.getSourceQuestion().getSharedContextStatus());
			var afterCorrection = coordinatorSnapshots.snapshot(EntityType.QUESTION, corrected.getId()).record();
			assertEquals(completed.get(code).recordId(), afterCorrection.recordId());

			// Only the Shared Context association may change.
			// Previously captured Question content and metadata survive.
			var expectedValues = (ObjectNode) completed.get(code).values();
			expectedValues.put("shared_context_id", portableContext.recordId().toString());
			assertEquals(expectedValues, afterCorrection.values());
		}
		assertEquals(beforeAnswerCorrection,
				coordinatorSnapshots.snapshot(EntityType.ANSWER, masterAnswer.getId()).record());
		assertEquals(unrelatedBefore, coordinatorSnapshots.snapshot(EntityType.QUESTION, unrelated.getId()).record());

		// Coordinator correction must not rewrite assignment history.
		assertArrayEquals(issuedBaseline.records(), assignments.readBaseline(fixture.assignment()).records());
		assertArrayEquals(issuedBaseline.assets(), assignments.readBaseline(fixture.assignment()).assets());

		// Coordinator correction must not rewrite the contributor's
		// published archive or recreate its disposed working corpus.
		assertArrayEquals(publishedArchive, Files.readAllBytes(returned));
		assertTrue(new SqliteQuestionRepository(worker).findAll().isEmpty());
		assertTrue(workerSessions.find(fixture.assignment()).isEmpty());
		assertEquals(manifest.packageId(),
				new SqliteContributionReturnLedger(worker).findLatest(fixture.assignment()).orElseThrow().packageId());
		coordinator.verifyIntegrity();
		worker.verifyIntegrity();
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

	@Test
	void identifiesIssuedQuestionsWithoutTreatingContributorAdditionsAsIssued() throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory);
		var worker = fixture.contributorDatabase();
		var service = new SqliteQuestionCaptureService(worker);
		var issued = question(worker, "6");
		var original = request(issued);
		assertTrue(service.isIssuedQuestionInActiveAssignment(issued.getId()));
		assertTrue(service.isIssuedQuestionInActiveAssignment(question(worker, "6a").getId()));

		// An already captured coordinator-issued Question remains
		// coordinator-owned.
		assertTrue(service.isIssuedQuestionInActiveAssignment(question(worker, "10").getId()));

		// A genuinely new contributor Question is not part of
		// the immutable issued baseline.
		var newRequest = new SqliteQuestionCaptureService.Request(SqliteQuestionCaptureService.Operation.NEW,
				original.booklet(), null, "11", original.marks(), original.regions(), original.classification(),
				original.responseType(), null, null, false);
		var created = service.save(newRequest);
		assertFalse(service.isIssuedQuestionInActiveAssignment(created.getId()));

		// Completing missing content does not transfer ownership
		// of an issued Question to the contributor.
		var completed = service.save(original);
		assertEquals(issued.getId(), completed.getId());
		assertTrue(service.isIssuedQuestionInActiveAssignment(completed.getId()));

		// The coordinator is not operating as a contributor.
		var coordinatorService = new SqliteQuestionCaptureService(fixture.database());
		assertFalse(coordinatorService.isIssuedQuestionInActiveAssignment(question(fixture.database(), "6").getId()));
		assertThrows(IllegalArgumentException.class, () -> service.isIssuedQuestionInActiveAssignment(0));
	}

	@Test
	void preservesUnknownIssuedResponseTypeThroughContributionApplication() throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory, true);
		var worker = fixture.contributorDatabase();
		var source = fixture.database();
		var original = question(worker, "6a");
		var masterOriginal = question(source, "6a");
		assertEquals(QuestionResponseType.UNKNOWN, original.getResponseType());
		var snapshots = new SqlitePortableContentRepository(worker);
		var before = snapshots.snapshot(EntityType.QUESTION, original.getId()).record();
		var saved = new SqliteQuestionCaptureService(worker).save(request(original));
		assertEquals(original.getId(), saved.getId());
		assertEquals(QuestionResponseType.UNKNOWN, saved.getResponseType());
		var after = snapshots.snapshot(EntityType.QUESTION, saved.getId()).record();
		assertTrue(AssignedQuestionCompletion.permits(before, after));
		Path returned = directory.resolve("unknown-response-return.examwork");
		new ContributionExporter(worker, new ManagedDataLayout(fixture.contributor().dataRoot()))
				.export(fixture.assignment(), returned);
		var intake = new MasterContributionIntake(source);
		var received = intake.receive(returned);
		var changes = intake.proposedChanges(received.received().packageId());
		assertEquals(1, changes.size());
		var choices = new HashMap<RecordKey, Choice>();
		for (var change : changes) {
			choices.put(new RecordKey(change.recordType(), change.recordId()), Choice.QUEUE_APPLY);
		}
		var review = new MasterContributionDecisionLedger(source).record(received.received().packageId(), choices,
				"Accept content without resolving issued metadata");
		var application = new MasterContributionApplicationCoordinator(source);
		application.execute(review.reviewId(), returned, new ManagedDataLayout(fixture.coordinator().dataRoot()));
		var masterSaved = question(source, "6a");
		assertEquals(masterOriginal.getId(), masterSaved.getId());
		assertEquals(QuestionResponseType.UNKNOWN, masterSaved.getResponseType());
		assertEquals(2, masterSaved.getRegions().size());
		var masterSnapshot = new SqlitePortableContentRepository(source)
				.snapshot(EntityType.QUESTION, masterSaved.getId()).record();
		assertEquals(after.recordId(), masterSnapshot.recordId());
		assertEquals(after.values(), masterSnapshot.values());
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(source).find(fixture.assignment()).orElseThrow().state());
		source.verifyIntegrity();
		worker.verifyIntegrity();
	}

	@Test
	void rejectsUnauthorisedSharedContextButPermitsBodyOnlyCompletion() throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory);
		var worker = fixture.contributorDatabase();
		var service = new SqliteQuestionCaptureService(worker);
		var existing = question(worker, "6a");
		var original = request(existing);
		assertTrue(existing.getContentParts().isEmpty());
		assertFalse(existing.hasSharedContext());
		var snapshots = new SqlitePortableContentRepository(worker);
		var before = snapshots.snapshot(EntityType.QUESTION, existing.getId()).record();
		var sessions = new SqliteContributorAssignmentSessionRepository(worker);
		var baseline = sessions.readBaseline(fixture.assignment());

		// Simulate the original capture failure with a newly
		// discovered, unauthorised Shared Context.
		var pendingContext = new SqliteQuestionCaptureService.PendingSharedContext("Question 6 context",
				List.of(new SharedQuestionContextRegion(1, 0.1, 0.05, 0.7, 0.1)));
		var changedRequest = new SqliteQuestionCaptureService.Request(original.operation(), original.booklet(),
				existing, original.questionCode(), original.marks(), original.regions(), original.classification(),
				original.responseType(), null, pendingContext, false);
		var failure = assertThrows(IllegalStateException.class, () -> service.save(changedRequest));
		assertTrue(failure.getMessage().contains("Rejected changes: new Shared Context"));
		assertTrue(failure.getMessage().contains("Only the coordinator may change these values."));
		assertEquals(before, snapshots.snapshot(EntityType.QUESTION, existing.getId()).record());
		assertTrue(question(worker, "6a").getContentParts().isEmpty());
		assertFalse(question(worker, "6a").hasSharedContext());

		// Retrying with Question body content alone must succeed.
		var saved = service.save(original);
		assertEquals(existing.getId(), saved.getId());
		assertEquals(original.regions().size(), saved.getRegions().size());
		assertFalse(saved.hasSharedContext());
		var after = snapshots.snapshot(EntityType.QUESTION, saved.getId()).record();
		assertTrue(AssignedQuestionCompletion.permits(before, after));
		assertArrayEquals(baseline.records(), sessions.readBaseline(fixture.assignment()).records());
		assertArrayEquals(baseline.assets(), sessions.readBaseline(fixture.assignment()).assets());
		worker.verifyIntegrity();
	}

	@Test
	void reopeningContributorDatabasePreservesCaptureProgressAndOwnership() throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.createWithTwoUncapturedParts(directory);
		var worker = fixture.contributorDatabase();
		var originalA = question(worker, "6a");
		var originalB = question(worker, "6b");
		var originalSessionRepository = new SqliteContributorAssignmentSessionRepository(worker);
		var baseline = originalSessionRepository.readBaseline(fixture.assignment());
		var service = new SqliteQuestionCaptureService(worker);
		service.save(request(originalA));
		var savedBeforeReopen = new SqlitePortableContentRepository(worker)
				.snapshot(EntityType.QUESTION, originalA.getId()).record();

		// Reconstruct the database and services using persisted
		// installation state, as happens when the application restarts.
		var reopened = new SqliteDatabase(fixture.contributor().databasePath());
		reopened.initialiseSchema();
		var reopenedSessions = new SqliteContributorAssignmentSessionRepository(reopened);
		assertEquals(fixture.assignment(), reopenedSessions.active().orElseThrow().assignmentId());
		var reopenedService = new SqliteQuestionCaptureService(reopened);
		var reloadedA = question(reopened, "6a");
		var reloadedB = question(reopened, "6b");
		assertEquals(originalA.getId(), reloadedA.getId());
		assertEquals(originalB.getId(), reloadedB.getId());
		assertEquals(2, reloadedA.getRegions().size());
		assertTrue(reloadedB.getContentParts().isEmpty());
		assertTrue(reopenedService.isIssuedQuestionInActiveAssignment(reloadedA.getId()));
		assertTrue(reopenedService.isIssuedQuestionInActiveAssignment(reloadedB.getId()));
		assertFalse(reopenedService.canAutomaticallyRepairQuestionRelationships(reloadedB));
		var reopenedSnapshots = new SqlitePortableContentRepository(reopened);
		assertEquals(savedBeforeReopen, reopenedSnapshots.snapshot(EntityType.QUESTION, reloadedA.getId()).record());

		// Restarting must not grant permission to replace
		// previously completed issued content.
		assertThrows(IllegalStateException.class, () -> reopenedService.save(request(reloadedA)));

		// The remaining Question can still receive its initial body.
		var completedB = reopenedService.save(request(reloadedB));
		assertEquals(originalB.getId(), completedB.getId());
		assertEquals(2, completedB.getRegions().size());
		assertFalse(completedB.hasSharedContext());
		assertArrayEquals(baseline.records(), reopenedSessions.readBaseline(fixture.assignment()).records());
		assertArrayEquals(baseline.assets(), reopenedSessions.readBaseline(fixture.assignment()).assets());
		reopened.verifyIntegrity();
	}

	@Test
	void reportsAllRejectedCoordinatorMetadataChanges() throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory);
		var worker = fixture.contributorDatabase();
		var existing = question(worker, "6");
		var original = request(existing);
		assertEquals(QuestionResponseType.WRITTEN_RESPONSE, existing.getResponseType());
		var snapshots = new SqlitePortableContentRepository(worker);
		var before = snapshots.snapshot(EntityType.QUESTION, existing.getId()).record();
		var changed = new SqliteQuestionCaptureService.Request(original.operation(), original.booklet(), existing,
				original.questionCode(), original.marks() + 1, original.regions(), original.classification(),
				QuestionResponseType.UNKNOWN, null, null, false);
		var failure = assertThrows(IllegalStateException.class,
				() -> new SqliteQuestionCaptureService(worker).save(changed));
		assertTrue(failure.getMessage().contains("Rejected changes: marks, response type"));
		assertEquals(before, snapshots.snapshot(EntityType.QUESTION, existing.getId()).record());
		worker.verifyIntegrity();
	}
}
