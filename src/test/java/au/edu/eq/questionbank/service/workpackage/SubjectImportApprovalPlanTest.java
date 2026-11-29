package au.edu.eq.questionbank.service.workpackage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import au.edu.eq.questionbank.service.workpackage.SubjectImportApprovalPlan.Decision;
import au.edu.eq.questionbank.service.workpackage.SubjectImportApprovalPlan.Operation;
import au.edu.eq.questionbank.service.workpackage.SubjectImportSnapshotFingerprint.Fingerprint;
import au.edu.eq.questionbank.service.workpackage.SubjectSnapshotIntakePreview.Inspection;
import au.edu.eq.questionbank.service.workpackage.SubjectSnapshotIntakePreview.State;

/** Verifies complete, non-destructive new-Subject planning. */
class SubjectImportApprovalPlanTest {

	@Test
	void preservesReleasedNewSubjectApprovalDigest() {
		var subject = new ExchangeRecord(1, "SUBJECT", UUID.fromString("00000000-0000-0000-0000-000000000001"),
				UUID.randomUUID(), null, JsonNodeFactory.instance.objectNode());
		var plan = SubjectImportApprovalPlan.prepareNewSubject(inspection(List.of(subject)), Map.of());

		// Golden digest of the released length-delimited approval fields,
		// including the empty legacy action fields. Old publication journals
		// must still identify an unchanged initial-import approval.
		assertEquals("ccf2639892b3e55b594a2b19210b34fd10179daf0269c15ac3722dfabef1f6fb", plan.approvalSha256());
	}

	@Test
	void approvalFingerprintIsDeterministicAndIncludesEveryRecord() {
		var inspection = inspection(List.of(record("SUBJECT"), record("EXAM_PROVIDER")));
		var first = SubjectImportApprovalPlan.prepareNewSubject(inspection, Map.of());
		var second = SubjectImportApprovalPlan.prepareNewSubject(inspection, Map.of());
		assertEquals(first.approvalSha256(), second.approvalSha256());
		assertEquals(64, first.approvalSha256().length());
		assertEquals(2, first.actions().size());
		assertTrue(first.actions().stream().allMatch(
				action -> action.decision() == Decision.ACCEPT && action.operation() == Operation.INSERT_RECORD));
	}

	@Test
	void verifiedSharedProviderProducesAliasWithoutChangingSubjectInsertion() {
		var provider = record("EXAM_PROVIDER");
		UUID canonical = UUID.randomUUID();
		var plan = SubjectImportApprovalPlan.prepareNewSubject(inspection(List.of(record("SUBJECT"), provider)),
				Map.of(provider.recordId(), canonical));
		var alias = plan.actions().stream().filter(action -> action.incomingId().equals(provider.recordId()))
				.findFirst().orElseThrow();
		assertEquals(Operation.LINK_ALIAS, alias.operation());
		assertEquals(canonical, alias.masterId());
		assertEquals(1,
				plan.actions().stream().filter(action -> action.operation() == Operation.INSERT_RECORD).count());
	}

	@Test
	void existingSubjectCannotUseInitialInstallationPlan() {
		var incoming = inspection(List.of(record("SUBJECT")));
		var existing = new Inspection(incoming.fingerprint(), State.EXISTING_SUBJECT, 1L, incoming.recordCounts(),
				incoming.records(), incoming.assets());
		assertThrows(IllegalArgumentException.class,
				() -> SubjectImportApprovalPlan.prepareNewSubject(existing, Map.of()));
	}

	@Test
	void duplicateIncomingIdentitiesCannotBePlanned() {
		var subject = record("SUBJECT");
		assertThrows(IllegalArgumentException.class,
				() -> SubjectImportApprovalPlan.prepareNewSubject(inspection(List.of(subject, subject)), Map.of()));
	}

	@Test
	void unrelatedProviderResolutionCannotBeApplied() {
		assertThrows(IllegalArgumentException.class,
				() -> SubjectImportApprovalPlan.prepareNewSubject(inspection(List.of(record("SUBJECT"))),
						Map.of(UUID.randomUUID(), UUID.randomUUID())));
	}

	private ExchangeRecord record(String type) {
		return new ExchangeRecord(1, type, UUID.randomUUID(), UUID.randomUUID(), null,
				JsonNodeFactory.instance.objectNode());
	}

	private Inspection inspection(List<ExchangeRecord> records) {
		var fingerprint = new Fingerprint(UUID.randomUUID(), UUID.randomUUID(), records.getFirst().recordId(),
				"Biology", "a".repeat(64), "b".repeat(64));
		return new Inspection(fingerprint, State.NEW_SUBJECT, null, Map.of(), records,
				new ExamWorkAssetIndex(List.of()));
	}
}
