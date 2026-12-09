package au.edu.eq.questionbank;

import org.junit.platform.suite.api.IncludeClassNamePatterns;
import org.junit.platform.suite.api.IncludeTags;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/**
 * Runs curriculum, Exam and Subject deletion workflows.
 */
@Suite
@SelectPackages("au.edu.eq.questionbank.ui")
@IncludeTags("workflow-ui")
@IncludeClassNamePatterns(".*(CurriculumExamWorkflowTest|SubjectDeletionWorkflowTest|ExamDeletionWorkflowTest|LegacyImportOptionsWorkflowTest)")
public class WorkflowApplicationCurriculumTests {
}
