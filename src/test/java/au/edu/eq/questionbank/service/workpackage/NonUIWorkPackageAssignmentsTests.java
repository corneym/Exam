package au.edu.eq.questionbank.service.workpackage;

import org.junit.platform.suite.api.ExcludeTags;
import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;

/**
 * Runs assignment lifecycle and contributor installation tests.
 */
@Suite
@SelectClasses({ ContributorAssignmentCorpusDisposalServiceTest.class, ContributorBaselineIdentityResolverTest.class,
		ContributorCorpusScopeResolverTest.class, ExamAssignmentPreflightTest.class, LegacyAssignmentCaptureTest.class,
		SqliteAssignmentMutationGuardTest.class, SqliteContributorAssignmentInstallationRecordTest.class,
		SqliteContributorAssignmentSessionRepositoryTest.class, WorkAssignmentInstallationCoordinatorTest.class,
		WorkAssignmentManagedAssetGateTest.class, SuccessivePhysicsAssignmentTest.class })
@ExcludeTags("ui")
public class NonUIWorkPackageAssignmentsTests {
}
