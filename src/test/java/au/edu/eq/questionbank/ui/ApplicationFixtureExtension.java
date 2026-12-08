package au.edu.eq.questionbank.ui;

import org.junit.jupiter.api.extension.AfterTestExecutionCallback;
import org.junit.jupiter.api.extension.BeforeTestExecutionCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.testfx.framework.junit5.ApplicationExtension;

/** Keeps TestFX's lifecycle intact, with preparation before its timed setup. */
final class ApplicationFixtureExtension extends ApplicationExtension
		implements BeforeTestExecutionCallback, AfterTestExecutionCallback {

	private UiLifecycleTrace trace;

	@Override
	public void beforeEach(ExtensionContext context) throws Exception {
		trace = new UiLifecycleTrace(context.getRequiredTestClass().getSimpleName() + "."
				+ context.getRequiredTestMethod().getName());
		try {
			trace.phase("fixture preparation");
			((PreparedUiFixture) context.getRequiredTestInstance()).prepareFixture(trace);
			trace.phase("TestFX setup before Start");
			super.beforeEach(context);
			trace.phase("JUnit BeforeEach");
		} catch (Exception | Error failure) {
			trace.snapshot("setup failure " + failure.getClass().getSimpleName());
			throw failure;
		}
	}

	@Override
	public void beforeTestExecution(ExtensionContext context) {
		trace.phase("test body");
	}

	@Override
	public void afterTestExecution(ExtensionContext context) {
		context.getExecutionException().ifPresent(failure -> trace.snapshot("test failure " + failure.getClass().getSimpleName()));
		trace.phase("JUnit AfterEach");
	}

	@Override
	public void afterEach(ExtensionContext context) throws Exception {
		try {
			trace.phase("TestFX cleanup");
			super.afterEach(context);
			context.getExecutionException().ifPresent(failure -> trace.snapshot("lifecycle failure " + failure.getClass().getSimpleName()));
		} catch (Exception | Error failure) {
			trace.snapshot("cleanup failure " + failure.getClass().getSimpleName());
			throw failure;
		} finally {
			trace.close();
		}
	}
}
