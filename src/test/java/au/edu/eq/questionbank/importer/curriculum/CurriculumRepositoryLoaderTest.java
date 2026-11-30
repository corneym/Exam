package au.edu.eq.questionbank.importer.curriculum;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.repository.curriculum.CurriculumRepository;

class CurriculumRepositoryLoaderTest {

	@TempDir
	Path directory;

	@Test
	void combinesWorkbooksAndAllocatesDistinctIdentitiesAcrossVersions() throws Exception {
		Subject subject = new Subject(1, "Biology");
		SyllabusVersion historical = new SyllabusVersion(1, subject, "Original", false);
		SyllabusVersion current = new SyllabusVersion(2, subject, "Revised", true);
		Path parents = workbook("parents.xlsx", "1", "1.1");
		Path descriptors = workbook("descriptors.xlsx", "1.1.1");
		CurriculumRepository repository = new CurriculumRepositoryLoader()
				.load(List.of(new CurriculumSource(historical, List.of(parents, descriptors)),
						new CurriculumSource(current, List.of(parents, descriptors))));
		assertEquals(List.of(subject), repository.findAllSubjects());
		assertEquals(List.of(historical, current), repository.findVersionsForSubject(subject));
		for (String code : List.of("1", "1.1", "1.1.1")) {
			assertNotEquals(repository.findByCode(historical, code).orElseThrow().getId(),
					repository.findByCode(current, code).orElseThrow().getId());
		}
		assertEquals(repository.findByCode(current, "1.1").orElseThrow(),
				repository.findByCode(current, "1.1.1").orElseThrow().getParent());
	}

	@Test
	void rejectsDuplicateCodesAcrossWorkbooks() throws Exception {
		SyllabusVersion version = new SyllabusVersion(1, new Subject(1, "Biology"), "Current", true);
		Path first = workbook("first.xlsx", "1", "1.1");
		Path duplicate = workbook("duplicate.xlsx", "1");
		assertThrows(IllegalArgumentException.class, () -> new CurriculumRepositoryLoader()
				.load(List.of(new CurriculumSource(version, List.of(first, duplicate)))));
	}

	@Test
	void rejectsEmptySourcesAndPropagatesUnreadableWorkbookFailure() {
		CurriculumRepositoryLoader loader = new CurriculumRepositoryLoader();
		assertThrows(IllegalArgumentException.class, () -> loader.load(null));
		assertThrows(IllegalArgumentException.class, () -> loader.load(List.of()));
		SyllabusVersion version = new SyllabusVersion(1, new Subject(1, "Biology"), "Current", true);
		assertThrows(IOException.class,
				() -> loader.load(List.of(new CurriculumSource(version, List.of(directory.resolve("missing.xlsx"))))));
	}

	private Path workbook(String filename, String... codes) throws IOException {
		Path path = directory.resolve(filename);
		try (XSSFWorkbook workbook = new XSSFWorkbook()) {
			Sheet sheet = workbook.createSheet("Curriculum");
			var header = sheet.createRow(0);
			header.createCell(0).setCellValue("Code");
			header.createCell(1).setCellValue("Content");
			for (int index = 0; index < codes.length; index++) {
				var row = sheet.createRow(index + 1);
				row.createCell(0).setCellValue(codes[index]);
				row.createCell(1).setCellValue("Content " + codes[index]);
			}
			try (OutputStream output = Files.newOutputStream(path)) {
				workbook.write(output);
			}
		}
		return path;
	}
}
