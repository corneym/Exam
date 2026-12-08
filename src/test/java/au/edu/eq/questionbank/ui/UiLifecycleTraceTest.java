package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UiLifecycleTraceTest {

	@TempDir
	Path directory;

	@Test
	void successfulPhasesRecordIdentityThreadAndCompletionWithoutDump() throws Exception {
		UiLifecycleTrace trace = new UiLifecycleTrace(directory, "successful-test", Duration.ofDays(1));
		try (trace) {
			trace.phase("prepare");
			trace.phase("start");
		}
		String report = Files.readString(trace.report());
		assertTrue(report.contains("test=successful-test"));
		assertTrue(report.contains("thread=" + Thread.currentThread().getName()));
		assertTrue(report.contains("end phase=prepare elapsedMs="));
		assertTrue(report.contains("completed phase=start"));
		assertFalse(report.contains("snapshot"));
	}

	@Test
	void failureSnapshotRetainsPhaseAndStacks() throws Exception {
		try (UiLifecycleTrace trace = new UiLifecycleTrace(directory, "failed-test", Duration.ofDays(1))) {
			trace.phase("startup");
			trace.snapshot("controlled failure");
			String report = Files.readString(trace.report());
			assertTrue(report.contains("snapshot reason=controlled failure phase=startup"));
			assertTrue(report.contains("UiLifecycleTraceTest.failureSnapshotRetainsPhaseAndStacks"));
		}
	}
}
