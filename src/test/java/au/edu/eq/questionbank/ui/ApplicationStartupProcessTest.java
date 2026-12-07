package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.ApplicationDataLock;

@Tag("ui")
class ApplicationStartupProcessTest {

	@TempDir(cleanup = CleanupMode.ON_SUCCESS)
	Path directory;
	private final Map<Process, LaunchDetails> processes = new LinkedHashMap<>();

	@Test
	void corruptDatabaseIsReportedAndStartupFailureReleasesOwnership() throws Exception {
		Path root = Files.createDirectory(directory.resolve("data"));
		Files.writeString(root.resolve("questionbank.db"), "preserve corrupt database");
		String result = completedOutput(start(configuration("corrupt", root)));
		assertTrue(result.contains("DIALOG: Database Error"), result);
		assertTrue(result.contains("SQLITE_NOTADB"), result);
		assertTrue(result.contains("NOT_STARTED"), result);
		assertTrue(result.contains("FAILED_START_LOCK_RELEASED: true"), result);
		try (var owner = ApplicationDataLock.tryAcquire(root)) {
			assertNotNull(owner);
		}
		assertEquals("preserve corrupt database", Files.readString(root.resolve("questionbank.db")));
	}

	@Test
	void differentConfigurationsCanRunTogetherOnlyForDifferentDataDirectories() throws Exception {
		Path firstRoot = directory.resolve("production");
		Process production = start(configuration("production-config", firstRoot));
		awaitStarted(production);
		Process development = start(configuration("development-config", directory.resolve("development")));
		awaitStarted(development);
		Path child = Files.createDirectory(firstRoot.resolve("child"));
		Process alias = start(configuration("alias-config", child.resolve("..")));
		String rejected = completedOutput(alias);
		assertTrue(rejected.contains("NOT_STARTED"), rejected);
		assertFalse(rejected.contains("DIALOG:"), rejected);
		assertTrue(production.isAlive());
		assertTrue(development.isAlive());
		finishNormally(production, "exit");
		finishNormally(development, "exit");
	}

	@Test
	void duplicateExitsQuietlyAndNormalShutdownPermitsReopening() throws Exception {
		Path config = configuration("production", directory.resolve("data"));
		Process first = start(config);
		awaitStarted(first);
		Process duplicate = start(config);
		String rejected = completedOutput(duplicate);
		assertTrue(rejected.contains("NOT_STARTED"), rejected);
		assertFalse(rejected.contains("DIALOG:"), rejected);
		assertTrue(first.isAlive());
		finishNormally(first, "exit");
		assertTrue(Files.exists(directory.resolve("data/.questionbank.lock")));
		Process reopened = start(config);
		awaitStarted(reopened);
		finishNormally(reopened, "exit");
	}

	@Test
	void failedChildExitReportsStderrAndLaunchDetails() throws Exception {
		Process process = start(configuration("missing-main", directory.resolve("data")), "missing.StartupFixture");
		AssertionError failure = assertThrows(AssertionError.class, () -> completedOutput(process));
		assertTrue(failure.getMessage().contains("ClassNotFoundException: missing.StartupFixture"),
				failure.getMessage());
		assertTrue(failure.getMessage().contains("Command:"), failure.getMessage());
		assertTrue(failure.getMessage().contains(directory.toString()), failure.getMessage());
	}

	@Test
	void missingStartupSignalReportsChildStderr() throws Exception {
		Process process = start(configuration("missing-signal", directory.resolve("data")), "missing.StartupFixture");
		AssertionError failure = assertThrows(AssertionError.class, () -> awaitStarted(process));
		assertTrue(failure.getMessage().contains("ClassNotFoundException: missing.StartupFixture"),
				failure.getMessage());
		assertTrue(failure.getMessage().contains("Exit code: 1"), failure.getMessage());
	}

	@Test
	void forcedTerminationReleasesOwnershipForTheNextProcess() throws Exception {
		Path config = configuration("crash", directory.resolve("data"));
		Process first = start(config);
		awaitStarted(first);
		first.destroyForcibly();
		assertTrue(first.waitFor(20, TimeUnit.SECONDS));
		Process recovered = start(config);
		awaitStarted(recovered);
		finishNormally(recovered, "exit");
	}

	@Test
	void heldDirectoryPreventsEvenReadingACorruptDatabase() throws Exception {
		Path root = Files.createDirectory(directory.resolve("data"));
		Files.writeString(root.resolve("questionbank.db"), "preserve corrupt database");
		Path config = configuration("locked", root);
		try (var owner = ApplicationDataLock.tryAcquire(root)) {
			assertNotNull(owner);
			String result = completedOutput(start(config));
			assertTrue(result.contains("NOT_STARTED"), result);
			assertFalse(result.contains("DIALOG:"), result);
		}
		assertEquals("preserve corrupt database", Files.readString(root.resolve("questionbank.db")));
	}

	@Test
	void lockAccessFailureIsReportedWithoutInitialisingTheDatabase() throws Exception {
		Path root = Files.createDirectory(directory.resolve("data"));
		Files.createDirectory(root.resolve(".questionbank.lock"));
		String result = completedOutput(start(configuration("inaccessible", root)));
		assertTrue(result.contains("DIALOG: Data Directory Error"), result);
		assertFalse(result.contains("DIALOG: Database Error"), result);
		assertTrue(result.contains("NOT_STARTED"), result);
		assertFalse(Files.exists(root.resolve("questionbank.db")));
	}

	@Test
	void restartAttemptsRelaunchOnlyAfterReleasingOwnership() throws Exception {
		Process process = start(configuration("restart", directory.resolve("data")));
		awaitStarted(process);
		String result = finishNormally(process, "restart");
		assertTrue(result.contains("DIALOG: Restart Unavailable"), result);
		assertTrue(result.contains("RESTART_LOCK_RELEASED: true"), result);
	}

	@AfterEach
	void stopOwnedProcesses() throws Exception {
		for (Process process : processes.keySet()) {
			try {
				if (process.isAlive()) {
					process.destroyForcibly();
					assertTrue(process.waitFor(20, TimeUnit.SECONDS), () -> diagnostics(process));
				}
			} finally {

				// Release the shared reader even when a test fails
				// before consuming the complete process output.
				process.inputReader(StandardCharsets.UTF_8).close();
			}
		}
	}

	private void awaitStarted(Process process) throws Exception {
		try (var executor = Executors.newSingleThreadExecutor()) {
			try {

				// Reuse the process-owned reader so subsequent reads
				// retain any output already buffered by this reader.
				String line = executor.submit(() -> process.inputReader(StandardCharsets.UTF_8).readLine()).get(40,
						TimeUnit.SECONDS);
				assertEquals("STARTED", line);
			} catch (Exception | AssertionError failure) {

				// Unblock a pending stdout read before the executor is closed.
				process.destroyForcibly();
				process.waitFor(20, TimeUnit.SECONDS);
				throw new AssertionError("Child did not report STARTED.\n" + diagnostics(process), failure);
			}
		}
	}

	private String completedOutput(Process process) throws Exception {
		assertTrue(process.waitFor(40, TimeUnit.SECONDS), () -> "Application did not exit.\n" + diagnostics(process));
		StringBuilder output = new StringBuilder();

		// Continue reading through the same reader used by awaitStarted.
		// Do not mix buffered character reads with raw stream reads.
		try (var reader = process.inputReader(StandardCharsets.UTF_8)) {
			String line;
			while ((line = reader.readLine()) != null) {
				output.append(line).append('\n');
			}
		}
		String result = output.toString();
		assertEquals(0, process.exitValue(), () -> result + "\n" + diagnostics(process));
		return result;
	}

	private Path configuration(String name, Path dataRoot) throws Exception {
		Path file = directory.resolve(name + ".properties");
		ApplicationConfig.saveDataRoot(file, dataRoot);
		return file;
	}

	private String diagnostics(Process process) {
		LaunchDetails launch = processes.get(process);
		String stderr;
		try {
			stderr = Files.readString(launch.stderr(), StandardCharsets.UTF_8);
		} catch (IOException failure) {
			stderr = "Could not read stderr: " + failure;
		}
		return "Command: " + launch.command() + "\nWorking directory: " + directory + "\nExit code: "
				+ (process.isAlive() ? "running" : process.exitValue()) + "\nStderr file: " + launch.stderr()
				+ "\nStderr:\n" + stderr;
	}

	private String finishNormally(Process process, String command) throws Exception {
		process.getOutputStream().write((command + "\n").getBytes(StandardCharsets.UTF_8));
		process.getOutputStream().flush();
		String result = completedOutput(process);
		assertTrue(result.contains("STOPPED"), result);
		return result;
	}

	private Process start(Path configuration) throws Exception {
		return start(configuration, ApplicationStartupProcess.class.getName());
	}

	private Process start(Path configuration, String mainClass) throws Exception {
		var command = new ArrayList<String>();
		command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
		command.add("--enable-native-access=ALL-UNNAMED");
		command.add("-Deqb.config.file=" + configuration);
		command.add("-Deqb.performance.enabled=false");
		if (Boolean.getBoolean("testfx.headless")) {
			command.addAll(List.of("-Dglass.platform=Monocle", "-Dmonocle.platform=Headless", "-Dprism.order=sw"));
		}
		command.add("-cp");

		// Include patched test output as well as the parent's class and module paths.
		command.add(ApplicationStartupProcessClasspath.current());
		command.add(mainClass);
		ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile());
		builder.environment().put("LOCALAPPDATA", directory.resolve("local-app-data").toString());
		Path stderr = directory.resolve("process-" + processes.size() + ".log");
		builder.redirectError(stderr.toFile());
		Process process = builder.start();
		processes.put(process, new LaunchDetails(List.copyOf(command), stderr));
		return process;
	}

	private record LaunchDetails(List<String> command, Path stderr) {
	}
}
