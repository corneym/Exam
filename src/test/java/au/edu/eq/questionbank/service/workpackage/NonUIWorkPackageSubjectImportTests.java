package au.edu.eq.questionbank.service.workpackage;

import org.junit.platform.suite.api.ExcludeTags;
import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;

/**
 * Runs Subject graph import, refresh planning and deletion regressions.
 */
@Suite
@SelectClasses({ PortableSemanticImportIntegrationTest.class, SubjectImportAssetStagerTest.class,
		SubjectImportCurriculumMappingsTest.class, SubjectImportGraphWriterAssignmentTest.class,
		SubjectImportSnapshotFingerprintTest.class, SubjectRefreshChangeClassifierTest.class,
		SubjectRefreshIdentityNormaliserTest.class, SubjectRefreshPlanTest.class, SubjectDeletionServiceTest.class,
		ExamDeletionServiceTest.class })
@ExcludeTags("ui")
public class NonUIWorkPackageSubjectImportTests {
}
