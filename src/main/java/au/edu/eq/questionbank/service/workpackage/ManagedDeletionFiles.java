package au.edu.eq.questionbank.service.workpackage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

import au.edu.eq.questionbank.ManagedDataLayout;

/** Shared path and byte verification for exact-file managed deletion. */
final class ManagedDeletionFiles {

	private ManagedDeletionFiles() {
	}

	static void requireOrdinaryPath(ManagedDataLayout layout, Path path) throws IOException {
		if (!path.startsWith(layout.subjectsRoot()) || path.equals(layout.subjectsRoot())) {
			throw new IOException("managed deletion path is outside managed Subjects: " + path);
		}
		Path current = layout.dataRoot();
		for (Path part : current.relativize(path)) {
			current = current.resolve(part);
			if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
				var attributes = Files.readAttributes(current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
				if (attributes.isSymbolicLink() || attributes.isOther()
						|| (!attributes.isDirectory() && !current.equals(path))) {
					throw new IOException("Indirect or unsafe managed deletion path: " + current);
				}
			}
		}
	}

	static String hash(Path path) throws IOException {
		var before = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
		if (!before.isRegularFile()) {
			throw new IOException("Missing ordinary managed file: " + path);
		}
		try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
			String digest = hash(input);
			var after = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
			if (!after.isRegularFile() || before.size() != after.size()
					|| !before.lastModifiedTime().equals(after.lastModifiedTime())
					|| !Objects.equals(before.fileKey(), after.fileKey())) {
				throw new IOException("Managed file changed during managed deletion verification: " + path);
			}
			return digest;
		}
	}

	static String hash(InputStream input) throws IOException {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] buffer = new byte[8192];
			for (int count; (count = input.read(buffer)) != -1;) {
				digest.update(buffer, 0, count);
			}
			return HexFormat.of().formatHex(digest.digest());
		} catch (NoSuchAlgorithmException failure) {
			throw new IllegalStateException(failure);
		}
	}
}
