package au.edu.eq.questionbank.service.workpackage;

import org.junit.platform.suite.api.ExcludeTags;
import org.junit.platform.suite.api.IncludeClassNamePatterns;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/**
 * Runs Subject snapshot export, preview and publication recovery regressions.
 */
@Suite
@SelectPackages("au.edu.eq.questionbank.service.workpackage")
@ExcludeTags("ui")
@IncludeClassNamePatterns(".*(SubjectSnapshotExporterTest|SubjectSnapshotIntakePreviewTest|SubjectImportPublicationJournalTest|SubjectSnapshotFreshnessTest)")
public class NonUIWorkPackageSubjectPublicationTests {
}
