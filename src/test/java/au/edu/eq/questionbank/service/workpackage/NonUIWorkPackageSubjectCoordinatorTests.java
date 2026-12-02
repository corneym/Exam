package au.edu.eq.questionbank.service.workpackage;

import org.junit.platform.suite.api.ExcludeTags;
import org.junit.platform.suite.api.IncludeClassNamePatterns;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/** Runs Subject import coordination, approval and backup regressions. */
@Suite
@SelectPackages("au.edu.eq.questionbank.service.workpackage")
@ExcludeTags("ui")
@IncludeClassNamePatterns(".*(SubjectImportCoordinatorIntegrationTest|SubjectImportApprovalPlanTest|SubjectImportBackupGateTest)")
public class NonUIWorkPackageSubjectCoordinatorTests {
}
