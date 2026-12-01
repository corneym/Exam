package au.edu.eq.questionbank.diagnostics;

import java.util.Objects;

/**
 * Binds nested Dashboard measurements to one refresh on the current thread. The
 * scope only carries diagnostics; it does not carry application authority or
 * propagate to other threads. Closing it restores the previous binding.
 */
public final class DashboardPerformanceScope implements AutoCloseable {

	private static final ThreadLocal<DashboardPerformanceScope> CURRENT = new ThreadLocal<>();
	private final long parentId;
	private final DashboardPerformanceScope previous;
	private final PerformanceRecorder recorder;

	private DashboardPerformanceScope(PerformanceRecorder recorder, long parentId) {
		this.recorder = Objects.requireNonNull(recorder, "recorder");
		this.parentId = parentId;
		previous = CURRENT.get();
		CURRENT.set(this);
	}

	/**
	 * Opens a thread-confined diagnostic binding, to be closed in nesting order.
	 *
	 * @param recorder recorder used by the enclosing refresh
	 * @param parentId enclosing diagnostic operation ID
	 * @return scope restoring the previous binding on close
	 * @throws NullPointerException if recorder is null
	 */
	public static DashboardPerformanceScope open(PerformanceRecorder recorder, long parentId) {
		return new DashboardPerformanceScope(recorder, parentId);
	}

	/**
	 * Starts a nested measurement, or a no-op outside a Dashboard scope.
	 *
	 * @param name stable diagnostic operation name
	 * @return operation to close after the measured work
	 */
	public static PerformanceOperation start(String name) {
		DashboardPerformanceScope scope = CURRENT.get();
		return scope == null ? PerformanceOperation.disabled() : scope.recorder.start(name, scope.parentId);
	}

	/** Restores the previous binding on the same thread. */
	@Override
	public void close() {
		if (previous == null) {
			CURRENT.remove();
		} else {
			CURRENT.set(previous);
		}
	}
}
