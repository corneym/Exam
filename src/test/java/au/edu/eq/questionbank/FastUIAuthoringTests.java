package au.edu.eq.questionbank;

import org.junit.platform.suite.api.IncludeTags;
import org.junit.platform.suite.api.IncludeClassNamePatterns;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/** Runs curriculum authoring and mapping UI regressions. */
@Suite
@SelectPackages("au.edu.eq.questionbank")
@IncludeTags("ui")
@IncludeClassNamePatterns(".*(CurriculumAuthoringApplicationRegressionTest|PersistedCurriculumAuthoringPaneTest|CurriculumMappingReviewDialogTest|CurriculumAuthoringPaneTest)")
public class FastUIAuthoringTests {
}
