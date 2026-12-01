package au.edu.eq.questionbank.ui;

import au.edu.eq.questionbank.diagnostics.PerformanceOperation;
import au.edu.eq.questionbank.diagnostics.PerformanceRecorder;

/**
 * Diagnostic hand-off timestamps; never controls task scheduling or validity.
 */
final class DashboardRefreshDiagnostics implements AutoCloseable {

	private boolean closed;
	private PerformanceOperation publicationWait;
	private final PerformanceRecorder recorder;
	private final long refreshId;
	private final PerformanceOperation workerWait;

	DashboardRefreshDiagnostics(PerformanceRecorder recorder, long refreshId) {
		this.recorder = recorder;
		this.refreshId = refreshId;
		workerWait = recorder.start("dashboard.worker.wait", refreshId);
	}

	synchronized void workerStarted() {
		workerWait.close();
	}

	synchronized void workerCompleted() {
		if (!closed) {
			publicationWait = recorder.start("dashboard.publication.wait", refreshId);
		}
	}

	@Override
	public synchronized void close() {
		closed = true;
		workerWait.close();
		if (publicationWait != null) {
			publicationWait.close();
		}
	}
}
