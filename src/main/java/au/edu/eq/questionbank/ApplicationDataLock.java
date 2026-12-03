package au.edu.eq.questionbank;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

/**
 * Owns exclusive operating-system access to one application data directory. The
 * lock file is retained after shutdown; only the live file lock denotes
 * ownership, so an interrupted process cannot leave a stale ownership marker.
 */
public final class ApplicationDataLock implements AutoCloseable {

	private final FileChannel channel;
	private final FileLock lock;

	private ApplicationDataLock(FileChannel channel, FileLock lock) {
		this.channel = channel;
		this.lock = lock;
	}

	/**
	 * Tries once to acquire exclusive access, creating the directory if necessary.
	 * Directory aliases are resolved before opening the shared lock file.
	 *
	 * @param dataRoot configured application data directory
	 * @return the owned lock, or {@code null} if another owner holds it
	 * @throws IOException          if directory preparation, file access or locking
	 *                              fails
	 * @throws NullPointerException if {@code dataRoot} is {@code null}
	 */
	public static ApplicationDataLock tryAcquire(Path dataRoot) throws IOException {
		Objects.requireNonNull(dataRoot, "dataRoot");
		Files.createDirectories(dataRoot);
		Path lockFile = dataRoot.toRealPath().resolve(".questionbank.lock");
		FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
		try {
			FileLock lock;
			try {
				lock = channel.tryLock();
			} catch (OverlappingFileLockException alreadyOwnedInThisJvm) {
				lock = null;
			}
			if (lock == null) {
				channel.close();
				return null;
			}
			return new ApplicationDataLock(channel, lock);
		} catch (IOException | RuntimeException | Error failure) {
			try {
				channel.close();
			} catch (IOException cleanupFailure) {
				failure.addSuppressed(cleanupFailure);
			}
			throw failure;
		}
	}

	/**
	 * Releases ownership and closes the channel without deleting the lock file.
	 * Repeated closure is harmless.
	 *
	 * @throws IOException if releasing the lock or closing its channel fails
	 */
	@Override
	public void close() throws IOException {
		try (channel) {
			if (lock.isValid()) {
				lock.release();
			}
		}
	}
}
