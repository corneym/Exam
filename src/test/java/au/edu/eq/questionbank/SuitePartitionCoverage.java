package au.edu.eq.questionbank;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.junit.jupiter.api.Disabled;
import org.junit.platform.commons.support.AnnotationSupport;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/** Discovery-only assertions shared by the UI and non-UI partition guards. */
final class SuitePartitionCoverage {

	private SuitePartitionCoverage() {
	}

	static void assertComplete(Class<?> whole, Class<?>... partitions) {
		Set<String> expected = discover(whole);
		Map<String, List<String>> assignments = new TreeMap<>();
		for (Class<?> partition : partitions) {
			Set<String> discovered = discover(partition);
			assertFalse(discovered.isEmpty(), () -> "No tests discovered for " + partition.getSimpleName());
			System.out.printf("%s: %d methods, %d classes%n", partition.getSimpleName(),
					discovered.stream().filter(id -> id.startsWith("method:")).count(),
					discovered.stream().filter(id -> id.startsWith("class:")).count());
			for (String identifier : discovered) {
				assignments.computeIfAbsent(identifier, _ -> new ArrayList<>()).add(partition.getSimpleName());
			}
		}
		Set<String> missing = new TreeSet<>(expected);
		missing.removeAll(assignments.keySet());
		Set<String> unexpected = new TreeSet<>(assignments.keySet());
		unexpected.removeAll(expected);
		Set<String> duplicated = new TreeSet<>();
		assignments.forEach((identifier, owners) -> {
			if (owners.size() > 1) {
				duplicated.add(identifier + " -> " + owners);
			}
		});
		assertAll(() -> assertFalse(expected.isEmpty(), "The complete suite discovered no tests"),
				() -> assertTrue(missing.isEmpty(), () -> "Unassigned tests: " + missing),
				() -> assertTrue(unexpected.isEmpty(), () -> "Unexpected tests: " + unexpected),
				() -> assertTrue(duplicated.isEmpty(), () -> "Multiply assigned tests: " + duplicated));
	}

	static Set<String> discover(Class<?> suite) {
		TestPlan plan = LauncherFactory.create().discover(LauncherDiscoveryRequestBuilder.request()
				.selectors(DiscoverySelectors.selectClass(suite)).build());
		Set<String> identifiers = new TreeSet<>();
		Set<String> disabled = new TreeSet<>();
		for (TestIdentifier root : plan.getRoots()) {
			for (TestIdentifier identifier : plan.getDescendants(root)) {
				TestSource source = identifier.getSource().orElse(null);
				if (source instanceof ClassSource classSource && !classSource.getJavaClass().equals(suite)) {
					identifiers.add("class:" + classSource.getClassName());
				} else if (source instanceof MethodSource methodSource) {

					// Parameterised methods are containers at discovery time, not test leaves.
					// Keep them, and disabled methods, in the required inventory.
					String method = "method:" + methodSource.getClassName() + "#" + methodSource.getMethodName()
							+ "(" + methodSource.getMethodParameterTypes() + ")";
					identifiers.add(method);
					if (AnnotationSupport.isAnnotated(methodSource.getJavaClass(), Disabled.class)
							|| AnnotationSupport.isAnnotated(methodSource.getJavaMethod(), Disabled.class)) {
						disabled.add(method);
					}
				}
			}
		}
		System.out.printf("%s: intentionally @Disabled methods=%s%n", suite.getSimpleName(), disabled);
		return identifiers;
	}
}
