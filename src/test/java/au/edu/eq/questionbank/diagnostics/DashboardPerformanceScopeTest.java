package au.edu.eq.questionbank.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DashboardPerformanceScopeTest {

	@TempDir
	Path directory;

	@Test
	void nestedBindingsRestoreCorrelationAndDoNotLeakAcrossThreadsOrFailures() throws Exception {
		Path csv = directory.resolve("operations.csv");
		try (var recorder = new PerformanceRecorder(true, csv)) {
			try (var outer = DashboardPerformanceScope.open(recorder, 11)) {
				CompletableFuture.runAsync(() -> {
					try (var otherThread = DashboardPerformanceScope.start("other.thread")) {
						assertEquals(0, otherThread.id());
					}
				}).get();
				try {
					try (var inner = DashboardPerformanceScope.open(recorder, 22);
							var operation = DashboardPerformanceScope.start("inner")) {
						throw new IllegalStateException("Injected workflow failure");
					}
				} catch (IllegalStateException expected) {
					assertEquals("Injected workflow failure", expected.getMessage());
				}
				try (var operation = DashboardPerformanceScope.start("outer")) {
					operation.resultCount(1);
				}
			}
			try (var outside = DashboardPerformanceScope.start("outside")) {
				assertEquals(0, outside.id());
			}
		}
		var rows = Files.readAllLines(csv).stream().skip(1).map(line -> line.split(",")).toList();
		assertEquals(List.of("22", "11"), rows.stream().map(row -> row[2]).toList());
		assertEquals(List.of("inner", "outer"), rows.stream().map(row -> row[3]).toList());
	}

	@Test
	void disabledScopeCreatesNoOutput() {
		Path csv = directory.resolve("absent.csv");
		try (var recorder = new PerformanceRecorder(false, csv);
				var scope = DashboardPerformanceScope.open(recorder, 11);
				var operation = DashboardPerformanceScope.start("disabled")) {
			assertEquals(0, operation.id());
		}
		assertFalse(Files.exists(csv));
	}
}
