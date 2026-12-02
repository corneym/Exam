package au.edu.eq.questionbank;

import org.junit.platform.suite.api.ExcludeClassNamePatterns;
import org.junit.platform.suite.api.ExcludeTags;
import org.junit.platform.suite.api.IncludeClassNamePatterns;
import org.junit.platform.suite.api.IncludeTags;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/**
 * Runs remaining non-workflow UI tests outside the dedicated UI partitions.
 */
@Suite
@SelectPackages("au.edu.eq.questionbank")
@IncludeClassNamePatterns(".*Test")
@ExcludeClassNamePatterns({
		".*(QuestionSearchPaneTest|QuestionSearchDialogTest|CorpusDashboardPaneTest|CurriculumSelectorPaneTest)",
		".*(ExamBuilderDialogTest|CurriculumAuthoringApplicationRegressionTest|PersistedCurriculumAuthoringPaneTest)",
		".*(CurriculumMappingReviewDialogTest|CurriculumAuthoringPaneTest)",
		".*(ExamAssetsPanePreviewTest|PdfWorkspacePaneAsyncTest|SharedContextCapturePaneTest)" })
@ExcludeTags("workflow-ui")
@IncludeTags("ui")
public class FastUITests {
}
