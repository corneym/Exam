package au.edu.eq.questionbank.service.workpackage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import au.edu.eq.questionbank.repository.identity.SqlitePortableAliasRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.repository.sqlite.SqliteImportedSubjectAuthorityRepository;

/** Enforces the authoritative Subject boundary for assignment installation. */
final class WorkAssignmentInstallationAuthority {

	private final SqliteDatabase database;

	WorkAssignmentInstallationAuthority(SqliteDatabase database) {
		this.database = Objects.requireNonNull(database, "database");
	}

	void requireInstallable(ExamWorkManifest manifest) throws SQLException, PackageFormatException {
		try (Connection connection = database.openConnection()) {
			requireInstallable(connection, manifest);
		}
	}

	void requireInstallable(Connection connection, ExamWorkManifest manifest)
			throws SQLException, PackageFormatException {
		Objects.requireNonNull(connection, "connection");
		Objects.requireNonNull(manifest, "manifest");
		UUID localInstallationId = installationId(connection);
		if (localInstallationId.equals(manifest.originInstallationId())) {
			throw new PackageFormatException("Cannot install a contributor assignment into "
					+ "its originating coordinator installation. Use a separate contributor data directory.");
		}
		Optional<Long> localSubjectId = localSubjectId(connection, manifest);
		if (localSubjectId.isEmpty()) {
			return;
		}
		long subjectId = localSubjectId.orElseThrow();
		var imported = new SqliteImportedSubjectAuthorityRepository(database).find(connection, subjectId);
		if (imported.isPresent()) {
			var authority = imported.orElseThrow();
			if (authority.originInstallationId().equals(manifest.originInstallationId())
					&& authority.originSubjectPortableId().equals(manifest.subjectId())) {
				return;
			}
			throw new PackageFormatException(
					"Work Assignment authority does not match the imported Subject authority.");
		}
		if (hasMatchingAssignmentAuthority(connection, subjectId, manifest)) {
			return;
		}
		throw new PackageFormatException("Cannot install a Work Assignment against a locally authoritative Subject.");
	}

	private boolean exists(Connection connection, String sql, Object... values) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			for (int index = 0; index < values.length; index++) {
				statement.setObject(index + 1, values[index]);
			}
			try (ResultSet rows = statement.executeQuery()) {
				return rows.next();
			}
		}
	}

	private boolean hasMatchingAssignmentAuthority(Connection connection, long subjectId, ExamWorkManifest manifest)
			throws SQLException {
		String origin = manifest.originInstallationId().toString();
		String subject = manifest.subjectId().toString();
		String exam = manifest.scope().examIds().getFirst().toString();
		return exists(connection, """
				SELECT 1
				FROM contributor_assignment_sessions
				WHERE subject_local_id = ?
				  AND master_installation_id = ?
				  AND subject_portable_id = ?
				LIMIT 1
				""", subjectId, origin, subject) || exists(connection, """
				SELECT 1
				FROM contributor_return_packages
				WHERE master_installation_id = ?
				  AND subject_portable_id = ?
				LIMIT 1
				""", origin, subject) || exists(connection, """
				SELECT 1
				FROM corpus_disposal_operations operation
				JOIN corpus_disposal_entities entity
				  ON entity.operation_id = operation.operation_id
				WHERE entity.entity_type = 'EXAM'
				  AND entity.portable_id = ?
				  AND entity.authority_installation_id = ?
				  AND entity.reattachable = 1
				LIMIT 1
				""", exam, origin);
	}

	private UUID installationId(Connection connection) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("""
				SELECT installation_id
				FROM installation_identity
				WHERE singleton_id = 1
				"""); ResultSet row = statement.executeQuery()) {
			if (!row.next()) {
				throw new SQLException("Database has no installation identity");
			}
			UUID installationId = UUID.fromString(row.getString(1));
			if (row.next()) {
				throw new SQLException("Database contains multiple installation identities");
			}
			return installationId;
		}
	}

	private Optional<Long> localSubjectId(Connection connection, ExamWorkManifest manifest) throws SQLException {
		var identities = new SqlitePortableIdentityRepository(database);
		var direct = identities.findByPortableId(connection, EntityType.SUBJECT, manifest.subjectId());
		var alias = new SqlitePortableAliasRepository(database).findAlias(connection, manifest.originInstallationId(),
				EntityType.SUBJECT, manifest.subjectId());
		if (direct.isPresent() && alias.isPresent() && !direct.orElseThrow().portableId().equals(alias.orElseThrow())) {
			throw new SQLException("Work Assignment Subject resolves to conflicting local identities");
		}
		if (direct.isPresent()) {
			return Optional.of(direct.orElseThrow().localId());
		}
		if (alias.isEmpty()) {
			return Optional.empty();
		}
		return identities.findByPortableId(connection, EntityType.SUBJECT, alias.orElseThrow())
				.map(SqlitePortableIdentityRepository.Identity::localId);
	}
}
