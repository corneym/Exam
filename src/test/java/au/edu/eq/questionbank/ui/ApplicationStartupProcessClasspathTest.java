package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ApplicationStartupProcessClasspathTest {

	@TempDir
	Path directory;

	@Test
	void includesPatchedTestOutputMissingFromBothRuntimePaths() throws Exception {
		List<Path> entries = entries(ApplicationStartupProcessClasspath.build("", "", directory,
				ApplicationStartupProcess.class, QuestionBankApplication.class));
		assertTrue(entries.contains(location(ApplicationStartupProcess.class)));
		assertTrue(entries.contains(location(QuestionBankApplication.class)));
	}

	@Test
	void resolvesRelativeEntriesBeforeChangingTheChildWorkingDirectory() throws Exception {
		List<Path> entries = entries(ApplicationStartupProcessClasspath
				.build("test output" + File.pathSeparator + "libs/../dependency.jar", "modules", directory));
		assertEquals(List.of(directory.resolve("test output"), directory.resolve("dependency.jar"),
				directory.resolve("modules")), entries);
	}

	@Test
	void deduplicatesRuntimeAndCodeSourceLocations() throws Exception {
		Path testOutput = location(ApplicationStartupProcess.class);
		List<Path> entries = entries(
				ApplicationStartupProcessClasspath.build(testOutput + File.pathSeparator + testOutput.resolve("."),
						testOutput.toString(), directory, ApplicationStartupProcess.class));
		assertEquals(List.of(testOutput), entries);
	}

	@Test
	void decodesSpacesInCodeSourceLocations() throws Exception {
		Path output = Files.createDirectory(directory.resolve("test output with spaces"));
		String className = ApplicationStartupProcessClasspath.class.getName();
		String resource = className.replace('.', '/') + ".class";
		Path copiedClass = output.resolve(resource);
		Files.createDirectories(copiedClass.getParent());
		try (var input = ApplicationStartupProcessClasspath.class.getResourceAsStream("/" + resource)) {
			Files.copy(input, copiedClass);
		}
		try (var loader = new URLClassLoader(new URL[] { output.toUri().toURL() }, null)) {
			Class<?> relocatedClass = loader.loadClass(className);
			assertEquals(List.of(output),
					entries(ApplicationStartupProcessClasspath.build("", "", directory, relocatedClass)));
		}
	}

	private List<Path> entries(String classPath) {
		return Arrays.stream(classPath.split(Pattern.quote(File.pathSeparator))).map(Path::of).toList();
	}

	private Path location(Class<?> type) throws Exception {
		return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toAbsolutePath().normalize();
	}
}
