package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testfx.framework.junit5.Start;
import org.testfx.framework.junit5.Stop;
import org.testfx.util.WaitForAsyncUtils;

import javafx.application.Platform;
import javafx.stage.Stage;

@Tag("ui")
@Tag("workflow-ui")
@ExtendWith(ApplicationFixtureExtension.class)
class ApplicationFixtureLifecycleTest implements PreparedUiFixture {

	private static final List<List<String>> EXECUTIONS = new ArrayList<>();
	private final List<String> events = new ArrayList<>();
	private UiLifecycleTrace lifecycle;

	@Override
	public void prepareFixture(UiLifecycleTrace trace) {
		assertFalse(Platform.isFxApplicationThread());
		assertTrue(events.isEmpty(), "Every selected test must receive a fresh fixture");
		for (List<String> previous : EXECUTIONS) {
			assertNotSame(previous, events, "Selected tests must not share their fixture state");
		}
		lifecycle = trace;
		events.add("prepare");
		EXECUTIONS.add(events);
	}

	@Start
	void start(Stage stage) {
		assertTrue(Platform.isFxApplicationThread());
		assertEquals(List.of("prepare"), events);
		events.add("start");
	}

	@BeforeEach
	void beforeEach() {
		assertFalse(Platform.isFxApplicationThread());
		assertEquals(List.of("prepare", "start"), events);
		events.add("beforeEach");
	}

	@Test
	void preparationRunsBeforeTestFxAndOrdinaryBeforeEach() {
		assertEquals(List.of("prepare", "start", "beforeEach"), events);
		events.add("test");
	}

	@Test
	void watchdogCapturesBlockedFxThreadWithoutUsingFxQueue() throws Exception {
		events.add("test");
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		var blocked = WaitForAsyncUtils.asyncFx(() -> {
			entered.countDown();
			assertTrue(release.await(10, TimeUnit.SECONDS));
			return null;
		});
		try (UiLifecycleTrace probe = new UiLifecycleTrace(lifecycle.report().getParent(), "blocked-fx-probe",
				Duration.ofMillis(50))) {
			assertTrue(entered.await(5, TimeUnit.SECONDS));
			probe.phase("controlled FX blockage");
			WaitForAsyncUtils.waitFor(5, TimeUnit.SECONDS,
					() -> Files.readString(probe.report()).contains("snapshot complete"));
			String report = Files.readString(probe.report());
			assertTrue(report.contains("thread=ui-lifecycle-watchdog"));
			assertTrue(report.contains("JavaFX Application Thread"));
			assertTrue(report.contains("CountDownLatch.await"));
			assertFalse(blocked.isDone(), "Snapshot must complete while FX is still blocked");
		} finally {
			release.countDown();
			blocked.get(5, TimeUnit.SECONDS);
		}
	}

	@AfterEach
	void afterEach() {
		assertFalse(Platform.isFxApplicationThread());
		events.add("afterEach");
	}

	@Stop
	void stop() {
		assertTrue(Platform.isFxApplicationThread());
		events.add("stop");
	}

	@AfterAll
	static void verifyCompleteOrderAndPerTestInstances() {

		// JUnit may select either method alone; verify every selected execution.
		assertFalse(EXECUTIONS.isEmpty());
		for (List<String> execution : EXECUTIONS) {
			assertEquals(List.of("prepare", "start", "beforeEach", "test", "afterEach", "stop"), execution);
		}
		EXECUTIONS.clear();
	}
}
