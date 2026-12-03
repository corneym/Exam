package au.edu.eq.questionbank.ui.export;

/**
 * Wording and control identities for the supported revision export dialogs.
 * Generation contracts and task lifecycles remain owned by their respective
 * outputs.
 */
public enum RevisionExportPresentation {

	/** Presentation for a revision HTML directory. */
	HTML("Export Revision HTML", "Create a student revision website", "revision-export-", "revision site",
			"Choose Revision Export Destination"),

	/** Presentation for a SCORM 1.2 ZIP package. */
	SCORM("Export Revision SCORM", "Create a SCORM 1.2 revision package for QLearn", "scorm-export-", "SCORM package",
			"Choose SCORM Export Destination"),

	/** Presentation for a printable revision PDF. */
	PDF("Export Revision PDF", "Create a printable revision booklet", "pdf-export-", "revision PDF",
			"Choose PDF Export Destination");

	final String chooserTitle;
	final String controlPrefix;
	final String header;
	final String outputDescription;
	final String title;

	RevisionExportPresentation(String title, String header, String controlPrefix, String outputDescription,
			String chooserTitle) {

		this.title = title;
		this.header = header;
		this.controlPrefix = controlPrefix;
		this.outputDescription = outputDescription;
		this.chooserTitle = chooserTitle;
	}
}
