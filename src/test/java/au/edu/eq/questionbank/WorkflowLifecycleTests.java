package au.edu.eq.questionbank;

import org.junit.platform.suite.api.IncludeTags;
import org.junit.platform.suite.api.IncludeClassNamePatterns;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/** Runs application lifecycle, focus disposal and save shortcuts. */
@Suite
@SelectPackages("au.edu.eq.questionbank")
@IncludeTags("ui")
@IncludeClassNamePatterns(".*(ApplicationLifecycleWorkflowTest|ApplicationFixtureLifecycleTest|QuestionBankApplicationFocusLifecycleTest|SaveShortcutTest)")
public class WorkflowLifecycleTests {
}
