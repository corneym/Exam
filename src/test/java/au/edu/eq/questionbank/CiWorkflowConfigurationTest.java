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

	private static void assertWorkloadCache(String job, String workload, String hash) {
		String prefix = "${{ runner.os }}-${{ runner.arch }}-maven-" + workload + "-";
		assertEquals(
				List.of("      - name: Cache Maven workload", "        uses: actions/cache@v5", "        with:",
						"          path: |", "            ~/.m2/repository", "            ~/.m2/wrapper/dists",
						"          key: " + prefix + hash, "          restore-keys: |", "            " + prefix),
				step(job, "Cache Maven workload"));
		assertFalse(job.contains("cache: maven"));
		assertTrue(job.indexOf("uses: actions/checkout@") < job.indexOf("uses: actions/setup-java@"));
		assertTrue(job.indexOf("uses: actions/setup-java@") < job.indexOf("uses: actions/cache@"));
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

	private static List<String> step(String job, String name) {
		List<String> stepLines = section(job, "steps", 4).lines().map(String::stripTrailing)
				.filter(line -> !line.isBlank() && !line.stripLeading().startsWith("#")).toList();
		String header = "      - name: " + name;
		int start = stepLines.indexOf(header);
		assertTrue(start >= 0, "Missing workflow step: " + name);
		assertEquals(start, stepLines.lastIndexOf(header), "Duplicate workflow step: " + name);

		// Stop at the next step while retaining the indentation of nested values.
		int end = start + 1;
		while (end < stepLines.size() && !stepLines.get(end).startsWith("      - ")) {
			end++;
		}
		return stepLines.subList(start, end);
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
		String offline = "${{ steps.maven-cache.outputs.cache-hit == 'true' && '--offline' || '' }}";
		assertEquals(
				List.of("      - name: Run non-UI test batch",
						"        run: bash ./mvnw --batch-mode " + offline
								+ " \"-Dtest.suite=**/${{ matrix.suite }}\" clean verify"),
				step(nonUi, "Run non-UI test batch"));
		assertEquals(
				List.of("      - name: Run UI tests", "        run: xvfb-run --auto-servernum bash ./mvnw --batch-mode "
						+ offline + " \"-Dtest.suite=**/${{ matrix.suite }}\" test"),
				step(ui, "Run UI tests"));
		for (String workload : List.of("non-ui-batches", "ui-tests")) {
			String job = section(ci, workload, 2);
			String preparation = workload.equals("non-ui-batches") ? "prepare-non-ui" : "prepare-ui";
			assertTrue(job.contains("runs-on: ubuntu-latest"));
			assertTrue(job.contains("ref: ${{ inputs.source_ref || github.sha }}"));
			assertTrue(lines(job).contains("needs: " + preparation));
			assertEquals(List.of("if: ${{ always() }}"),
					job.lines().filter(line -> line.startsWith("    if:")).map(String::strip).toList());

			// A failed prerequisite must produce a failed required check.
			assertEquals(List.of("      - name: Verify Maven preparation", "        env:",
					"          PREPARATION_RESULT: ${{ needs." + preparation + ".result }}", "        run: |",
					"          if [ \"$PREPARATION_RESULT\" != \"success\" ]; then",
					"            echo \"Maven preparation failed: $PREPARATION_RESULT\"", "            exit 1",
					"          fi"), step(job, "Verify Maven preparation"));
			assertEquals("- name: Verify Maven preparation", lines(section(job, "steps", 4)).getFirst());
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
		String hash = "${{ hashFiles('pom.xml', '.mvn/**', '.github/workflows/ci.yml') }}";
		String base = "${{ runner.os }}-${{ runner.arch }}-maven-";
		for (String workload : List.of("non-ui-batches", "ui-tests")) {
			boolean nonUi = workload.equals("non-ui-batches");
			String preparation = nonUi ? "prepare-non-ui" : "prepare-ui";
			String goal = nonUi ? "clean verify" : "test";
			String producer = section(ci, preparation, 2);
			String consumer = section(ci, workload, 2);
			String prefix = base + workload + "-";
			assertTrue(producer.contains("runs-on: ubuntu-latest"));
			assertTrue(producer.contains("ref: ${{ inputs.source_ref || github.sha }}"));

			// Only the preparation job may populate the workload cache.
			assertEquals(
					List.of("      - name: Cache Maven workload", "        id: maven-cache",
							"        uses: actions/cache@v5", "        with:", "          path: |",
							"            ~/.m2/repository", "            ~/.m2/wrapper/dists",
							"          key: " + prefix + "prepared-v1-" + hash, "          restore-keys: |",
							"            " + prefix + "prepared-v1-", "            " + prefix),
					step(producer, "Cache Maven workload"));
			assertEquals(List.of("      - name: Prepare Maven dependencies",
					"        if: steps.maven-cache.outputs.cache-hit != 'true'",
					"        run: bash ./mvnw --batch-mode "
							+ "\"-Dtest=CiWorkflowConfigurationTest#developmentPushesDoNotDuplicatePullRequestGates\" "
							+ goal),
					step(producer, "Prepare Maven dependencies"));

			// Matrix jobs restore only the exact prepared cache.
			assertEquals(
					List.of("      - name: Restore prepared Maven workload", "        id: maven-cache",
							"        uses: actions/cache/restore@v5", "        with:", "          path: |",
							"            ~/.m2/repository", "            ~/.m2/wrapper/dists",
							"          key: " + base + "${{ github.job }}-prepared-v1-" + hash),
					step(consumer, "Restore prepared Maven workload"));
			assertFalse(consumer.contains("uses: actions/cache@"));
			assertFalse(consumer.contains("uses: actions/cache/save@"));
			assertFalse(consumer.contains("restore-keys:"));
			assertTrue(producer.indexOf("uses: actions/checkout@") < producer.indexOf("uses: actions/cache@"));
			assertTrue(producer.indexOf("uses: actions/cache@") < producer.indexOf("name: Prepare Maven dependencies"));
			assertTrue(consumer.indexOf("uses: actions/checkout@") < consumer.indexOf("uses: actions/cache/restore@"));
		}
		assertFalse(ci.contains("cache: maven"));
		assertFalse(ci.contains("uses: actions/cache/save@"));
		assertEquals(2L, Pattern.compile("(?m)^        uses: actions/cache@v5$").matcher(ci).results().count());
		assertEquals(2L, Pattern.compile("(?m)^        uses: actions/cache/restore@v5$").matcher(ci).results().count());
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
	void remainingWorkflowsUseSeparateCompatibleMavenCaches() throws Exception {
		String codeql = section(workflow("codeql.yml"), "analyze", 2);
		String release = workflow("release.yml");
		String staticChecks = section(release, "static-checks", 2);
		String releaseUi = section(release, "windows-ui", 2);
		String releaseMsi = section(release, "build-msi", 2);
		String diagnosticUi = section(workflow("windows-ui-diagnostic.yml"), "windows-ui", 2);
		String diagnosticMsi = section(workflow("windows-msi-check.yml"), "build-unsigned-msi", 2);
		String codeqlHash = "${{ hashFiles('pom.xml', '.mvn/**', '.github/workflows/codeql.yml') }}";
		String staticHash = "${{ hashFiles('pom.xml', '.mvn/**', '.github/workflows/release.yml', "
				+ "'config/eclipse-java-formatter.xml') }}";
		String windowsUiHash = "${{ hashFiles('pom.xml', '.mvn/**', '.github/workflows/release.yml', "
				+ "'.github/workflows/windows-ui-diagnostic.yml') }}";
		String windowsMsiHash = "${{ hashFiles('pom.xml', '.mvn/**', '.github/workflows/release.yml', "
				+ "'.github/workflows/windows-msi-check.yml', 'scripts/**') }}";
		assertWorkloadCache(codeql, "codeql-compile-v1", codeqlHash);
		assertWorkloadCache(staticChecks, "release-static-v1", staticHash);

		// Release and diagnostic jobs share a cache only when they use the same
		// workload.
		for (String job : List.of(releaseUi, diagnosticUi)) {
			assertWorkloadCache(job, "windows-monocle-v1", windowsUiHash);
			assertTrue(job.indexOf("uses: actions/cache@") < job.indexOf("-Pheadless-ui-tests"));
		}
		for (String job : List.of(releaseMsi, diagnosticMsi)) {
			assertWorkloadCache(job, "windows-msi-v1", windowsMsiHash);
			assertTrue(job.indexOf("uses: actions/cache@") < job.indexOf("package-windows-app-image.ps1"));
		}
		assertTrue(codeql.indexOf("uses: actions/cache@") < codeql.indexOf("uses: github/codeql-action/init@"));
		assertTrue(staticChecks.indexOf("uses: actions/cache@") < staticChecks.indexOf("spotless:check"));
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
