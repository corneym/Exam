package au.edu.eq.questionbank;

import org.junit.platform.suite.api.IncludeClassNamePatterns;
import org.junit.platform.suite.api.IncludeTags;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/**
 * Runs Dashboard publication, refresh and snapshot reuse UI regressions.
 */
@Suite
@SelectPackages("au.edu.eq.questionbank.ui")
@IncludeTags("workflow-ui")
@IncludeClassNamePatterns(".*(CorpusDashboardWorkflowTest|CorpusDashboardRefreshProgressWorkflowTest|EmptySubjectSnapshotDashboardWorkflowTest|CorpusDashboardSnapshotReuseTest)")
public class WorkflowApplicationTests {
}
