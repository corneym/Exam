package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.diagnostics.PerformanceRecorder;

class DashboardRefreshDiagnosticsTest {

	@TempDir
	Path directory;

	@Test
	void separatesWorkerAndPublicationWaitsWithRefreshCorrelation() throws Exception {
		Path csv = directory.resolve("operations.csv");
		try (var recorder = new PerformanceRecorder(true, csv);
				var diagnostics = new DashboardRefreshDiagnostics(recorder, 42)) {
			diagnostics.workerStarted();
			diagnostics.workerCompleted();
		}
		var rows = Files.readAllLines(csv).stream().skip(1).map(line -> line.split(",")).toList();
		assertEquals(List.of("dashboard.worker.wait", "dashboard.publication.wait"),
				rows.stream().map(row -> row[3]).toList());
		assertTrue(rows.stream().allMatch(row -> row[2].equals("42")));
	}

	@Test
	void cancellationBeforeLateWorkerCompletionDoesNotLeaveAnOpenWait() throws Exception {
		Path csv = directory.resolve("cancelled.csv");
		try (var recorder = new PerformanceRecorder(true, csv)) {
			var diagnostics = new DashboardRefreshDiagnostics(recorder, 43);
			diagnostics.close();
			diagnostics.workerStarted();
			diagnostics.workerCompleted();
			diagnostics.close();
		}
		assertEquals(2, Files.readAllLines(csv).size());
	}
}
