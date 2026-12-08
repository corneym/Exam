package au.edu.eq.questionbank;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

class CiWorkflowConfigurationTest {

	private static void assertMatrix(String job, String name, int size) {
		assertTrue(job.contains("name: " + name));
		String strategy = section(job, "strategy", 4);
		assertTrue(strategy.contains("fail-fast: false"));
		assertTrue(strategy.contains("max-parallel: 8"));
		assertEquals(size, Pattern.compile("(?m)^\\s+suite: ").matcher(strategy).results().count());
	}

	private static List<String> lines(String text) {
		return text.lines().map(String::strip).filter(line -> !line.isEmpty() && !line.startsWith("#")).toList();
	}

	private static String section(String text, String key, int indent) {

		// These guards inspect the repository's block-style workflow configuration.
		// Stop at a sibling/ancestor key, so another job cannot satisfy an assertion.
		String prefix = " ".repeat(indent);
		var matcher = Pattern.compile("(?m)^" + prefix + Pattern.quote(key) + ":\\s*\\R").matcher(text);
		assertTrue(matcher.find(), "Missing workflow section: " + key);
		String remainder = text.substring(matcher.end());
		var end = Pattern.compile("(?m)^ {0," + indent + "}[^\\s#][^\\r\\n]*:").matcher(remainder);
		return end.find() ? remainder.substring(0, end.start()) : remainder;
	}

	private static String workflow(String name) throws Exception {
		return Files.readString(Path.of(".github", "workflows", name));
	}

	@Test
	void boundedMatricesRetainNamesCommandsAndFailureSemantics() throws Exception {
		String ci = workflow("ci.yml");
		String nonUi = section(ci, "non-ui-batches", 2);
		String ui = section(ci, "ui-tests", 2);
		assertMatrix(nonUi, "Non-UI - ${{ matrix.name }}", 16);
		assertMatrix(ui, "UI - ${{ matrix.name }}", 15);
		assertTrue(nonUi.contains("bash ./mvnw --batch-mode \"-Dtest.suite=**/${{ matrix.suite }}\" clean verify"));
		assertTrue(ui.contains(
				"xvfb-run --auto-servernum bash ./mvnw --batch-mode \"-Dtest.suite=**/${{ matrix.suite }}\" test"));
		for (String job : List.of(nonUi, ui)) {
			assertTrue(job.contains("runs-on: ubuntu-latest"));
			assertTrue(job.contains("ref: ${{ inputs.source_ref || github.sha }}"));
			assertFalse(Pattern.compile("(?m)^    if:").matcher(job).find(),
					"Required matrices must not be conditionally skipped");
		}
		String aggregate = section(ci, "non-ui-tests", 2);
		assertTrue(aggregate.contains("name: Non-UI tests"));
		assertTrue(aggregate.contains("needs: non-ui-batches"));
		assertTrue(aggregate.contains("if: ${{ always() }}"));
		assertTrue(aggregate.contains("BATCH_RESULT: ${{ needs.non-ui-batches.result }}"));
		assertTrue(aggregate.contains("if [ \"$BATCH_RESULT\" != \"success\" ]; then"));
		assertTrue(aggregate.contains("exit 1"));
		assertFalse(ci.contains("continue-on-error:"));
	}

	@Test
	void cachesSeparateLifecycleWorkloadsAndTrackBuildInputs() throws Exception {
		String ci = workflow("ci.yml");
		for (String name : List.of("non-ui-batches", "ui-tests")) {
			String job = section(ci, name, 2);
			String steps = section(job, "steps", 4);
			List<String> stepLines = steps.lines().map(String::stripTrailing)
					.filter(line -> !line.isBlank() && !line.stripLeading().startsWith("#")).toList();
			List<String> normalised = stepLines.stream().map(String::strip).toList();
			String header = "- name: Cache Maven workload";
			int start = normalised.indexOf(header);
			assertTrue(start >= 0, "Missing Maven cache step in " + name + ". Available steps: "
					+ normalised.stream().filter(line -> line.startsWith("- ")).toList());
			assertEquals(start, normalised.lastIndexOf(header), "Duplicate Maven cache step in " + name);

			// Locate the complete step before validating its configuration
			// and YAML indentation.
			int end = start + 1;
			while (end < normalised.size() && !normalised.get(end).startsWith("- ")) {
				end++;
			}
			assertEquals(List.of("      - name: Cache Maven workload", "        uses: actions/cache@v5",
					"        with:", "          path: |", "            ~/.m2/repository",
					"            ~/.m2/wrapper/dists",
					"          key: ${{ runner.os }}-${{ runner.arch }}-maven-${{ github.job }}-${{ hashFiles('pom.xml', '.mvn/**', '.github/workflows/ci.yml') }}",
					"          restore-keys: |",
					"            ${{ runner.os }}-${{ runner.arch }}-maven-${{ github.job }}-"),
					stepLines.subList(start, end), "Unexpected Maven cache configuration in " + name);
			assertFalse(job.contains("cache: maven"), "Do not race setup-java's shared cache with the workload cache");
			assertTrue(job.indexOf("uses: actions/checkout@") < job.indexOf("uses: actions/cache@"));
		}
	}

	@Test
	void codeqlAndExplicitWindowsReleaseBranchValidationRemainAvailable() throws Exception {
		String codeql = workflow("codeql.yml");
		String events = section(codeql, "on", 0);
		for (String event : List.of("push", "pull_request")) {
			assertEquals(List.of("branches:", "- main"), lines(section(events, event, 2)));
		}
		assertTrue(events.contains("  workflow_dispatch:"));
		assertTrue(events.contains("  schedule:"));
		assertTrue(codeql.contains("name: CodeQL Java Analysis"));
		assertTrue(codeql.contains("queries: security-and-quality"));
		String windows = section(workflow("windows-ui-diagnostic.yml"), "on", 0);
		assertEquals(List.of("branches:", "- 'release/**'"), lines(section(windows, "push", 2)));
		assertTrue(windows.contains("  workflow_dispatch:"));
	}

	@Test
	void developmentPushesDoNotDuplicatePullRequestGates() throws Exception {
		String events = section(workflow("ci.yml"), "on", 0);
		assertEquals(List.of("branches:", "- main"), lines(section(events, "push", 2)));
		assertEquals(List.of("branches:", "- main", "- 'revision/**'"), lines(section(events, "pull_request", 2)));
		assertTrue(events.contains("  workflow_dispatch:"));
		assertTrue(section(events, "workflow_call", 2).contains("source_ref:"));
	}

	@Test
	void manualAndPinnedReleaseRunsCannotCancelRequiredCi() throws Exception {
		assertEquals(List.of(
				"group: ci-${{ github.workflow }}-${{ github.event_name }}-${{ github.ref }}-${{ inputs.source_ref && github.run_id || '' }}",
				"cancel-in-progress: ${{ !inputs.source_ref }}"), lines(section(workflow("ci.yml"), "concurrency", 0)));
		assertTrue(section(workflow("release.yml"), "concurrency", 0).contains("cancel-in-progress: false"));
	}

	@Test
	void releaseKeepsPinnedLinuxWindowsAndPublicationGates() throws Exception {
		String release = workflow("release.yml");
		String quality = section(release, "quality", 2);
		assertTrue(quality.contains("uses: ./.github/workflows/ci.yml"));
		assertTrue(quality.contains("source_ref: ${{ needs.validate.outputs.source_sha }}"));
		String windows = section(release, "windows-ui", 2);
		assertMatrix(windows, "Windows UI - ${{ matrix.name }}", 15);
		assertTrue(windows.contains("runs-on: windows-2025"));
		assertTrue(windows.contains("ref: ${{ needs.validate.outputs.source_sha }}"));
		assertTrue(windows.contains("-Pheadless-ui-tests \"-Dtest.suite=**/$env:SUITE\" test"));
		assertTrue(section(release, "build-msi", 2).contains("needs: [validate, quality, windows-ui, static-checks]"));
		assertTrue(section(release, "publish", 2).contains("environment: release-publication"));
	}

	@Test
	void uiCheckNamesRemainStableAcrossCiAndRelease() throws Exception {
		List<String> expected = List.of("fast-search", "fast-dashboard", "fast-remaining", "fast-authoring",
				"fast-preview", "capture-answers", "capture-questions", "state-context", "state-selection",
				"application-dashboard", "application-layout", "application-curriculum", "application-assignment",
				"application-export", "application-lifecycle");
		for (String job : List.of(section(workflow("ci.yml"), "ui-tests", 2),
				section(workflow("release.yml"), "windows-ui", 2))) {
			assertEquals(expected, Pattern.compile("(?m)^          - name: (.+)$").matcher(job).results()
					.map(match -> match.group(1).strip()).toList());
		}
	}
}
