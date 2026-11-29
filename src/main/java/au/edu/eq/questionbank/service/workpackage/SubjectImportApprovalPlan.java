package au.edu.eq.questionbank.service.workpackage;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import au.edu.eq.questionbank.service.workpackage.SubjectImportSnapshotFingerprint.Fingerprint;

/**
 * Plans complete installation of a previously absent authoritative Subject.
 *
 * <p>
 * Every incoming record and asset is approved together. Verified shared
 * examination providers may be linked without replacing their local content.
 * Existing Subjects use the separate authoritative refresh workflow.
 *
 * <p>
 * Planning does not mutate data. Publication revalidates archive bytes,
 * destination absence and shared-provider identities within its guarded
 * transaction.
 */
public final class SubjectImportApprovalPlan {

	/**
	 * Creates the stable key for a portable incoming record.
	 *
	 * @param type       portable entity type
	 * @param incomingId portable incoming UUID
	 * @return stable record review key
	 */
	public static Key recordKey(String type, UUID incomingId) {
		Objects.requireNonNull(type, "type");
		Objects.requireNonNull(incomingId, "incomingId");
		return new Key("RECORD", type + ":" + incomingId);
	}

	/** Approval recorded for each item in a complete Subject installation. */
	public enum Decision {
		/** Included in the approved, not yet published installation. */
		ACCEPT
	}

	/**
	 * Stable identifier for either an incoming record or an asset usage.
	 *
	 * @param kind  RECORD or ASSET
	 * @param value portable record identity or logical asset key
	 */
	public record Key(String kind, String value) {

		/** Validates a stable review identity. */
		public Key {
			if (!("RECORD".equals(kind) || "ASSET".equals(kind)) || value == null || value.isBlank()) {
				throw new IllegalArgumentException("Invalid import key");
			}
		}
	}

	private final List<Action> actions;
	private final String approvalSha256;
	private final Fingerprint reviewedIncoming;

	/**
	 * Constructs an immutable approved plan.
	 */
	private SubjectImportApprovalPlan(Fingerprint reviewedIncoming, List<Action> actions) {
		this.reviewedIncoming = reviewedIncoming;
		this.actions = List.copyOf(actions);
		this.approvalSha256 = fingerprintApproval(reviewedIncoming, actions);
	}

	/**
	 * Prepares a complete, non-destructive installation of a previously absent
	 * Subject.
	 *
	 * <p>
	 * Every incoming record and asset is included. Existing shared examination
	 * providers may be linked to verified canonical identities, but their values
	 * must not be overwritten.
	 *
	 * <p>
	 * The destination Subject's absence and all shared-provider resolutions must be
	 * revalidated in the installation transaction.
	 *
	 * @param inspection      validated incoming Subject inspection
	 * @param sharedProviders incoming provider UUIDs mapped to verified existing
	 *                        canonical provider UUIDs
	 * @return complete installation approval plan
	 * @throws IllegalArgumentException if the inspection or provider mappings are
	 *                                  invalid
	 * @throws NullPointerException     if a required argument is null
	 */
	public static SubjectImportApprovalPlan prepareNewSubject(SubjectSnapshotIntakePreview.Inspection inspection,
			Map<UUID, UUID> sharedProviders) {
		Objects.requireNonNull(inspection, "inspection");
		Map<UUID, UUID> providers = Map.copyOf(Objects.requireNonNull(sharedProviders, "sharedProviders"));
		if (inspection.state() != SubjectSnapshotIntakePreview.State.NEW_SUBJECT
				|| inspection.existingSubjectId() != null) {
			throw new IllegalArgumentException("New Subject installation requires " + "an absent destination Subject");
		}
		List<Action> actions = new ArrayList<>();
		Set<UUID> consumedProviders = new HashSet<>();
		Set<Key> keys = new HashSet<>();
		for (ExchangeRecord record : inspection.records()) {
			Key key = recordKey(record.recordType(), record.recordId());
			if (!keys.add(key)) {
				throw new IllegalArgumentException("Duplicate incoming record: " + key);
			}
			UUID canonicalProvider = null;
			if ("EXAM_PROVIDER".equals(record.recordType())) {
				canonicalProvider = providers.get(record.recordId());
				if (canonicalProvider != null) {
					consumedProviders.add(record.recordId());
				}
			}
			boolean reuseProvider = canonicalProvider != null;
			actions.add(new Action(key, Decision.ACCEPT, reuseProvider ? Operation.LINK_ALIAS : Operation.INSERT_RECORD,
					reuseProvider ? "IDENTICAL" : "NEW", record.recordId(), canonicalProvider, null, null, null,
					reuseProvider ? "Reuse verified shared examination provider"
							: "Install complete authoritative Subject record",
					""));
		}
		if (!consumedProviders.equals(providers.keySet())) {
			throw new IllegalArgumentException(
					"Shared-provider mappings contain " + "unknown incoming provider identities");
		}
		for (var reference : inspection.assets().references()) {
			Key key = new Key("ASSET", reference.usage() + ":" + reference.managedPath() + ":"
					+ (reference.ownerType() == null ? "" : reference.ownerType() + ":" + reference.ownerId()));
			if (!keys.add(key)) {
				throw new IllegalArgumentException("Duplicate incoming asset: " + key);
			}
			actions.add(new Action(key, Decision.ACCEPT, Operation.COPY_ASSET, "NEW", reference.ownerId(), null,
					reference.managedPath(), null, reference.sha256(), "Install authoritative Subject asset", ""));
		}
		actions.sort(Comparator.comparing((Action action) -> action.key().kind())
				.thenComparing(action -> action.key().value()));
		return new SubjectImportApprovalPlan(inspection.fingerprint(), actions);
	}

	/**
	 * Calculates an approval digest over decisions and source evidence.
	 */
	private static String fingerprintApproval(Fingerprint incoming, List<Action> actions) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");

			// Preserve the released new-Subject approval digest representation.
			update(digest, "subject-install-approval-v1");
			update(digest, "ABSENT_DESTINATION_SUBJECT");
			update(digest, incoming.archiveSha256());
			for (Action action : actions) {
				update(digest, action.key().kind());
				update(digest, action.key().value());
				update(digest, action.decision().name());
				update(digest, action.operation().name());
				update(digest, action.classification());
				update(digest, Objects.toString(action.incomingId(), ""));
				update(digest, Objects.toString(action.masterId(), ""));
				update(digest, Objects.toString(action.incomingAssetPath(), ""));
				update(digest, Objects.toString(action.masterAssetPath(), ""));
				update(digest, Objects.toString(action.incomingAssetSha256(), ""));
				update(digest, action.reason());
				update(digest, action.justification());
			}
			return HexFormat.of().formatHex(digest.digest());
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	/**
	 * Appends an unambiguous, length-delimited digest field.
	 */
	private static void update(MessageDigest digest, String value) {
		byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
		digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
		digest.update(bytes);
	}

	/**
	 * Returns the ordered, fully reviewed import operations.
	 *
	 * @return immutable operations
	 */
	public List<Action> actions() {
		return actions;
	}

	/**
	 * Returns a deterministic fingerprint of the approved plan.
	 *
	 * @return lower-case SHA-256 digest
	 */
	public String approvalSha256() {
		return approvalSha256;
	}

	/**
	 * Revalidates the incoming archive against its exact approved bytes.
	 *
	 * @param archive currently supplied incoming archive
	 * @throws IOException           if archive validation fails
	 * @throws IllegalStateException if the package has changed
	 */
	public void requireFreshIncoming(Path archive) throws IOException {
		new SubjectImportSnapshotFingerprint().requireSamePackage(reviewedIncoming, archive);
	}

	/**
	 * Returns the approved incoming package fingerprint.
	 *
	 * @return incoming fingerprint
	 */
	public Fingerprint reviewedIncoming() {
		return reviewedIncoming;
	}

	/**
	 * Approved, non-destructive operations available to an import planner.
	 */
	public enum Operation {
		/** Publish a new verified binary asset. */
		COPY_ASSET,
		/** Insert an independent new canonical master record. */
		INSERT_RECORD,
		/** Link an approved origin identity to a master canonical identity. */
		LINK_ALIAS
	}

	/**
	 * One immutable import-plan action.
	 *
	 * <p>
	 * The decision and optional audit fields retain the released approval-digest
	 * representation. Initial installation accepts every item; an absent master
	 * asset path and empty per-item justification are still encoded in that digest.
	 *
	 * @param key                 original coordinator review key
	 * @param decision            coordinator decision
	 * @param operation           supported non-destructive operation
	 * @param classification      original comparison classification
	 * @param incomingId          incoming record or asset-owner UUID
	 * @param masterId            proposed canonical master UUID
	 * @param incomingAssetPath   incoming logical asset path, if applicable
	 * @param masterAssetPath     matching master asset path, if applicable
	 * @param incomingAssetSha256 incoming verified asset digest, if applicable
	 * @param reason              installation evidence
	 * @param justification       coordinator's explicit explanation
	 */
	public record Action(Key key, Decision decision, Operation operation, String classification, UUID incomingId,
			UUID masterId, String incomingAssetPath, String masterAssetPath, String incomingAssetSha256, String reason,
			String justification) {

		/**
		 * Validates the immutable operation's review provenance.
		 */
		public Action {
			Objects.requireNonNull(key, "key");
			Objects.requireNonNull(decision, "decision");
			Objects.requireNonNull(operation, "operation");
			Objects.requireNonNull(classification, "classification");
			if (reason == null || reason.isBlank()) {
				throw new IllegalArgumentException("Import action must retain installation evidence");
			}
			justification = justification == null ? "" : justification;
		}
	}
}
