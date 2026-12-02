package au.edu.eq.questionbank;

import org.junit.platform.suite.api.ExcludeTags;
import org.junit.platform.suite.api.ExcludeClassNamePatterns;
import org.junit.platform.suite.api.IncludeClassNamePatterns;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/**
 * Runs SQLite infrastructure and schema tests outside the identity partition.
 */
@Suite
@SelectPackages("au.edu.eq.questionbank.repository.sqlite")
@IncludeClassNamePatterns(".*Test")
@ExcludeClassNamePatterns(".*Sqlite(Portable.*|ContributorIdentityBinder|SubjectImportLedger|SubjectSnapshotFreshnessSchema|Assignment.*|ExamWorkAssignmentLedgerSchema|ContributorAssignmentSessionSchema)Test")
@ExcludeTags("ui")
public class NonUIRepositorySqliteTests {
}
