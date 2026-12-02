package au.edu.eq.questionbank.service.workpackage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.ApplicationVersion;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.model.Answer;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamProvider;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.repository.assessment.SqliteAnswerWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteContributorBaselineWriteGuard;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.HistoricalSchemaFixture;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.repository.sqlite.SqliteDirectChanges;
import au.edu.eq.questionbank.service.workpackage.ExamWorkAssetIndex.Reference;

class ContributionArchiveInspectorTest extends ContributionArchiveFixture {

	@Test
	void approvedImagePreparationRejectsAnotherReceivedArchive() throws Exception {
		Fixture fixture = fixture();
		Path original = publishNewContributorImage(fixture, "original-image-return.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(original).received().packageId();
		Map<MasterContributionDecisionLedger.RecordKey, MasterContributionDecisionLedger.Choice> choices = new HashMap<>();
		for (ExchangeRecord proposal : intake.proposedChanges(packageId)) {
			choices.put(new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId()),
					MasterContributionDecisionLedger.Choice.QUEUE_APPLY);
		}
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId, choices,
				"Approve original returned image");
		var preparer = new MasterContributionApprovedImagePreparer(fixture.master());
		assertEquals(1, preparer.prepare(review, original).size());

		// Construct a substituted archive without attempting
		// a prohibited second contributor submission.
		List<ExchangeRecord> alteredRecords = new ArrayList<>();
		for (ExchangeRecord proposal : intake.proposedChanges(packageId)) {
			if ("QUESTION".equals(proposal.recordType())) {
				ObjectNode altered = ((ObjectNode) proposal.values()).deepCopy();
				altered.put("question_text", "Substituted Question content");
				alteredRecords.add(withValues(proposal, altered));
			} else {
				alteredRecords.add(proposal);
			}
		}
		Path substituted = repackage(original, "records/contribution-changes.jsonl", encode(alteredRecords));

		// Verify that the substituted archive is independently valid,
		// but is not the archive recorded by the original intake.
		assertArchiveWellFormed(substituted, fixture.master());
		new ContributionArchiveInspector(fixture.master()).inspect(substituted);
		IOException failure = assertThrows(IOException.class, () -> preparer.prepare(review, substituted));
		assertTrue(failure.getMessage().contains("Image archive differs from durable"), failure.getMessage());
		assertNull(questionTextForCode(fixture.master(), "2"));
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@Test
	void approvedImagePreparationRejectsUnapprovedParentQuestion() throws Exception {
		Fixture fixture = fixture();
		Path archive = publishNewContributorImage(fixture, "rejected-parent-image.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		Map<MasterContributionDecisionLedger.RecordKey, MasterContributionDecisionLedger.Choice> choices = new HashMap<>();
		for (ExchangeRecord proposal : intake.proposedChanges(packageId)) {
			choices.put(new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId()),
					"QUESTION_IMAGE".equals(proposal.recordType()) ? MasterContributionDecisionLedger.Choice.QUEUE_APPLY
							: MasterContributionDecisionLedger.Choice.REJECT);
		}
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId, choices,
				"Reject parent Question but queue image");
		IOException failure = assertThrows(IOException.class,
				() -> new MasterContributionApprovedImagePreparer(fixture.master()).prepare(review, archive));
		assertTrue(failure.getMessage().contains("approved parent Question"), failure.getMessage());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@Test
	void approvedImagePreparationRetainsExactBytesAndPortableOwnership() throws Exception {
		Fixture fixture = fixture();
		Path archive = publishNewContributorImage(fixture, "approved-image-preparation.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		Map<MasterContributionDecisionLedger.RecordKey, MasterContributionDecisionLedger.Choice> choices = new HashMap<>();
		for (ExchangeRecord proposal : intake.proposedChanges(packageId)) {
			choices.put(new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId()),
					MasterContributionDecisionLedger.Choice.QUEUE_APPLY);
		}
		assertEquals(2, choices.size());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId, choices,
				"Approve Question and its new embedded image");
		var prepared = new MasterContributionApprovedImagePreparer(fixture.master()).prepare(review, archive);
		assertEquals(1, prepared.size());
		var image = prepared.getFirst();
		ExchangeRecord sourceImage = intake.proposedChanges(packageId).stream()
				.filter(record -> "QUESTION_IMAGE".equals(record.recordType())).findFirst().orElseThrow();
		assertEquals(sourceImage.recordId(), image.imageId());
		assertEquals(sourceImage.revisionId(), image.proposedRevisionId());
		assertEquals(sourceImage.values().path("question_id").asText(), image.questionId().toString());
		assertEquals(sourceImage.values().path("image_png").asText(), image.sha256());
		byte[] expected = Base64.getDecoder().decode(
				"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwC" + "AAAAC0lEQVR42mP8/x8AAwMCAO3Ry8UAAAAASUVORK5CYII=");
		assertArrayEquals(expected, image.pngBytes());

		// A caller must not be able to mutate the prepared image
		// through the array returned by its accessor.
		byte[] altered = image.pngBytes();
		altered[0] = 0;
		assertArrayEquals(expected, image.pngBytes());

		// Preparation must not import the image or unlock the Exam.
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet result = statement.executeQuery("""
						SELECT COUNT(*)
						FROM question_images
						""")) {
			assertTrue(result.next());
			assertEquals(0, result.getInt(1));
		}
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@Test
	void approvedSharedContextPreparationPreservesPngEvidenceAndMasterLock() throws Exception {
		Fixture fixture = fixture();
		byte[] png = Base64.getDecoder().decode(
				"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwC" + "AAAAC0lEQVR42mP8/x8AAwMCAO3Ry8UAAAAASUVORK5CYII=");
		try (Connection connection = fixture.contributor().openConnection()) {
			connection.setAutoCommit(false);
			try {
				long bookletId;
				try (PreparedStatement lookup = connection.prepareStatement("""
						SELECT id
						FROM exam_booklets
						WHERE booklet_name = 'Paper 1'
						"""); ResultSet rows = lookup.executeQuery()) {
					assertTrue(rows.next());
					bookletId = rows.getLong(1);
					assertFalse(rows.next());
				}
				long contextId;
				try (PreparedStatement insert = connection.prepareStatement("""
						INSERT INTO shared_question_contexts (
						    booklet_id, context_label
						) VALUES (?, 'Imported image context')
						""")) {
					insert.setLong(1, bookletId);
					assertEquals(1, insert.executeUpdate());
				}
				try (Statement statement = connection.createStatement();
						ResultSet rows = statement.executeQuery("SELECT last_insert_rowid()")) {
					assertTrue(rows.next());
					contextId = rows.getLong(1);
				}
				try (PreparedStatement insert = connection.prepareStatement("""
						INSERT INTO shared_question_context_images (
						    shared_context_id, image_order, image_png
						) VALUES (?, 0, ?)
						""")) {
					insert.setLong(1, contextId);
					insert.setBytes(2, png);
					assertEquals(1, insert.executeUpdate());
				}
				try (PreparedStatement insert = connection.prepareStatement("""
						INSERT INTO shared_question_context_content_parts (
						    shared_context_id, content_order,
						    content_type, region_order, image_order
						) VALUES (?, 0, 'IMAGE', NULL, 0)
						""")) {
					insert.setLong(1, contextId);
					assertEquals(1, insert.executeUpdate());
				}
				connection.commit();
			} catch (SQLException | RuntimeException failure) {
				connection.rollback();
				throw failure;
			}
		}
		Path archive = directory.resolve("shared-context-return.examwork");
		new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), archive);
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		Map<MasterContributionDecisionLedger.RecordKey, MasterContributionDecisionLedger.Choice> choices = new HashMap<>();
		for (ExchangeRecord proposal : intake.proposedChanges(packageId)) {
			choices.put(new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId()),
					MasterContributionDecisionLedger.Choice.QUEUE_APPLY);
		}
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId, choices,
				"Approve returned Shared Context image");
		var prepared = new MasterContributionApprovedContextPreparer(fixture.master()).prepare(review, archive);
		assertEquals(1, prepared.size());
		var context = prepared.getFirst();
		assertEquals("SHARED_QUESTION_CONTEXT", context.proposal().recordType());
		assertEquals(1, context.images().size());
		var image = context.images().getFirst();
		assertEquals(0, image.imageOrder());
		assertArrayEquals(png, image.pngBytes());
		byte[] altered = image.pngBytes();
		altered[0] = 0;
		assertArrayEquals(png, image.pngBytes());

		// Preparation must not apply any contributor content.
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet result = statement.executeQuery("""
						SELECT COUNT(*)
						FROM shared_question_contexts
						""")) {
			assertTrue(result.next());
			assertEquals(0, result.getInt(1));
		}
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@Test
	void approvedSharedContextPreparationRejectsDifferentReturnArchive() throws Exception {
		Fixture fixture = fixture();
		Path original = publish(fixture, "Original contributor response", "original-context-lineage.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(original).received().packageId();
		Map<MasterContributionDecisionLedger.RecordKey, MasterContributionDecisionLedger.Choice> choices = new HashMap<>();
		for (ExchangeRecord proposal : intake.proposedChanges(packageId)) {
			choices.put(new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId()),
					MasterContributionDecisionLedger.Choice.QUEUE_APPLY);
		}
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId, choices,
				"Original contribution review");

		// Construct a different but structurally valid archive for the same
		// package identity. No second contributor export is performed.
		ExchangeRecord proposed = intake.proposedChanges(packageId).getFirst();
		ObjectNode alteredValues = ((ObjectNode) proposed.values()).deepCopy();
		alteredValues.put("question_text", "Substituted unapproved contributor response");
		Path substituted = repackage(original, "records/contribution-changes.jsonl",
				encode(List.of(withValues(proposed, alteredValues))));
		assertArchiveWellFormed(substituted, fixture.master());
		assertThrows(IOException.class,
				() -> new MasterContributionApprovedContextPreparer(fixture.master()).prepare(review, substituted));
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
	}

	@Test
	void contributorCanCreateAndCorrectAnswerForIssuedQuestion() throws Exception {
		Fixture fixture = fixture(false, false, true);
		SqliteDatabase database = fixture.contributor();
		var questions = new SqliteQuestionRepository(database);
		var writer = new SqliteAnswerWriter(database, new SqliteExamWriter(database));
		var identities = new SqlitePortableIdentityRepository(database);
		Question issuedAnswered = questions.findAll().stream()
				.filter(question -> "1".equals(question.getQuestionCode())).findFirst().orElseThrow();
		Question issuedUnanswered = questions.findAll().stream()
				.filter(question -> "2".equals(question.getQuestionCode())).findFirst().orElseThrow();
		assertTrue(issuedAnswered.hasAnswer());
		assertFalse(issuedUnanswered.hasAnswer());
		var originalQuestionIdentity = identities.requireByLocalId(EntityType.QUESTION, issuedUnanswered.getId());
		var originalAnswerIdentity = identities.requireByLocalId(EntityType.ANSWER, issuedAnswered.getAnswer().getId());

		// Existing coordinator-owned Answers cannot be
		// duplicated or replaced.
		assertThrows(IllegalStateException.class, () -> writer.insertAnswer(issuedAnswered, "Duplicate", List.of()));
		assertThrows(IllegalStateException.class, () -> writer.updateAnswer(issuedAnswered,
				issuedAnswered.getAnswer().getId(), "Forbidden correction", List.of()));

		// The issued Question remains immutable.
		try (Connection connection = database.openConnection()) {
			assertThrows(IllegalStateException.class, () -> new SqliteContributorBaselineWriteGuard()
					.requireMutable(connection, EntityType.QUESTION, issuedUnanswered.getId()));
		}
		Answer created = writer.insertAnswer(issuedUnanswered, "Contributor first answer", List.of());
		Answer corrected = writer.updateAnswer(issuedUnanswered, created.getId(), "Contributor corrected answer",
				List.of());
		assertEquals(created.getId(), corrected.getId());
		assertEquals("Contributor corrected answer", corrected.getAnswerText());
		assertEquals(originalQuestionIdentity,
				identities.requireByLocalId(EntityType.QUESTION, issuedUnanswered.getId()));
		assertEquals(originalAnswerIdentity,
				identities.requireByLocalId(EntityType.ANSWER, issuedAnswered.getAnswer().getId()));

		// Returning this Answer must not propose replacement
		// of its issued parent Question.
		Path snapshotPath = directory.resolve("missing-answer-snapshot.db");
		database.createConsistentSnapshot(snapshotPath);
		var snapshot = new ContributionSnapshotReader(snapshotPath).read(fixture.assignmentId());
		assertEquals(1, snapshot.delta().candidates().size());
		ExchangeRecord candidate = snapshot.delta().candidates().getFirst();
		assertEquals("ANSWER", candidate.recordType());
		assertEquals(originalQuestionIdentity.portableId().toString(), candidate.values().path("question_id").asText());
		Path contribution = directory.resolve("issued-question-answer.examwork");
		new ContributionExporter(database, new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), contribution);

		// Submission removes permission to alter even
		// contributor-created Answers.
		assertThrows(IllegalStateException.class, () -> writer.updateAnswer(issuedUnanswered, created.getId(),
				"Forbidden post-submission edit", List.of()));
		mergeRefreshContribution(fixture.master(), new ManagedDataLayout(directory.resolve("coordinator")),
				contribution);
		Question merged = new SqliteQuestionRepository(fixture.master()).findAll().stream()
				.filter(question -> "2".equals(question.getQuestionCode())).findFirst().orElseThrow();
		assertEquals("Issued unanswered question", merged.getQuestionText());
		assertTrue(merged.hasAnswer());
		assertEquals("Contributor corrected answer", merged.getAnswer().getAnswerText());
		assertEquals(originalQuestionIdentity.portableId(), new SqlitePortableIdentityRepository(fixture.master())
				.requireByLocalId(EntityType.QUESTION, merged.getId()).portableId());
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
		database.verifySchema();
		database.verifyIntegrity();
	}

	@Test
	void contributorCannotExportReplacementOfIssuedImage() throws Exception {
		Fixture fixture = fixture(true);
		byte[] originalImage = Base64.getDecoder().decode(
				"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwC" + "AAAAC0lEQVR42mP8/x8AAwMCAO3Ry8UAAAAASUVORK5CYII=");
		byte[] replacement = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJ"
				+ "AAAADUlEQVR4nGP4z8DwHwAFAAH/iZk9HQAAAABJRU5ErkJggg==");
		var identities = new SqlitePortableIdentityRepository(fixture.master());
		var originalIdentity = identities.findByLocalId(EntityType.QUESTION_IMAGE, 151L).orElseThrow();

		// Simulate an out-of-band database modification, bypassing
		// ordinary contributor capture and correction services.
		try (Connection connection = fixture.contributor().openConnection();
				PreparedStatement statement = connection.prepareStatement("""
						UPDATE question_images
						SET image_png = ?
						WHERE question_id = (
						    SELECT id
						    FROM questions
						    WHERE question_code = '1'
						)
						""")) {
			statement.setBytes(1, replacement);
			assertEquals(1, statement.executeUpdate());
		}
		Path archive = directory.resolve("prohibited-issued-image-replacement.examwork");
		PackageFormatException failure = assertThrows(PackageFormatException.class,
				() -> new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
						.export(fixture.assignmentId(), archive));
		assertTrue(failure.getMessage().contains("Existing coordinator-owned records cannot be modified"),
				failure.getMessage());

		// Rejected content must not become a published contribution
		// or cause the contributor assignment to be submitted.
		assertFalse(Files.exists(archive));
		assertTrue(
				new SqliteContributionReturnLedger(fixture.contributor()).findLatest(fixture.assignmentId()).isEmpty());
		try (Connection connection = fixture.master().openConnection();
				PreparedStatement statement = connection.prepareStatement("""
						SELECT image_png
						FROM question_images
						WHERE id = 151
						""");
				ResultSet rows = statement.executeQuery()) {
			assertTrue(rows.next());
			assertArrayEquals(originalImage, rows.getBytes(1));
			assertFalse(rows.next());
		}
		var retainedIdentity = identities.findByLocalId(EntityType.QUESTION_IMAGE, 151L).orElseThrow();
		assertEquals(originalIdentity.portableId(), retainedIdentity.portableId());
		assertEquals(originalIdentity.revisionId(), retainedIdentity.revisionId());
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
		fixture.contributor().verifyIntegrity();
	}

	@Test
	void contributorInstallationUsesPortableIdentityIndependentOfLocalPrimaryKey() throws Exception {
		Fixture fixture = fixture();
		var masterIdentities = new SqlitePortableIdentityRepository(fixture.master());
		var contributorIdentities = new SqlitePortableIdentityRepository(fixture.contributor());
		var masterQuestion = masterIdentities.findByLocalId(EntityType.QUESTION, 81L).orElseThrow();
		var contributorQuestion = contributorIdentities
				.findByPortableId(EntityType.QUESTION, masterQuestion.portableId()).orElseThrow();

		// Portable identity survives installation, but the SQLite
		// primary key belongs exclusively to its local database.
		assertEquals(masterQuestion.portableId(), contributorQuestion.portableId());

		// Deliberately preserve different fixture-local IDs so that
		// future cross-database ID assumptions cannot pass unnoticed.
		assertNotEquals(masterQuestion.localId(), contributorQuestion.localId());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertEquals("Biology question", masterQuestionText(fixture.contributor()));
	}

	@Test
	void coordinatorAcceptanceRetainsDetachedContributorProvenance() throws Exception {
		Fixture fixture = fixture();
		Path contribution = publish(fixture, "Accepted contributor text", "accepted-contributor-work.examwork");
		mergeRefreshContribution(fixture.master(), new ManagedDataLayout(directory.resolve("coordinator")),
				contribution);
		assertEquals("Biology question", questionTextForCode(fixture.master(), "1"));
		assertEquals("Accepted contributor text", questionTextForCode(fixture.master(), "2"));
		assertAssignmentDisposed(fixture, fixture.assignmentId());
		assertEquals(0, count(fixture.contributor(), "SELECT COUNT(*) FROM questions"));
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.contributor().verifyIntegrity();
		fixture.master().verifyIntegrity();
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void historicalAssignmentReconciliationEvidenceRemainsInspectableAndInstallable(boolean freshContributor)
			throws Exception {
		Fixture fixture = fixture();
		Path historical = historicalAssignmentWithReconciliationEvidence(fixture);
		var inspection = new WorkAssignmentPackageInspector().inspect(historical, ApplicationVersion.current(),
				SqliteDatabase.latestSchemaVersion());
		assertEquals(1, inspection.context().values().path("reconciliation_evidence").size());
		assertEquals(inspection.baseline(), inspection.records());
		assertArrayEquals(
				new WorkAssignmentLedger(fixture.master()).readBaseline(inspection.manifest().assignmentId()).records(),
				readEntry(historical, "baseline/initial-records.jsonl"));
		Path dataRoot = freshContributor ? directory.resolve("fresh-historical-contributor")
				: fixture.contributorRoot();
		ApplicationConfig config = ApplicationConfig.fromDataRoot(dataRoot);
		Files.createDirectories(dataRoot);
		SqliteDatabase database = new SqliteDatabase(config.databasePath());
		database.initialiseSchema();
		var installer = new WorkAssignmentInstallationCoordinator(config);
		var installed = installer.install(historical);
		assertEquals(inspection.manifest().assignmentId(), installed.assignmentId());
		assertFalse(installed.replay());
		requireExactInstalledBaseline(database, installed.assignmentId(), "historical-installed-baseline.db");
		assertEquals("Biology question", questionTextForCode(database, "1"));
		assertEquals("New contributor question", questionTextForCode(database, "2"));
		assertTrue(installer.install(historical).replay());

		// Legacy mappings are accepted as historical metadata, even when this
		// installation has no local return to reconcile.
		assertEquals(freshContributor ? 0 : 1, count(database, "SELECT COUNT(*) FROM contributor_return_packages"));
		assertAssignmentDisposed(fixture, fixture.assignmentId());
		database.verifySchema();
		database.verifyIntegrity();
		fixture.master().verifyIntegrity();
	}

	@ParameterizedTest
	@ValueSource(strings = { "foreign-contributor", "foreign-master", "duplicate", "invalid-digest", "invalid-identity",
			"invalid-uuid", "not-array", "unsupported-type" })
	void historicalReconciliationEvidenceRejectsMalformedPackages(String defect) throws Exception {
		Fixture fixture = fixture();
		Path historical = historicalAssignmentWithReconciliationEvidence(fixture);
		var inspector = new WorkAssignmentPackageInspector();
		var inspection = inspector.inspect(historical, ApplicationVersion.current(),
				SqliteDatabase.latestSchemaVersion());
		ExchangeRecord context = inspection.context();
		ObjectNode values = (ObjectNode) context.values();
		ArrayNode evidence = (ArrayNode) values.path("reconciliation_evidence");
		ObjectNode entry = (ObjectNode) evidence.get(0);
		ObjectNode mapping = (ObjectNode) entry.path("mapping");
		switch (defect) {
		case "foreign-contributor" -> mapping.put("contributor_id", UUID.randomUUID().toString());
		case "foreign-master" -> mapping.put("master_installation_id", UUID.randomUUID().toString());
		case "duplicate" -> evidence.add(entry.deepCopy());
		case "invalid-digest" -> mapping.put("archive_sha256", "invalid");
		case "invalid-identity" -> entry.put("evidence_id", UUID.randomUUID().toString());
		case "invalid-uuid" -> mapping.put("return_package_id", "invalid");
		case "not-array" -> values.put("reconciliation_evidence", "invalid");
		case "unsupported-type" -> mapping.put("record_type", "EXAM");
		default -> throw new IllegalArgumentException(defect);
		}
		Path malformed = repackage(historical, "records/assignment-context.jsonl",
				encode(List.of(withValues(context, values))));

		// Recomputed checksums make these semantic-validation failures, not ZIP
		// integrity failures. Both public entry points must reject the context.
		assertArchiveWellFormed(malformed, fixture.contributor());
		assertThrows(PackageFormatException.class,
				() -> inspector.inspect(malformed, ApplicationVersion.current(), SqliteDatabase.latestSchemaVersion()));
		assertThrows(PackageFormatException.class, () -> new WorkAssignmentInstallationCoordinator(
				ApplicationConfig.fromDataRoot(fixture.contributorRoot())).install(malformed));
		assertTrue(new SqliteContributorAssignmentSessionRepository(fixture.contributor())
				.find(inspection.manifest().assignmentId()).isEmpty());
		assertEquals(0, count(fixture.contributor(), "SELECT COUNT(*) FROM questions"));
		assertAssignmentDisposed(fixture, fixture.assignmentId());
		assertEquals(1, count(fixture.contributor(), "SELECT COUNT(*) FROM contributor_return_packages"));
		fixture.master().verifyIntegrity();
		fixture.contributor().verifySchema();
		fixture.contributor().verifyIntegrity();
	}

	@Test
	void masterAssetPreflightAcceptsUnchangedSources() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Contributor revision", "verified-assets.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		ManagedDataLayout layout = new ManagedDataLayout(directory.resolve("coordinator"));
		MasterContributionAssetPreflight preflight = new MasterContributionAssetPreflight(fixture.master(), layout);
		preflight.verify(packageId, archive);

		// Asset verification is read-only and cannot unlock the Exam.
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterAssetPreflightRejectsChangedMasterPdf() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Contributor revision", "changed-master-pdf.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		Path masterPdf = directory.resolve("coordinator").resolve("subjects/Biology/exams/questions.pdf");

		// Simulate external filesystem tampering. Ordinary managed-PDF
		// replacement services are already blocked by Batch 02.
		Files.writeString(masterPdf, "Unexpected replacement of master source PDF");
		MasterContributionAssetPreflight preflight = new MasterContributionAssetPreflight(fixture.master(),
				new ManagedDataLayout(directory.resolve("coordinator")));
		IOException failure = assertThrows(IOException.class, () -> preflight.verify(packageId, archive));
		assertTrue(failure.getMessage().contains("Master PDF bytes differ from issued dependency"),
				failure.getMessage());
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
	}

	@Test
	void masterAssetPreflightRejectsDifferentReturnArchive() throws Exception {
		Fixture fixture = fixture();
		Path original = publish(fixture, "First contributor revision", "verified-first.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(original).received().packageId();

		// A different archive is constructed without publishing a prohibited
		// second contribution from the contributor installation.
		ExchangeRecord proposed = intake.proposedChanges(packageId).getFirst();
		ObjectNode altered = ((ObjectNode) proposed.values()).deepCopy();
		altered.put("question_text", "Substituted return content");
		Path substituted = repackage(original, "records/contribution-changes.jsonl",
				encode(List.of(withValues(proposed, altered))));
		MasterContributionAssetPreflight preflight = new MasterContributionAssetPreflight(fixture.master(),
				new ManagedDataLayout(directory.resolve("coordinator")));

		// It must not accept substituted archive bytes as the recorded return.
		assertThrows(IOException.class, () -> preflight.verify(packageId, substituted));
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
	}

	@Test
	void masterAssignmentLockRejectsUnreviewedImageInsertion() throws Exception {
		Fixture fixture = fixture();
		SQLException failure = assertThrows(SQLException.class, () -> execute(fixture.master(), """
				INSERT INTO question_images (
				    question_id,
				    image_png
				)
				VALUES (
				    81,
				    X'89504E470D0A1A0A'
				)
				"""));
		assertTrue(failure.getMessage().contains("Assigned Exam image insertion"), failure.getMessage());
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet result = statement.executeQuery("""
						SELECT COUNT(*)
						FROM question_images
						""")) {
			assertTrue(result.next());
			assertEquals(0, result.getInt(1));
		}
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterDecisionHistoryIsImmutable() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Immutable proposal", "decision-immutable.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		var proposal = intake.proposedChanges(packageId).getFirst();
		var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());
		MasterContributionDecisionLedger ledger = new MasterContributionDecisionLedger(fixture.master());
		var recorded = ledger.record(packageId, Map.of(key, MasterContributionDecisionLedger.Choice.REJECT),
				"Evidence protection regression");
		String reviewId = recorded.reviewId().toString();
		assertThrows(SQLException.class, () -> execute(fixture.master(), """
				UPDATE contribution_review_decisions
				SET choice = 'HOLD'
				WHERE review_id = '%s'
				""".formatted(reviewId)));
		assertThrows(SQLException.class, () -> execute(fixture.master(), """
				DELETE FROM contribution_review_decisions
				WHERE review_id = '%s'
				""".formatted(reviewId)));
		assertThrows(SQLException.class, () -> execute(fixture.master(), """
				UPDATE contribution_review_batches
				SET review_note = 'Altered'
				WHERE review_id = '%s'
				""".formatted(reviewId)));
		assertThrows(SQLException.class, () -> execute(fixture.master(), """
				DELETE FROM contribution_review_batches
				WHERE review_id = '%s'
				""".formatted(reviewId)));
		assertEquals(recorded, ledger.find(recorded.reviewId()).orElseThrow());
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterDecisionsQueueNewQuestionWithoutApplyingIt() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Contributor revision", "decision-new-question.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		ExchangeRecord proposal = intake.proposedChanges(packageId).getFirst();
		var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());
		MasterContributionDecisionLedger ledger = new MasterContributionDecisionLedger(fixture.master());
		var recorded = ledger.record(packageId, Map.of(key, MasterContributionDecisionLedger.Choice.QUEUE_APPLY),
				"Approve a new contributor Question");
		assertEquals(packageId, recorded.packageId());
		assertEquals(1, recorded.decisions().size());
		var decision = recorded.decisions().getFirst();
		assertEquals(MasterContributionDecisionLedger.Choice.QUEUE_APPLY, decision.choice());
		assertEquals(MasterContributionReviewPlanner.ReviewStatus.READY_NEW, decision.preliminaryStatus());
		assertNull(decision.baselineRevisionId());
		assertNull(decision.masterRevisionId());
		assertNull(decision.resultRevisionId());
		assertEquals(recorded, ledger.find(recorded.reviewId()).orElseThrow());

		// Recording the approval does not insert the proposed Question.
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertNull(questionTextForCode(fixture.master(), "2"));
	}

	@Test
	void masterDecisionsRejectCancelledAssignmentReturn() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Contributor Question returned after cancellation",
				"cancelled-return.examwork");
		WorkAssignmentLedger assignments = new WorkAssignmentLedger(fixture.master());
		assignments.closeWithoutReturn(fixture.assignmentId(),
				"Coordinator cancelled assignment before receiving work");

		// Reconstruct evidence that could have been retained by an earlier
		// application release. Current intake must not create this evidence.
		UUID packageId = recordHistoricalHeldReturn(fixture.master(), archive);
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		var received = intake.find(packageId).orElseThrow();
		assertEquals(MasterContributionIntake.IntakeStatus.HELD_LINEAGE, received.status());
		assertThrows(PackageFormatException.class, () -> intake.receive(archive));
		ExchangeRecord proposal = intake.proposedChanges(packageId).getFirst();
		var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());
		MasterContributionDecisionLedger decisions = new MasterContributionDecisionLedger(fixture.master());
		assertThrows(PackageFormatException.class, () -> decisions.recordMerge(packageId));
		assertThrows(IllegalArgumentException.class,
				() -> decisions.record(packageId, Map.of(key, MasterContributionDecisionLedger.Choice.QUEUE_APPLY),
						"Invalid attempt to apply cancelled assignment"));

		// Historical HOLD decisions remain supported, but cannot authorise
		// authoritative corpus changes.
		var held = decisions.record(packageId, Map.of(key, MasterContributionDecisionLedger.Choice.HOLD),
				"Preserve historical rejected lineage");
		assertEquals(MasterContributionDecisionLedger.Choice.HOLD, held.decisions().getFirst().choice());
		assertEquals(MasterContributionReviewPlanner.ReviewStatus.HELD_LINEAGE,
				held.decisions().getFirst().preliminaryStatus());
		assertNull(held.decisions().getFirst().resultRevisionId());
		assertEquals(held, decisions.find(held.reviewId()).orElseThrow());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertNull(questionTextForCode(fixture.master(), "2"));
	}

	@Test
	void masterDecisionsRejectIdenticalSkipWithoutMatchingMasterContent() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Already present", "decision-identical.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		ExchangeRecord proposal = intake.proposedChanges(packageId).getFirst();
		assertThrows(SQLException.class, () -> execute(fixture.master(), """
				UPDATE questions
				SET question_text = 'Already present'
				WHERE id = 81
				"""));
		var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());
		MasterContributionDecisionLedger ledger = new MasterContributionDecisionLedger(fixture.master());
		assertThrows(IllegalArgumentException.class,
				() -> ledger.record(packageId, Map.of(key, MasterContributionDecisionLedger.Choice.SKIP_IDENTICAL),
						"Master already contains identical content"));
		assertEquals("Biology question", masterQuestionText(fixture.master()));
	}

	@Test
	void masterDecisionsRequireCompleteChoicesAndAllowRejection() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Unwanted contributor edit", "decision-rejected.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		MasterContributionDecisionLedger ledger = new MasterContributionDecisionLedger(fixture.master());
		assertThrows(IllegalArgumentException.class, () -> ledger.record(packageId, Map.of(), "Incomplete review"));
		assertThrows(IllegalArgumentException.class, () -> ledger.record(packageId, Map.of(), "  "));
		var proposal = intake.proposedChanges(packageId).getFirst();
		var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());
		var recorded = ledger.record(packageId, Map.of(key, MasterContributionDecisionLedger.Choice.REJECT),
				"Contributor edit not required");
		assertEquals(MasterContributionDecisionLedger.Choice.REJECT, recorded.decisions().getFirst().choice());
		assertNull(recorded.decisions().getFirst().resultRevisionId());
		assertEquals(recorded, ledger.find(recorded.reviewId()).orElseThrow());

		// Rejection does not remove the proposed intake evidence.
		assertEquals(1, intake.proposedChanges(packageId).size());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
	}

	@Test
	void masterEmbeddedPreflightAcceptsVerifiedIssuedImage() throws Exception {
		Fixture fixture = fixture(true);
		Path archive = publish(fixture, "Question with unchanged issued image", "preflight-image-valid.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		var preflight = new MasterContributionAssetPreflight(fixture.master(),
				new ManagedDataLayout(directory.resolve("coordinator")));
		preflight.verify(packageId, archive);

		// Preflight is read-only. No accepted content should have
		// appeared on the master before reviewed application.
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		ExchangeRecord proposed = intake.proposedChanges(packageId).getFirst();
		var key = new MasterContributionDecisionLedger.RecordKey(proposed.recordType(), proposed.recordId());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId,
				Map.of(key, MasterContributionDecisionLedger.Choice.QUEUE_APPLY),
				"Accept Question with verified issued image");
		var result = new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId(), archive,
				new ManagedDataLayout(directory.resolve("coordinator")));
		assertEquals(MasterContributionApplicationCoordinator.Outcome.APPLIED, result.outcomes().getFirst().outcome());
		assertEquals("Biology question", questionTextForCode(fixture.master(), "1"));
		assertEquals("Question with unchanged issued image", questionTextForCode(fixture.master(), "2"));
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
		fixture.contributor().verifyIntegrity();
	}

	@Test
	void masterEmbeddedPreflightRejectsChangedLockedMasterImage() throws Exception {
		Fixture fixture = fixture(true);
		Path archive = publish(fixture, "Contributor proposal with original image",
				"preflight-master-image-drift.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();

		// Deliberately simulate an unexpected direct database
		// modification that bypasses the normal master capture
		// protection. This represents damaged authoritative data,
		// not a permitted application operation.
		execute(fixture.master(), """
				DROP TRIGGER trg_master_capture_question_images_update
				""");
		execute(fixture.master(), """
				UPDATE question_images
				SET image_png = X'0102030405060708090A'
				WHERE question_id = (
				    SELECT id
				    FROM questions
				    WHERE question_code = '1'
				)
				""");
		var preflight = new MasterContributionAssetPreflight(fixture.master(),
				new ManagedDataLayout(directory.resolve("coordinator")));
		IOException failure = assertThrows(IOException.class, () -> preflight.verify(packageId, archive));
		assertTrue(failure.getMessage().contains("Master embedded content differs")
				|| failure.getMessage().contains("Master Question images differ"), failure.getMessage());
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertTrue(new MasterContributionApplicationCoordinator(fixture.master()).find(UUID.randomUUID()).isEmpty());

		// This test deliberately removed a trigger, so schema
		// verification is not expected to pass for the damaged
		// fixture. Referential and SQLite integrity should hold.
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterEmbeddedPreflightRejectsInvalidContributorPngBytes() throws Exception {
		Fixture fixture = fixture(true);

		// Create a new contributor-owned Question and image.
		// The image is deliberately invalid, but its archive hashes
		// will accurately represent the supplied bytes.
		byte[] invalidPng = { 1, 2, 3, 4, 5, 6, 7, 8, 9, 10 };
		Path archive = publishNewContributorImage(fixture, "preflight-invalid-png.examwork", invalidPng);

		// The archive is structurally valid. Binary preflight must
		// independently reject the invalid PNG signature.
		assertArchiveWellFormed(archive, fixture.master());
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		var preflight = new MasterContributionAssetPreflight(fixture.master(),
				new ManagedDataLayout(directory.resolve("coordinator")));
		IOException failure = assertThrows(IOException.class, () -> preflight.verify(packageId, archive));
		assertTrue(failure.getMessage().contains("invalid PNG signature"), failure.getMessage());
		assertEquals("Biology question", questionTextForCode(fixture.master(), "1"));
		assertNull(questionTextForCode(fixture.master(), "2"));

		// Only the original coordinator-owned image may exist.
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT id
						FROM question_images
						""")) {
			assertTrue(rows.next());
			assertEquals(151L, rows.getLong("id"));
			assertFalse(rows.next());
		}
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
		fixture.contributor().verifyIntegrity();
	}

	@Test
	void masterIntakeAcceptsOneReturnAndRecognisesExactReplay() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Only contributor submission", "one-return.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		var first = intake.receive(archive);
		assertFalse(first.duplicate());
		assertEquals(MasterContributionIntake.IntakeStatus.READY_FOR_REVIEW, first.received().status());
		assertEquals(1, first.received().returnNumber());
		assertNull(first.received().previousPackageId());
		assertEquals(1, intake.proposedChanges(first.received().packageId()).size());

		// A duplicate transfer of the same archive is idempotent.
		var replay = intake.receive(archive);
		assertTrue(replay.duplicate());
		assertEquals(first.received(), replay.received());

		// A new return from the same assignment is prohibited locally.
		assertThrows(IllegalStateException.class,
				() -> new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
						.export(fixture.assignmentId(), directory.resolve("second-return.examwork")));
		assertEquals(first.received(), intake.find(first.received().packageId()).orElseThrow());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertNull(questionTextForCode(fixture.master(), "2"));
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterIntakeEvidenceCannotBeUpdatedOrDeleted() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Immutable contribution", "immutable-return.examwork");
		var receipt = new MasterContributionIntake(fixture.master()).receive(archive);
		String packageId = receipt.received().packageId().toString();
		try (Connection connection = fixture.master().openConnection();
				PreparedStatement update = connection.prepareStatement("""
						UPDATE contribution_intake_packages
						SET intake_status = 'HELD_LINEAGE'
						WHERE package_id = ?
						""");
				PreparedStatement remove = connection.prepareStatement("""
						DELETE FROM contribution_intake_proposals WHERE package_id = ?
						""")) {
			update.setString(1, packageId);
			remove.setString(1, packageId);
			assertThrows(SQLException.class, update::executeUpdate);
			assertThrows(SQLException.class, remove::executeUpdate);
		}
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterIntakeRejectsCancelledReturnWithoutRecordingEvidence() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Contributor return after cancellation", "late-first-return.examwork");
		new WorkAssignmentLedger(fixture.master()).closeWithoutReturn(fixture.assignmentId(),
				"Assignment cancelled before package arrival");
		var inspected = new ContributionArchiveInspector(fixture.master()).inspect(archive);
		UUID packageId = inspected.manifest().packageId();
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());

		// Neither the original late return nor repeated delivery may
		// create intake evidence.
		for (int attempt = 0; attempt < 2; attempt++) {
			assertThrows(PackageFormatException.class, () -> intake.receive(archive));
			assertTrue(intake.find(packageId).isEmpty());
			assertTrue(intake.proposedChanges(packageId).isEmpty());
			assertEquals(0, count(fixture.master(), "SELECT COUNT(*) FROM contribution_intake_packages"));
			assertEquals(0, count(fixture.master(), "SELECT COUNT(*) FROM contribution_intake_proposals"));
		}
		assertEquals(WorkAssignmentLedger.State.CANCELLED,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertNull(questionTextForCode(fixture.master(), "2"));
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void masterIntakeRejectsCompetingAndSubsequentReturns(boolean subsequentReturn) throws Exception {
		Fixture fixture = fixture();
		Path original = publish(fixture, "Legitimate final contributor submission", "legitimate-return.examwork");
		Path competing = reidentifyContribution(original, subsequentReturn);

		// Establish that the competing archive is structurally valid.
		// It must be rejected because of assignment lifecycle and lineage,
		// not because of malformed archive contents.
		var inspected = new ContributionArchiveInspector(fixture.master()).inspect(competing);
		UUID competingId = inspected.manifest().packageId();
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		if (subsequentReturn) {

			// A subsequent return cannot arrive before the final first return.
			assertThrows(PackageFormatException.class, () -> intake.receive(competing));
			assertEquals(0, count(fixture.master(), "SELECT COUNT(*) FROM contribution_intake_packages"));
			assertEquals(0, count(fixture.master(), "SELECT COUNT(*) FROM contribution_intake_proposals"));
		}
		var first = intake.receive(original);
		UUID originalId = first.received().packageId();
		assertNotEquals(originalId, competingId);
		int proposals = count(fixture.master(), "SELECT COUNT(*) FROM contribution_intake_proposals");
		assertThrows(PackageFormatException.class, () -> intake.receive(competing));
		assertTrue(intake.find(competingId).isEmpty());
		assertEquals(first.received(), intake.find(originalId).orElseThrow());
		assertEquals(1, count(fixture.master(), "SELECT COUNT(*) FROM contribution_intake_packages"));
		assertEquals(proposals, count(fixture.master(), "SELECT COUNT(*) FROM contribution_intake_proposals"));

		// Refusing the competing return must not poison the legitimate
		// first return or prevent its review and application.
		assertTrue(new MasterContributionReviewPlanner(fixture.master()).planPending(originalId).isPresent());
		var retry = intake.receive(original);
		assertTrue(retry.duplicate());
		assertEquals(first.received(), retry.received());
		ExchangeRecord proposal = intake.proposedChanges(originalId).getFirst();
		var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(originalId,
				Map.of(key, MasterContributionDecisionLedger.Choice.QUEUE_APPLY), "Accept legitimate final return");
		var applied = new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId());
		assertFalse(applied.duplicate());
		assertEquals("Legitimate final contributor submission", questionTextForCode(fixture.master(), "2"));
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterIntakeRejectsPackageIdReusedForDifferentValidArchiveBytes() throws Exception {
		Fixture fixture = fixture();
		Path original = publish(fixture, "First submitted text", "submitted.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		var recorded = intake.receive(original);
		List<ExchangeRecord> changes = new ExamWorkJsonlCodec()
				.readRecords(new ByteArrayInputStream(readEntry(original, "records/contribution-changes.jsonl")));
		ExchangeRecord question = changes.getFirst();
		ObjectNode values = (ObjectNode) question.values();
		values.put("question_text", "Different submitted text");
		Path reused = repackage(original, "records/contribution-changes.jsonl",
				encode(List.of(withValues(question, values))));
		assertArchiveWellFormed(reused, fixture.master());
		assertThrows(PackageFormatException.class, () -> intake.receive(reused));
		assertEquals(recorded.received(), intake.find(recorded.received().packageId()).orElseThrow());
		assertEquals(1, intake.proposedChanges(recorded.received().packageId()).size());
	}

	@Test
	void masterIntakeRejectsWrongTypeAndForeignReturnsWithoutMutation() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Valid contributor submission", "foreign-return.examwork");
		MasterContributionIntake masterIntake = new MasterContributionIntake(fixture.master());

		// An issued Work Assignment is a valid archive, but is not
		// a Contribution and must not enter the intake workflow.
		assertThrows(PackageFormatException.class, () -> masterIntake.receive(directory.resolve("issued.examwork")));
		SqliteDatabase empty = new SqliteDatabase(directory.resolve("foreign-master.db"));
		empty.initialiseSchema();
		assertThrows(PackageFormatException.class, () -> new MasterContributionIntake(empty).receive(archive));
		assertThrows(PackageFormatException.class,
				() -> new MasterContributionIntake(fixture.contributor()).receive(archive));
		for (SqliteDatabase database : List.of(fixture.master(), fixture.contributor(), empty)) {
			assertEquals(0, count(database, "SELECT COUNT(*) FROM contribution_intake_packages"));
			assertEquals(0, count(database, "SELECT COUNT(*) FROM contribution_intake_proposals"));
			database.verifyIntegrity();
		}
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertNull(questionTextForCode(fixture.master(), "2"));
	}

	@Test
	void masterPendingReviewCanResumeAfterCancellationUntilApplication() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Contributor work awaiting reconciliation", "pending-review.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		MasterContributionReviewPlanner planner = new MasterContributionReviewPlanner(fixture.master());
		var firstReceipt = intake.receive(archive);
		assertFalse(firstReceipt.duplicate());
		UUID packageId = firstReceipt.received().packageId();
		var firstPlan = planner.planPending(packageId).orElseThrow();
		assertEquals(1, firstPlan.assessments().size());
		assertEquals(MasterContributionReviewPlanner.ReviewStatus.READY_NEW,
				firstPlan.assessments().getFirst().status());

		// Simulate cancellation of review rather than cancellation of
		// the underlying assignment.
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertNull(questionTextForCode(fixture.master(), "2"));
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		var secondReceipt = intake.receive(archive);
		assertTrue(secondReceipt.duplicate());
		assertEquals(firstReceipt.received(), secondReceipt.received());
		var secondPlan = planner.planPending(packageId).orElseThrow();
		assertEquals(firstPlan.assessments(), secondPlan.assessments());
		assertNull(questionTextForCode(fixture.master(), "2"));
		ApplicationConfig config = ApplicationConfig.fromDataRoot(directory.resolve("coordinator"));
		SqliteDatabase reopened = new SqliteDatabase(config.databasePath());
		MasterContributionIntake reopenedIntake = new MasterContributionIntake(reopened);
		MasterContributionReviewPlanner reopenedPlanner = new MasterContributionReviewPlanner(reopened);
		var thirdReceipt = reopenedIntake.receive(archive);
		assertTrue(thirdReceipt.duplicate());
		assertEquals(firstReceipt.received(), thirdReceipt.received());
		var thirdPlan = reopenedPlanner.planPending(packageId).orElseThrow();
		assertEquals(firstPlan.assessments(), thirdPlan.assessments());
		assertNull(questionTextForCode(reopened, "2"));
		ExchangeRecord proposal = reopenedIntake.proposedChanges(packageId).getFirst();
		var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());
		var review = new MasterContributionDecisionLedger(reopened).record(packageId,
				Map.of(key, MasterContributionDecisionLedger.Choice.QUEUE_APPLY),
				"Accept previously cancelled contribution review");
		var applied = new MasterContributionApplicationCoordinator(reopened).execute(review.reviewId());
		assertFalse(applied.duplicate());
		assertEquals(MasterContributionApplicationCoordinator.Outcome.APPLIED, applied.outcomes().getFirst().outcome());
		assertEquals("Biology question", masterQuestionText(reopened));
		assertEquals("Contributor work awaiting reconciliation", questionTextForCode(reopened, "2"));
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(reopened).find(fixture.assignmentId()).orElseThrow().state());

		// The same archive was retryable while review remained pending.
		// Completion removes intake eligibility permanently.
		assertThrows(PackageFormatException.class, () -> reopenedIntake.receive(archive));
		assertEquals(firstReceipt.received(), reopenedIntake.find(packageId).orElseThrow());
		assertTrue(reopenedPlanner.planPending(packageId).isEmpty());
		assertEquals(1, count(reopened, "SELECT COUNT(*) FROM contribution_intake_packages"));
		assertEquals(1, count(reopened, "SELECT COUNT(*) FROM contribution_intake_proposals"));
		assertEquals("Contributor work awaiting reconciliation", questionTextForCode(reopened, "2"));
		reopened.verifySchema();
		reopened.verifyIntegrity();
	}

	@Test
	void masterReviewCannotClaimUnapprovedConcurrentContent() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Matching text", "review-identical.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		assertThrows(SQLException.class, () -> execute(fixture.master(), """
				UPDATE questions
				SET question_text = 'Matching text'
				WHERE id = 81
				"""));
		var plan = new MasterContributionReviewPlanner(fixture.master()).plan(packageId);
		var assessment = plan.assessments().getFirst();
		assertEquals(MasterContributionReviewPlanner.ReviewStatus.READY_NEW, assessment.status());
		assertNull(assessment.baselineRevisionId());
		assertNull(assessment.masterRevisionId());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
	}

	@Test
	void masterReviewKeepsCancelledAssignmentReturnHeld() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Historical late contributor Question", "review-late-return.examwork");
		new WorkAssignmentLedger(fixture.master()).closeWithoutReturn(fixture.assignmentId(),
				"Cancelled before contribution was received");
		UUID packageId = recordHistoricalHeldReturn(fixture.master(), archive);
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		var received = intake.find(packageId).orElseThrow();
		assertEquals(MasterContributionIntake.IntakeStatus.HELD_LINEAGE, received.status());
		MasterContributionReviewPlanner planner = new MasterContributionReviewPlanner(fixture.master());
		var firstReview = planner.plan(packageId);
		assertEquals(MasterContributionReviewPlanner.ReviewStatus.HELD_LINEAGE,
				firstReview.assessments().getFirst().status());
		assertTrue(planner.planPending(packageId).isEmpty());

		// Historical evidence remains readable, but redelivery must not
		// promote the cancelled return into an actionable submission.
		assertThrows(PackageFormatException.class, () -> intake.receive(archive));
		var secondReview = planner.plan(packageId);
		assertEquals(firstReview.assessments(), secondReview.assessments());
		assertEquals(received, intake.find(packageId).orElseThrow());
		assertTrue(planner.planPending(packageId).isEmpty());
		assertEquals(1, count(fixture.master(), "SELECT COUNT(*) FROM contribution_intake_packages"));
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertNull(questionTextForCode(fixture.master(), "2"));
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterReviewPreservesBaselineAgainstCoordinatorCorrection() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Contributor revision", "review-stale.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();
		assertThrows(SQLException.class, () -> execute(fixture.master(), """
				UPDATE questions
				SET question_text = 'Master correction'
				WHERE id = 81
				"""));
		var plan = new MasterContributionReviewPlanner(fixture.master()).plan(packageId);
		var assessment = plan.assessments().getFirst();
		assertEquals(MasterContributionReviewPlanner.ReviewStatus.READY_NEW, assessment.status());
		assertNull(assessment.baselineRevisionId());
		assertNull(assessment.masterRevisionId());
		assertNull(assessment.masterRecordSha256());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
	}

	@Test
	void masterReviewProtectsBaselineQuestionAgainstDeletion() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Contributor revision", "review-missing-master.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(archive).received().packageId();

		// The coordinator's issued Question and Answer remain protected
		// for the entire active assignment.
		assertThrows(SQLException.class, () -> execute(fixture.master(), """
				DELETE FROM answers
				WHERE question_id = 81
				"""));
		assertThrows(SQLException.class, () -> execute(fixture.master(), """
				DELETE FROM questions
				WHERE id = 81
				"""));
		var plan = new MasterContributionReviewPlanner(fixture.master()).plan(packageId);
		assertEquals(1, plan.assessments().size());
		var assessment = plan.assessments().getFirst();

		// The contribution contains a new Question 2.
		// It does not propose an update to baseline Question 1.
		assertEquals(MasterContributionReviewPlanner.ReviewStatus.READY_NEW, assessment.status());
		assertEquals("QUESTION", assessment.recordType());
		assertNull(assessment.baselineRevisionId());
		assertNull(assessment.masterRevisionId());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		fixture.master().verifyIntegrity();
	}

	@Test
	void masterReviewRecognisesNewContributorQuestion() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Contributor revision", "review-new-question.examwork");
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		var receipt = intake.receive(archive);
		var plan = new MasterContributionReviewPlanner(fixture.master()).plan(receipt.received().packageId());
		assertEquals(MasterContributionIntake.IntakeStatus.READY_FOR_REVIEW, plan.intakeStatus());
		assertEquals(fixture.assignmentId(), plan.assignmentId());
		assertEquals(1, plan.assessments().size());
		var assessment = plan.assessments().getFirst();
		assertEquals(MasterContributionReviewPlanner.ReviewStatus.READY_NEW, assessment.status());
		assertNull(assessment.baselineRevisionId());
		assertNull(assessment.masterRevisionId());
		assertNull(assessment.masterRecordSha256());
		assertEquals(intake.proposedChanges(receipt.received().packageId()).getFirst().revisionId(),
				assessment.proposedRevisionId());
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertNull(questionTextForCode(fixture.master(), "2"));
	}

	@Test
	void masterReviewRecognisesNewQuestionWithoutInsertingIt() throws Exception {
		Fixture fixture = fixture();
		var session = new SqliteContributorAssignmentSessionRepository(fixture.contributor())
				.find(fixture.assignmentId()).orElseThrow();
		try (Connection connection = fixture.contributor().openConnection();
				PreparedStatement source = connection.prepareStatement("""
						SELECT question.booklet_id,
						       question.classification_node_id
						FROM questions question
						JOIN exam_booklets booklet
						    ON booklet.id = question.booklet_id
						WHERE booklet.exam_id = ?
						  AND question.question_code = '1'
						""");
				PreparedStatement insert = connection.prepareStatement("""
						INSERT INTO questions (
						    booklet_id,
						    classification_node_id,
						    question_code,
						    question_text,
						    marks,
						    shared_context_capture_required
						)
						VALUES (?, ?, '2', 'New contributor question', 3, 0)
						""")) {
			source.setLong(1, session.examLocalId());
			long bookletId;
			long classificationId;
			try (ResultSet result = source.executeQuery()) {
				assertTrue(result.next());
				bookletId = result.getLong("booklet_id");
				classificationId = result.getLong("classification_node_id");
				assertFalse(result.next());
			}

			// Reuse valid contributor-local Booklet and classification
			// identities from the installed assignment.
			insert.setLong(1, bookletId);
			insert.setLong(2, classificationId);
			assertEquals(1, SqliteDirectChanges.executeUpdate(insert));
		}
		Path archive = directory.resolve("review-new-question.examwork");
		new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), archive);
		MasterContributionIntake intake = new MasterContributionIntake(fixture.master());
		var receipt = intake.receive(archive);
		var plan = new MasterContributionReviewPlanner(fixture.master()).plan(receipt.received().packageId());
		assertEquals(1, plan.assessments().size());
		var assessment = plan.assessments().getFirst();
		assertEquals("QUESTION", assessment.recordType());
		assertEquals(MasterContributionReviewPlanner.ReviewStatus.READY_NEW, assessment.status());
		assertNull(assessment.baselineRevisionId());
		assertNull(assessment.masterRevisionId());

		// Inspection and review must not insert the contributor's Question
		// into the authoritative coordinator database.
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet result = statement.executeQuery("""
						SELECT COUNT(*)
						FROM questions
						WHERE question_code = '2'
						""")) {
			assertTrue(result.next());
			assertEquals(0, result.getInt(1));
		}
	}

	@Test
	void migrationToVersion35InstallsProtectedIntakeTables() throws Exception {
		SqliteDatabase database = new SqliteDatabase(directory.resolve("v35-migration.db"));
		database.initialiseSchema();
		assertEquals(SqliteDatabase.latestSchemaVersion(), database.schemaVersion());
		try (Connection connection = database.openConnection()) {
			connection.setAutoCommit(false);
			try (Statement statement = connection.createStatement()) {
				HistoricalSchemaFixture.removeVersion35Objects(statement);
				assertEquals(1, SqliteDirectChanges.executeUpdate(statement, """
						UPDATE schema_version
						SET version = 34
						WHERE version = %d
						""".formatted(SqliteDatabase.latestSchemaVersion())));
				connection.commit();
			} catch (SQLException | RuntimeException failure) {
				connection.rollback();
				throw failure;
			}
		}
		assertEquals(34, database.schemaVersion());
		database.verifySchema();
		database.initialiseSchema();
		assertEquals(SqliteDatabase.latestSchemaVersion(), database.schemaVersion());
		database.verifySchema();
		database.verifyIntegrity();
	}

	@Test
	void migrationToVersion36InstallsProtectedReviewTables() throws Exception {
		SqliteDatabase database = new SqliteDatabase(directory.resolve("v36-migration.db"));
		database.initialiseSchema();
		assertEquals(SqliteDatabase.latestSchemaVersion(), database.schemaVersion());
		try (Connection connection = database.openConnection()) {
			connection.setAutoCommit(false);
			try (Statement statement = connection.createStatement()) {
				HistoricalSchemaFixture.removeVersion36Objects(statement);
				assertEquals(1, SqliteDirectChanges.executeUpdate(statement, """
						UPDATE schema_version
						SET version = 35
						WHERE version = %d
						""".formatted(SqliteDatabase.latestSchemaVersion())));
				connection.commit();
			} catch (SQLException | RuntimeException failure) {
				connection.rollback();
				throw failure;
			}
		}
		assertEquals(35, database.schemaVersion());
		database.verifySchema();
		database.initialiseSchema();
		assertEquals(SqliteDatabase.latestSchemaVersion(), database.schemaVersion());
		database.verifySchema();
		database.verifyIntegrity();
	}

	@Test
	void migrationToVersion37InstallsProtectedApplicationTables() throws Exception {
		SqliteDatabase database = new SqliteDatabase(directory.resolve("v37-migration.db"));
		database.initialiseSchema();
		assertEquals(SqliteDatabase.latestSchemaVersion(), database.schemaVersion());
		try (Connection connection = database.openConnection()) {
			connection.setAutoCommit(false);
			try (Statement statement = connection.createStatement()) {
				HistoricalSchemaFixture.removeVersion37Objects(statement);
				assertEquals(1, SqliteDirectChanges.executeUpdate(statement, """
						UPDATE schema_version
						SET version = 36
						WHERE version = %d
						""".formatted(SqliteDatabase.latestSchemaVersion())));
				connection.commit();
			} catch (SQLException | RuntimeException failure) {
				connection.rollback();
				throw failure;
			}
		}
		assertEquals(36, database.schemaVersion());
		database.verifySchema();
		database.initialiseSchema();
		assertEquals(SqliteDatabase.latestSchemaVersion(), database.schemaVersion());
		database.verifySchema();
		database.verifyIntegrity();
	}

	@Test
	void migrationToVersion43InstallsReceiptAcknowledgementLedger() throws Exception {
		SqliteDatabase database = new SqliteDatabase(directory.resolve("v43-migration.db"));
		database.initialiseSchema();
		assertEquals(SqliteDatabase.latestSchemaVersion(), database.schemaVersion());
		try (Connection connection = database.openConnection()) {
			connection.setAutoCommit(false);
			try (Statement statement = connection.createStatement()) {
				HistoricalSchemaFixture.removeVersion43Objects(statement);
				assertEquals(1, SqliteDirectChanges.executeUpdate(statement, """
						UPDATE schema_version
						SET version = 42
						WHERE version = %d
						""".formatted(SqliteDatabase.latestSchemaVersion())));
				connection.commit();
			} catch (SQLException | RuntimeException failure) {
				connection.rollback();
				throw failure;
			}
		}
		assertEquals(42, database.schemaVersion());
		database.verifySchema();
		database.initialiseSchema();
		assertEquals(SqliteDatabase.latestSchemaVersion(), database.schemaVersion());
		database.verifySchema();
		database.verifyIntegrity();
	}

	@Test
	void migrationToVersion44InstallsQuestionContentPartPermissions() throws Exception {
		SqliteDatabase database = new SqliteDatabase(directory.resolve("v44-migration.db"));
		database.initialiseSchema();
		assertEquals(SqliteDatabase.latestSchemaVersion(), database.schemaVersion());
		try (Connection connection = database.openConnection()) {
			connection.setAutoCommit(false);
			try (Statement statement = connection.createStatement()) {
				HistoricalSchemaFixture.removeVersion44Objects(statement);
				assertEquals(1, SqliteDirectChanges.executeUpdate(statement, """
						UPDATE schema_version
						SET version = 43
						WHERE version = %d
						""".formatted(SqliteDatabase.latestSchemaVersion())));
				connection.commit();
			} catch (SQLException | RuntimeException failure) {
				connection.rollback();
				throw failure;
			}
		}
		assertEquals(43, database.schemaVersion());
		database.verifySchema();
		database.initialiseSchema();
		assertEquals(SqliteDatabase.latestSchemaVersion(), database.schemaVersion());
		database.verifySchema();
		database.verifyIntegrity();
	}

	@Test
	void migrationToVersion45InstallsApprovedImageInsertionGuard() throws Exception {
		SqliteDatabase database = new SqliteDatabase(directory.resolve("v45-migration.db"));
		database.initialiseSchema();
		assertEquals(SqliteDatabase.latestSchemaVersion(), database.schemaVersion());

		// Reconstruct v44 from the latest schema.
		// This removes v45, v46 and v47 additions in dependency order.
		try (Connection connection = database.openConnection()) {
			connection.setAutoCommit(false);
			try (Statement statement = connection.createStatement()) {
				HistoricalSchemaFixture.removeVersion45Objects(statement);
				assertEquals(1, SqliteDirectChanges.executeUpdate(statement, """
						UPDATE schema_version
						SET version = 44
						WHERE version = %d
						""".formatted(SqliteDatabase.latestSchemaVersion())));
				connection.commit();
			} catch (SQLException | RuntimeException failure) {
				connection.rollback();
				throw failure;
			}
		}
		assertEquals(44, database.schemaVersion());
		database.verifySchema();

		// Initialisation applies v45 and verifies its image-insertion
		// guard before proceeding through v46 and v47.
		database.initialiseSchema();
		assertEquals(SqliteDatabase.latestSchemaVersion(), database.schemaVersion());
		database.verifySchema();
		database.verifyIntegrity();
	}

	@Test
	void newAssignmentsOmitReconciliationEvidenceAndPreserveCanonicalBaseline() throws Exception {
		Fixture fixture = fixture();
		var inspector = new WorkAssignmentPackageInspector();
		var initial = inspector.inspect(directory.resolve("issued.examwork"), ApplicationVersion.current(),
				SqliteDatabase.latestSchemaVersion());
		assertFalse(initial.context().values().has("reconciliation_evidence"));
		assertEquals(initial.baseline(), initial.records());
		var ledger = new WorkAssignmentLedger(fixture.master());
		var assignment = ledger.find(fixture.assignmentId()).orElseThrow();
		addNewContributorQuestionAndAnswer(fixture);
		Path contribution = directory.resolve("evidence-contribution.examwork");
		new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), contribution);
		var intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(contribution).received().packageId();
		var review = new MasterContributionDecisionLedger(fixture.master()).recordMerge(packageId);
		new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId(), contribution,
				new ManagedDataLayout(directory.resolve("coordinator")));
		Exam exam = new Exam(31, new Subject(1, "Biology"), new ExamProvider(21, "QCAA"), 2025, "External Assessment");
		UUID newAssignmentId = UUID.randomUUID();
		Path newAssignment = directory.resolve("assignment-without-evidence.examwork");
		new WorkAssignmentIssuanceService(fixture.master(), new ManagedDataLayout(directory.resolve("coordinator")))
				.issue(new WorkAssignmentExporter.Request(exam, newAssignmentId, assignment.contributorId(),
						assignment.contributorName(), false, newAssignment));
		var inspection = inspector.inspect(newAssignment, ApplicationVersion.current(),
				SqliteDatabase.latestSchemaVersion());
		assertFalse(inspection.context().values().has("reconciliation_evidence"));
		assertEquals(inspection.baseline(), inspection.records());
		assertTrue(inspection.records().stream()
				.noneMatch(record -> record.recordType().equals("ASSIGNMENT_RECONCILIATION_EVIDENCE")));
		assertArrayEquals(ledger.readBaseline(newAssignmentId).records(),
				readEntry(newAssignment, "baseline/initial-records.jsonl"));
		assertArrayEquals(readEntry(newAssignment, "records/subject-graph.jsonl"),
				readEntry(newAssignment, "baseline/initial-records.jsonl"));
		assertEquals(2, inspection.records().stream().filter(record -> record.recordType().equals("QUESTION")).count());
		assertEquals(2, inspection.records().stream().filter(record -> record.recordType().equals("ANSWER")).count());

		// Accepted identities and revisions remain authoritative baseline records.
		// Removing their historical context copy must not remove coordinator mappings.
		try (Connection connection = fixture.master().openConnection();
				PreparedStatement statement = connection.prepareStatement("""
						SELECT mapping.record_type, mapping.record_id, mapping.canonical_record_id,
						       outcome.resulting_revision_id
						FROM contribution_application_entity_mappings mapping
						JOIN contribution_application_results outcome
						  ON outcome.review_id = mapping.review_id
						 AND outcome.record_type = mapping.record_type
						 AND outcome.record_id = mapping.record_id
						WHERE mapping.review_id = ?
						""")) {
			statement.setString(1, review.reviewId().toString());
			try (ResultSet rows = statement.executeQuery()) {
				int mappings = 0;
				while (rows.next()) {
					String type = rows.getString("record_type");
					UUID canonicalId = UUID.fromString(rows.getString("canonical_record_id"));
					UUID revisionId = UUID.fromString(rows.getString("resulting_revision_id"));
					assertNotEquals(rows.getString("record_id"), canonicalId.toString());
					assertTrue(inspection.baseline().stream().anyMatch(record -> record.recordType().equals(type)
							&& record.recordId().equals(canonicalId) && record.revisionId().equals(revisionId)));
					mappings++;
				}
				assertEquals(2, mappings);
			}
		}
		var installed = new WorkAssignmentInstallationCoordinator(
				ApplicationConfig.fromDataRoot(fixture.contributorRoot())).install(newAssignment);
		assertEquals(newAssignmentId, installed.assignmentId());
		requireExactInstalledBaseline(fixture.contributor(), newAssignmentId, "without-evidence-baseline.db");
		assertEquals("New contributor question", questionTextForCode(fixture.contributor(), "2"));
		assertAssignmentDisposed(fixture, fixture.assignmentId());
		assertEquals(1, count(fixture.contributor(), "SELECT COUNT(*) FROM contributor_return_packages"));
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
		fixture.contributor().verifyIntegrity();
	}

	@Test
	void ordinaryMasterCaptureWritesAreBlockedWhileAssigned() throws Exception {
		Fixture fixture = fixture();
		SQLException questionFailure = assertThrows(SQLException.class, () -> execute(fixture.master(), """
				UPDATE questions
				SET question_text = 'Unauthorised master correction'
				WHERE id = 81
				"""));
		assertTrue(questionFailure.getMessage().contains("Assigned Exam capture is read-only on the master"));
		SQLException answerFailure = assertThrows(SQLException.class, () -> execute(fixture.master(), """
				UPDATE answers
				SET answer_text = 'Unauthorised master answer'
				WHERE id = 91
				"""));
		assertTrue(answerFailure.getMessage().contains("Assigned Exam capture is read-only on the master"));
		assertThrows(SQLException.class, () -> execute(fixture.master(), """
				DELETE FROM answers
				WHERE id = 91
				"""));
		assertEquals("Biology question", masterQuestionText(fixture.master()));
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifyIntegrity();
	}

	@Test
	void ordinaryMasterPdfRegionWriteRemainsBlocked() throws Exception {
		Fixture fixture = fixture();
		SQLException failure = assertThrows(SQLException.class, () -> execute(fixture.master(), """
				INSERT INTO question_regions (
				    question_id,
				    region_order,
				    booklet_id,
				    page_number,
				    x, y, width, height
				)
				VALUES (
				    81, 0, 61, 1,
				    0.1, 0.1, 0.4, 0.4
				)
				"""));
		assertTrue(failure.getMessage().contains("Assigned Exam capture is read-only on the master"));
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifyIntegrity();
	}

	@Test
	void ordinaryMasterSharedContextInsertionRemainsBlocked() throws Exception {
		Fixture fixture = fixture();
		assertThrows(SQLException.class, () -> execute(fixture.master(), """
				INSERT INTO shared_question_contexts (
				    booklet_id, context_label
				) VALUES (61, 'Unauthorised master context')
				"""));
		try (Connection connection = fixture.master().openConnection();
				Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("""
						SELECT COUNT(*)
						FROM shared_question_contexts
						""")) {
			assertTrue(rows.next());
			assertEquals(0, rows.getInt(1));
		}
		assertEquals(WorkAssignmentLedger.State.ACTIVE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		fixture.master().verifySchema();
		fixture.master().verifyIntegrity();
	}

	@Test
	void outstandingCoordinatorAssignmentsChangeAfterCancellationAndReissue() throws Exception {
		Fixture fixture = fixture();
		var resolver = new ContributorCorpusScopeResolver(fixture.master());
		var ledger = new WorkAssignmentLedger(fixture.master());
		assertTrue(resolver.hasOutstandingCoordinatorAssignments());
		var issued = ledger.find(fixture.assignmentId()).orElseThrow();
		ledger.closeWithoutReturn(fixture.assignmentId(), "Cancel assignment before receiving contributor work");
		assertEquals(WorkAssignmentLedger.State.CANCELLED, ledger.find(fixture.assignmentId()).orElseThrow().state());
		assertFalse(resolver.hasOutstandingCoordinatorAssignments());
		Exam exam = new Exam(31, new Subject(1, "Biology"), new ExamProvider(21, "QCAA"), 2025, "External Assessment");
		var replacement = new WorkAssignmentIssuanceService(fixture.master(),
				new ManagedDataLayout(directory.resolve("coordinator")))
				.issue(new WorkAssignmentExporter.Request(exam, UUID.randomUUID(), issued.contributorId(),
						issued.contributorName(), false, directory.resolve("replacement-assignment.examwork")));
		assertEquals(WorkAssignmentLedger.State.ACTIVE, replacement.state());
		assertTrue(resolver.hasOutstandingCoordinatorAssignments());
		fixture.master().verifyIntegrity();
	}

	@Test
	void outstandingCoordinatorAssignmentsExcludeEmptyAndContributorInstallations() throws Exception {
		SqliteDatabase empty = new SqliteDatabase(directory.resolve("empty.db"));
		empty.initialiseSchema();
		assertFalse(new ContributorCorpusScopeResolver(empty).hasOutstandingCoordinatorAssignments());
		Fixture fixture = fixture();
		assertTrue(new ContributorCorpusScopeResolver(fixture.master()).hasOutstandingCoordinatorAssignments());
		var contributorResolver = new ContributorCorpusScopeResolver(fixture.contributor());
		assertFalse(contributorResolver.hasOutstandingCoordinatorAssignments());

		// Leaving contributor context must not convert an installed
		// assignment into a locally issued Coordinator assignment.
		new SqliteContributorAssignmentSessionRepository(fixture.contributor()).clearActive();
		assertFalse(contributorResolver.hasOutstandingCoordinatorAssignments());
	}

	@Test
	void outstandingCoordinatorAssignmentsPreservePendingReviewUntilMerge() throws Exception {
		Fixture fixture = fixture();
		var resolver = new ContributorCorpusScopeResolver(fixture.master());
		assertTrue(resolver.hasOutstandingCoordinatorAssignments());
		Path archive = publish(fixture, "Contributor work awaiting merge", "outstanding-return.examwork");
		var intake = new MasterContributionIntake(fixture.master());
		var first = intake.receive(archive);
		UUID packageId = first.received().packageId();
		assertFalse(first.duplicate());
		assertTrue(resolver.hasOutstandingCoordinatorAssignments());
		var planner = new MasterContributionReviewPlanner(fixture.master());
		assertTrue(planner.planPending(packageId).isPresent());

		// Reopening a pending review must not create a second return
		// or make its still-active assignment ineligible.
		var replay = intake.receive(archive);
		assertTrue(replay.duplicate());
		assertEquals(first.received(), replay.received());
		assertTrue(resolver.hasOutstandingCoordinatorAssignments());
		assertTrue(planner.planPending(packageId).isPresent());
		ExchangeRecord proposal = intake.proposedChanges(packageId).getFirst();
		var key = new MasterContributionDecisionLedger.RecordKey(proposal.recordType(), proposal.recordId());
		var review = new MasterContributionDecisionLedger(fixture.master()).record(packageId,
				Map.of(key, MasterContributionDecisionLedger.Choice.QUEUE_APPLY),
				"Accept outstanding contributor work");
		var result = new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId());
		assertFalse(result.duplicate());
		assertEquals(WorkAssignmentLedger.State.COMPLETE,
				new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow().state());
		assertFalse(resolver.hasOutstandingCoordinatorAssignments());
		assertTrue(planner.planPending(packageId).isEmpty());
		assertEquals("Contributor work awaiting merge", questionTextForCode(fixture.master(), "2"));

		// Eligibility must also remain false after reopening the database.
		ApplicationConfig config = ApplicationConfig.fromDataRoot(directory.resolve("coordinator"));
		var reopened = new ContributorCorpusScopeResolver(new SqliteDatabase(config.databasePath()));
		assertFalse(reopened.hasOutstandingCoordinatorAssignments());
		fixture.master().verifyIntegrity();
	}

	@Test
	void outstandingCoordinatorAssignmentsRequireOrdinaryLocalAuthority() throws Exception {
		Fixture fixture = importedHodFixture();
		var coordinatorResolver = new ContributorCorpusScopeResolver(fixture.master());
		var hodResolver = new ContributorCorpusScopeResolver(fixture.contributor());
		assertTrue(coordinatorResolver.hasOutstandingCoordinatorAssignments());
		assertFalse(hodResolver.hasOutstandingCoordinatorAssignments());
		ApplicationConfig masterConfig = ApplicationConfig.fromDataRoot(directory.resolve("coordinator"));
		new WorkAssignmentInstallationCoordinator(masterConfig).install(
				WorkAssignmentArchiveFixture.write(directory.resolve("unrelated-assignment.examwork"), "Physics"));

		// Selecting a contributor assignment temporarily prohibits
		// Coordinator incorporation, even when an issued assignment exists.
		assertFalse(coordinatorResolver.hasOutstandingCoordinatorAssignments());
		new SqliteContributorAssignmentSessionRepository(fixture.master()).clearActive();
		assertTrue(coordinatorResolver.hasOutstandingCoordinatorAssignments());

		// A ledger row alone must not override persisted imported authority.
		markImportedForPermissionTest(fixture.master(), 1);
		assertFalse(coordinatorResolver.hasOutstandingCoordinatorAssignments());
	}

	@Test
	void rejectsBaselineChangedInsideOtherwiseValidArchive() throws Exception {
		Fixture fixture = fixture();
		Path issued = publish(fixture, "Modified question", "valid.examwork");
		var codec = new ExamWorkJsonlCodec();
		List<ExchangeRecord> records = codec
				.readRecords(new ByteArrayInputStream(readEntry(issued, "baseline/initial-records.jsonl")));
		List<ExchangeRecord> forged = new ArrayList<>();
		for (ExchangeRecord record : records) {
			if ("QUESTION".equals(record.recordType())) {
				ObjectNode values = (ObjectNode) record.values();
				values.put("question_text", "Altered issued baseline");
				forged.add(withValues(record, values));
			} else {
				forged.add(record);
			}
		}
		Path changed = repackage(issued, "baseline/initial-records.jsonl", encode(forged));
		assertArchiveWellFormed(changed, fixture.master());
		assertThrows(PackageFormatException.class,
				() -> new ContributionArchiveInspector(fixture.master()).inspect(changed));
	}

	@Test
	void rejectsForeignBookletReferenceInAValidContributionArchive() throws Exception {
		Fixture fixture = fixture();
		Path issued = publish(fixture, "Modified question", "valid.examwork");
		var codec = new ExamWorkJsonlCodec();
		List<ExchangeRecord> records = codec
				.readRecords(new ByteArrayInputStream(readEntry(issued, "records/contribution-changes.jsonl")));
		ExchangeRecord original = records.getFirst();
		assertEquals("QUESTION", original.recordType());
		ObjectNode values = (ObjectNode) original.values();
		values.put("booklet_id", UUID.randomUUID().toString());
		Path changed = repackage(issued, "records/contribution-changes.jsonl",
				encode(List.of(withValues(original, values))));
		assertArchiveWellFormed(changed, fixture.master());
		PackageFormatException failure = assertThrows(PackageFormatException.class,
				() -> new ContributionArchiveInspector(fixture.master()).inspect(changed));
		assertTrue(failure.getMessage().contains("out-of-scope"), failure.getMessage());
	}

	@Test
	void rejectsInconsistentContributorIdentityAndReturnLineage() throws Exception {
		Fixture fixture = fixture();
		Path issued = publish(fixture, "Modified question", "valid.examwork");
		var codec = new ExamWorkJsonlCodec();
		ExchangeRecord context = codec
				.readRecords(new ByteArrayInputStream(readEntry(issued, "records/contribution-context.jsonl")))
				.getFirst();
		ObjectNode wrongContributor = (ObjectNode) context.values();
		wrongContributor.put("contributor_id", UUID.randomUUID().toString());
		Path foreign = repackage(issued, "records/contribution-context.jsonl",
				encode(List.of(withValues(context, wrongContributor))));
		assertArchiveWellFormed(foreign, fixture.master());
		assertThrows(PackageFormatException.class,
				() -> new ContributionArchiveInspector(fixture.master()).inspect(foreign));
		ObjectNode wrongOrder = (ObjectNode) context.values();
		wrongOrder.put("return_number", 2);
		wrongOrder.putNull("previous_return_package_id");
		Path missingParent = repackage(issued, "records/contribution-context.jsonl",
				encode(List.of(withValues(context, wrongOrder))));
		assertArchiveWellFormed(missingParent, fixture.master());
		assertThrows(PackageFormatException.class,
				() -> new ContributionArchiveInspector(fixture.master()).inspect(missingParent));
	}

	@Test
	void rejectsOutOfScopeAssetOwner() throws Exception {
		Fixture fixture = fixture();
		Path issued = publish(fixture, "Modified question", "valid.examwork");
		var codec = new ExamWorkJsonlCodec();
		ExamWorkAssetIndex index = codec
				.readAssetIndex(new ByteArrayInputStream(readEntry(issued, ExamWorkAssetIndex.INDEX_PATH)));
		List<Reference> altered = new ArrayList<>();
		boolean changedOwner = false;
		for (Reference reference : index.references()) {
			if (!changedOwner && "SOURCE_PDF".equals(reference.usage())) {
				altered.add(new Reference(reference.archivePath(), reference.sha256(), reference.size(),
						reference.mediaType(), reference.managedPath(), reference.ownerType(), UUID.randomUUID(),
						reference.usage()));
				changedOwner = true;
			} else {
				altered.add(reference);
			}
		}
		assertTrue(changedOwner);
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		codec.writeAssetIndex(new ExamWorkAssetIndex(altered), bytes);
		Path changed = repackage(issued, ExamWorkAssetIndex.INDEX_PATH, bytes.toByteArray());
		assertArchiveWellFormed(changed, fixture.master());
		PackageFormatException failure = assertThrows(PackageFormatException.class,
				() -> new ContributionArchiveInspector(fixture.master()).inspect(changed));
		assertTrue(failure.getMessage().contains("out-of-scope"), failure.getMessage());
	}

	@Test
	void rejectsSemanticallyInvalidContributionAfterMerge() throws Exception {
		Fixture fixture = fixture();
		Path original = publish(fixture, "Modified question", "semantic-valid.examwork");
		ExamWorkJsonlCodec codec = new ExamWorkJsonlCodec();
		List<ExchangeRecord> changes = codec
				.readRecords(new ByteArrayInputStream(readEntry(original, "records/contribution-changes.jsonl")));
		assertEquals(1, changes.size());
		ExchangeRecord question = changes.getFirst();
		assertEquals("QUESTION", question.recordType());
		ObjectNode invalidValues = (ObjectNode) question.values();

		// A multiple-choice Question cannot carry two marks.
		// This package remains checksum-valid and structurally in scope.
		invalidValues.put("response_type", "MULTIPLE_CHOICE");
		invalidValues.put("marks", 2);
		Path invalid = repackage(original, "records/contribution-changes.jsonl",
				encode(List.of(withValues(question, invalidValues))));
		assertArchiveWellFormed(invalid, fixture.master());
		assertThrows(PackageFormatException.class,
				() -> new ContributionArchiveInspector(fixture.master()).inspect(invalid));
	}

	@Test
	void rejectsUnknownMasterAssignmentWithoutWritingMasterData() throws Exception {
		Fixture fixture = fixture();
		Path issued = publish(fixture, "Modified question", "valid.examwork");
		SqliteDatabase otherMaster = new SqliteDatabase(directory.resolve("unrelated.db"));
		otherMaster.initialiseSchema();
		assertThrows(PackageFormatException.class, () -> new ContributionArchiveInspector(otherMaster).inspect(issued));
		otherMaster.verifyIntegrity();
	}

	@Test
	void selectedUnrelatedContributorAssignmentBlocksStaleCoordinatorReview() throws Exception {
		Fixture fixture = fixture();
		Path archive = publish(fixture, "Permission test", "permission-return.examwork");
		UUID packageId = new MasterContributionIntake(fixture.master()).receive(archive).received().packageId();
		var review = new MasterContributionDecisionLedger(fixture.master()).recordMerge(packageId);
		ApplicationConfig masterConfig = ApplicationConfig.fromDataRoot(directory.resolve("coordinator"));
		new WorkAssignmentInstallationCoordinator(masterConfig)
				.install(WorkAssignmentArchiveFixture.write(directory.resolve("other-assignment.examwork"), "Physics"));
		assertTrue(new SqliteContributorAssignmentSessionRepository(fixture.master()).active().isPresent());
		assertThrows(SQLException.class, () -> new MasterContributionIntake(fixture.master()).receive(archive));
		assertThrows(SQLException.class, () -> new MasterContributionReviewPlanner(fixture.master()).plan(packageId));
		assertThrows(SQLException.class,
				() -> new MasterContributionDecisionLedger(fixture.master()).recordMerge(packageId));
		var coordinator = new MasterContributionApplicationCoordinator(fixture.master());
		assertThrows(SQLException.class, () -> coordinator.execute(review.reviewId()));
		assertTrue(coordinator.find(review.reviewId()).isEmpty());
		new SqliteContributorAssignmentSessionRepository(fixture.master()).clearActive();
		assertFalse(coordinator.execute(review.reviewId()).duplicate());
	}
}
