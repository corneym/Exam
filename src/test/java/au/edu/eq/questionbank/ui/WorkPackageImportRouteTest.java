package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;

import au.edu.eq.questionbank.ManagedAssetPublicationLock;
import au.edu.eq.questionbank.service.workpackage.ExamWorkArchiveValidator;
import au.edu.eq.questionbank.service.workpackage.ExamWorkArchiveWriter;
import au.edu.eq.questionbank.service.workpackage.ExamWorkAssetIndex;
import au.edu.eq.questionbank.service.workpackage.ExamWorkJsonlCodec;
import au.edu.eq.questionbank.service.workpackage.ExamWorkManifest;
import au.edu.eq.questionbank.service.workpackage.ExamWorkPackageType;
import au.edu.eq.questionbank.service.workpackage.ExchangeRecord;
import au.edu.eq.questionbank.service.workpackage.PackageFormatException;

class WorkPackageImportRouteTest {

	@TempDir
	Path directory;

	@Test
	void deletesSuccessfullyImportedCopiesOfAllSupportedTypes() throws Exception {
		Path managed = Files.createDirectory(directory.resolve("managed"));
		for (ExamWorkPackageType type : List.of(ExamWorkPackageType.SUBJECT_SNAPSHOT,
				ExamWorkPackageType.WORK_ASSIGNMENT, ExamWorkPackageType.CONTRIBUTION)) {
			Path inbox = Files.createDirectory(directory.resolve(type.name()));
			Path original = directory.resolve(type.name() + ".examwork");
			ExamWorkManifest manifest = writeArchive(original, type);
			byte[] originalBytes = Files.readAllBytes(original);
			Path incoming = Files.copy(original, inbox.resolve(original.getFileName()));
			var source = IncomingArchiveCleanup.capture(incoming, managed);
			assertNotNull(source);
			Path deleted = IncomingArchiveCleanup.delete(source, type, manifest.packageId(), sha256(originalBytes),
					UUID.randomUUID(), "1.0.1", 24);
			assertEquals(incoming, deleted);
			assertTrue(Files.notExists(incoming));
			assertArrayEquals(originalBytes, Files.readAllBytes(original));

			// No permanent archive or temporary deletion directory remains.
			try (var entries = Files.list(inbox)) {
				assertTrue(entries.findAny().isEmpty());
			}

			// The sender's original remains available for reimport.
			assertEquals(manifest, WorkPackageImportRoute.validate(original, "1.0.1", 24, type));

			// A deleted incoming file cannot be selected for cleanup again.
			assertNull(IncomingArchiveCleanup.capture(incoming, managed));
		}
	}

	@Test
	void historicalReceiptWithReceiptEntriesIsRecognisedAndExplicitlyUnavailable() throws Exception {
		Path archive = writeHistoricalReceipt();
		byte[] original = Files.readAllBytes(archive);
		var manifest = new ExamWorkArchiveValidator().validate(archive, "1.3.1", 52);
		assertEquals(ExamWorkPackageType.IMPORT_RECEIPT, manifest.packageType());
		assertTrue(manifest.entries().stream().anyMatch(entry -> entry.role() == ExamWorkManifest.EntryRole.RECEIPT));
		for (var route : List.of(ExamWorkPackageType.SUBJECT_SNAPSHOT, ExamWorkPackageType.WORK_ASSIGNMENT,
				ExamWorkPackageType.CONTRIBUTION)) {
			PackageFormatException failure = assertThrows(PackageFormatException.class,
					() -> WorkPackageImportRoute.validate(archive, "1.3.1", 52, route));
			assertTrue(failure.getMessage().contains("Import receipt acknowledgement is not available."),
					failure.getMessage());
		}
		assertArrayEquals(original, Files.readAllBytes(archive));
	}

	@Test
	void matchingPackageTypeDoesNotBypassArchiveValidation() throws Exception {
		Path archive = directory.resolve("invalid-assignment.examwork");
		Files.writeString(archive, "Not a valid ZIP archive");
		assertThrows(IOException.class,
				() -> WorkPackageImportRoute.validate(archive, "1.0.1", 24, ExamWorkPackageType.WORK_ASSIGNMENT));
	}

	@Test
	void receiptCannotBeRequestedAsAnImportOperation() {
		assertThrows(IllegalArgumentException.class,
				() -> WorkPackageImportRoute.title(ExamWorkPackageType.IMPORT_RECEIPT));
	}

	@Test
	void refusesChangedArchiveOrDifferentEvidence() throws Exception {
		Path managed = Files.createDirectory(directory.resolve("managed"));
		Path incoming = directory.resolve("incoming.examwork");
		ExamWorkManifest manifest = writeArchive(incoming, ExamWorkPackageType.WORK_ASSIGNMENT);
		byte[] original = Files.readAllBytes(incoming);
		String digest = sha256(original);
		UUID localInstallation = UUID.randomUUID();
		var source = IncomingArchiveCleanup.capture(incoming, managed);
		assertNotNull(source);
		assertThrows(IOException.class, () -> IncomingArchiveCleanup.delete(source, ExamWorkPackageType.WORK_ASSIGNMENT,
				UUID.randomUUID(), digest, localInstallation, "1.0.1", 24));
		assertThrows(IOException.class, () -> IncomingArchiveCleanup.delete(source, ExamWorkPackageType.WORK_ASSIGNMENT,
				manifest.packageId(), "0".repeat(64), localInstallation, "1.0.1", 24));
		assertThrows(IOException.class, () -> IncomingArchiveCleanup.delete(source, ExamWorkPackageType.CONTRIBUTION,
				manifest.packageId(), digest, localInstallation, "1.0.1", 24));
		assertArrayEquals(original, Files.readAllBytes(incoming));
		Files.writeString(incoming, "Replacement content");
		assertThrows(IOException.class, () -> IncomingArchiveCleanup.delete(source, ExamWorkPackageType.WORK_ASSIGNMENT,
				manifest.packageId(), digest, localInstallation, "1.0.1", 24));
		assertEquals("Replacement content", Files.readString(incoming));
		assertNoDeletionStaging(directory);
	}

	@Test
	void refusesManagedEvidenceAndLocallyOriginatedContribution() throws Exception {
		Path managed = Files.createDirectory(directory.resolve("managed"));
		Path recoveryDirectory = Files.createDirectories(managed.resolve(".subject-import-staging"));
		Path recoveryArchive = recoveryDirectory.resolve("incoming.examwork");
		writeArchive(recoveryArchive, ExamWorkPackageType.SUBJECT_SNAPSHOT);
		assertNull(IncomingArchiveCleanup.capture(recoveryArchive, managed));
		assertTrue(Files.isRegularFile(recoveryArchive));
		Path outbound = directory.resolve("outbound.examwork");
		ExamWorkManifest manifest = writeArchive(outbound, ExamWorkPackageType.CONTRIBUTION);
		byte[] original = Files.readAllBytes(outbound);
		var source = IncomingArchiveCleanup.capture(outbound, managed);
		assertNotNull(source);
		assertThrows(IOException.class, () -> IncomingArchiveCleanup.delete(source, ExamWorkPackageType.CONTRIBUTION,
				manifest.packageId(), sha256(original), manifest.originInstallationId(), "1.0.1", 24));
		assertArrayEquals(original, Files.readAllBytes(outbound));
		assertNoDeletionStaging(directory);
	}

	@Test
	void refusesPendingPublication() throws Exception {
		Path managed = Files.createDirectory(directory.resolve("managed"));
		Path incoming = directory.resolve("subject.examwork");
		ExamWorkManifest manifest = writeArchive(incoming, ExamWorkPackageType.SUBJECT_SNAPSHOT);
		byte[] original = Files.readAllBytes(incoming);
		String digest = sha256(original);
		UUID localInstallation = UUID.randomUUID();
		var source = IncomingArchiveCleanup.capture(incoming, managed);
		assertNotNull(source);

		// A committed import may still require managed publication recovery.
		// Its external archive must remain untouched.
		Files.createDirectories(managed.resolve(".subject-import-staging").resolve(manifest.packageId().toString()));
		assertThrows(IOException.class, () -> IncomingArchiveCleanup.delete(source,
				ExamWorkPackageType.SUBJECT_SNAPSHOT, manifest.packageId(), digest, localInstallation, "1.0.1", 24));
		assertArrayEquals(original, Files.readAllBytes(incoming));
		assertNoDeletionStaging(directory);
	}

	@Test
	void refusesWhenPublicationLockIsHeld() throws Exception {
		Path managed = Files.createDirectory(directory.resolve("managed"));
		Path incoming = directory.resolve("contribution.examwork");
		ExamWorkManifest manifest = writeArchive(incoming, ExamWorkPackageType.CONTRIBUTION);
		byte[] original = Files.readAllBytes(incoming);
		var source = IncomingArchiveCleanup.capture(incoming, managed);
		assertNotNull(source);
		try (var _ = ManagedAssetPublicationLock.acquire(managed)) {
			assertThrows(IOException.class,
					() -> IncomingArchiveCleanup.delete(source, ExamWorkPackageType.CONTRIBUTION, manifest.packageId(),
							sha256(original), UUID.randomUUID(), "1.0.1", 24));
		}
		assertArrayEquals(original, Files.readAllBytes(incoming));
		assertNoDeletionStaging(directory);
	}

	@Test
	void validatesManifestTypeForEverySupportedImportRoute() throws Exception {
		List<ExamWorkPackageType> supportedTypes = List.of(ExamWorkPackageType.SUBJECT_SNAPSHOT,
				ExamWorkPackageType.WORK_ASSIGNMENT, ExamWorkPackageType.CONTRIBUTION);
		for (ExamWorkPackageType actualType : ExamWorkPackageType.values()) {
			Path archive = directory.resolve(actualType.name() + ".examwork");
			ExamWorkManifest original = writeArchive(archive, actualType);
			byte[] originalBytes = Files.readAllBytes(archive);
			for (ExamWorkPackageType requestedType : supportedTypes) {
				if (actualType == requestedType) {
					assertEquals(original, WorkPackageImportRoute.validate(archive, "1.0.1", 24, requestedType));
				} else {
					PackageFormatException failure = assertThrows(PackageFormatException.class,
							() -> WorkPackageImportRoute.validate(archive, "1.0.1", 24, requestedType));
					assertTrue(failure.getMessage().contains(WorkPackageImportRoute.title(requestedType)));
					if (actualType == ExamWorkPackageType.IMPORT_RECEIPT) {
						assertTrue(failure.getMessage().contains("Receipt acknowledgement")
								|| failure.getMessage().contains("receipt acknowledgement"));
					} else {
						assertTrue(failure.getMessage().contains("Use " + WorkPackageImportRoute.title(actualType)));
					}
				}

				// Import routing is entirely read-only.
				assertArrayEquals(originalBytes, Files.readAllBytes(archive));
			}
		}
	}

	private void assertNoDeletionStaging(Path parent) throws IOException {
		try (var entries = Files.list(parent)) {
			assertFalse(entries.anyMatch(path -> path.getFileName().toString().startsWith(".examwork-delete-")));
		}
		assertFalse(Files.exists(parent.resolve("Imported ExamWork")));
	}

	private String sha256(byte[] bytes) throws Exception {
		return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
	}

	private ExamWorkManifest writeArchive(Path archive, ExamWorkPackageType type) throws Exception {
		ByteArrayOutputStream indexOutput = new ByteArrayOutputStream();
		ExamWorkJsonlCodec codec = new ExamWorkJsonlCodec();
		codec.writeAssetIndex(new ExamWorkAssetIndex(List.of()), indexOutput);
		byte[] indexBytes = indexOutput.toByteArray();
		UUID subjectId = UUID.randomUUID();
		ExchangeRecord record = new ExchangeRecord(ExchangeRecord.CURRENT_RECORD_VERSION, "SUBJECT", subjectId,
				UUID.randomUUID(), null, new ObjectMapper().createObjectNode().put("subject_name", "Biology"));
		ByteArrayOutputStream recordOutput = new ByteArrayOutputStream();
		codec.writeRecords(List.of(record), recordOutput);
		byte[] recordBytes = recordOutput.toByteArray();
		String indexPath = ExamWorkAssetIndex.INDEX_PATH;
		String recordPath = "records/subject.jsonl";
		List<ExamWorkManifest.Entry> entries = List.of(
				new ExamWorkManifest.Entry(indexPath, ExamWorkManifest.EntryRole.INDEX, indexBytes.length,
						sha256(indexBytes)),
				new ExamWorkManifest.Entry(recordPath, ExamWorkManifest.EntryRole.RECORDS, recordBytes.length,
						sha256(recordBytes)));
		boolean assigned = type == ExamWorkPackageType.WORK_ASSIGNMENT || type == ExamWorkPackageType.CONTRIBUTION;
		UUID masterId = type == ExamWorkPackageType.SUBJECT_SNAPSHOT ? null : UUID.randomUUID();
		ExamWorkManifest manifest = new ExamWorkManifest(ExamWorkManifest.CURRENT_FORMAT_VERSION, UUID.randomUUID(),
				type, Instant.parse("2026-11-24T10:00:00Z"), UUID.randomUUID(), masterId, subjectId, "Biology",
				assigned ? UUID.randomUUID() : null, assigned ? UUID.randomUUID() : null, "1.0.1", "1.0.1", 24, 24,
				new ExamWorkManifest.Scope(ExamWorkManifest.ScopeLevel.SUBJECT, List.of(), List.of()), entries);
		Map<String, ExamWorkArchiveWriter.EntrySource> sources = Map.of(indexPath,
				() -> new ByteArrayInputStream(indexBytes), recordPath, () -> new ByteArrayInputStream(recordBytes));
		try (OutputStream output = Files.newOutputStream(archive)) {
			new ExamWorkArchiveWriter().write(manifest, sources, output);
		}
		return manifest;
	}

	private Path writeHistoricalReceipt() throws Exception {
		UUID review = UUID.randomUUID();
		UUID receipt = UUID
				.nameUUIDFromBytes(("examwork-import-receipt-v1:" + review).getBytes(StandardCharsets.UTF_8));
		UUID master = UUID.randomUUID();
		UUID assignment = UUID.randomUUID();
		UUID baseline = UUID.randomUUID();
		UUID question = UUID.randomUUID();
		Instant completed = Instant.parse("2026-11-24T10:00:00Z");
		var mapper = new ObjectMapper();
		var context = mapper.createObjectNode();
		context.put("receipt_package_id", receipt.toString());
		context.put("review_id", review.toString());
		context.put("contribution_package_id", UUID.randomUUID().toString());
		context.put("assignment_id", assignment.toString());
		context.put("baseline_snapshot_id", baseline.toString());
		context.put("master_installation_id", master.toString());
		context.put("contributor_id", UUID.randomUUID().toString());
		context.put("contributor_installation_id", UUID.randomUUID().toString());
		context.put("completed_at", completed.toString());
		context.put("record_count", 1);
		var outcome = mapper.createObjectNode();
		outcome.put("review_id", review.toString());
		outcome.put("record_type", "QUESTION");
		outcome.put("record_id", question.toString());
		outcome.put("outcome", "REJECTED");
		outcome.put("review_status", "READY_NEW");
		outcome.put("decision", "REJECT");
		outcome.put("proposed_revision_id", UUID.randomUUID().toString());
		outcome.putNull("canonical_record_id");
		outcome.putNull("resulting_revision_id");

		// Keep the released receipt layout as a test fixture, independent of the
		// retired operational exporter. A rejected result has no accepted records.
		var codec = new ExamWorkJsonlCodec();
		var receiptOutput = new ByteArrayOutputStream();
		codec.writeRecords(
				List.of(new ExchangeRecord(1, "IMPORT_RECEIPT_CONTEXT", receipt, receipt, null, context),
						new ExchangeRecord(1, "IMPORT_RECEIPT_QUESTION", question, null, null, outcome)),
				receiptOutput);
		var indexOutput = new ByteArrayOutputStream();
		codec.writeAssetIndex(new ExamWorkAssetIndex(List.of()), indexOutput);
		Map<String, byte[]> contents = Map.of(ExamWorkAssetIndex.INDEX_PATH, indexOutput.toByteArray(),
				"receipts/import-results.jsonl", receiptOutput.toByteArray(), "records/accepted-master-state.jsonl",
				new byte[0]);
		var entries = new ArrayList<ExamWorkManifest.Entry>();
		var sources = new HashMap<String, ExamWorkArchiveWriter.EntrySource>();
		for (var entry : contents.entrySet()) {
			String name = entry.getKey();
			byte[] bytes = entry.getValue();
			var role = name.equals(ExamWorkAssetIndex.INDEX_PATH) ? ExamWorkManifest.EntryRole.INDEX
					: name.startsWith("receipts/") ? ExamWorkManifest.EntryRole.RECEIPT
							: ExamWorkManifest.EntryRole.RECORDS;
			entries.add(new ExamWorkManifest.Entry(name, role, bytes.length, sha256(bytes)));
			sources.put(name, () -> new ByteArrayInputStream(bytes));
		}
		var manifest = new ExamWorkManifest(1, receipt, ExamWorkPackageType.IMPORT_RECEIPT, completed, master, master,
				UUID.randomUUID(), "Biology", assignment, baseline, "1.3.1", "1.3.1", 52, 52,
				new ExamWorkManifest.Scope(ExamWorkManifest.ScopeLevel.EXAMS, List.of(UUID.randomUUID()), List.of()),
				entries);
		Path archive = directory.resolve("historical-receipt.examwork");
		try (OutputStream output = Files.newOutputStream(archive)) {
			new ExamWorkArchiveWriter().write(manifest, sources, output);
		}
		return archive;
	}
}
