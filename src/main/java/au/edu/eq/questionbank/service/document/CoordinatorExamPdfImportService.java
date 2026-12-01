package au.edu.eq.questionbank.service.document;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Objects;

import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.pdf.PdfStore;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;

/**
 * Imports coordinator-owned Exam PDFs into managed storage.
 *
 * <p>
 * Assignment-mode restrictions are checked before any managed directory or file
 * is created. Persisting the corresponding Exam, Booklet or AnswerFile metadata
 * remains the responsibility of the calling workflow.
 *
 * <p>
 * Database triggers independently protect structural persistence. This service
 * does not authorise bypassing those triggers.
 */
public final class CoordinatorExamPdfImportService {

	private final SqliteExamWriter examWriter;
	private final PdfStore store;

	/**
	 * Creates a guarded Exam PDF import service.
	 *
	 * @param store      managed Exam PDF storage
	 * @param examWriter persistent Exam editing boundary
	 * @throws NullPointerException if either argument is null
	 */
	public CoordinatorExamPdfImportService(PdfStore store, SqliteExamWriter examWriter) {
		this.store = Objects.requireNonNull(store, "store");
		this.examWriter = Objects.requireNonNull(examWriter, "examWriter");
	}

	/**
	 * Imports a source PDF for an existing, structurally editable Exam.
	 *
	 * <p>
	 * Persisted Exam authority is checked before any managed directory or file is
	 * created.
	 *
	 * @param sourcePath external or already-managed source PDF
	 * @param exam       persisted owning Exam
	 * @return managed PDF path
	 * @throws IOException              if the source or managed copy is invalid
	 * @throws SQLException             if persisted authority cannot be read
	 * @throws NullPointerException     if the Exam or source path is null
	 * @throws IllegalArgumentException if the Exam identity is invalid or unknown
	 * @throws IllegalStateException    if structural editing is prohibited
	 */
	public Path importPdf(Path sourcePath, Exam exam) throws IOException, SQLException {
		Objects.requireNonNull(sourcePath, "sourcePath");
		Objects.requireNonNull(exam, "exam");
		examWriter.requireCoordinatorStructureEdit(exam.getId());
		return store.importExamPdf(sourcePath, exam.getSubject().getName(), exam.getProvider().getName(),
				exam.getYear(), exam.getName());
	}

	/**
	 * Imports a source PDF into its canonical managed Exam directory.
	 *
	 * <p>
	 * The selected assignment is checked before attempting any file operation. An
	 * identical existing PDF may be reused in ordinary mode according to the
	 * existing PdfStore contract.
	 *
	 * @param sourcePath     external or already-managed source PDF
	 * @param subjectName    owning Subject name
	 * @param providerName   Exam provider name
	 * @param year           examination year
	 * @param assessmentName assessment name
	 * @return managed PDF path
	 * @throws IOException           if the source or managed copy is invalid
	 * @throws SQLException          if contributor selection cannot be read
	 * @throws IllegalStateException if a contributor assignment is active
	 */
	public Path importPdf(Path sourcePath, String subjectName, String providerName, int year, String assessmentName)
			throws IOException, SQLException {

		// File publication must not precede the contributor-mode check.
		examWriter.requireCoordinatorStructureEdit();
		return store.importExamPdf(sourcePath, subjectName, providerName, year, assessmentName);
	}
}
