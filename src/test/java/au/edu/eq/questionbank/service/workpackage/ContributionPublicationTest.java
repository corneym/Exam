package au.edu.eq.questionbank.service.workpackage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;


import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.ApplicationVersion;
import au.edu.eq.questionbank.ManagedAssetPublicationLock;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.model.Answer;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamProvider;
import au.edu.eq.questionbank.model.PdfQuestionContentPart;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionRegion;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.repository.assessment.SqliteAnswerWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteContributorBaselineWriteGuard;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionWriter;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.SqliteContributorAssignmentVisibilityRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.repository.sqlite.SqliteImportedSubjectAuthorityRepository;

class ContributionPublicationTest extends ContributionArchiveFixture {

	@Test
	void completedAssignmentRejectsFurtherExportAndIntakeReplay() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Accepted contributor revision", "accepted-return.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		var receipt = intake.receive(archive);
		UUID packageId = receipt.received().packageId();
		ExchangeRecord proposed = intake.proposedChanges(packageId).getFirst();
		var key = new MasterContributionDecisionLedger.RecordKey(proposed.recordType(), proposed.recordId());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId,
				Map.of(key, MasterContributionDecisionLedger.Choice.QUEUE_APPLY), "Accept final submitted work");
		new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId());
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		assertThrows(IllegalStateException.class,
				() -> new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
						.export(fixture.assignmentId(), directory.resolve("late-return.examwork")));
		int packages = count(fixture.master(), "SELECT COUNT(*) FROM contribution_intake_packages");
		int proposals = count(fixture.master(), "SELECT COUNT(*) FROM contribution_intake_proposals");

		// Closed assignments no longer permit intake retry, even when
		// the original archive is identical.
		assertThrows(PackageFormatException.class, () -> intake.receive(archive));
		assertEquals(packages, count(fixture.master(), "SELECT COUNT(*) FROM contribution_intake_packages"));
		assertEquals(proposals, count(fixture.master(), "SELECT COUNT(*) FROM contribution_intake_proposals"));
		assertEquals(receipt.received(), intake.find(packageId).orElseThrow());
		assertThrows(PackageFormatException.class,
				() -> new MasterContributionDecisionLedger(fixture.master()).recordMerge(packageId));
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertEquals("Accepted contributor revision", questionTextForCode(fixture.master(), "2"));
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@Test
	void confirmedPrePublicationAttemptIsCancelledAndAssignmentReopens() throws Exception {
		Fixture fixture = fixture();
		PendingPublication pending = pendingPublication(fixture, ContributionPublicationJournal.State.PREPARED,
				"prepared-recovery.examwork");
		assertEquals(ContributionExportOutcomeInspector.State.PUBLICATION_FAILED,
				new ContributionExportOutcomeInspector(fixture.contributor(),
						new ManagedDataLayout(fixture.contributorRoot()))
						.inspect(fixture.assignmentId(), pending.destination()).state());
		try (ManagedAssetPublicationLock lock = ManagedAssetPublicationLock.acquire(fixture.contributorRoot())) {
			pending.journal().recoverPending(lock);
		}
		assertTrue(pending.journal().find(fixture.assignmentId()).isEmpty());
		assertFalse(Files.exists(pending.staging()));
		assertFalse(Files.exists(pending.destination()));
		assertEquals(SqliteContributorAssignmentVisibilityRepository.State.ACTIVE,
				new SqliteContributorAssignmentVisibilityRepository(fixture.contributor()).find(fixture.assignmentId())
						.orElseThrow());
		assertTrue(new SqliteContributorAssignmentSessionRepository(fixture.contributor()).active().isPresent());
		fixture.contributor().verifySchema();
		fixture.contributor().verifyIntegrity();
	}

	@Test
	void exactArchiveRecoversUncertainPublicationAndPreventsDuplicateReturn() throws Exception {
		Fixture fixture = fixture();
		PendingPublication pending = pendingPublication(fixture, ContributionPublicationJournal.State.PUBLISHING,
				"exact-recovery.examwork");
		Files.copy(pending.staging(), pending.destination());
		var inspector = new ContributionExportOutcomeInspector(fixture.contributor(),
				new ManagedDataLayout(fixture.contributorRoot()));
		var unresolved = inspector.inspect(fixture.assignmentId(), pending.destination());
		assertEquals(ContributionExportOutcomeInspector.State.PUBLICATION_UNCERTAIN, unresolved.state());
		assertEquals(pending.destination().toAbsolutePath().normalize(), unresolved.archivePath().orElseThrow());
		try (ManagedAssetPublicationLock lock = ManagedAssetPublicationLock.acquire(fixture.contributorRoot())) {
			ManagedAssetPublicationRecovery.recoverPending(ApplicationConfig.fromDataRoot(fixture.contributorRoot()),
					lock);
		}
		assertTrue(pending.journal().find(fixture.assignmentId()).isEmpty());
		assertFalse(Files.exists(pending.staging()));
		assertTrue(Files.exists(pending.destination()));
		assertEquals(ContributionExportOutcomeInspector.State.COMPLETED,
				inspector.inspect(fixture.assignmentId(), pending.destination()).state());
		assertEquals(pending.manifest().packageId(), new SqliteContributionReturnLedger(fixture.contributor())
				.findLatest(fixture.assignmentId()).orElseThrow().packageId());
		assertAssignmentDisposed(fixture, fixture.assignmentId());
		assertThrows(IllegalStateException.class,
				() -> new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
						.export(fixture.assignmentId(), directory.resolve("duplicate-after-recovery.examwork")));
		fixture.contributor().verifySchema();
		fixture.contributor().verifyIntegrity();
	}

	@Test
	void importedHodCanPublishAndReturnActiveContribution() throws Exception {
		Fixture fixture = fixture();
		var session = new SqliteContributorAssignmentSessionRepository(fixture.contributor()).active().orElseThrow();
		markImportedForPermissionTest(fixture.contributor(), session.subjectLocalId());
		Path archive = publish(fixture, "HoD contributor returned work", "hod-return.examwork");
		assertTrue(Files.isRegularFile(archive));
		UUID packageId = new MasterContributionIntake(fixture.master()).receive(archive).received().packageId();
		var review = new MasterContributionDecisionLedger(fixture.master()).recordMerge(packageId);
		assertFalse(
				new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId()).duplicate());
		assertEquals("HoD contributor returned work", questionTextForCode(fixture.master(), "2"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "lost", "rejected", "cancelled" })
	void importedHodCanReplaceUnacceptedOrCancelledAssignment(String outcome) throws Exception {
		Fixture fixture = importedHodFixture();
		var hod = fixture.contributor();
		var config = ApplicationConfig.fromDataRoot(fixture.contributorRoot());
		var installer = new WorkAssignmentInstallationCoordinator(config);
		var originals = activeIdentities(hod);
		installer.install(directory.resolve("issued.examwork"));
		var ledger = new WorkAssignmentLedger(fixture.master());
		var issued = ledger.find(fixture.assignmentId()).orElseThrow();
		var questions = new SqliteQuestionRepository(hod);
		Question baseline = questions.findAll().getFirst();
		byte[] originalPdf = Files.readAllBytes(config.dataRoot().resolve("subjects/Biology/exams/questions.pdf"));
		if (outcome.equals("cancelled")) {
			new ContributorAssignmentRemovalService(hod).removeUnchanged(fixture.assignmentId());
			ledger.closeWithoutReturn(fixture.assignmentId(), "Cancelled unchanged HoD assignment");
		} else {
			new SqliteQuestionWriter(hod).insertQuestionWithContent(baseline.getBooklet(), "2", "Unaccepted HoD work",
					2,
					List.of(new PdfQuestionContentPart(
							new QuestionRegion(baseline.getBooklet(), 1, 0.1, 0.1, 0.8, 0.3))),
					baseline.getClassification(), false, null, null, baseline.getResponseType());
			Path contribution = directory.resolve("unaccepted-hod.examwork");
			new ContributionExporter(hod, new ManagedDataLayout(config.dataRoot())).export(fixture.assignmentId(),
					contribution);
			if (outcome.equals("lost")) {
				ledger.closeWithoutReturn(fixture.assignmentId(), "HoD return lost before intake");
			} else {
				var intake = new MasterContributionIntake(fixture.master());
				UUID packageId = intake.receive(contribution).received().packageId();
				ExchangeRecord proposal = intake.proposedChanges(packageId).getFirst();
				var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());
				var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId,
						Map.of(key, MasterContributionDecisionLedger.Choice.REJECT), "Reject HoD proposal");
				new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId());
			}
		}
		assertEquals(originals, activeIdentities(hod));
		UUID replacementId = UUID.randomUUID();
		Path replacement = directory.resolve("hod-replacement.examwork");
		Exam exam = new Exam(31, new Subject(1, "Biology"), new ExamProvider(21, "QCAA"), 2025, "External Assessment");
		new WorkAssignmentIssuanceService(fixture.master(), new ManagedDataLayout(directory.resolve("coordinator")))
				.issue(new WorkAssignmentExporter.Request(exam, replacementId, issued.contributorId(),
						issued.contributorName(), false, replacement));
		assertEquals(replacementId, installer.install(replacement).assignmentId());
		assertEquals(originals, activeIdentities(hod));
		assertEquals(1, questions.findAll().size());
		assertNull(questionTextForCode(hod, "2"));
		assertArrayEquals(originalPdf,
				Files.readAllBytes(config.dataRoot().resolve("subjects/Biology/exams/questions.pdf")));
		requireExactInstalledBaseline(hod, replacementId, "hod-replacement.db");
		assertTrue(new SqliteContributorAssignmentSessionRepository(hod).find(fixture.assignmentId()).isEmpty());
		hod.verifyIntegrity();
	}

	@ParameterizedTest
	@EnumSource(value = ContributorAssignmentCorpusDisposalService.FaultPoint.class, names = { "AFTER_GRAPH_DELETE",
			"AFTER_DATABASE_RELEASE_COMMIT" })
	void importedHodDisposalRecoveryPreservesCanonicalBaseline(
			ContributorAssignmentCorpusDisposalService.FaultPoint fault) throws Exception {
		Fixture fixture = importedHodFixture();
		var hod = fixture.contributor();
		var config = ApplicationConfig.fromDataRoot(fixture.contributorRoot());
		var originals = activeIdentities(hod);
		var questions = new SqliteQuestionRepository(hod);
		Question baseline = questions.findAll().getFirst();
		Path pdf = config.dataRoot().resolve("subjects/Biology/exams/questions.pdf");
		byte[] bytes = Files.readAllBytes(pdf);
		new WorkAssignmentInstallationCoordinator(config).install(directory.resolve("issued.examwork"));
		PendingPublication pending = pendingPublication(fixture, ContributionPublicationJournal.State.PUBLISHED,
				"hod-recovery.examwork");
		Files.copy(pending.staging(), pending.destination());
		try (ManagedAssetPublicationLock lock = ManagedAssetPublicationLock.acquire(config.dataRoot())) {
			pending.journal().finalisePublished(pending.attempt(), pending.manifest(), lock);
			var failing = new ContributorAssignmentCorpusDisposalService(hod, new ManagedDataLayout(config.dataRoot()),
					point -> {
						if (point == fault) {
							throw new IOException("Simulated HoD release interruption");
						}
					});
			assertThrows(IOException.class, () -> failing.releaseSubmitted(fixture.assignmentId(), lock));
		}
		var scope = new ContributorCorpusScopeResolver(hod).resolve(baseline.getExam().getSubject());
		assertEquals(ContributorCorpusScope.Context.HOD, scope.context());
		assertEquals(List.of(baseline.getId()),
				questions.findAll().stream().filter(scope::includes).map(Question::getId).toList());
		if (fault == ContributorAssignmentCorpusDisposalService.FaultPoint.AFTER_GRAPH_DELETE) {
			assertEquals(2, questions.findAll().size());
			assertEquals(1, count(hod, "SELECT COUNT(*) FROM corpus_disposal_operations WHERE state = 'PLANNED'"));
		}
		ManagedAssetPublicationRecovery.recoverPending(config);
		assertEquals(originals, activeIdentities(hod));
		assertEquals(1, questions.findAll().size());
		assertArrayEquals(bytes, Files.readAllBytes(pdf));
		assertEquals(1, count(hod, "SELECT COUNT(*) FROM corpus_disposal_operations WHERE state = 'VERIFIED'"));
		assertTrue(new SqliteContributorAssignmentSessionRepository(hod).findAll().isEmpty());
		hod.verifySchema();
		hod.verifyIntegrity();
	}

	@ParameterizedTest
	@ValueSource(strings = { "wrong-origin", "ambiguous", "wrong-target", "changed-content" })
	void importedHodFailedIdentityResolutionPreservesImportedGraphAndSelection(String conflict) throws Exception {
		Fixture fixture = importedHodFixture();
		SqliteDatabase hod = fixture.contributor();
		UUID origin = new SqlitePortableIdentityRepository(fixture.master()).installationId();
		if (conflict.equals("wrong-origin")) {
			execute(hod, "UPDATE portable_identity_aliases SET origin_installation_id = '" + UUID.randomUUID() + "'");
		} else if (conflict.equals("ambiguous")) {
			execute(hod, """
					UPDATE portable_identity_aliases SET canonical_portable_id = (
					    SELECT canonical_portable_id FROM portable_identity_aliases
					    WHERE entity_type = 'CURRICULUM_NODE' LIMIT 1)
					WHERE entity_type = 'CURRICULUM_NODE'
					""");
		} else if (conflict.equals("wrong-target")) {
			execute(hod, """
					UPDATE portable_identity_aliases SET canonical_portable_id = (
					    SELECT canonical_portable_id FROM portable_identity_aliases WHERE entity_type = 'SUBJECT')
					WHERE entity_type = 'EXAM'
					""");
		} else {
			execute(hod, "UPDATE questions SET question_text = 'Changed imported content'");
		}
		var originals = activeIdentities(hod);
		var questions = new SqliteQuestionRepository(hod);
		String originalText = questions.findAll().getFirst().getQuestionText();
		Path source = fixture.contributorRoot().resolve("subjects/Biology/exams/questions.pdf");
		byte[] bytes = Files.readAllBytes(source);
		var installer = new WorkAssignmentInstallationCoordinator(
				ApplicationConfig.fromDataRoot(fixture.contributorRoot()));
		Exception failure = assertThrows(Exception.class,
				() -> installer.install(directory.resolve("issued.examwork")));
		assertTrue(failure instanceof SQLException || failure instanceof PackageFormatException, failure.toString());
		assertEquals(originals, activeIdentities(hod));
		assertEquals(originalText, questions.findAll().getFirst().getQuestionText());
		assertEquals(1, count(hod, "SELECT COUNT(*) FROM subjects"));
		assertArrayEquals(bytes, Files.readAllBytes(source));
		var sessions = new SqliteContributorAssignmentSessionRepository(hod);
		assertTrue(sessions.findAll().isEmpty());
		assertTrue(sessions.active().isEmpty());
		assertEquals(0, count(hod, "SELECT COUNT(*) FROM corpus_disposal_operations"));
		assertEquals(origin,
				new SqliteImportedSubjectAuthorityRepository(hod)
						.find(questions.findAll().getFirst().getExam().getSubject().getId()).orElseThrow()
						.originInstallationId());
		hod.verifyIntegrity();
	}

	@Test
	void importedHodReplacementRejectsAliasConflictBeforeReleasingRemovedPredecessor() throws Exception {
		Fixture fixture = importedHodFixture();
		var hod = fixture.contributor();
		var installer = new WorkAssignmentInstallationCoordinator(
				ApplicationConfig.fromDataRoot(fixture.contributorRoot()));
		installer.install(directory.resolve("issued.examwork"));
		var sessions = new SqliteContributorAssignmentSessionRepository(hod);
		byte[] baseline = sessions.readBaseline(fixture.assignmentId()).records();
		new ContributorAssignmentRemovalService(hod).removeUnchanged(fixture.assignmentId());
		var ledger = new WorkAssignmentLedger(fixture.master());
		var issued = ledger.find(fixture.assignmentId()).orElseThrow();
		ledger.closeWithoutReturn(fixture.assignmentId(), "Cancelled unchanged assignment");
		Path replacement = directory.resolve("conflicting-replacement.examwork");
		Exam exam = new Exam(31, new Subject(1, "Biology"), new ExamProvider(21, "QCAA"), 2025, "External Assessment");
		new WorkAssignmentIssuanceService(fixture.master(), new ManagedDataLayout(directory.resolve("coordinator")))
				.issue(new WorkAssignmentExporter.Request(exam, UUID.randomUUID(), issued.contributorId(),
						issued.contributorName(), false, replacement));
		execute(hod, """
				UPDATE portable_identity_aliases SET canonical_portable_id = (
				    SELECT canonical_portable_id FROM portable_identity_aliases
				    WHERE entity_type = 'CURRICULUM_NODE' LIMIT 1)
				WHERE entity_type = 'CURRICULUM_NODE'
				""");
		var identities = activeIdentities(hod);
		assertThrows(PackageFormatException.class, () -> installer.install(replacement));
		assertEquals(identities, activeIdentities(hod));
		assertArrayEquals(baseline, sessions.readBaseline(fixture.assignmentId()).records());
		assertEquals(SqliteContributorAssignmentVisibilityRepository.State.REMOVED,
				new SqliteContributorAssignmentVisibilityRepository(hod).find(fixture.assignmentId()).orElseThrow());
		assertEquals(0, count(hod, "SELECT COUNT(*) FROM corpus_disposal_operations"));
		assertEquals(1, sessions.findAll().size());
	}

	@Test
	void importedHodReturnsCapturedWorkThenRefreshesAndInstallsAnotherAssignment() throws Exception {
		Fixture original = fixture(true);
		var masterLayout = new ManagedDataLayout(directory.resolve("coordinator"));
		ApplicationConfig hodConfig = ApplicationConfig.fromDataRoot(directory.resolve("hod"));
		Files.createDirectories(hodConfig.dataRoot());
		SqliteDatabase hod = new SqliteDatabase(hodConfig.databasePath());
		hod.initialiseSchema();
		var hodLayout = new ManagedDataLayout(hodConfig.dataRoot());
		var intake = new SubjectSnapshotIntakePreview(hod);
		var imports = new SubjectImportCoordinator(hodConfig);
		Path initial = directory.resolve("hod-initial.examwork");
		new SubjectSnapshotExporter(original.master(), masterLayout).export(1L, initial);
		assertTrue(imports.executeNewSubject(intake.inspect(initial), initial).applied());
		var questions = new SqliteQuestionRepository(hod);
		Question baseline = questions.findAll().getFirst();
		Subject subject = baseline.getExam().getSubject();
		var scope = new ContributorCorpusScopeResolver(hod);
		assertEquals(ContributorCorpusScope.Context.HOD, scope.resolve(subject).context());
		assertTrue(scope.resolve(subject).includes(baseline));
		Path sourcePdf = hodLayout.resolve("subjects/Biology/exams/questions.pdf");
		byte[] originalPdf = Files.readAllBytes(sourcePdf);
		var canonicalIdentities = activeIdentities(hod);
		UUID issuedSubject = new SqlitePortableIdentityRepository(original.master())
				.requireByLocalId(EntityType.SUBJECT, 1L).portableId();
		assertNotEquals(issuedSubject, canonicalIdentities.get(EntityType.SUBJECT).get(subject.getId()).portableId());
		var installer = new WorkAssignmentInstallationCoordinator(hodConfig);
		try {
			installer.install(directory.resolve("issued.examwork"));
		} finally {

			// Installation, including failure rollback, must preserve the imported graph.
			assertEquals(1, count(hod, "SELECT COUNT(*) FROM subjects"));
			assertEquals(List.of(baseline.getId()), questions.findAll().stream().map(Question::getId).toList());
			assertArrayEquals(originalPdf, Files.readAllBytes(sourcePdf));
			assertEquals(canonicalIdentities, activeIdentities(hod));
		}
		assertEquals(ContributorCorpusScope.Context.CONTRIBUTOR, scope.resolve(subject).context());
		assertThrows(IllegalStateException.class, () -> scope.requireOutput(subject));
		assertFalse(scope.resolve(subject).permitsContributionIncorporation());
		var sessions = new SqliteContributorAssignmentSessionRepository(hod);
		byte[] issuedBaseline = readEntry(directory.resolve("issued.examwork"), "baseline/initial-records.jsonl");
		assertArrayEquals(issuedBaseline, sessions.readBaseline(original.assignmentId()).records());
		assertArrayEquals(readEntry(directory.resolve("issued.examwork"), ExamWorkAssetIndex.INDEX_PATH),
				sessions.readBaseline(original.assignmentId()).assets());
		requireExactInstalledBaseline(hod, original.assignmentId(), "hod-installed-baseline.db");
		var guard = new SqliteContributorBaselineWriteGuard();
		try (Connection connection = hod.openConnection()) {
			assertThrows(IllegalStateException.class,
					() -> guard.requireMutable(connection, EntityType.QUESTION, baseline.getId()));
			assertThrows(IllegalStateException.class,
					() -> guard.requireMutable(connection, EntityType.ANSWER, baseline.getAnswer().getId()));
		}

		// Capture through the real writers, not synthetic import/authority ledger rows.
		Question captured = new SqliteQuestionWriter(hod).insertQuestionWithContent(baseline.getBooklet(), "2",
				"HoD captured question", 2, baseline.getContentParts(), baseline.getClassification(), false, null, null,
				baseline.getResponseType());
		Answer answer = new SqliteAnswerWriter(hod, new SqliteExamWriter(hod)).insertAnswer(captured,
				"HoD captured answer", List.of());
		try (Connection connection = hod.openConnection()) {
			assertDoesNotThrow(() -> guard.requireMutable(connection, EntityType.QUESTION, captured.getId()));
			assertDoesNotThrow(() -> guard.requireMutable(connection, EntityType.ANSWER, answer.getId()));
		}
		Path contribution = directory.resolve("hod-captured-return.examwork");
		assertArrayEquals(issuedBaseline, sessions.readBaseline(original.assignmentId()).records());
		new ContributionExporter(hod, hodLayout).export(original.assignmentId(), contribution);
		assertArrayEquals(issuedBaseline, readEntry(contribution, "baseline/initial-records.jsonl"));
		assertTrue(new SqliteContributorAssignmentSessionRepository(hod).active().isEmpty());
		assertEquals(ContributorCorpusScope.Context.HOD, scope.resolve(subject).context());
		assertEquals(List.of(baseline.getId()), questions.findAll().stream().map(Question::getId).toList());
		assertEquals("Biology answer", questions.findAll().getFirst().getAnswer().getAnswerText());
		assertTrue(scope.resolve(subject).includes(questions.findAll().getFirst()));
		assertArrayEquals(originalPdf, Files.readAllBytes(sourcePdf));
		assertEquals(canonicalIdentities, activeIdentities(hod));
		assertHodOutput(hod, hodLayout, subject, "hod-returned", 1);
		mergeRefreshContribution(original.master(), masterLayout, contribution);
		Path refreshed = directory.resolve("hod-authoritative-refresh.examwork");
		new SubjectSnapshotExporter(original.master(), masterLayout).export(1L, refreshed);
		var plan = intake.previewRefresh(refreshed, hodLayout);
		assertTrue(imports.executeRefresh(plan.approve("Accept incorporated HoD work"), refreshed).applied());
		assertEquals(ContributorCorpusScope.Context.HOD, scope.resolve(subject).context());
		assertEquals(2, questions.findAll().size());
		assertEquals("HoD captured question", questionTextForCode(hod, "2"));
		assertTrue(questions.findAll().stream().allMatch(scope.resolve(subject)::includes));
		assertArrayEquals(originalPdf, Files.readAllBytes(sourcePdf));
		for (var type : canonicalIdentities.entrySet()) {
			for (var identity : type.getValue().entrySet()) {
				assertEquals(identity.getValue(), activeIdentities(hod).get(type.getKey()).get(identity.getKey()));
			}
		}
		assertHodOutput(hod, hodLayout, subject, "hod-refreshed", 2);
		var issued = new WorkAssignmentLedger(original.master()).find(original.assignmentId()).orElseThrow();
		Exam exam = new Exam(31, new Subject(1, "Biology"), new ExamProvider(21, "QCAA"), 2025, "External Assessment");
		UUID nextId = UUID.randomUUID();
		Path next = directory.resolve("hod-next-assignment.examwork");
		new WorkAssignmentIssuanceService(original.master(), masterLayout).issue(new WorkAssignmentExporter.Request(
				exam, nextId, issued.contributorId(), issued.contributorName(), false, next));
		installer.install(next);
		assertEquals(nextId, scope.resolve(subject).assignmentId());
		requireExactInstalledBaseline(hod, nextId, "hod-next-baseline.db");
		hod.verifySchema();
		hod.verifyIntegrity();
	}

	@Test
	void missingOrRelocatedUncertainArchiveRemainsFailClosed() throws Exception {
		Fixture fixture = fixture();
		PendingPublication pending = pendingPublication(fixture, ContributionPublicationJournal.State.PUBLISHING,
				"relocated-recovery.examwork");
		Path relocated = directory.resolve("user-relocated-contribution.examwork");
		Files.copy(pending.staging(), pending.destination());
		Files.move(pending.destination(), relocated);
		try (ManagedAssetPublicationLock lock = ManagedAssetPublicationLock.acquire(fixture.contributorRoot())) {
			ApplicationConfig config = ApplicationConfig.fromDataRoot(fixture.contributorRoot());
			IOException failure = assertThrows(IOException.class,
					() -> ManagedAssetPublicationRecovery.recoverPending(config, lock));
			assertTrue(failure.getMessage().contains("remains unresolved"), failure.getMessage());
		}
		assertTrue(pending.journal().find(fixture.assignmentId()).isPresent());
		assertTrue(Files.exists(relocated));
		assertTrue(Files.exists(pending.staging()));
		assertEquals(SqliteContributorAssignmentVisibilityRepository.State.SUBMITTED,
				new SqliteContributorAssignmentVisibilityRepository(fixture.contributor()).find(fixture.assignmentId())
						.orElseThrow());
		assertTrue(new SqliteContributorAssignmentSessionRepository(fixture.contributor()).active().isEmpty());
		assertTrue(
				new SqliteContributionReturnLedger(fixture.contributor()).findLatest(fixture.assignmentId()).isEmpty());
		assertEquals("Uncertain publication work", questionTextForCode(fixture.contributor(), "2"));
	}

	@Test
	void modifiedDestinationRemainsFailClosedAndIsNeverOverwrittenOrDeleted() throws Exception {
		Fixture fixture = fixture();
		PendingPublication pending = pendingPublication(fixture, ContributionPublicationJournal.State.PUBLISHING,
				"modified-recovery.examwork");
		byte[] unrelated = "unrelated existing archive".getBytes(StandardCharsets.UTF_8);
		Files.write(pending.destination(), unrelated);
		try (ManagedAssetPublicationLock lock = ManagedAssetPublicationLock.acquire(fixture.contributorRoot())) {
			IOException failure = assertThrows(IOException.class, () -> pending.journal().recoverPending(lock));
			assertTrue(failure.getMessage().contains("remains unresolved"), failure.getMessage());
		}
		assertArrayEquals(unrelated, Files.readAllBytes(pending.destination()));
		assertTrue(pending.journal().find(fixture.assignmentId()).isPresent());
		assertTrue(Files.exists(pending.staging()));
		assertTrue(
				new SqliteContributionReturnLedger(fixture.contributor()).findLatest(fixture.assignmentId()).isEmpty());
		assertEquals("Uncertain publication work", questionTextForCode(fixture.contributor(), "2"));
	}

	@Test
	void publishedJournalStateCompletesDetachedTerminalEvidence() throws Exception {
		Fixture fixture = fixture();
		PendingPublication pending = pendingPublication(fixture, ContributionPublicationJournal.State.PUBLISHED,
				"published-state-recovery.examwork");
		Files.copy(pending.staging(), pending.destination());
		try (ManagedAssetPublicationLock lock = ManagedAssetPublicationLock.acquire(fixture.contributorRoot())) {
			ManagedAssetPublicationRecovery.recoverPending(ApplicationConfig.fromDataRoot(fixture.contributorRoot()),
					lock);
		}
		assertTrue(pending.journal().find(fixture.assignmentId()).isEmpty());
		assertFalse(Files.exists(pending.staging()));
		assertEquals(pending.manifest().packageId(), new SqliteContributionReturnLedger(fixture.contributor())
				.findLatest(fixture.assignmentId()).orElseThrow().packageId());
		assertAssignmentDisposed(fixture, fixture.assignmentId());
		fixture.contributor().verifySchema();
		fixture.contributor().verifyIntegrity();
	}

	@ParameterizedTest
	@ValueSource(strings = { "Teacher Resources/contribution.examwork", "Teacher's Resources/contribution.examwork",
			"Teacher Resources/contributor's return.examwork", "Teacher's Resources/contributor's return.examwork" })
	void publishesContributionWithApostropheInDestination(String relativePath) throws Exception {
		Fixture fixture = fixture();
		Path destination = directory.resolve(relativePath);
		Files.createDirectories(destination.getParent());

		// Create genuine contributor work and publish through the normal export
		// service.
		Path archive = publish(fixture, "Contributor Question", relativePath);
		assertEquals(destination, archive);
		assertTrue(Files.isRegularFile(destination));
		ExamWorkManifest manifest = new ExamWorkArchiveValidator().validate(destination, ApplicationVersion.current(),
				SqliteDatabase.latestSchemaVersion());
		assertEquals(fixture.assignmentId(), manifest.assignmentId());

		// Verify that the coordinator can inspect the published contribution.
		var inspected = new ContributionArchiveInspector(fixture.master()).inspect(destination);
		assertEquals(fixture.assignmentId(), inspected.assignment().assignmentId());
		assertEquals(1, inspected.returnNumber());
		assertEquals(1, inspected.changes().size());
		assertEquals("QUESTION", inspected.changes().getFirst().recordType());

		// Successful publication must record the terminal contribution return.
		var returned = new SqliteContributionReturnLedger(fixture.contributor()).findLatest(fixture.assignmentId())
				.orElseThrow();
		assertEquals(1, returned.returnNumber());
		try (var entries = Files.list(destination.getParent())) {
			assertEquals(List.of(destination), entries.toList());
		}
	}

	@Test
	void publishesOneFinalContributionWithoutCoordinatorAcknowledgement() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Final contributor Question", "single-final-return.examwork");
		ContributionArchiveInspector inspector = new ContributionArchiveInspector(fixture.master());
		var inspected = inspector.inspect(archive);
		assertEquals(1, inspected.returnNumber());
		assertNull(inspected.previousPackageId());
		assertEquals(1, inspected.changes().size());
		assertEquals("QUESTION", inspected.changes().getFirst().recordType());
		assertTrue(inspected.proposedRecords().size() > inspected.changes().size());
		assertEquals(fixture.assignmentId(), inspected.assignment().assignmentId());
		assertTrue(inspected.archiveSha256().matches("[0-9a-f]{64}"));
		assertArrayEquals(new WorkAssignmentLedger(fixture.master()).readBaseline(fixture.assignmentId()).records(),
				readEntry(archive, "baseline/initial-records.jsonl"));

		// No coordinator acknowledgement is necessary to finish the local
		// submission. A second export from the same assignment is forbidden.
		assertThrows(IllegalStateException.class,
				() -> new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
						.export(fixture.assignmentId(), directory.resolve("second-return.examwork")));
		assertEquals(1, new SqliteContributionReturnLedger(fixture.contributor()).findLatest(fixture.assignmentId())
				.orElseThrow().returnNumber());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@Test
	void replacementAfterRejectedContributionInstallsCoordinatorBaseline() throws Exception {
		Fixture fixture = fixture();
		var original = new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow();
		Path contribution = publish(fixture, "Rejected contributor-only question",
				"rejected-replacement-source.examwork");
		var intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(contribution).received().packageId();
		ExchangeRecord proposal = intake.proposedChanges(packageId).getFirst();
		var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId,
				Map.of(key, MasterContributionDecisionLedger.Choice.REJECT), "Reject contributor-only Question");
		new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId());
		UUID replacementId = UUID.randomUUID();
		Path replacement = directory.resolve("replacement-after-rejection.examwork");
		Exam exam = new Exam(31, new Subject(1, "Biology"), new ExamProvider(21, "QCAA"), 2025, "External Assessment");
		new WorkAssignmentIssuanceService(fixture.master(), new ManagedDataLayout(directory.resolve("coordinator")))
				.issue(new WorkAssignmentExporter.Request(exam, replacementId, original.contributorId(),
						original.contributorName(), false, replacement));
		var installed = new WorkAssignmentInstallationCoordinator(
				ApplicationConfig.fromDataRoot(fixture.contributorRoot())).install(replacement);
		assertEquals(replacementId, installed.assignmentId());
		assertEquals("Biology question", questionTextForCode(fixture.contributor(), "1"));
		assertNull(questionTextForCode(fixture.contributor(), "2"));
		requireExactInstalledBaseline(fixture.contributor(), replacementId, "rejected-return-replacement.db");
		assertAssignmentDisposed(fixture, fixture.assignmentId());
		fixture.contributor().verifySchema();
		fixture.contributor().verifyIntegrity();
		fixture.master().verifyIntegrity();
	}

	@Test
	void replacementAfterUnreceivedContributionInstallsCoordinatorBaseline() throws Exception {
		Fixture fixture = fixture();
		var ledger = new WorkAssignmentLedger(fixture.master());
		var original = ledger.find(fixture.assignmentId()).orElseThrow();
		publish(fixture, "Contribution archive lost before coordinator intake", "lost-contribution.examwork");
		assertAssignmentDisposed(fixture, fixture.assignmentId());
		ledger.closeWithoutReturn(fixture.assignmentId(), "Contributor return was not received");
		UUID replacementId = UUID.randomUUID();
		Path replacement = directory.resolve("replacement-after-lost-return.examwork");
		Exam exam = new Exam(31, new Subject(1, "Biology"), new ExamProvider(21, "QCAA"), 2025, "External Assessment");
		new WorkAssignmentIssuanceService(fixture.master(), new ManagedDataLayout(directory.resolve("coordinator")))
				.issue(new WorkAssignmentExporter.Request(exam, replacementId, original.contributorId(),
						original.contributorName(), false, replacement));
		var installed = new WorkAssignmentInstallationCoordinator(
				ApplicationConfig.fromDataRoot(fixture.contributorRoot())).install(replacement);
		assertEquals(replacementId, installed.assignmentId());
		assertEquals("Biology question", questionTextForCode(fixture.contributor(), "1"));
		assertNull(questionTextForCode(fixture.contributor(), "2"));
		requireExactInstalledBaseline(fixture.contributor(), replacementId, "lost-return-replacement.db");
		assertAssignmentDisposed(fixture, fixture.assignmentId());
		fixture.contributor().verifySchema();
		fixture.contributor().verifyIntegrity();
	}

	@Test
	void submittedContributionCannotBeExportedAgain() throws Exception {
		Fixture fixture = fixture();
		Path original = publish(fixture, "First submitted revision", "original-final-return.examwork");
		byte[] originalBytes = Files.readAllBytes(original);
		Path second = directory.resolve("second-final-return.examwork");
		IllegalStateException failure = assertThrows(IllegalStateException.class,
				() -> new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
						.export(fixture.assignmentId(), second));
		assertTrue(failure.getMessage().contains("already been submitted"), failure.getMessage());

		// A submitted assignment cannot publish another contribution. The original
		// archive and detached return evidence remain after live-corpus disposal.
		assertFalse(Files.exists(second));
		assertArrayEquals(originalBytes, Files.readAllBytes(original));
		assertAssignmentDisposed(fixture, fixture.assignmentId());
		assertEquals(0, count(fixture.contributor(), "SELECT COUNT(*) FROM questions"));
		assertTrue(new SqliteContributionReturnLedger(fixture.contributor()).findLatest(fixture.assignmentId())
				.isPresent());
		IOException reopen = assertThrows(IOException.class,
				() -> new WorkAssignmentInstallationCoordinator(
						ApplicationConfig.fromDataRoot(fixture.contributorRoot()))
						.install(directory.resolve("issued.examwork")));
		assertTrue(reopen.getMessage().contains("cannot be reopened"), reopen.getMessage());
		fixture.contributor().verifySchema();
		fixture.contributor().verifyIntegrity();
	}

	@Test
	void subsequentAssignmentInstallationRollsBackAfterIdentityReattachment() throws Exception {
		Fixture fixture = fixture();
		var ledger = new WorkAssignmentLedger(fixture.master());
		var original = ledger.find(fixture.assignmentId()).orElseThrow();
		var sessions = new SqliteContributorAssignmentSessionRepository(fixture.contributor());
		var returns = new SqliteContributionReturnLedger(fixture.contributor());
		var coordinatorLayout = new ManagedDataLayout(directory.resolve("coordinator"));
		var contributorLayout = new ManagedDataLayout(fixture.contributorRoot());
		var installer = new WorkAssignmentInstallationCoordinator(
				ApplicationConfig.fromDataRoot(fixture.contributorRoot()));
		addNewContributorQuestionAndAnswer(fixture);
		Path contribution = directory.resolve("rollback-contribution.examwork");
		new ContributionExporter(fixture.contributor(), contributorLayout).export(fixture.assignmentId(), contribution);
		var published = returns.findLatest(fixture.assignmentId()).orElseThrow();
		assertAssignmentDisposed(fixture, fixture.assignmentId());
		mergeRefreshContribution(fixture.master(), coordinatorLayout, contribution);
		execute(fixture.master(), """
				UPDATE questions
				SET question_text = 'Authoritative revised question'
				WHERE question_code = '2'
				""");
		Exam exam = new Exam(31, new Subject(1, "Biology"), new ExamProvider(21, "QCAA"), 2025, "External Assessment");
		UUID nextId = UUID.randomUUID();
		Path archive = directory.resolve("rollback-assignment.examwork");
		new WorkAssignmentIssuanceService(fixture.master(), coordinatorLayout).issue(new WorkAssignmentExporter.Request(
				exam, nextId, original.contributorId(), original.contributorName(), false, archive));

		// Fail when the session would be published, after the fresh graph and its
		// portable identities have been installed in the same transaction.
		execute(fixture.contributor(), """
				CREATE TRIGGER test_install_failure
				BEFORE INSERT ON contributor_assignment_sessions
				WHEN NEW.assignment_id = '%s'
				BEGIN
				    SELECT RAISE(
				        ABORT,
				        'Injected assignment installation failure'
				    );
				END
				""".formatted(nextId));
		try {
			SQLException failure = assertThrows(SQLException.class, () -> installer.install(archive));
			assertTrue(failure.getMessage().contains("Injected assignment installation failure"), failure.getMessage());
		} finally {
			execute(fixture.contributor(), "DROP TRIGGER test_install_failure");
		}
		assertTrue(sessions.find(nextId).isEmpty());
		assertEquals(0, count(fixture.contributor(), "SELECT COUNT(*) FROM questions"));
		assertEquals(published, returns.findLatest(fixture.assignmentId()).orElseThrow());
		assertAssignmentDisposed(fixture, fixture.assignmentId());
		fixture.contributor().verifySchema();
		fixture.contributor().verifyIntegrity();

		// The complete baseline installs successfully once the injected failure is
		// removed.
		assertEquals(nextId, installer.install(archive).assignmentId());
		assertEquals("Authoritative revised question", questionTextForCode(fixture.contributor(), "2"));
		requireExactInstalledBaseline(fixture.contributor(), nextId, "successful-install-retry.db");
		assertEquals(published, returns.findLatest(fixture.assignmentId()).orElseThrow());
		fixture.contributor().verifySchema();
		fixture.contributor().verifyIntegrity();
	}

	@Test
	void subsequentAssignmentsInstallCompleteBaselinesAfterEachSubmission() throws Exception {
		Fixture fixture = fixture();
		var masterLedger = new WorkAssignmentLedger(fixture.master());
		var originalAssignment = masterLedger.find(fixture.assignmentId()).orElseThrow();
		var sessions = new SqliteContributorAssignmentSessionRepository(fixture.contributor());
		var coordinatorLayout = new ManagedDataLayout(directory.resolve("coordinator"));
		var contributorLayout = new ManagedDataLayout(fixture.contributorRoot());
		var installer = new WorkAssignmentInstallationCoordinator(
				ApplicationConfig.fromDataRoot(fixture.contributorRoot()));
		var exporter = new ContributionExporter(fixture.contributor(), contributorLayout);
		var issuanceService = new WorkAssignmentIssuanceService(fixture.master(), coordinatorLayout);

		// Capture and return work from the first assignment.
		addNewContributorQuestionAndAnswer(fixture);
		Path contribution = directory.resolve("first-contribution.examwork");
		exporter.export(fixture.assignmentId(), contribution);
		assertAssignmentDisposed(fixture, fixture.assignmentId());
		assertEquals(0, count(fixture.contributor(), "SELECT COUNT(*) FROM questions"));
		mergeRefreshContribution(fixture.master(), coordinatorLayout, contribution);
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				masterLedger.find(fixture.assignmentId()).orElseThrow().state());
		assertEquals("New contributor question", questionTextForCode(fixture.master(), "2"));

		// Issue the same Exam to the same contributor again.
		Exam exam = new Exam(31, new Subject(1, "Biology"), new ExamProvider(21, "QCAA"), 2025, "External Assessment");
		UUID newAssignmentId = UUID.randomUUID();
		Path newAssignment = directory.resolve("subsequent-assignment.examwork");
		issuanceService.issue(new WorkAssignmentExporter.Request(exam, newAssignmentId,
				originalAssignment.contributorId(), originalAssignment.contributorName(), false, newAssignment));

		// The next assignment is a fresh authoritative installation. It does not
		// refresh, reopen or retain the submitted predecessor session.
		var installed = installer.install(newAssignment);
		assertEquals(newAssignmentId, installed.assignmentId());
		assertFalse(installed.replay());
		assertEquals(newAssignmentId, sessions.active().orElseThrow().assignmentId());
		assertAssignmentDisposed(fixture, fixture.assignmentId());
		requireExactInstalledBaseline(fixture.contributor(), newAssignmentId, "subsequent-installed.db");
		assertEquals("New contributor question", questionTextForCode(fixture.contributor(), "2"));

		// Capture new work during the second assignment.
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
				    '3',
				    'Third-cycle contributor question',
				    marks,
				    shared_context_capture_required,
				    response_type,
				    source_capture_required
				FROM questions
				WHERE question_code = '2'
				""");
		execute(fixture.contributor(), """
				INSERT INTO answers (
				    question_id,
				    answer_text
				)
				SELECT id, 'Third-cycle contributor answer'
				FROM questions
				WHERE question_code = '3'
				""");
		Path secondContribution = directory.resolve("second-contribution.examwork");
		exporter.export(newAssignmentId, secondContribution);
		assertAssignmentDisposed(fixture, newAssignmentId);
		assertEquals(0, count(fixture.contributor(), "SELECT COUNT(*) FROM questions"));
		mergeRefreshContribution(fixture.master(), coordinatorLayout, secondContribution);
		assertEquals(WorkAssignmentLedger.State.COMPLETE, masterLedger.find(newAssignmentId).orElseThrow().state());

		// A third assignment installs the newly authoritative complete graph.
		UUID thirdAssignmentId = UUID.randomUUID();
		Path thirdAssignment = directory.resolve("third-assignment.examwork");
		issuanceService.issue(new WorkAssignmentExporter.Request(exam, thirdAssignmentId,
				originalAssignment.contributorId(), originalAssignment.contributorName(), false, thirdAssignment));
		var thirdInstalled = installer.install(thirdAssignment);
		assertEquals(thirdAssignmentId, thirdInstalled.assignmentId());
		assertFalse(thirdInstalled.replay());
		assertEquals(thirdAssignmentId, sessions.active().orElseThrow().assignmentId());
		requireExactInstalledBaseline(fixture.contributor(), thirdAssignmentId, "third-installed-baseline.db");
		assertEquals("New contributor question", questionTextForCode(fixture.contributor(), "2"));
		assertEquals("Third-cycle contributor question", questionTextForCode(fixture.contributor(), "3"));
		assertAssignmentDisposed(fixture, fixture.assignmentId());
		assertAssignmentDisposed(fixture, newAssignmentId);
		assertEquals(2, count(fixture.contributor(), """
				SELECT COUNT(*)
				FROM contributor_return_packages
				WHERE assignment_id IN ('%s', '%s')
				""".formatted(fixture.assignmentId(), newAssignmentId)));
		fixture.contributor().verifySchema();
		fixture.contributor().verifyIntegrity();
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@Test
	void supersededRemovedAssignmentCannotBeReactivated() throws Exception {
		Fixture fixture = fixture();
		var ledger = new WorkAssignmentLedger(fixture.master());
		var original = ledger.find(fixture.assignmentId()).orElseThrow();
		var sessions = new SqliteContributorAssignmentSessionRepository(fixture.contributor());
		var removal = new ContributorAssignmentRemovalService(fixture.contributor());
		removal.removeUnchanged(fixture.assignmentId());
		ledger.closeWithoutReturn(fixture.assignmentId(), "Replace an unchanged assignment");
		Exam exam = new Exam(31, new Subject(1, "Biology"), new ExamProvider(21, "QCAA"), 2025, "External Assessment");
		UUID replacementId = UUID.randomUUID();
		Path replacement = directory.resolve("replacement-assignment.examwork");
		new WorkAssignmentIssuanceService(fixture.master(), new ManagedDataLayout(directory.resolve("coordinator")))
				.issue(new WorkAssignmentExporter.Request(exam, replacementId, original.contributorId(),
						original.contributorName(), false, replacement));
		var installer = new WorkAssignmentInstallationCoordinator(
				ApplicationConfig.fromDataRoot(fixture.contributorRoot()));
		assertEquals(replacementId, installer.install(replacement).assignmentId());
		assertThrows(IllegalStateException.class, () -> removal.reactivate(fixture.assignmentId()));
		assertEquals(replacementId, sessions.active().orElseThrow().assignmentId());
		var visibility = new SqliteContributorAssignmentVisibilityRepository(fixture.contributor());
		assertTrue(visibility.find(fixture.assignmentId()).isEmpty());
		assertTrue(sessions.find(fixture.assignmentId()).isEmpty());
		assertThrows(SQLException.class, () -> sessions.readBaseline(fixture.assignmentId()));
		assertEquals(1, count(fixture.contributor(), """
				SELECT COUNT(*)
				FROM corpus_disposal_operations
				WHERE scope_id = '%s'
				  AND reason = 'REMOVED_UNCHANGED'
				  AND state = 'VERIFIED'
				""".formatted(fixture.assignmentId())));
		requireExactInstalledBaseline(fixture.contributor(), replacementId, "replacement-installed.db");
		fixture.contributor().verifySchema();
		fixture.contributor().verifyIntegrity();
	}

	@Test
	void transferredDatabaseDoesNotTrustOriginalAbsolutePublicationDestination() throws Exception {
		Fixture fixture = fixture();
		PendingPublication pending = pendingPublication(fixture, ContributionPublicationJournal.State.PUBLISHING,
				"transferred-recovery.examwork");
		Path transferredRoot = directory.resolve("transferred-contributor");
		Files.createDirectories(transferredRoot);
		Path transferredDatabasePath = transferredRoot.resolve("question-bank.db");
		fixture.contributor().createConsistentSnapshot(transferredDatabasePath);
		SqliteDatabase transferred = new SqliteDatabase(transferredDatabasePath);
		ContributionPublicationJournal transferredJournal = new ContributionPublicationJournal(transferred,
				new ManagedDataLayout(transferredRoot));
		try (ManagedAssetPublicationLock lock = ManagedAssetPublicationLock.acquire(transferredRoot)) {
			IOException failure = assertThrows(IOException.class, () -> transferredJournal.recoverPending(lock));
			assertTrue(failure.getMessage().contains("remains unresolved"), failure.getMessage());
		}
		assertTrue(transferredJournal.find(fixture.assignmentId()).isPresent());
		assertEquals(SqliteContributorAssignmentVisibilityRepository.State.SUBMITTED,
				new SqliteContributorAssignmentVisibilityRepository(transferred).find(fixture.assignmentId())
						.orElseThrow());
		assertTrue(new SqliteContributionReturnLedger(transferred).findLatest(fixture.assignmentId()).isEmpty());
		assertEquals("Uncertain publication work", questionTextForCode(transferred, "2"));
		assertTrue(Files.exists(pending.staging()));
		transferred.verifySchema();
		transferred.verifyIntegrity();
	}

	@Test
	void unrelatedExistingDestinationIsNeverOverwritten() throws Exception {
		Fixture fixture = fixture();
		Path destination = directory.resolve("existing-destination.examwork");
		byte[] unrelated = "existing unrelated archive".getBytes(StandardCharsets.UTF_8);
		Files.write(destination, unrelated);
		IOException failure = assertThrows(IOException.class,
				() -> publish(fixture, "Unsent changed work", destination.getFileName().toString()));
		assertTrue(failure.getMessage().contains("already exists"), failure.getMessage());
		assertArrayEquals(unrelated, Files.readAllBytes(destination));
		assertTrue(
				new SqliteContributionReturnLedger(fixture.contributor()).findLatest(fixture.assignmentId()).isEmpty());
		assertTrue(new ContributionPublicationJournal(fixture.contributor(),
				new ManagedDataLayout(fixture.contributorRoot())).find(fixture.assignmentId()).isEmpty());
		assertEquals("Unsent changed work", questionTextForCode(fixture.contributor(), "2"));
	}
}
