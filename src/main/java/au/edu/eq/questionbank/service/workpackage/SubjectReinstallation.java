package au.edu.eq.questionbank.service.workpackage;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.repository.sqlite.SqliteSubjectImportLedger;
import au.edu.eq.questionbank.repository.sqlite.SqliteSubjectImportLedger.OriginatingSnapshotEvidence;
import au.edu.eq.questionbank.repository.sqlite.SqliteSubjectImportLedger.PackageOutcome;
import au.edu.eq.questionbank.repository.sqlite.SqliteImportedSubjectAuthorityRepository.ImportedAuthority;
import au.edu.eq.questionbank.service.workpackage.SubjectImportSnapshotFingerprint.Fingerprint;
import au.edu.eq.questionbank.service.workpackage.SubjectImportSnapshotFingerprint.SnapshotEvidence;

/**
 * Validates one unused imported-copy deletion against a newly exported
 * snapshot.
 */
final class SubjectReinstallation {

	private SubjectReinstallation() {
	}

	static OriginatingSnapshotEvidence acceptedEvidence(Connection connection, SqliteDatabase database,
			ImportedAuthority authority, String subjectName, Path originalArchive) throws SQLException, IOException {
		var ledger = new SqliteSubjectImportLedger(database);
		var accepted = ledger.find(connection, authority.latestPackageId())
				.orElseThrow(() -> new SQLException("Missing accepted Subject package history"));
		if (accepted.outcome() != PackageOutcome.APPLIED
				|| !accepted.originInstallationId().equals(authority.originInstallationId())
				|| !accepted.subjectPortableId().equals(authority.originSubjectPortableId())
				|| !accepted.archiveSha256().equals(authority.archiveSha256())) {
			throw new SQLException("Imported authority and accepted package history disagree.");
		}
		var known = ledger.findOriginatingSnapshotEvidence(connection, authority.latestPackageId());
		if (known.isPresent()) {
			return known.orElseThrow();
		}
		if (originalArchive == null) {
			throw new PackageFormatException(
					"Deletion is blocked: this legacy imported Subject has no recorded snapshot creation time. Select the exact last accepted .examwork archive to preserve safe reinstallation. A new export cannot substitute for that archive.");
		}

		// Revalidate a private copy against the immutable accepted archive checksum.
		// Do not substitute destination import time or rewrite old package history.
		var recovered = new SubjectImportSnapshotFingerprint().inspectEvidence(originalArchive);
		var fingerprint = recovered.fingerprint();
		if (!fingerprint.packageId().equals(accepted.packageId())
				|| !fingerprint.archiveSha256().equals(accepted.archiveSha256())
				|| !fingerprint.originInstallationId().equals(accepted.originInstallationId())
				|| !fingerprint.subjectId().equals(accepted.subjectPortableId())
				|| !fingerprint.subjectName().equals(subjectName)) {
			throw new PackageFormatException(
					"The selected archive is not the exact last accepted Subject snapshot. Nothing was deleted.");
		}
		return new OriginatingSnapshotEvidence(recovered.createdAt(), fingerprint.contentSha256());
	}

	static UUID eligible(Connection connection, SqliteDatabase database, SnapshotEvidence incoming)
			throws SQLException, PackageFormatException {
		Fingerprint fingerprint = incoming.fingerprint();
		try (var statement = connection.prepareStatement(
				"""
						SELECT d.*, evidence.created_at AS accepted_created_at, evidence.content_sha256 AS accepted_content_sha256
						FROM subject_deletions d LEFT JOIN subject_deletion_snapshot_evidence evidence USING (operation_id)
						WHERE NOT EXISTS (SELECT 1 FROM subject_reinstallations r WHERE r.operation_id = d.operation_id)
						AND (d.subject_name = ? COLLATE NOCASE OR (d.origin_installation_id = ? AND d.origin_subject_id = ?))
						ORDER BY d.deleted_at DESC
						""")) {
			statement.setString(1, fingerprint.subjectName());
			statement.setString(2, fingerprint.originInstallationId().toString());
			statement.setString(3, fingerprint.subjectId().toString());
			try (var row = statement.executeQuery()) {
				if (!row.next()) {
					return null;
				}
				if (!"COMPLETE".equals(row.getString("state"))) {
					throw new PackageFormatException("Complete pending Subject file cleanup before reinstallation.");
				}
				if (!fingerprint.originInstallationId().toString().equals(row.getString("origin_installation_id"))
						|| !fingerprint.subjectId().toString().equals(row.getString("origin_subject_id"))
						|| !fingerprint.subjectName().equals(row.getString("subject_name"))) {
					throw new PackageFormatException(
							"Reinstallation must match the deleted imported Subject's exact name and originating authority.");
				}
				UUID operation = UUID.fromString(row.getString("operation_id"));
				UUID acceptedPackage = UUID.fromString(row.getString("latest_package_id"));
				var ledger = new SqliteSubjectImportLedger(database);
				var previous = ledger.find(connection, acceptedPackage)
						.orElseThrow(() -> new SQLException("Missing accepted snapshot history"));
				if (row.getString("accepted_created_at") == null) {
					throw new SQLException("Missing verified pre-deletion snapshot evidence");
				}
				SnapshotEvidence accepted = new SnapshotEvidence(
						new Fingerprint(previous.packageId(), previous.originInstallationId(),
								previous.subjectPortableId(), row.getString("subject_name"),
								row.getString("accepted_content_sha256"), previous.archiveSha256()),
						Instant.parse(row.getString("accepted_created_at")));
				new SubjectSnapshotFreshness().requireNewer(accepted, incoming);
				if (ledger.find(connection, fingerprint.packageId()).isPresent()) {
					throw new PackageFormatException(
							"Reinstallation requires a newly exported, previously unapplied snapshot package.");
				}
				if (row.next()) {
					throw new PackageFormatException("Conflicting Subject deletion history prevents reinstallation.");
				}
				return operation;
			}
		}
	}
}
