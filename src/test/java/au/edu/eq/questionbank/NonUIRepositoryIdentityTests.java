package au.edu.eq.questionbank;

import org.junit.platform.suite.api.ExcludeTags;
import org.junit.platform.suite.api.IncludeClassNamePatterns;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/**
 * Runs portable identity repositories and their identity/assignment schema
 * guards.
 */
@Suite
@SelectPackages("au.edu.eq.questionbank.repository")
@IncludeClassNamePatterns({ "au\\.edu\\.eq\\.questionbank\\.repository\\.identity\\..*Test",
		".*Sqlite(Portable.*|ContributorIdentityBinder|SubjectImportLedger|SubjectSnapshotFreshnessSchema|Assignment.*|ExamWorkAssignmentLedgerSchema|ContributorAssignmentSessionSchema)Test" })
@ExcludeTags("ui")
public class NonUIRepositoryIdentityTests {
}
