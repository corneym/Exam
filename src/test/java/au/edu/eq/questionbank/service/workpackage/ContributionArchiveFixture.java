package au.edu.eq.questionbank.service.workpackage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.commons.compress.archivers.zip.ZipFile;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.node.ObjectNode;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.ApplicationVersion;
import au.edu.eq.questionbank.ManagedAssetPublicationLock;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.TestPdf;
import au.edu.eq.questionbank.model.Answer;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamProvider;
import au.edu.eq.questionbank.model.Question;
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
import au.edu.eq.questionbank.pdf.QuestionExtractor;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionOutputApplicabilityRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.repository.sqlite.SqliteDirectChanges;
import au.edu.eq.questionbank.repository.sqlite.SqliteImportedSubjectAuthorityRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteSubjectImportLedger;
import au.edu.eq.questionbank.service.retrieval.CurriculumSearchNodeExpansionService;
import au.edu.eq.questionbank.service.retrieval.QuestionRetrievalService;
import au.edu.eq.questionbank.service.revision.RevisionCorpusBuilder;
import au.edu.eq.questionbank.service.revision.RevisionPresentationPlanner;
import au.edu.eq.questionbank.service.workpackage.ExamWorkArchiveWriter.EntrySource;
import au.edu.eq.questionbank.service.workpackage.ExamWorkManifest.Entry;

/** Shared isolated corpus setup for Contribution integration regressions. */
abstract class ContributionArchiveFixture {

	@TempDir
	Path directory;

	Map<EntityType, Map<Long, SqlitePortableIdentityRepository.Identity>> activeIdentities(
			SqliteDatabase database) throws SQLException {
		var identities = new SqlitePortableIdentityRepository(database);
		Map<EntityType, Map<Long, SqlitePortableIdentityRepository.Identity>> result = new HashMap<>();
		for (EntityType type : EntityType.values()) {
			result.put(type, identities.findAllByLocalId(type));
		}
		return Map.copyOf(result);
	}

	void addNewContributorQuestionAndAnswer(Fixture fixture) throws SQLException {
		try (Connection connection = fixture.contributor().openConnection();
				Statement statement = connection.createStatement()) {

			// Copy the existing Question's valid classification and
			// capture metadata, but create a distinct Question identity.
			assertEquals(1, SqliteDirectChanges.executeUpdate(statement, """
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
					    'New contributor question',
					    marks,
					    shared_context_capture_required,
					    response_type,
					    source_capture_required
					FROM questions
					WHERE question_code = '1'
					"""));
			assertEquals(1, SqliteDirectChanges.executeUpdate(statement, """
					INSERT INTO answers (
					    question_id,
					    answer_text
					)
					SELECT
					    id,
					    'New contributor answer'
					FROM questions
					WHERE question_code = '2'
					"""));
		}
	}

	void assertArchiveWellFormed(Path archive, SqliteDatabase database) throws Exception {
		assertNotNull(new ExamWorkArchiveValidator().validate(archive, ApplicationVersion.current(),
				database.schemaVersion()));
	}

	void assertAssignmentDisposed(Fixture fixture, UUID assignmentId) throws SQLException {
		assertTrue(
				new SqliteContributorAssignmentSessionRepository(fixture.contributor()).find(assignmentId).isEmpty());
		assertEquals(1, count(fixture.contributor(), """
				SELECT COUNT(*)
				FROM corpus_disposal_operations
				WHERE scope_id = '%s'
				  AND state = 'VERIFIED'
				""".formatted(assignmentId)));
	}

	void assertHodOutput(SqliteDatabase database, ManagedDataLayout layout, Subject subject, String name,
			int expectedQuestions) throws Exception {
		var curriculum = new SqliteCurriculumRepository(database);
		var retrieval = new QuestionRetrievalService(new SqliteQuestionRepository(database),
				new CurriculumSearchNodeExpansionService(curriculum));
		var builder = new RevisionCorpusBuilder(curriculum, retrieval,
				new SqliteQuestionOutputApplicabilityRepository(database));
		PdfStore store = new PdfStore(layout);
		QuestionExtractor extractor = new QuestionExtractor();
		var html = new RevisionExportService(builder, new RevisionPresentationPlanner(),
				new RevisionQuestionAssetRenderer(store, extractor),
				new RevisionSharedContextAssetRenderer(store, extractor),
				new RevisionAnswerAssetRenderer(store, extractor), new RevisionExportValidator());
		var scorm = new ScormExportService(html, new ScormManifestWriter(), new ScormSchemaSupport(),
				new ScormPackageValidator(), new ScormZipWriter());
		assertEquals(expectedQuestions, html.export(new RevisionExportRequest(subject, directory.resolve(name)))
				.getStatistics().getRenderableQuestions());
		assertEquals(expectedQuestions, scorm.export(new ScormExportRequest(subject, directory.resolve(name + ".zip")))
				.getStatistics().getRenderableQuestions());
	}

	void copyTree(Path source, Path target) throws IOException {
		if (!Files.exists(source)) {
			return;
		}
		try (var paths = Files.walk(source)) {
			for (Path path : paths.toList()) {
				Path destination = target.resolve(source.relativize(path));
				if (Files.isDirectory(path)) {
					Files.createDirectories(destination);
				} else {
					Files.createDirectories(destination.getParent());
					Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING);
				}
			}
		}
	}

	int count(SqliteDatabase database, String sql) throws SQLException {
		try (Connection connection = database.openConnection();
				Statement statement = connection.createStatement();
				ResultSet result = statement.executeQuery(sql)) {
			assertTrue(result.next());
			int value = result.getInt(1);
			assertFalse(result.next());
			return value;
		}
	}

	byte[] digest(byte[] bytes) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(bytes);
		} catch (java.security.NoSuchAlgorithmException exception) {
			throw new IllegalStateException(exception);
		}
	}

	byte[] encode(List<ExchangeRecord> records) throws IOException {
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		new ExamWorkJsonlCodec().writeRecords(records, output);
		return output.toByteArray();
	}

	void execute(SqliteDatabase database, String sql) throws SQLException {
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	Fixture fixture() throws Exception {
		return fixture(false);
	}

	Fixture fixture(boolean includeOriginalImage) throws Exception {
		return fixture(includeOriginalImage, false);
	}

	Fixture fixture(boolean includeOriginalImage, boolean includeReviewedBooklets) throws Exception {
		return fixture(includeOriginalImage, includeReviewedBooklets, false);
	}

	Fixture fixture(boolean includeOriginalImage, boolean includeReviewedBooklets,
			boolean includeUnansweredQuestion) throws Exception {
		ApplicationConfig coordinator = ApplicationConfig.fromDataRoot(directory.resolve("coordinator"));
		ApplicationConfig contributor = ApplicationConfig.fromDataRoot(directory.resolve("contributor"));
		Files.createDirectories(coordinator.dataRoot());
		Files.createDirectories(contributor.dataRoot());
		SqliteDatabase master = new SqliteDatabase(coordinator.databasePath());
		SqliteDatabase local = new SqliteDatabase(contributor.databasePath());
		master.initialiseSchema();
		local.initialiseSchema();
		Path questionPdf = coordinator.dataRoot().resolve("subjects/Biology/exams/questions.pdf");
		Path answerPdf = coordinator.dataRoot().resolve("subjects/Biology/exams/answers.pdf");
		Files.createDirectories(questionPdf.getParent());
		Files.write(questionPdf, TestPdf.bytes("Question PDF content"));
		Files.write(answerPdf, TestPdf.bytes("Answer PDF content"));
		execute(master, """
				INSERT INTO subjects (id, subject_name)
				VALUES (1, 'Biology')
				""");
		execute(master, """
				INSERT INTO syllabus_versions (
				    id, subject_id, syllabus_name, is_current
				)
				VALUES (11, 1, 'Biology 2025', 1)
				""");
		execute(master, """
				INSERT INTO curriculum_nodes (
				    id, syllabus_version_id, parent_id,
				    curriculum_code, curriculum_name,
				    curriculum_level, display_order
				)
				VALUES
				    (101, 11, NULL, 'B25U1',
				     'Biology Unit', 'UNIT', 0),
				    (102, 11, 101, 'B25U1T1',
				     'Biology Topic', 'TOPIC', 0),
				    (103, 11, 102, 'B25U1T1D1',
				     'Biology Descriptor', 'DESCRIPTOR', 0),
				    (104, 11, 102, 'B25U1T1D2',
				     'Second Biology Descriptor', 'DESCRIPTOR', 1)
				""");
		execute(master, """
				INSERT INTO exam_providers (
				    id, provider_name
				)
				VALUES (21, 'QCAA')
				""");
		execute(master, """
				INSERT INTO source_documents (
				    id, relative_path
				)
				VALUES
				    (51, 'subjects/Biology/exams/questions.pdf'),
				    (52, 'subjects/Biology/exams/answers.pdf')
				""");
		execute(master, """
				INSERT INTO exams (
				    id, subject_id, provider_id,
				    exam_year, exam_name,
				    expected_question_booklet_count,
				    expected_answer_file_count
				)
				VALUES (
				    31, 1, 21, 2025, 'External Assessment', 2, 1
				)
				""");
		execute(master, """
				INSERT INTO answer_files (
				    id, exam_id, source_document_id,
				    answer_file_name
				)
				VALUES (71, 31, 52, 'Marking Guide')
				""");
		execute(master, """
				INSERT INTO exam_booklets (
				    id, exam_id, source_document_id,
				    answer_file_id, booklet_name
				)
				VALUES
				    (61, 31, 51, 71, 'Paper 1'),
				    (62, 31, 51, 71, 'Paper 2')
				""");
		execute(master, """
				INSERT INTO questions (
				    id, booklet_id, classification_node_id,
				    question_code, question_text,
				    marks, shared_context_capture_required
				)
				VALUES (
				    81, 61, 103, '1', 'Biology question', 2, 0
				)
				""");
		execute(master, """
				INSERT INTO answers (
				    id, question_id, answer_text
				)
				VALUES (91, 81, 'Biology answer')
				""");
		if (includeUnansweredQuestion) {
			execute(master, """
					INSERT INTO questions (
					    id,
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
					    82,
					    booklet_id,
					    classification_node_id,
					    '2',
					    'Issued unanswered question',
					    marks,
					    shared_context_capture_required,
					    response_type,
					    source_capture_required
					FROM questions
					WHERE id = 81
					""");
		}
		if (includeOriginalImage) {

			// Create a valid small PNG before issuance so that
			// master and contributor retain the same portable image
			// identity despite independently assigned SQLite IDs.
			byte[] png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwC"
					+ "AAAAC0lEQVR42mP8/x8AAwMCAO3Ry8UAAAAASUVORK5CYII=");
			try (Connection connection = master.openConnection();
					PreparedStatement statement = connection.prepareStatement("""
							INSERT INTO question_images (
							    id, question_id, image_png
							)
							VALUES (151, 81, ?)
							""")) {
				statement.setBytes(1, png);
				assertEquals(1, statement.executeUpdate());
			}
			execute(master, """
					INSERT INTO question_content_parts (
					    question_id, content_order, content_type,
					    region_order, image_id
					)
					VALUES (81, 0, 'IMAGE', NULL, 151)
					""");
		}
		if (includeReviewedBooklets) {

			// Reviews must exist before issuance; master capture is locked
			// after the assignment has been registered.
			execute(master, """
					INSERT INTO booklet_applicability_reviews (booklet_id)
					VALUES (61), (62)
					""");
		}
		UUID assignmentId = UUID.randomUUID();
		Exam exam = new Exam(31, new Subject(1, "Biology"), new ExamProvider(21, "QCAA"), 2025, "External Assessment");
		Path assignment = directory.resolve("issued.examwork");
		new WorkAssignmentExporter(master, new ManagedDataLayout(coordinator.dataRoot()))
				.export(new WorkAssignmentExporter.Request(exam, assignmentId, UUID.randomUUID(),
						"Integration Contributor", false, assignment));
		new WorkAssignmentLedger(master).register(assignment);
		new WorkAssignmentInstallationCoordinator(contributor).install(assignment);
		return new Fixture(master, local, contributor.dataRoot(), assignmentId);
	}

	Path historicalAssignmentWithReconciliationEvidence(Fixture fixture) throws Exception {
		var assignment = new WorkAssignmentLedger(fixture.master()).find(fixture.assignmentId()).orElseThrow();
		addNewContributorQuestionAndAnswer(fixture);
		Path contribution = directory.resolve("historical-evidence-contribution.examwork");
		new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), contribution);
		var published = new SqliteContributionReturnLedger(fixture.contributor()).findLatest(fixture.assignmentId())
				.orElseThrow();
		var intake = new MasterContributionIntake(fixture.master());
		UUID packageId = intake.receive(contribution).received().packageId();
		ExchangeRecord proposal = intake.proposedChanges(packageId).stream()
				.filter(record -> record.recordType().equals("QUESTION")).findFirst().orElseThrow();
		var review = new MasterContributionDecisionLedger(fixture.master()).recordMerge(packageId);
		var applied = new MasterContributionApplicationCoordinator(fixture.master()).execute(review.reviewId(),
				contribution, new ManagedDataLayout(directory.resolve("coordinator")));
		var outcome = applied.outcomes().stream().filter(result -> result.key().recordId().equals(proposal.recordId()))
				.findFirst().orElseThrow();
		assertEquals(MasterContributionApplicationCoordinator.Outcome.APPLIED, outcome.outcome());
		String canonicalId;
		try (Connection connection = fixture.master().openConnection();
				PreparedStatement statement = connection.prepareStatement("""
						SELECT canonical_record_id
						FROM contribution_application_entity_mappings
						WHERE review_id = ? AND record_type = 'QUESTION' AND record_id = ?
						""")) {
			statement.setString(1, review.reviewId().toString());
			statement.setString(2, proposal.recordId().toString());
			try (ResultSet rows = statement.executeQuery()) {
				assertTrue(rows.next());
				canonicalId = rows.getString("canonical_record_id");
				assertFalse(rows.next());
			}
		}
		Exam exam = new Exam(31, new Subject(1, "Biology"), new ExamProvider(21, "QCAA"), 2025, "External Assessment");
		Path archive = directory.resolve("historical-assignment-base.examwork");
		new WorkAssignmentIssuanceService(fixture.master(), new ManagedDataLayout(directory.resolve("coordinator")))
				.issue(new WorkAssignmentExporter.Request(exam, UUID.randomUUID(), assignment.contributorId(),
						assignment.contributorName(), false, archive));
		var inspection = new WorkAssignmentPackageInspector().inspect(archive, ApplicationVersion.current(),
				SqliteDatabase.latestSchemaVersion());
		ObjectNode values = (ObjectNode) inspection.context().values();

		// Reconstruct the released optional context from actual applied work.
		// This fixture deliberately owns the legacy shape and identity algorithm;
		// it must not rely on a production evidence writer.
		ObjectNode entry = values.putArray("reconciliation_evidence").addObject();
		String identity = "assignment-reconciliation-v1:" + review.reviewId() + ":QUESTION:" + proposal.recordId();
		entry.put("evidence_id", UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString());
		ObjectNode mapping = entry.putObject("mapping");
		mapping.put("assignment_id", fixture.assignmentId().toString());
		mapping.put("return_package_id", published.packageId().toString());
		mapping.put("baseline_snapshot_id", published.baselineSnapshotId().toString());
		mapping.put("master_installation_id", published.masterInstallationId().toString());
		mapping.put("contributor_id", published.contributorId().toString());
		mapping.put("origin_installation_id", published.originInstallationId().toString());
		mapping.put("archive_sha256", published.archiveSha256());
		mapping.put("review_id", review.reviewId().toString());
		mapping.put("record_type", "QUESTION");
		mapping.put("contributor_record_id", proposal.recordId().toString());
		mapping.put("canonical_record_id", canonicalId);
		mapping.put("proposed_revision_id", proposal.revisionId().toString());
		mapping.put("resulting_revision_id", outcome.resultingRevisionId().toString());
		return repackage(archive, "records/assignment-context.jsonl",
				encode(List.of(withValues(inspection.context(), values))));
	}

	Fixture importedHodFixture() throws Exception {
		Fixture original = fixture(true);
		ApplicationConfig config = ApplicationConfig.fromDataRoot(directory.resolve("hod"));
		Files.createDirectories(config.dataRoot());
		SqliteDatabase hod = new SqliteDatabase(config.databasePath());
		hod.initialiseSchema();
		Path snapshot = directory.resolve("hod-initial.examwork");
		new SubjectSnapshotExporter(original.master(), new ManagedDataLayout(directory.resolve("coordinator")))
				.export(1L, snapshot);
		var preview = new SubjectSnapshotIntakePreview(hod).inspect(snapshot);
		assertTrue(new SubjectImportCoordinator(config).executeNewSubject(preview, snapshot).applied());
		return new Fixture(original.master(), hod, config.dataRoot(), original.assignmentId());
	}

	void insertContributorQuestion(Fixture fixture, String text) throws SQLException {

		// The contributor may create a new Question but must never alter
		// Question 1, which was included in the immutable issued baseline.
		try (Connection connection = fixture.contributor().openConnection();
				PreparedStatement statement = connection.prepareStatement("""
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
						    ?,
						    marks,
						    shared_context_capture_required,
						    response_type,
						    source_capture_required
						FROM questions
						WHERE question_code = '1'
						""")) {
			statement.setString(1, text);
			assertEquals(1, SqliteDirectChanges.executeUpdate(statement));
		}
	}

	void markImportedForPermissionTest(SqliteDatabase database, long subjectId) throws SQLException {
		UUID packageId = UUID.randomUUID();
		UUID subjectIdentity = new SqlitePortableIdentityRepository(database)
				.findByLocalId(EntityType.SUBJECT, subjectId).orElseThrow().portableId();
		try (Connection connection = database.openConnection()) {
			connection.setAutoCommit(false);
			new SqliteSubjectImportLedger(database).recordPackage(connection,
					new SqliteSubjectImportLedger.PackageEntry(packageId, "a".repeat(64), UUID.randomUUID(),
							subjectIdentity, "b".repeat(64), "c".repeat(64),
							SqliteSubjectImportLedger.PackageOutcome.APPLIED, "fixture-backup.zip",
							"Permission fixture"));
			new SqliteImportedSubjectAuthorityRepository(database).recordImported(connection, subjectId, packageId);
			connection.commit();
		}
	}

	String masterQuestionText(SqliteDatabase database) throws SQLException {
		try (Connection connection = database.openConnection();
				Statement statement = connection.createStatement();
				ResultSet result = statement.executeQuery("""
						SELECT q.question_text
						FROM questions q
						JOIN exam_booklets b
						    ON b.id = q.booklet_id
						JOIN exams e
						    ON e.id = b.exam_id
						WHERE e.exam_name = 'External Assessment'
						  AND b.booklet_name = 'Paper 1'
						  AND q.question_code = '1'
						""")) {

			// This fixture lookup uses stable business attributes.
			// It must not assume master and contributor local IDs agree.
			assertTrue(result.next());
			String text = result.getString(1);
			assertFalse(result.next());
			return text;
		}
	}

	void mergeRefreshContribution(SqliteDatabase master, ManagedDataLayout layout, Path contribution)
			throws Exception {
		UUID packageId = new MasterContributionIntake(master).receive(contribution).received().packageId();
		var review = new MasterContributionDecisionLedger(master).recordMerge(packageId);
		new MasterContributionApplicationCoordinator(master).execute(review.reviewId(), contribution, layout);
	}

	PendingPublication pendingPublication(Fixture fixture, ContributionPublicationJournal.State state,
			String filename) throws Exception {
		insertContributorQuestion(fixture, "Uncertain publication work");
		Path databaseBackup = directory.resolve(filename + ".before-publication.db");
		fixture.contributor().createConsistentSnapshot(databaseBackup);
		Path subjectsBackup = directory.resolve(filename + ".before-publication-subjects");
		copyTree(fixture.contributorRoot().resolve("subjects"), subjectsBackup);
		Path destination = directory.resolve(filename);
		new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), destination);
		ExamWorkManifest manifest = new ExamWorkArchiveValidator().validate(destination, ApplicationVersion.current(),
				SqliteDatabase.latestSchemaVersion());
		String archiveSha256 = HexFormat.of().formatHex(digest(Files.readAllBytes(destination)));
		Path staging = destination.resolveSibling(".examwork-contribution-" + manifest.packageId() + ".tmp");
		Files.move(destination, staging);
		restoreContributorFixture(fixture, databaseBackup, subjectsBackup);
		ManagedDataLayout layout = new ManagedDataLayout(fixture.contributorRoot());
		ContributionPublicationJournal journal = new ContributionPublicationJournal(fixture.contributor(), layout);
		ContributionPublicationJournal.Attempt attempt;
		try (ManagedAssetPublicationLock lock = ManagedAssetPublicationLock.acquire(fixture.contributorRoot())) {
			attempt = journal.prepare(manifest, archiveSha256, destination, staging, lock);
			if (state == ContributionPublicationJournal.State.PUBLISHING) {
				attempt = journal.markPublishing(attempt, lock);
			} else if (state == ContributionPublicationJournal.State.PUBLISHED) {
				attempt = journal.markPublished(journal.markPublishing(attempt, lock), lock);
			}
		}
		return new PendingPublication(journal, attempt, manifest, destination, staging);
	}

	Path publish(Fixture fixture, String text, String name) throws Exception {
		insertContributorQuestion(fixture, text);
		Path target = directory.resolve(name);
		new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), target);
		return target;
	}

	Path publishNewContributorContext(Fixture fixture, String filename) throws Exception {
		byte[] png = Base64.getDecoder().decode(
				"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwC" + "AAAAC0lEQVR42mP8/x8AAwMCAO3Ry8UAAAAASUVORK5CYII=");
		try (Connection connection = fixture.contributor().openConnection()) {
			connection.setAutoCommit(false);
			try {

				// Create a contributor-owned Question. Never modify issued Q1.
				try (Statement statement = connection.createStatement()) {
					assertEquals(1, SqliteDirectChanges.executeUpdate(statement, """
							INSERT INTO questions (
							    booklet_id, classification_node_id,
							    question_code, question_text, marks,
							    shared_context_capture_required,
							    response_type, source_capture_required
							)
							SELECT booklet_id, classification_node_id,
							       '2', 'Question with shared image', marks,
							       shared_context_capture_required,
							       response_type, source_capture_required
							FROM questions
							WHERE question_code = '1'
							"""));
				}
				long questionId;
				long bookletId;
				try (PreparedStatement lookup = connection.prepareStatement("""
						SELECT id, booklet_id
						FROM questions
						WHERE question_code = '2'
						"""); ResultSet rows = lookup.executeQuery()) {
					assertTrue(rows.next());
					questionId = rows.getLong("id");
					bookletId = rows.getLong("booklet_id");
					assertFalse(rows.next());
				}
				try (PreparedStatement insert = connection.prepareStatement("""
						INSERT INTO shared_question_contexts (
						    booklet_id, context_label
						)
						VALUES (?, 'Imported shared image')
						""")) {
					insert.setLong(1, bookletId);
					assertEquals(1, insert.executeUpdate());
				}
				long contextId;
				try (Statement statement = connection.createStatement();
						ResultSet rows = statement.executeQuery("SELECT last_insert_rowid()")) {
					assertTrue(rows.next());
					contextId = rows.getLong(1);
				}
				try (PreparedStatement insert = connection.prepareStatement("""
						INSERT INTO shared_question_context_images (
						    shared_context_id, image_order, image_png
						)
						VALUES (?, 0, ?)
						""")) {
					insert.setLong(1, contextId);
					insert.setBytes(2, png);
					assertEquals(1, insert.executeUpdate());
				}
				try (PreparedStatement insert = connection.prepareStatement("""
						INSERT INTO shared_question_context_content_parts (
						    shared_context_id, content_order,
						    content_type, region_order, image_order
						)
						VALUES (?, 0, 'IMAGE', NULL, 0)
						""")) {
					insert.setLong(1, contextId);
					assertEquals(1, insert.executeUpdate());
				}
				try (PreparedStatement update = connection.prepareStatement("""
						UPDATE questions
						SET shared_context_id = ?
						WHERE id = ?
						""")) {
					update.setLong(1, contextId);
					update.setLong(2, questionId);
					assertEquals(1, update.executeUpdate());
				}
				connection.commit();
			} catch (SQLException | RuntimeException failure) {
				connection.rollback();
				throw failure;
			}
		}
		Path archive = directory.resolve(filename);
		new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), archive);
		return archive;
	}

	Path publishNewContributorImage(Fixture fixture, String filename) throws Exception {
		byte[] png = Base64.getDecoder().decode(
				"iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwC" + "AAAAC0lEQVR42mP8/x8AAwMCAO3Ry8UAAAAASUVORK5CYII=");
		return publishNewContributorImage(fixture, filename, png);
	}

	Path publishNewContributorImage(Fixture fixture, String filename, byte[] png) throws Exception {
		try (Connection connection = fixture.contributor().openConnection()) {
			connection.setAutoCommit(false);
			try {

				// Create a contributor-owned Question without modifying
				// the coordinator's immutable issued Question.
				try (Statement statement = connection.createStatement()) {
					assertEquals(1, SqliteDirectChanges.executeUpdate(statement, """
							INSERT INTO questions (
							    booklet_id, classification_node_id,
							    question_code, question_text, marks,
							    shared_context_capture_required,
							    response_type, source_capture_required
							)
							SELECT
							    booklet_id,
							    classification_node_id,
							    '2',
							    'Contributor Question with image',
							    marks,
							    shared_context_capture_required,
							    response_type,
							    source_capture_required
							FROM questions
							WHERE question_code = '1'
							"""));
				}
				long questionId;
				try (PreparedStatement lookup = connection.prepareStatement("""
						SELECT id
						FROM questions
						WHERE question_code = '2'
						"""); ResultSet result = lookup.executeQuery()) {
					assertTrue(result.next());
					questionId = result.getLong(1);
					assertFalse(result.next());
				}

				// Preserve the supplied bytes exactly, including deliberately
				// invalid bytes used by binary-validation regression tests.
				try (PreparedStatement insert = connection.prepareStatement("""
						INSERT INTO question_images (
						    question_id, image_png
						)
						VALUES (?, ?)
						""")) {
					insert.setLong(1, questionId);
					insert.setBytes(2, png);
					assertEquals(1, insert.executeUpdate());
				}
				long imageId;
				try (PreparedStatement lookup = connection.prepareStatement("""
						SELECT id
						FROM question_images
						WHERE question_id = ?
						""")) {
					lookup.setLong(1, questionId);
					try (ResultSet result = lookup.executeQuery()) {
						assertTrue(result.next());
						imageId = result.getLong(1);
						assertFalse(result.next());
					}
				}
				try (PreparedStatement insert = connection.prepareStatement("""
						INSERT INTO question_content_parts (
						    question_id, content_order, content_type,
						    region_order, image_id
						)
						VALUES (?, 0, 'IMAGE', NULL, ?)
						""")) {
					insert.setLong(1, questionId);
					insert.setLong(2, imageId);
					assertEquals(1, insert.executeUpdate());
				}
				connection.commit();
			} catch (SQLException | RuntimeException failure) {
				connection.rollback();
				throw failure;
			}
		}
		Path destination = directory.resolve(filename);
		new ContributionExporter(fixture.contributor(), new ManagedDataLayout(fixture.contributorRoot()))
				.export(fixture.assignmentId(), destination);
		return destination;
	}

	String questionTextForCode(SqliteDatabase database, String questionCode) throws SQLException {
		try (Connection connection = database.openConnection();
				PreparedStatement statement = connection.prepareStatement("""
						SELECT question.question_text
						FROM questions question
						JOIN exam_booklets booklet
						  ON booklet.id = question.booklet_id
						JOIN exams exam
						  ON exam.id = booklet.exam_id
						WHERE exam.exam_name = 'External Assessment'
						  AND booklet.booklet_name = 'Paper 1'
						  AND question.question_code = ?
						""")) {
			statement.setString(1, questionCode);
			try (ResultSet result = statement.executeQuery()) {
				if (!result.next()) {
					return null;
				}
				String value = result.getString(1);
				assertFalse(result.next(), "Question code must be unique within the test Booklet");
				return value;
			}
		}
	}

	byte[] readEntry(Path archive, String name) throws IOException {
		try (ZipFile zip = ZipFile.builder().setPath(archive).get();
				InputStream input = zip.getInputStream(zip.getEntry(name))) {
			return input.readAllBytes();
		}
	}

	UUID recordHistoricalHeldReturn(SqliteDatabase database, Path archive) throws Exception {
		var inspected = new ContributionArchiveInspector(database).inspect(archive);
		var manifest = inspected.manifest();
		var assignment = inspected.assignment();
		UUID packageId = manifest.packageId();
		try (Connection connection = database.openConnection()) {
			connection.setAutoCommit(false);
			try {
				try (PreparedStatement statement = connection.prepareStatement("""
						INSERT INTO contribution_intake_packages (
						    package_id,
						    assignment_id,
						    return_number,
						    previous_package_id,
						    baseline_snapshot_id,
						    master_installation_id,
						    contributor_id,
						    origin_installation_id,
						    archive_sha256,
						    intake_status,
						    received_at
						)
						VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'HELD_LINEAGE', ?)
						""")) {
					statement.setString(1, packageId.toString());
					statement.setString(2, assignment.assignmentId().toString());
					statement.setInt(3, inspected.returnNumber());
					statement.setString(4,
							inspected.previousPackageId() == null ? null : inspected.previousPackageId().toString());
					statement.setString(5, assignment.baselineSnapshotId().toString());
					statement.setString(6, assignment.masterInstallationId().toString());
					statement.setString(7, assignment.contributorId().toString());
					statement.setString(8, manifest.originInstallationId().toString());
					statement.setString(9, inspected.archiveSha256());
					statement.setString(10, manifest.createdAt().toString());
					assertEquals(1, statement.executeUpdate());
				}
				try (PreparedStatement statement = connection.prepareStatement("""
						INSERT INTO contribution_intake_proposals (
						    package_id,
						    record_type,
						    record_id,
						    proposed_revision_id,
						    baseline_revision_id,
						    record_jsonl
						)
						VALUES (?, ?, ?, ?, ?, ?)
						""")) {
					for (ExchangeRecord record : inspected.changes()) {
						statement.setString(1, packageId.toString());
						statement.setString(2, record.recordType());
						statement.setString(3, record.recordId().toString());
						statement.setString(4, record.revisionId().toString());
						statement.setString(5,
								record.baselineRevisionId() == null ? null : record.baselineRevisionId().toString());
						statement.setBytes(6, encode(List.of(record)));
						assertEquals(1, statement.executeUpdate());
					}
				}
				connection.commit();
			} catch (Exception | Error failure) {
				try {
					connection.rollback();
				} catch (SQLException rollbackFailure) {
					failure.addSuppressed(rollbackFailure);
				}
				throw failure;
			}
		}
		return packageId;
	}

	Path reidentifyContribution(Path original, boolean subsequentReturn) throws Exception {
		ExamWorkManifest manifest = new ExamWorkArchiveValidator().validate(original, ApplicationVersion.current(),
				SqliteDatabase.latestSchemaVersion());
		Map<String, byte[]> contents = new HashMap<>();
		try (ZipFile zip = ZipFile.builder().setPath(original).get()) {
			for (Entry entry : manifest.entries()) {
				try (InputStream input = zip.getInputStream(zip.getEntry(entry.path()))) {
					contents.put(entry.path(), input.readAllBytes());
				}
			}
		}
		String contextPath = "records/contribution-context.jsonl";
		ExchangeRecord originalContext = new ExamWorkJsonlCodec()
				.readRecords(new ByteArrayInputStream(contents.get(contextPath))).getFirst();
		UUID replacementId = UUID.randomUUID();
		ObjectNode values = (ObjectNode) originalContext.values();
		values.put("package_id", replacementId.toString());
		if (subsequentReturn) {
			values.put("return_number", 2);
			values.put("previous_return_package_id", manifest.packageId().toString());
		} else {
			values.put("return_number", 1);
			values.putNull("previous_return_package_id");
		}
		ExchangeRecord replacementContext = new ExchangeRecord(originalContext.recordVersion(),
				originalContext.recordType(), replacementId, replacementId, null, values);
		contents.put(contextPath, encode(List.of(replacementContext)));

		// Rebuild the manifest and entry digests so the resulting archive
		// remains structurally valid despite its different return identity.
		List<Entry> entries = manifest.entries().stream().map(entry -> new Entry(entry.path(), entry.role(),
				contents.get(entry.path()).length, HexFormat.of().formatHex(digest(contents.get(entry.path())))))
				.toList();
		ExamWorkManifest replacement = new ExamWorkManifest(manifest.formatVersion(), replacementId,
				manifest.packageType(), manifest.createdAt(), manifest.originInstallationId(),
				manifest.intendedMasterInstallationId(), manifest.subjectId(), manifest.subjectName(),
				manifest.assignmentId(), manifest.baselineSnapshotId(), manifest.producerApplicationVersion(),
				manifest.minimumReaderApplicationVersion(), manifest.producerSchemaVersion(),
				manifest.minimumReaderSchemaVersion(), manifest.scope(), entries);
		Map<String, EntrySource> sources = new HashMap<>();
		for (Map.Entry<String, byte[]> entry : contents.entrySet()) {
			byte[] bytes = entry.getValue();
			sources.put(entry.getKey(), () -> new ByteArrayInputStream(bytes));
		}
		Path destination = directory.resolve("competing-return-" + replacementId + ".examwork");
		try (OutputStream output = Files.newOutputStream(destination)) {
			new ExamWorkArchiveWriter().write(replacement, sources, output);
		}
		return destination;
	}

	Path repackage(Path original, String modifiedPath, byte[] replacement) throws Exception {
		ExamWorkManifest manifest = new ExamWorkArchiveValidator().validate(original, ApplicationVersion.current(),
				SqliteDatabase.latestSchemaVersion());
		Map<String, byte[]> contents = new HashMap<>();
		try (ZipFile zip = ZipFile.builder().setPath(original).get()) {
			for (Entry entry : manifest.entries()) {
				try (InputStream input = zip.getInputStream(zip.getEntry(entry.path()))) {
					contents.put(entry.path(), input.readAllBytes());
				}
			}
		}
		assertNotNull(contents.put(modifiedPath, replacement));
		List<Entry> entries = manifest.entries().stream().map(entry -> new Entry(entry.path(), entry.role(),
				contents.get(entry.path()).length, HexFormat.of().formatHex(digest(contents.get(entry.path())))))
				.toList();
		ExamWorkManifest altered = new ExamWorkManifest(manifest.formatVersion(), manifest.packageId(),
				manifest.packageType(), manifest.createdAt(), manifest.originInstallationId(),
				manifest.intendedMasterInstallationId(), manifest.subjectId(), manifest.subjectName(),
				manifest.assignmentId(), manifest.baselineSnapshotId(), manifest.producerApplicationVersion(),
				manifest.minimumReaderApplicationVersion(), manifest.producerSchemaVersion(),
				manifest.minimumReaderSchemaVersion(), manifest.scope(), entries);
		Map<String, EntrySource> sources = new HashMap<>();
		for (Map.Entry<String, byte[]> entry : contents.entrySet()) {
			byte[] bytes = entry.getValue();
			sources.put(entry.getKey(), () -> new ByteArrayInputStream(bytes));
		}
		Path destination = directory.resolve("forged-" + UUID.randomUUID() + ".examwork");
		try (OutputStream output = Files.newOutputStream(destination)) {
			new ExamWorkArchiveWriter().write(altered, sources, output);
		}
		return destination;
	}

	void requireExactInstalledBaseline(SqliteDatabase database, UUID assignmentId, String snapshotName)
			throws Exception {
		Path snapshotPath = directory.resolve(snapshotName);
		database.createConsistentSnapshot(snapshotPath);
		var snapshot = new ContributionSnapshotReader(snapshotPath).read(assignmentId);
		assertEquals(snapshot.baselineRecords(), snapshot.currentRecords());
		assertTrue(snapshot.delta().candidates().isEmpty());
	}

	void restoreContributorFixture(Fixture fixture, Path databaseBackup, Path subjectsBackup)
			throws IOException {
		Path databasePath = ApplicationConfig.fromDataRoot(fixture.contributorRoot()).databasePath();
		Files.deleteIfExists(Path.of(databasePath + "-wal"));
		Files.deleteIfExists(Path.of(databasePath + "-shm"));
		Files.copy(databaseBackup, databasePath, StandardCopyOption.REPLACE_EXISTING);
		copyTree(subjectsBackup, fixture.contributorRoot().resolve("subjects"));
	}

	ExchangeRecord withValues(ExchangeRecord original, ObjectNode values) {
		return new ExchangeRecord(original.recordVersion(), original.recordType(), original.recordId(),
				original.revisionId(), original.baselineRevisionId(), values);
	}

	record Fixture(SqliteDatabase master, SqliteDatabase contributor, Path contributorRoot, UUID assignmentId) {
	}

	record PendingPublication(ContributionPublicationJournal journal,
			ContributionPublicationJournal.Attempt attempt, ExamWorkManifest manifest, Path destination, Path staging) {
	}
}
