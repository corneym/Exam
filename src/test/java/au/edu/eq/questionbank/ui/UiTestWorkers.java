package au.edu.eq.questionbank.ui;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Tracks only workers deliberately blocked by a test-owned latch. */
final class UiTestWorkers {

	private final Set<CountDownLatch> releases = ConcurrentHashMap.newKeySet();
	private final Set<Thread> workers = ConcurrentHashMap.newKeySet();

	void track(CountDownLatch release) {
		releases.add(release);
		workers.add(Thread.currentThread());
	}

	void releaseAndJoin() throws InterruptedException {
		releases.forEach(CountDownLatch::countDown);
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		for (Thread worker : workers) {
			if (worker == Thread.currentThread()) {
				throw new AssertionError("A fixture gate must run on a background worker");
			}
			long remaining = deadline - System.nanoTime();
			if (remaining > 0) {
				TimeUnit.NANOSECONDS.timedJoin(worker, remaining);
			}
			if (worker.isAlive()) {
				throw new AssertionError("Test-owned worker survived teardown: " + worker.getName());
			}
		}
		workers.clear();
		releases.clear();
	}
}
