package au.edu.eq.questionbank;

import org.junit.platform.suite.api.IncludeTags;
import org.junit.platform.suite.api.IncludeClassNamePatterns;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/** Runs contributor assignment and coordinator review UI workflows. */
@Suite
@SelectPackages("au.edu.eq.questionbank")
@IncludeTags("ui")
@IncludeClassNamePatterns(".*(ContributorAssignmentDashboardWorkflowTest|LegacyContributionReviewWorkflowTest)")
public class WorkflowAssignmentTests {
}
