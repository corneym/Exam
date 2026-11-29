package au.edu.eq.questionbank.service.workpackage;

import org.junit.platform.suite.api.ExcludeTags;
import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;

/**
 * Runs contribution, reconciliation and return-ledger tests.
 */
@Suite
@SelectClasses({ ContributionDeltaPlannerTest.class, ContributionSnapshotReaderTest.class,
		SqliteContributionReturnLedgerTest.class })
@ExcludeTags("ui")
public class NonUIWorkPackageContributionsTests {
}
