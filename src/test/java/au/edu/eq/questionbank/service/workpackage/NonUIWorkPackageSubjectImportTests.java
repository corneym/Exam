package au.edu.eq.questionbank.service.workpackage;

import org.junit.platform.suite.api.ExcludeTags;
import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;

/**
 * Runs Subject snapshot export, import, refresh, publication, authority
 * validation tests.
 */
@Suite
@SelectClasses({ PortableSemanticImportIntegrationTest.class, SubjectImportApprovalPlanTest.class,
		SubjectImportAssetStagerTest.class, SubjectImportBackupGateTest.class,
		SubjectImportCoordinatorIntegrationTest.class, SubjectImportCurriculumMappingsTest.class,
		SubjectImportGraphWriterAssignmentTest.class, SubjectImportPublicationJournalTest.class,
		SubjectImportSnapshotFingerprintTest.class, SubjectRefreshChangeClassifierTest.class,
		SubjectRefreshIdentityNormaliserTest.class, SubjectRefreshPlanTest.class, SubjectSnapshotExporterTest.class,
		SubjectSnapshotFreshnessTest.class, SubjectSnapshotIntakePreviewTest.class, SubjectDeletionServiceTest.class })
@ExcludeTags("ui")
public class NonUIWorkPackageSubjectImportTests {
}
