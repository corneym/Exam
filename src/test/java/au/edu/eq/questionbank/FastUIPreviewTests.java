package au.edu.eq.questionbank;

import org.junit.platform.suite.api.IncludeTags;
import org.junit.platform.suite.api.IncludeClassNamePatterns;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;

/** Runs PDF preview and shared-context pane UI regressions. */
@Suite
@SelectPackages("au.edu.eq.questionbank")
@IncludeTags("ui")
@IncludeClassNamePatterns(".*(ExamAssetsPanePreviewTest|PdfWorkspacePaneAsyncTest|SharedContextCapturePaneTest)")
public class FastUIPreviewTests {
}
