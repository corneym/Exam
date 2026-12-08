package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

class UiTestWorkersTest {

	@Test
	void teardownReleasesGateAndWaitsForWorkerExit() throws Exception {
		UiTestWorkers workers = new UiTestWorkers();
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicBoolean finished = new AtomicBoolean();
		Thread worker = Thread.ofPlatform().daemon().start(() -> {
			workers.track(release);
			entered.countDown();
			try {
				if (release.await(5, TimeUnit.SECONDS)) {
					finished.set(true);
				}
			} catch (InterruptedException failure) {
				Thread.currentThread().interrupt();
			}
		});
		try {
			assertTrue(entered.await(5, TimeUnit.SECONDS));
			assertFalse(finished.get());
			workers.releaseAndJoin();
			assertFalse(worker.isAlive());
			assertTrue(finished.get());
			workers.releaseAndJoin();
		} finally {
			release.countDown();
			worker.join(TimeUnit.SECONDS.toMillis(5));
		}
	}
}
