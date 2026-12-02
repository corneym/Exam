package au.edu.eq.questionbank;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SuiteConfigurationTest {

	@Test
	void allTestsBelongToExactlyOneVerificationGate() {
		SuitePartitionCoverage.assertComplete(AllTests.class, NonUITests.class, UITests.class);
	}

	@Test
	void ciAndWindowsReleaseUseTheGuardedPartitions() throws Exception {
		List<String> ui = names(UiSuitePartitionCoverageTest.PARTITIONS);
		List<String> nonUi = names(NonUiSuitePartitionCoverageTest.PARTITIONS);
		List<String> ci = workflowSuites("ci.yml");
		assertEquals(Stream.concat(ui.stream(), nonUi.stream()).sorted().toList(), ci);
		assertEquals(ui, workflowSuites("release.yml"));
		assertEquals(ui, workflowSuites("windows-ui-diagnostic.yml"));
	}

	@Test
	void mavenProfilesUseTheGuardedVerificationGates() throws Exception {
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
		var document = factory.newDocumentBuilder().parse(Path.of("pom.xml").toFile());
		var xpath = XPathFactory.newInstance().newXPath();
		assertEquals("**/NonUITests.java", xpath.evaluate("/project/properties/test.suite", document).trim());
		assertEquals("**/UITests.java",
				xpath.evaluate("/project/profiles/profile[id='ui-tests']/properties/test.suite", document).trim());
		String headless = xpath.evaluate("/project/profiles/profile[id='headless-ui-tests']/properties/test.suite",
				document);
		assertEquals(names(UiSuitePartitionCoverageTest.PARTITIONS), Arrays.stream(headless.trim().split(","))
				.map(String::trim).map(value -> value.replace("**/", "")).sorted().toList());
	}

	@Test
	void discoveryIncludesParameterisedContainersAndDisabledMethodsWithoutExecution() {
		Set<String> discovered = SuitePartitionCoverage.discover(DiscoveryProbe.class);
		assertEquals(Set.of("method:" + DiscoveryProbe.class.getName() + "#disabled()",
				"method:" + DiscoveryProbe.class.getName() + "#parameterised(int)"), discovered);
		assertTrue(SuitePartitionCoverage.discover(DisabledProbe.class)
				.contains("method:" + DisabledProbe.class.getName() + "#disabledByClass()"));
	}

	private static List<String> names(Class<?>[] suites) {
		return Arrays.stream(suites).map(suite -> suite.getSimpleName() + ".java").sorted().toList();
	}

	private static List<String> workflowSuites(String filename) throws Exception {
		String workflow = Files.readString(Path.of(".github", "workflows", filename));
		List<String> suites = Pattern.compile("(?m)^\\s+suite: ([^\\s#]+)").matcher(workflow).results()
				.map(match -> match.group(1)).sorted().toList();
		assertEquals(suites.size(), new TreeSet<>(suites).size(), "Duplicate workflow matrix suite");
		return suites;
	}

	// These fixtures deliberately fail if the guard ever executes instead of
	// discovers.
	static class DiscoveryProbe {

		@Disabled("Discovery fixture: must remain visible in the inventory")
		@Test
		void disabled() {
			throw new AssertionError("Discovery executed a disabled fixture");
		}

		@ParameterizedTest
		@ValueSource(ints = { 1, 2 })
		void parameterised(int value) {
			throw new AssertionError("Discovery executed parameter " + value);
		}
	}

	@Disabled("Discovery fixture: class-level disabling must not hide methods")
	static class DisabledProbe {

		@Test
		void disabledByClass() {
			throw new AssertionError("Discovery executed a disabled class");
		}
	}
}
