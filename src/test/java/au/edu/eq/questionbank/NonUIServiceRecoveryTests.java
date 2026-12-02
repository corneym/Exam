package au.edu.eq.questionbank;

import org.junit.platform.suite.api.ExcludeTags;
import org.junit.platform.suite.api.IncludeClassNamePatterns;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/**
 * Runs backup, restore and managed-layout migration service tests.
 */
@Suite
@SelectPackages("au.edu.eq.questionbank")
@ExcludeTags("ui")
@IncludeClassNamePatterns("au\\.edu\\.eq\\.questionbank\\.service\\.(?:backup|restore|migration)\\..*Test")
public class NonUIServiceRecoveryTests {
}
