package au.edu.eq.questionbank;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.diagnostics.PerformanceDiagnosticsPreferences;

class LegacyImportPreferencesTest {

	@TempDir
	Path tempDir;

	@Test
	void freshAndUpgradedInstallationsDefaultToDisabledWithoutWriting() throws Exception {
		Path properties = tempDir.resolve("questionbank.properties");
		assertFalse(LegacyImportPreferences.load(properties));
		assertFalse(Files.exists(properties));
		Files.writeString(properties, "data.root=existing-data\ncustom.option=retained\n");
		String original = Files.readString(properties);
		assertFalse(LegacyImportPreferences.load(properties));
		assertEquals(original, Files.readString(properties));
	}

	@Test
	void bothSavedStatesSurviveReloadAndOtherOptionsChanges() throws Exception {
		Path properties = tempDir.resolve("configuration/questionbank.properties");
		for (boolean enabled : new boolean[] { true, false }) {
			LegacyImportPreferences.save(properties, enabled);
			ApplicationConfig.saveDataRoot(properties, tempDir);
			PerformanceDiagnosticsPreferences.save(properties, true);
			assertEquals(enabled, LegacyImportPreferences.load(properties));
			LegacyImportPreferences.save(properties, enabled);
			assertTrue(PerformanceDiagnosticsPreferences.load(properties));
			assertEquals(tempDir, ApplicationConfig.load(properties).dataRoot());
		}
	}

	@Test
	void malformedSettingIsRejected() throws Exception {
		Path properties = tempDir.resolve("questionbank.properties");
		Files.writeString(properties, "legacy.excel.import.enabled=perhaps\n");
		assertThrows(IOException.class, () -> LegacyImportPreferences.load(properties));
	}
}
