package au.edu.eq.questionbank.ui;

import java.io.File;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Builds a child JVM classpath independently of the parent test launcher. */
final class ApplicationStartupProcessClasspath {

	private ApplicationStartupProcessClasspath() {
	}

	static String current() throws URISyntaxException {
		return build(System.getProperty("surefire.test.class.path", System.getProperty("java.class.path", "")),
				System.getProperty("jdk.module.path", ""), Path.of("").toAbsolutePath(),
				ApplicationStartupProcess.class, QuestionBankApplication.class);
	}

	static String build(String classPath, String modulePath, Path parentDirectory, Class<?>... requiredClasses)
			throws URISyntaxException {
		Set<Path> entries = new LinkedHashSet<>();
		for (Class<?> requiredClass : requiredClasses) {

			// Eclipse can supply test output only through --patch-module. Neither
			// java.class.path nor jdk.module.path contains that location.
			var source = requiredClass.getProtectionDomain().getCodeSource();
			if (source == null) {
				throw new IllegalStateException("No code-source location for " + requiredClass.getName());
			}
			entries.add(Path.of(source.getLocation().toURI()).toAbsolutePath().normalize());
		}
		addEntries(entries, classPath, parentDirectory);
		addEntries(entries, modulePath, parentDirectory);
		return entries.stream().map(Path::toString).collect(Collectors.joining(File.pathSeparator));
	}

	private static void addEntries(Set<Path> entries, String path, Path parentDirectory) {
		if (path == null || path.isEmpty()) {
			return;
		}
		for (String entry : path.split(Pattern.quote(File.pathSeparator), -1)) {

			// Resolve relative entries (including an empty entry meaning the current
			// directory) before the child changes to its isolated working directory.
			entries.add(parentDirectory.resolve(entry).toAbsolutePath().normalize());
		}
	}
}
