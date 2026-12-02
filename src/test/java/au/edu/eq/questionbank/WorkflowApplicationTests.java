package au.edu.eq.questionbank;

import org.junit.platform.suite.api.IncludeClassNamePatterns;
import org.junit.platform.suite.api.IncludeTags;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/**
 * Runs application Dashboard, export, Subject snapshot and contributor
 * assignment workflow tests in the application CI shard.
 */
@Suite
@SelectPackages("au.edu.eq.questionbank.ui")
@IncludeTags("workflow-ui")
@IncludeClassNamePatterns(".*(CorpusDashboardWorkflowTest|ContributorAssignmentDashboardWorkflowTest|"
		+ "CorpusDashboardRefreshProgressWorkflowTest|"
		+ "EmptySubjectSnapshotDashboardWorkflowTest|ExportWorkflowTest|LegacyContributionReviewWorkflowTest)")
public class WorkflowApplicationTests {
}
