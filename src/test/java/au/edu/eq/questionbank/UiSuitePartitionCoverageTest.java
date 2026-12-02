package au.edu.eq.questionbank;

import org.junit.jupiter.api.Test;

class UiSuitePartitionCoverageTest {

	static final Class<?>[] PARTITIONS = { FastUISearchTests.class, FastUIDashboardTests.class, FastUITests.class,
			FastUIAuthoringTests.class, FastUIPreviewTests.class, WorkflowCaptureTests.class,
			WorkflowCaptureQuestionTests.class, WorkflowStateEditingTests.class,
			WorkflowStateEditingSelectionTests.class, WorkflowApplicationTests.class,
			WorkflowApplicationLayoutTests.class, WorkflowApplicationCurriculumTests.class,
			WorkflowAssignmentTests.class, WorkflowExportTests.class, WorkflowLifecycleTests.class };

	@Test
	void everyUiTestIsAssignedExactlyOnce() {
		SuitePartitionCoverage.assertComplete(UITests.class, PARTITIONS);
	}
}
