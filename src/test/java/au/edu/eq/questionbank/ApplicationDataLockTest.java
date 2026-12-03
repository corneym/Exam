package au.edu.eq.questionbank;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class ApplicationDataLockTest {

	@TempDir
	Path directory;

	@Test
	void firstOwnerExcludesSecondOwnerAndClosingPermitsReuse() throws Exception {
		Path root = directory.resolve("data");
		try (var owner = ApplicationDataLock.tryAcquire(root)) {
			assertNotNull(owner);
			assertNull(ApplicationDataLock.tryAcquire(root));
		}
		assertTrue(Files.isRegularFile(root.resolve(".questionbank.lock")));
		try (var next = ApplicationDataLock.tryAcquire(root)) {
			assertNotNull(next);
		}
	}

	@Test
	void existingUnlockedFileIsReusedWithoutChangingItsContents() throws Exception {
		Path file = directory.resolve(".questionbank.lock");
		Files.writeString(file, "left by an earlier process");
		try (var owner = ApplicationDataLock.tryAcquire(directory)) {
			assertNotNull(owner);
		}
		assertEquals("left by an earlier process", Files.readString(file));
	}

	@Test
	void distinctDirectoriesHaveIndependentOwners() throws Exception {
		try (var first = ApplicationDataLock.tryAcquire(directory.resolve("production"));
				var second = ApplicationDataLock.tryAcquire(directory.resolve("development"))) {
			assertNotNull(first);
			assertNotNull(second);
		}
	}

	@Test
	void equivalentDirectoryPathsCannotBypassOwnership() throws Exception {
		Path child = Files.createDirectory(directory.resolve("child"));
		try (var owner = ApplicationDataLock.tryAcquire(directory)) {
			assertNotNull(owner);
			assertNull(ApplicationDataLock.tryAcquire(child.resolve("..")));
			assertNull(ApplicationDataLock.tryAcquire(directory.resolve(".")));
		}
	}

	@Test
	void symbolicDirectoryAliasCannotBypassOwnership() throws Exception {
		Path root = Files.createDirectory(directory.resolve("data"));
		Path alias = directory.resolve("alias");
		try {
			Files.createSymbolicLink(alias, root);
		} catch (IOException | UnsupportedOperationException unavailable) {
			assumeTrue(false, "Symbolic link creation unavailable: " + unavailable.getMessage());
		}
		try (var owner = ApplicationDataLock.tryAcquire(root)) {
			assertNotNull(owner);
			assertNull(ApplicationDataLock.tryAcquire(alias));
		}
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void windowsCaseAliasCannotBypassOwnership() throws Exception {
		try (var owner = ApplicationDataLock.tryAcquire(directory)) {
			assertNotNull(owner);
			assertNull(ApplicationDataLock.tryAcquire(Path.of(directory.toString().toUpperCase(Locale.ROOT))));
		}
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void readOnlyLockFileReportsAccessFailure() throws Exception {
		Path file = Files.createFile(directory.resolve(".questionbank.lock"));
		Files.setAttribute(file, "dos:readonly", true);
		try {
			assertThrows(IOException.class, () -> ApplicationDataLock.tryAcquire(directory));
		} finally {
			Files.setAttribute(file, "dos:readonly", false);
		}
	}

	@Test
	void simultaneousAttemptsHaveExactlyOneOwner() throws Exception {
		CountDownLatch ready = new CountDownLatch(4);
		CountDownLatch start = new CountDownLatch(1);
		var owners = new ArrayList<ApplicationDataLock>();
		try (var executor = Executors.newFixedThreadPool(4)) {
			var attempts = new ArrayList<Future<ApplicationDataLock>>();
			for (int i = 0; i < 4; i++) {
				attempts.add(executor.submit(() -> {
					ready.countDown();
					assertTrue(start.await(10, TimeUnit.SECONDS));
					return ApplicationDataLock.tryAcquire(directory);
				}));
			}
			try {
				assertTrue(ready.await(10, TimeUnit.SECONDS));
			} finally {
				start.countDown();
			}
			for (var attempt : attempts) {
				var owner = attempt.get(10, TimeUnit.SECONDS);
				if (owner != null) {
					owners.add(owner);
				}
			}
			assertEquals(1, owners.size());
		} finally {
			for (var owner : owners) {
				owner.close();
			}
		}
	}

	@Test
	void fileAccessFailureIsNotReportedAsContention() throws Exception {
		Files.createDirectory(directory.resolve(".questionbank.lock"));
		assertThrows(IOException.class, () -> ApplicationDataLock.tryAcquire(directory));
	}

	@Test
	void invalidDataDirectoryIsNotReportedAsContention() throws Exception {
		Path file = Files.writeString(directory.resolve("file"), "preserve me");
		assertThrows(IOException.class, () -> ApplicationDataLock.tryAcquire(file));
		assertEquals("preserve me", Files.readString(file));
	}
}
