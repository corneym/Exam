package au.edu.eq.questionbank;

import org.junit.platform.suite.api.ExcludeTags;
import org.junit.platform.suite.api.ExcludeClassNamePatterns;
import org.junit.platform.suite.api.IncludeClassNamePatterns;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/**
 * Runs non-UI service tests outside the work-package subsystem.
 */
@Suite
@SelectPackages("au.edu.eq.questionbank")
@IncludeClassNamePatterns("au\\.edu\\.eq\\.questionbank\\.service\\.(?!workpackage\\.).*Test")
@ExcludeTags("ui")
@ExcludeClassNamePatterns("au\\.edu\\.eq\\.questionbank\\.service\\.(?:backup|restore|migration)\\..*Test")
public class NonUIServiceTests {
}
