package au.edu.eq.questionbank.service.workpackage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.repository.sqlite.SqliteSubjectImportLedger;
import au.edu.eq.questionbank.service.workpackage.SubjectImportSnapshotFingerprint.Fingerprint;
import au.edu.eq.questionbank.service.workpackage.SubjectImportSnapshotFingerprint.SnapshotEvidence;

/**
 * Validates one unused imported-copy deletion against a newly exported
 * snapshot.
 */
final class SubjectReinstallation {

	private SubjectReinstallation() {
	}

	static UUID eligible(Connection connection, SqliteDatabase database, SnapshotEvidence incoming)
			throws SQLException, PackageFormatException {
		Fingerprint fingerprint = incoming.fingerprint();
		try (var statement = connection.prepareStatement("""
				SELECT d.* FROM subject_deletions d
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
				var evidence = ledger.findOriginatingSnapshotEvidence(connection, acceptedPackage)
						.orElseThrow(() -> new SQLException(
								"Missing originating freshness evidence; reinstallation is unavailable."));
				SnapshotEvidence accepted = new SnapshotEvidence(new Fingerprint(previous.packageId(),
						previous.originInstallationId(), previous.subjectPortableId(), row.getString("subject_name"),
						evidence.contentSha256(), previous.archiveSha256()), evidence.createdAt());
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
