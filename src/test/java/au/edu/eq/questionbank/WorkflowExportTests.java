package au.edu.eq.questionbank;

import org.junit.platform.suite.api.IncludeTags;
import org.junit.platform.suite.api.IncludeClassNamePatterns;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/** Runs Revision export and Exam Builder UI regressions. */
@Suite
@SelectPackages("au.edu.eq.questionbank")
@IncludeTags("ui")
@IncludeClassNamePatterns(".*(ExportWorkflowTest|ExamBuilderDialogTest)")
public class WorkflowExportTests {
}
