package au.edu.eq.questionbank.service.workpackage;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;

import au.edu.eq.questionbank.repository.identity.SqlitePortableAliasRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.service.workpackage.SubjectRefreshChangeClassifier.RecordKey;
import au.edu.eq.questionbank.service.workpackage.WorkAssignmentInstallationCoordinator.ProviderApproval;
import au.edu.eq.questionbank.service.workpackage.WorkAssignmentInstallationCoordinator.ProviderReconciliation;

/**
 * Discovers and verifies shared Exam Provider equivalences without modifying
 * existing canonical provider identities or revisions.
 *
 * <p>
 * New equivalences require explicit approval of the exact originating and
 * canonical revisions and their matching domain content.
 */
final class AssignmentProviderReconciliation {

	private static final String EVIDENCE_PREFIX = "assignment-provider-v1:";
	private static final int MAX_APPROVAL_NOTE_LENGTH = 1000;

	private AssignmentProviderReconciliation() {
	}

	static Match inspect(Connection connection, UUID origin, ExchangeRecord incoming, UUID resolved)
			throws SQLException, PackageFormatException {
		String providerName = requireProviderName(incoming);
		ExistingProvider existing = findExisting(connection, providerName, resolved);
		if (existing == null) {

			// Shared providers must not be recreated over a previously
			// allocated identity or revision.
			requireAvailableHistory(connection, incoming, null, false);
			return new Match(resolved, null, false);
		}
		if (!providerName.equals(existing.name())) {
			throw new PackageFormatException("Exam Provider naming conflict: incoming '" + providerName
					+ "', existing '" + existing.name() + "'");
		}
		if (incoming.recordId().equals(existing.portableId())) {
			if (!resolved.equals(existing.portableId()) || !incoming.revisionId().equals(existing.revisionId())) {
				throw new PackageFormatException(
						"Existing Exam Provider revision differs from " + "the issued baseline: " + providerName);
			}
			return new Match(existing.portableId(), null, false);
		}
		boolean hasAlias = !resolved.equals(incoming.recordId());
		if (hasAlias && !resolved.equals(existing.portableId())) {
			throw new PackageFormatException(
					"Approved Exam Provider alias conflicts with " + "the existing provider: " + providerName);
		}
		boolean revisionRecorded = requireAvailableHistory(connection, incoming, existing.portableId(), hasAlias);

		// An existing alias with the exact authoritative revision needs
		// no additional revision-equivalence approval.
		if (hasAlias && incoming.revisionId().equals(existing.revisionId())) {
			if (!revisionRecorded) {
				throw new SQLException("Approved Exam Provider revision history is missing");
			}
			return new Match(existing.portableId(), null, false);
		}
		ProviderReconciliation equivalence = new ProviderReconciliation(providerName, origin, incoming.recordId(),
				incoming.revisionId(), existing.portableId(), existing.revisionId(), fingerprint(providerName));
		String note = readApprovalNote(connection, origin, incoming.recordId());
		String evidence = evidenceLine(equivalence);
		boolean approved = hasAlias && note != null && note.lines().anyMatch(evidence::equals);
		if (approved && !revisionRecorded) {
			throw new SQLException("Approved Exam Provider revision evidence is missing: " + providerName);
		}
		if (!approved) {
			requireApprovalNoteCapacity(note, evidence);
		}
		return new Match(existing.portableId(), equivalence, !approved);
	}

	static void persist(Connection connection, SqliteDatabase database,
			WorkAssignmentPackageInspector.Inspection inspection, ProviderApproval approval)
			throws SQLException, PackageFormatException {
		if (connection.getAutoCommit()) {
			throw new IllegalStateException("Provider reconciliation requires an installation transaction");
		}

		// Approval applies only to the exact archive and current local
		// identities and revisions that were presented for review.
		ProviderApproval current = prepare(connection, inspection);
		if (!current.equals(approval)) {
			throw new PackageFormatException(
					"Exam Provider reconciliation changed after review. " + "Review the assignment again.");
		}
		var aliases = new SqlitePortableAliasRepository(database);
		for (ProviderReconciliation equivalence : approval.providers()) {
			String previousNote = readApprovalNote(connection, equivalence.originInstallationId(),
					equivalence.issuedPortableId());
			String evidence = evidenceLine(equivalence);
			requireApprovalNoteCapacity(previousNote, evidence);
			aliases.approveAlias(connection, equivalence.originInstallationId(), EntityType.EXAM_PROVIDER,
					equivalence.issuedPortableId(), equivalence.canonicalPortableId(), evidence);
			if (previousNote != null && previousNote.lines().noneMatch(evidence::equals)) {
				appendApprovalEvidence(connection, equivalence, previousNote, evidence);
			}

			// The approved issued revision belongs to this canonical
			// provider, but must not replace its current local revision.
			reserveIssuedRevision(connection, equivalence);
		}
	}

	static ProviderApproval prepare(Connection connection, WorkAssignmentPackageInspector.Inspection inspection)
			throws SQLException, PackageFormatException {
		UUID origin = inspection.manifest().originInstallationId();
		List<ProviderReconciliation> pending = new ArrayList<>();
		Map<RecordKey, UUID> mappings = new HashMap<>();
		Set<UUID> revisions = new HashSet<>();
		for (ExchangeRecord record : inspection.baseline()) {
			if (record.revisionId() == null || !revisions.add(record.revisionId())) {
				throw new PackageFormatException("Assignment contains a missing or repeated revision identity");
			}
			EntityType type = EntityType.valueOf(record.recordType());
			UUID canonical = SqlitePortableAliasRepository.resolveCanonicalId(connection, origin, type,
					record.recordId());
			if (type == EntityType.EXAM_PROVIDER) {
				Match match = inspect(connection, origin, record, canonical);
				canonical = match.canonicalId();
				if (match.requiresApproval()) {
					pending.add(match.equivalence());
				}
			}
			RecordKey key = new RecordKey(record.recordType(), record.recordId());
			if (mappings.put(key, canonical) != null) {
				throw new PackageFormatException("Assignment contains a repeated portable identity");
			}
		}

		// Validate the proposed identity mapping and relationship closure
		// before any existing assignment corpus can be disposed.
		var normaliser = new SubjectRefreshIdentityNormaliser();
		normaliser.normalise(inspection.baseline(), mappings);
		normaliser.normaliseAssets(inspection.assets(), mappings);
		pending.sort(Comparator.comparing(candidate -> candidate.issuedPortableId().toString()));
		return new ProviderApproval(inspection.archiveSha256(), pending);
	}

	static String requireProviderName(ExchangeRecord record) throws PackageFormatException {
		JsonNode values = record.values();
		JsonNode name = values.path("provider_name");
		if (!EntityType.EXAM_PROVIDER.name().equals(record.recordType()) || record.revisionId() == null
				|| record.baselineRevisionId() != null || values.size() != 1 || !name.isTextual()
				|| name.asText().isBlank()) {
			throw new PackageFormatException("Invalid authoritative Exam Provider record");
		}
		return name.asText();
	}

	private static void appendApprovalEvidence(Connection connection, ProviderReconciliation equivalence,
			String previousNote, String evidence) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("""
				UPDATE portable_identity_aliases
				SET approval_note = ?
				WHERE origin_installation_id = ?
				  AND entity_type = 'EXAM_PROVIDER'
				  AND origin_portable_id = ?
				  AND canonical_portable_id = ?
				  AND approval_note = ?
				""")) {
			statement.setString(1, previousNote + "\n" + evidence);
			statement.setString(2, equivalence.originInstallationId().toString());
			statement.setString(3, equivalence.issuedPortableId().toString());
			statement.setString(4, equivalence.canonicalPortableId().toString());
			statement.setString(5, previousNote);
			if (statement.executeUpdate() != 1) {
				throw new SQLException("Exam Provider approval changed during installation");
			}
		}
	}

	private static String evidenceLine(ProviderReconciliation equivalence) {
		return EVIDENCE_PREFIX + equivalence.issuedRevisionId() + ":" + equivalence.canonicalRevisionId() + ":"
				+ equivalence.contentSha256();
	}

	private static ExistingProvider findExisting(Connection connection, String providerName, UUID resolved)
			throws SQLException, PackageFormatException {
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT p.provider_name,
				       i.portable_id,
				       i.revision_id
				FROM exam_providers p
				LEFT JOIN portable_entity_identities i
				  ON i.entity_type = 'EXAM_PROVIDER'
				 AND i.local_id = p.id
				 AND i.retired = 0
				WHERE p.provider_name = ? COLLATE NOCASE
				   OR i.portable_id = ?
				""")) {
			statement.setString(1, providerName);
			statement.setString(2, resolved.toString());
			try (ResultSet rows = statement.executeQuery()) {
				if (!rows.next()) {
					return null;
				}
				ExistingProvider result = new ExistingProvider(rows.getString("provider_name"),
						requireUuid(rows.getString("portable_id")), requireUuid(rows.getString("revision_id")));
				if (rows.next()) {
					throw new PackageFormatException("Ambiguous Exam Provider identity: " + providerName);
				}
				return result;
			}
		}
	}

	private static String fingerprint(String providerName) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			digest.update("assignment-provider-v1\n".getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest.digest(providerName.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException failure) {
			throw new IllegalStateException("SHA-256 is unavailable", failure);
		}
	}

	private static String readApprovalNote(Connection connection, UUID origin, UUID issuedId) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT approval_note
				FROM portable_identity_aliases
				WHERE origin_installation_id = ?
				  AND entity_type = 'EXAM_PROVIDER'
				  AND origin_portable_id = ?
				""")) {
			statement.setString(1, origin.toString());
			statement.setString(2, issuedId.toString());
			try (ResultSet rows = statement.executeQuery()) {
				return rows.next() ? rows.getString(1) : null;
			}
		}
	}

	private static void requireApprovalNoteCapacity(String previousNote, String evidence)
			throws PackageFormatException {
		String combined = previousNote == null ? evidence : previousNote + "\n" + evidence;
		if (combined.length() > MAX_APPROVAL_NOTE_LENGTH) {
			throw new PackageFormatException("Exam Provider approval history cannot accommodate "
					+ "another revision equivalence. " + "Coordinator review is required.");
		}
	}

	private static boolean requireAvailableHistory(Connection connection, ExchangeRecord incoming, UUID canonicalId,
			boolean hasAlias) throws SQLException, PackageFormatException {
		boolean revisionRecorded = false;
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT revision_id, portable_id, entity_type
				FROM portable_revision_history
				WHERE portable_id = ?
				   OR revision_id = ?
				""")) {
			statement.setString(1, incoming.recordId().toString());
			statement.setString(2, incoming.revisionId().toString());
			try (ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					UUID owner = requireUuid(rows.getString("portable_id"));
					UUID revision = requireUuid(rows.getString("revision_id"));

					// Only an already established origin alias may
					// explain an issued revision recorded under the
					// existing canonical provider.
					if (!hasAlias || !EntityType.EXAM_PROVIDER.name().equals(rows.getString("entity_type"))
							|| !owner.equals(canonicalId) || !revision.equals(incoming.revisionId())) {
						throw new PackageFormatException("Exam Provider identity or revision "
								+ "conflicts with allocated history: " + incoming.recordId());
					}
					revisionRecorded = true;
				}
			}
		}
		return revisionRecorded;
	}

	private static UUID requireUuid(String value) throws SQLException {
		try {
			UUID uuid = UUID.fromString(value);
			if (!uuid.toString().equals(value)) {
				throw new IllegalArgumentException("Noncanonical UUID");
			}
			return uuid;
		} catch (IllegalArgumentException | NullPointerException failure) {
			throw new SQLException("Invalid persisted Exam Provider identity", failure);
		}
	}

	private static void reserveIssuedRevision(Connection connection, ProviderReconciliation equivalence)
			throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("""
				INSERT INTO portable_revision_history (
				    revision_id,
				    portable_id,
				    entity_type,
				    first_observed_at
				)
				VALUES (?, ?, 'EXAM_PROVIDER', ?)
				ON CONFLICT (revision_id) DO NOTHING
				""")) {
			statement.setString(1, equivalence.issuedRevisionId().toString());
			statement.setString(2, equivalence.canonicalPortableId().toString());
			statement.setString(3, Instant.now().toString());
			statement.executeUpdate();
		}

		// An existing revision association must never be overwritten.
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT portable_id, entity_type
				FROM portable_revision_history
				WHERE revision_id = ?
				""")) {
			statement.setString(1, equivalence.issuedRevisionId().toString());
			try (ResultSet rows = statement.executeQuery()) {
				if (!rows.next() || !equivalence.canonicalPortableId().toString().equals(rows.getString("portable_id"))
						|| !"EXAM_PROVIDER".equals(rows.getString("entity_type"))) {
					throw new SQLException("Issued provider revision belongs " + "to another portable entity");
				}
			}
		}
	}

	record Match(UUID canonicalId, ProviderReconciliation equivalence, boolean requiresApproval) {
	}

	private record ExistingProvider(String name, UUID portableId, UUID revisionId) {
	}
}
