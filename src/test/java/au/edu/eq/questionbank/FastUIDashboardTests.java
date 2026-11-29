package au.edu.eq.questionbank;

import org.junit.platform.suite.api.IncludeClassNamePatterns;
import org.junit.platform.suite.api.IncludeTags;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/**
 * Runs Dashboard and curriculum selector UI tests.
 */
@Suite
@SelectPackages("au.edu.eq.questionbank.ui")
@IncludeTags("ui")
@IncludeClassNamePatterns(".*(CorpusDashboardPaneTest|CurriculumSelectorPaneTest)")
public class FastUIDashboardTests {
}
