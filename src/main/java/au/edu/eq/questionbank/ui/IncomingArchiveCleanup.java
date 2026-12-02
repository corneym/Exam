package au.edu.eq.questionbank.ui;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import au.edu.eq.questionbank.ManagedAssetPublicationLock;
import au.edu.eq.questionbank.service.workpackage.ExamWorkManifest;
import au.edu.eq.questionbank.service.workpackage.ExamWorkPackageType;

/**
 * Safely deletes external copies of successfully imported ExamWork packages.
 *
 * <p>
 * Deletion is independent of package publication and requires verified identity
 * and content evidence.
 */
final class IncomingArchiveCleanup {

	private static final String DELETE_STAGING_PREFIX = ".examwork-delete-";

	private IncomingArchiveCleanup() {
	}

	static Source capture(Path archive, Path dataRoot) {
		try {
			Path path = archive.toAbsolutePath().normalize();
			Path root = dataRoot.toRealPath();
			if (path.getFileName() == null
					|| !path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".examwork")) {
				return null;
			}
			if (!path.toRealPath().equals(path) || path.startsWith(root)) {
				return null;
			}

			// Do not offer deletion for directly addressed UNC shares.
			// Mapped drives require an explicit local-copy decision.
			if (path.toString().startsWith("\\\\")) {
				return null;
			}
			Path parent = path.getParent();
			if (parent == null) {
				return null;
			}
			if (parent.getFileName() != null && parent.getFileName().toString().startsWith(DELETE_STAGING_PREFIX)) {
				return null;
			}
			BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class,
					LinkOption.NOFOLLOW_LINKS);
			if (!attributes.isRegularFile()) {
				return null;
			}
			return new Source(path, root, attributes);
		} catch (IOException | SecurityException failure) {

			// Optional deletion must never prevent an otherwise valid import.
			return null;
		}
	}

	static Path delete(Source source, ExamWorkPackageType expectedType, UUID expectedPackageId, String expectedSha256,
			UUID localInstallationId, String applicationVersion, int schemaVersion) throws IOException {
		Objects.requireNonNull(source, "source");
		try (var lock = ManagedAssetPublicationLock.acquire(source.dataRoot())) {
			lock.requireNoPendingPublications();
			requireSameFile(source, source.path());
			requireDigest(source.path(), expectedSha256);
			ExamWorkManifest manifest = WorkPackageImportRoute.validate(source.path(), applicationVersion,
					schemaVersion, expectedType);
			if (!expectedPackageId.equals(manifest.packageId())) {
				throw new IOException("The archive package identity has changed.");
			}
			if (localInstallationId.equals(manifest.originInstallationId())) {
				throw new IOException("An archive originating from this installation must be retained.");
			}
			requireSameFile(source, source.path());
			requireDigest(source.path(), expectedSha256);
			return deleteVerifiedFile(source, expectedSha256);
		}
	}

	private static Path deleteVerifiedFile(Source source, String expectedSha256) throws IOException {
		Path directory = Files.createTempDirectory(source.path().getParent(), DELETE_STAGING_PREFIX);
		Path staged = directory.resolve(source.path().getFileName());
		try {
			if (!directory.toRealPath().equals(directory)
					|| !Files.getFileStore(source.path()).equals(Files.getFileStore(directory))) {
				throw new IOException("Unsafe deletion staging directory.");
			}
			requireSameFile(source, source.path());
			requireDigest(source.path(), expectedSha256);

			// Isolate the selected file before irreversible deletion.
			// A replacement appearing at the original path must not be deleted.
			Files.move(source.path(), staged);
			requireSameFile(source, staged);
			requireDigest(staged, expectedSha256);
			if (!Files.notExists(source.path(), LinkOption.NOFOLLOW_LINKS)) {
				throw new IOException("The original archive location became occupied.");
			}
			Files.delete(staged);
			return source.path();
		} catch (IOException | RuntimeException failure) {

			// Restore the file when possible, without overwriting a
			// replacement that appeared at the original location.
			try {
				if (Files.exists(staged, LinkOption.NOFOLLOW_LINKS)
						&& Files.notExists(source.path(), LinkOption.NOFOLLOW_LINKS)) {
					Files.move(staged, source.path());
				}
			} catch (IOException | RuntimeException restoreFailure) {
				failure.addSuppressed(restoreFailure);
			}
			throw new IOException(
					"File deletion could not be confirmed. Inspect these locations:\n" + source.path() + "\n" + staged,
					failure);
		} finally {
			try {

				// Remove only an empty staging directory. If restoration
				// failed, retain the remaining file for manual recovery.
				Files.deleteIfExists(directory);
			} catch (IOException | RuntimeException ignored) {

				// Never recursively remove unresolved staging evidence.
			}
		}
	}

	private static void requireDigest(Path path, String expectedSha256) throws IOException {
		if (expectedSha256 == null || !expectedSha256.matches("[0-9a-f]{64}") || !expectedSha256.equals(sha256(path))) {
			throw new IOException("The archive does not match the successfully imported package.");
		}
	}

	private static void requireSameFile(Source source, Path path) throws IOException {
		BasicFileAttributes expected = source.attributes();
		BasicFileAttributes actual = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
		if (!actual.isRegularFile() || !path.toRealPath().equals(path)
				|| !Objects.equals(expected.fileKey(), actual.fileKey()) || expected.size() != actual.size()
				|| !expected.creationTime().equals(actual.creationTime())
				|| !expected.lastModifiedTime().equals(actual.lastModifiedTime())) {
			throw new IOException("The selected archive has changed: " + path);
		}
	}

	private static String sha256(Path path) throws IOException {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			try (var input = new DigestInputStream(Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS), digest)) {
				input.transferTo(OutputStream.nullOutputStream());
			}
			return HexFormat.of().formatHex(digest.digest());
		} catch (NoSuchAlgorithmException failure) {
			throw new IllegalStateException("SHA-256 is unavailable.", failure);
		}
	}

	record Source(Path path, Path dataRoot, BasicFileAttributes attributes) {
	}
}
