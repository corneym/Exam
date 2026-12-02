package au.edu.eq.questionbank.service.workpackage;

import org.junit.platform.suite.api.ExcludeTags;
import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;

/**
 * Runs Subject snapshot export, import, refresh, publication, authority
 * validation tests.
 */
@Suite
@SelectClasses({ PortableSemanticImportIntegrationTest.class, SubjectImportAssetStagerTest.class, SubjectImportCurriculumMappingsTest.class,
		SubjectImportGraphWriterAssignmentTest.class, SubjectImportSnapshotFingerprintTest.class, SubjectRefreshChangeClassifierTest.class,
		SubjectRefreshIdentityNormaliserTest.class, SubjectRefreshPlanTest.class, SubjectDeletionServiceTest.class })
@ExcludeTags("ui")
public class NonUIWorkPackageSubjectImportTests {
}
