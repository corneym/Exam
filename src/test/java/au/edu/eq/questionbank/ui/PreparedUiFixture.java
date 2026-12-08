package au.edu.eq.questionbank.ui;

/** Per-test preparation invoked before TestFX starts its timed FX callback. */
interface PreparedUiFixture {

	void prepareFixture(UiLifecycleTrace trace) throws Exception;
}
