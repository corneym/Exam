package au.edu.eq.questionbank.ui;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Independent, bounded diagnostics; never queues work on the FX thread. */
final class UiLifecycleTrace implements AutoCloseable {

	private final Path report;
	private final long started = System.nanoTime();
	private final Duration threshold;
	private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(task -> {
		Thread thread = new Thread(task, "ui-lifecycle-watchdog");
		thread.setDaemon(true);
		return thread;
	});
	private boolean closed;
	private String phase = "created";
	private long phaseStarted = started;
	private ScheduledFuture<?> pending;

	UiLifecycleTrace(String identity) throws IOException {
		this(Path.of("target", "surefire-reports", "lifecycle"), identity, Duration.ofSeconds(10));
	}

	UiLifecycleTrace(Path directory, String identity, Duration threshold) throws IOException {
		this.threshold = threshold;
		Files.createDirectories(directory);
		report = directory.resolve(identity.replaceAll("[^a-zA-Z0-9._-]", "_") + "-" + UUID.randomUUID() + ".log");
		write("test=" + identity);
	}

	@Override
	public synchronized void close() {
		if (!closed) {
			if (pending != null) {
				pending.cancel(false);
			}
			watchdog.shutdownNow();
			write("completed phase=" + phase + " elapsedMs=" + elapsed(phaseStarted));
			closed = true;
		}
	}

	synchronized void phase(String next) {
		if (closed) {
			throw new IllegalStateException("Lifecycle trace already closed");
		}
		if (pending != null) {
			pending.cancel(false);
		}
		write("end phase=" + phase + " elapsedMs=" + elapsed(phaseStarted));
		phase = next;
		phaseStarted = System.nanoTime();
		write("begin phase=" + next);
		long generation = phaseStarted;
		pending = watchdog.schedule(() -> {
			synchronized (this) {
				if (!closed && generation == phaseStarted) {
					snapshot("watchdog");
				}
			}
		}, threshold.toMillis(), TimeUnit.MILLISECONDS);
	}

	Path report() {
		return report;
	}

	void failure(String reason, Throwable failure) {
		try {
			snapshot(reason + " " + failure.getClass().getSimpleName());
		} catch (RuntimeException | Error diagnosticFailure) {

			// Diagnostic I/O must never replace the original setup/test/cleanup error.
			failure.addSuppressed(diagnosticFailure);
		}
	}

	synchronized void snapshot(String reason) {
		write("snapshot reason=" + reason + " phase=" + phase + " elapsedMs=" + elapsed(phaseStarted));

		// Raw stacks stay in the report. Printing sampled renderer frames to stdout
		// would falsely resemble renderer exceptions to the Windows output gate.
		StringBuilder dump = new StringBuilder();
		for (ThreadInfo thread : ManagementFactory.getThreadMXBean().dumpAllThreads(true, true, 64)) {
			dump.append(thread).append('\n');
			for (StackTraceElement frame : thread.getStackTrace()) {
				dump.append("    at ").append(frame).append('\n');
			}
		}
		write(dump.toString());
		write("snapshot complete");
		System.out.println("UI-LIFECYCLE " + reason + " phase=" + phase + " report=" + report);
	}

	private static long elapsed(long start) {
		return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
	}

	private void write(String message) {
		try {
			Files.writeString(report, "t=" + elapsed(started) + "ms thread=" + Thread.currentThread().getName() + " "
					+ message + System.lineSeparator(), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		} catch (IOException exception) {
			throw new UncheckedIOException("Cannot retain lifecycle evidence: " + report, exception);
		}
	}
}
