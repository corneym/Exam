package au.edu.eq.questionbank.service.workpackage;

import static au.edu.eq.questionbank.service.workpackage.SubjectDeletionStore.execute;
import static au.edu.eq.questionbank.service.workpackage.ManagedDeletionFiles.hash;
import static au.edu.eq.questionbank.service.workpackage.ManagedDeletionFiles.requireOrdinaryPath;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipFile;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.ManagedAssetPublicationLock;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.service.workpackage.ExamDeletionService.Selection;
import au.edu.eq.questionbank.service.workpackage.SubjectDeletionService.PendingCleanup;

/**
 * Inventories only exclusive Exam files, then releases exact verified bytes
 * after commit.
 */
final class ExamDeletionAssets {

	private final ApplicationConfig config;
	private final ManagedDataLayout layout;

	ExamDeletionAssets(ApplicationConfig config) {
		this.config = config;
		layout = new ManagedDataLayout(config.dataRoot());
	}

	Path examDirectory(Selection selection) {
		return layout.examDirectory(selection.subjectName(), selection.providerName(), selection.year(),
				selection.examName());
	}

	Set<Path> inventory(Connection connection, Selection selection, Map<EntityType, List<Long>> graph)
			throws SQLException, IOException {
		Set<Path> preserved = new HashSet<>();
		Set<Path> candidates = new HashSet<>();
		Path examRoot = examDirectory(selection);
		Path allowedRoot = layout.examsDirectory(selection.subjectName());
		requireOrdinaryPath(layout, examRoot);
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"""
								SELECT 'SOURCE_DOCUMENT', id, relative_path FROM source_documents
								UNION ALL SELECT 'SYLLABUS_VERSION', id, source_pdf_path FROM syllabus_versions WHERE source_pdf_path IS NOT NULL
								""")) {
			while (rows.next()) {
				Path path = layout.resolve(rows.getString(3));
				requireOrdinaryPath(layout, path);
				if (graph.getOrDefault(EntityType.valueOf(rows.getString(1)), List.of()).contains(rows.getLong(2))) {
					if (!path.startsWith(allowedRoot) || path.equals(allowedRoot)) {
						throw new IOException("Exam source is outside its managed Exam assets: " + path);
					}
					candidates.add(path);
				} else {
					preserved.add(path);
				}
			}
		}
		if (Files.exists(examRoot, LinkOption.NOFOLLOW_LINKS)) {
			try (var paths = Files.walk(examRoot)) {
				for (Path path : paths.toList()) {
					requireOrdinaryPath(layout, path);
					if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
						candidates.add(path);
					}
				}
			}
		}
		Set<Path> otherRoots = liveExamRoots(connection, selection.examId());

		// Historical spelling/case differences can map distinct Subjects onto one
		// directory.
		try (var statement = connection.prepareStatement("SELECT subject_name FROM subjects WHERE id <> ?")) {
			statement.setLong(1, selection.subjectId());
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					otherRoots.add(layout.subjectDirectory(rows.getString(1)));
				}
			}
		}
		candidates.removeIf(path -> preserved.contains(path) || otherRoots.stream().anyMatch(path::startsWith));
		for (Path path : candidates) {
			hash(path); // Missing or indirect sources fail preflight, before creating the backup.
		}
		return Set.copyOf(candidates);
	}

	void recordInventory(Connection connection, UUID operation, Set<Path> candidates, Path backupPath)
			throws SQLException, IOException {
		try (var archive = new ZipFile(backupPath.toFile())) {
			for (Path path : candidates) {
				requireOrdinaryPath(layout, path);
				String relative = layout.relativePath(path);
				String digest = hash(path);
				var entry = archive.getEntry(relative);
				if (entry == null || entry.isDirectory()) {
					throw new IOException("Exam file is missing from the full backup: " + relative);
				}
				try (var bytes = archive.getInputStream(entry)) {
					if (!digest.equals(hash(bytes))) {
						throw new IOException("Exam file changed since backup: " + relative);
					}
				}
				execute(connection, "INSERT INTO exam_deletion_assets VALUES (?, ?, ?)", operation.toString(), relative,
						digest);
			}
		}
	}

	List<PendingCleanup> recover(ManagedAssetPublicationLock lock, ExamDeletionService.FaultInjector faults)
			throws SQLException, IOException {
		List<PendingCleanup> pending = new ArrayList<>();
		try (var references = new ManagedAssetRecoveryReferences(config, lock)) {
			Connection connection = references.connection();
			Set<Path> liveRoots = liveExamRoots(connection, null);
			List<String> operations = new ArrayList<>();
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery(
							"SELECT operation_id FROM exam_deletions WHERE state = 'CLEANUP' ORDER BY deleted_at, operation_id")) {
				while (rows.next()) {
					operations.add(rows.getString(1));
				}
			}
			for (String operation : operations) {
				try {
					Set<Path> protectedRoots = new HashSet<>(liveRoots);
					protectOtherSubjects(connection, operation, protectedRoots);
					releaseFiles(references, protectedRoots, operation, faults);
					execute(connection, "UPDATE exam_deletions SET state = 'COMPLETE' WHERE operation_id = ?",
							operation);
				} catch (IOException failure) {
					try (var query = connection.prepareStatement(
							"SELECT subject_name, exam_directory, backup_path FROM exam_deletions WHERE operation_id = ?")) {
						query.setString(1, operation);
						try (var row = query.executeQuery()) {
							if (!row.next()) {
								throw new SQLException("Missing Exam deletion journal");
							}
							pending.add(new PendingCleanup(UUID.fromString(operation),
									row.getString(1) + " — Exam " + row.getString(2), Path.of(row.getString(3)),
									failure.getMessage()));
						}
					}
				}
			}
			references.commit();
		}
		return List.copyOf(pending);
	}

	private void releaseFiles(ManagedAssetRecoveryReferences references, Set<Path> liveRoots, String operation,
			ExamDeletionService.FaultInjector faults) throws SQLException, IOException {
		Path allowedRoot = recordedAssetsRoot(references.connection(), operation);
		try (var query = references.connection().prepareStatement(
				"SELECT relative_path, content_sha256 FROM exam_deletion_assets WHERE operation_id = ? ORDER BY relative_path")) {
			query.setString(1, operation);
			try (var rows = query.executeQuery()) {
				while (rows.next()) {
					Path path = layout.resolve(rows.getString(1));
					requireOrdinaryPath(layout, path);
					if (!path.startsWith(allowedRoot) || path.equals(allowedRoot)) {
						throw new IOException(
								"Recorded cleanup file is outside its owning Subject's Exam assets: " + path);
					}
					if (references.contains(path)) {
						throw new IOException("Pending Exam cleanup file has a live reference: " + path);
					}
					if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
						if (liveRoots.stream().anyMatch(path::startsWith) || !hash(path).equals(rows.getString(2))) {
							throw new IOException(
									"Pending Exam cleanup file changed or belongs to a live Exam: " + path);
						}
						Files.delete(path);
						faults.reach(ExamDeletionService.FaultPoint.AFTER_FILE_DELETE);
					}
				}
			}
		}
		removeEmptyExamDirectories(references.connection(), liveRoots, operation);
	}

	private void removeEmptyExamDirectories(Connection connection, Set<Path> liveRoots, String operation)
			throws SQLException, IOException {
		try (var query = connection
				.prepareStatement("SELECT exam_directory FROM exam_deletions WHERE operation_id = ?")) {
			query.setString(1, operation);
			try (var row = query.executeQuery()) {
				if (!row.next()) {
					throw new SQLException("Missing Exam deletion directory");
				}
				Path root = layout.resolve(row.getString(1));
				requireOrdinaryPath(layout, root);
				requireCanonicalExamDirectory(root);
				if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)
						|| liveRoots.stream().anyMatch(live -> root.startsWith(live) || live.startsWith(root))) {
					return;
				}
				try (var paths = Files.walk(root)) {
					for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
						requireOrdinaryPath(layout, path);
						if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
							try (var children = Files.list(path)) {
								if (children.findAny().isPresent()) {
									continue;
								}
							}
							Files.delete(path);
						}
					}
				}
			}
		}
	}

	private Path recordedAssetsRoot(Connection connection, String operation) throws SQLException, IOException {
		try (var query = connection
				.prepareStatement("SELECT exam_directory, subject_name FROM exam_deletions WHERE operation_id = ?")) {
			query.setString(1, operation);
			try (var row = query.executeQuery()) {
				if (!row.next()) {
					throw new SQLException("Missing Exam deletion journal");
				}
				Path root = layout.resolve(row.getString(1));
				requireCanonicalExamDirectory(root);
				if (!root.startsWith(layout.examsDirectory(row.getString(2)))) {
					throw new IOException("Recorded Exam cleanup directory belongs to another Subject");
				}
				return layout.examsDirectory(row.getString(2));
			}
		}
	}

	private void protectOtherSubjects(Connection connection, String operation, Set<Path> roots) throws SQLException {
		try (var query = connection.prepareStatement("""
				SELECT s.subject_name FROM subjects s
				JOIN portable_entity_identities i ON i.entity_type = 'SUBJECT' AND i.local_id = s.id
				WHERE i.portable_id <> (SELECT subject_portable_id FROM exam_deletions WHERE operation_id = ?)
				""")) {
			query.setString(1, operation);
			try (var rows = query.executeQuery()) {
				while (rows.next()) {
					roots.add(layout.subjectDirectory(rows.getString(1)));
				}
			}
		}
	}

	private void requireCanonicalExamDirectory(Path root) throws IOException {
		Path relative = layout.dataRoot().relativize(root);
		try {
			if (relative.getNameCount() != 6 || !"subjects".equals(relative.getName(0).toString())
					|| !"exams".equals(relative.getName(2).toString())
					|| !root.equals(layout.examDirectory(relative.getName(1).toString(), relative.getName(3).toString(),
							Integer.parseInt(relative.getName(4).toString()), relative.getName(5).toString()))) {
				throw new IOException("Invalid recorded Exam cleanup directory: " + root);
			}
		} catch (IllegalArgumentException failure) {
			throw new IOException("Invalid recorded Exam cleanup directory: " + root, failure);
		}
	}

	private Set<Path> liveExamRoots(Connection connection, Long excludedExamId) throws SQLException {
		Set<Path> roots = new HashSet<>();
		try (var query = connection.createStatement(); var rows = query.executeQuery("""
				SELECT e.id, s.subject_name, p.provider_name, e.exam_year, e.exam_name
				FROM exams e JOIN subjects s ON s.id = e.subject_id JOIN exam_providers p ON p.id = e.provider_id
				""")) {
			while (rows.next()) {
				if (excludedExamId == null || rows.getLong(1) != excludedExamId) {
					roots.add(layout.examDirectory(rows.getString(2), rows.getString(3), rows.getInt(4),
							rows.getString(5)));
				}
			}
		}
		return roots;
	}
}
