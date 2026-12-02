package au.edu.eq.questionbank.service.workpackage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.ManagedAssetPublicationLock;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.identity.SqliteSubjectGraphReader.SubjectGraph;

/**
 * Exact-file inventory and restartable cleanup under the managed publication
 * lock.
 */
final class SubjectDeletionAssets {

	private SubjectDeletionAssets() {
	}

	static void inventory(Connection connection, ManagedDataLayout layout, SubjectGraph graph, UUID operation)
			throws SQLException, IOException {
		Set<Path> preserved = new HashSet<>();
		Set<Path> candidates = new HashSet<>();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"""
								SELECT 'SOURCE_DOCUMENT', id, relative_path FROM source_documents
								UNION ALL SELECT 'SYLLABUS_VERSION', id, source_pdf_path FROM syllabus_versions WHERE source_pdf_path IS NOT NULL
								""")) {
			while (rows.next()) {
				Path path = layout.resolve(rows.getString(3));
				requireOrdinaryPath(layout, path);
				if (graph.ids(EntityType.valueOf(rows.getString(1))).contains(rows.getLong(2))) {
					candidates.add(path);
				} else {
					preserved.add(path);
				}
			}
		}
		Path root = layout.subjectDirectory(graph.subjectName());
		requireOrdinaryPath(layout, root);
		if (Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
			try (var paths = Files.walk(root)) {
				for (Path path : paths.toList()) {
					requireOrdinaryPath(layout, path);
					if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
						candidates.add(path);
					}
				}
			}
		}
		for (Path path : candidates) {
			if (!preserved.contains(path)) {
				SubjectDeletionStore.execute(connection, "INSERT INTO subject_deletion_assets VALUES (?, ?, ?)",
						operation.toString(), layout.dataRoot().relativize(path).toString().replace('\\', '/'),
						hash(path));
			}
		}
	}

	static void recover(ApplicationConfig config, ManagedAssetPublicationLock lock,
			SubjectDeletionService.FaultInjector faults) throws SQLException, IOException {
		ManagedDataLayout layout = new ManagedDataLayout(config.dataRoot());
		try (ManagedAssetRecoveryReferences references = new ManagedAssetRecoveryReferences(config, lock)) {
			Connection connection = references.connection();
			List<String> operations = new ArrayList<>();
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery(
							"SELECT operation_id FROM subject_deletions WHERE state = 'CLEANUP' ORDER BY deleted_at, operation_id")) {
				while (rows.next()) {
					operations.add(rows.getString(1));
				}
			}
			for (String operation : operations) {
				try (var statement = connection.prepareStatement(
						"SELECT relative_path, content_sha256 FROM subject_deletion_assets WHERE operation_id = ? ORDER BY relative_path")) {
					statement.setString(1, operation);
					try (var rows = statement.executeQuery()) {
						while (rows.next()) {
							Path path = layout.resolve(rows.getString(1));
							requireOrdinaryPath(layout, path);
							if (references.contains(path)) {
								throw new IOException("Pending Subject cleanup file has a live reference: " + path);
							}
							if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
								if (!hash(path).equals(rows.getString(2))) {
									throw new IOException("Pending Subject cleanup file changed: " + path);
								}
								Files.delete(path);
								faults.reach(SubjectDeletionService.FaultPoint.AFTER_FILE_DELETE);
							}
						}
					}
				}
				SubjectDeletionStore.execute(connection,
						"UPDATE subject_deletions SET state = 'COMPLETE' WHERE operation_id = ? AND state = 'CLEANUP'",
						operation);
			}
			references.commit();
		}
	}

	private static void requireOrdinaryPath(ManagedDataLayout layout, Path path) throws IOException {
		if (!path.startsWith(layout.subjectsRoot()) || path.equals(layout.subjectsRoot())) {
			throw new IOException("Subject deletion path is outside managed Subjects: " + path);
		}
		Path current = layout.dataRoot();
		for (Path part : current.relativize(path)) {
			current = current.resolve(part);
			if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
				var attributes = Files.readAttributes(current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
				if (attributes.isSymbolicLink() || attributes.isOther()
						|| (!attributes.isDirectory() && !current.equals(path))) {
					throw new IOException("Indirect or unsafe Subject deletion path: " + current);
				}
			}
		}
	}

	private static String hash(Path path) throws IOException {
		var before = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
		if (!before.isRegularFile()) {
			throw new IOException("Missing ordinary managed file: " + path);
		}
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
				byte[] buffer = new byte[8192];
				for (int count; (count = input.read(buffer)) != -1;) {
					digest.update(buffer, 0, count);
				}
			}
			var after = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
			if (!after.isRegularFile() || before.size() != after.size()
					|| !before.lastModifiedTime().equals(after.lastModifiedTime())
					|| !Objects.equals(before.fileKey(), after.fileKey())) {
				throw new IOException("Managed file changed during Subject deletion verification: " + path);
			}
			return HexFormat.of().formatHex(digest.digest());
		} catch (NoSuchAlgorithmException failure) {
			throw new IllegalStateException(failure);
		}
	}
}
