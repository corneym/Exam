package au.edu.eq.questionbank;

import org.junit.jupiter.api.Test;

import au.edu.eq.questionbank.service.workpackage.NonUIWorkPackageArchivesTests;
import au.edu.eq.questionbank.service.workpackage.NonUIWorkPackageApplicationTests;
import au.edu.eq.questionbank.service.workpackage.NonUIWorkPackagePublicationTests;
import au.edu.eq.questionbank.service.workpackage.NonUIWorkPackageAssignmentsTests;
import au.edu.eq.questionbank.service.workpackage.NonUIWorkPackageContributionsTests;
import au.edu.eq.questionbank.service.workpackage.NonUIWorkPackageSubjectImportTests;
import au.edu.eq.questionbank.service.workpackage.NonUIWorkPackageSubjectCoordinatorTests;
import au.edu.eq.questionbank.service.workpackage.NonUIWorkPackageSubjectPublicationTests;

class NonUiSuitePartitionCoverageTest {

	static final Class<?>[] PARTITIONS = { NonUIRepositoryAssessmentTests.class, NonUIRepositoryCurriculumTests.class,
			NonUIRepositoryIdentityTests.class, NonUIRepositorySqliteTests.class, NonUIWorkPackageArchivesTests.class,
			NonUIWorkPackageApplicationTests.class, NonUIWorkPackagePublicationTests.class,
			NonUIWorkPackageAssignmentsTests.class, NonUIWorkPackageContributionsTests.class,
			NonUIWorkPackageSubjectImportTests.class, NonUIWorkPackageSubjectCoordinatorTests.class,
			NonUIWorkPackageSubjectPublicationTests.class, NonUIServiceTests.class, NonUIServiceRecoveryTests.class,
			NonUICoreTests.class, NonUIImportOutputTests.class };

	@Test
	void everyNonUiTestIsAssignedExactlyOnce() {
		SuitePartitionCoverage.assertComplete(NonUITests.class, PARTITIONS);
	}
}
