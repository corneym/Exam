package au.edu.eq.questionbank.service.workpackage;

import org.junit.platform.suite.api.ExcludeTags;
import org.junit.platform.suite.api.IncludeClassNamePatterns;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/** Runs contributor publication, disposal, recovery and reissue regressions. */
@Suite
@SelectPackages("au.edu.eq.questionbank.service.workpackage")
@ExcludeTags("ui")
@IncludeClassNamePatterns(".*(ContributionPublicationTest)")
public class NonUIWorkPackagePublicationTests {
}
