# Offline Work Assignments, Contributions and Subject Snapshots

> Operating contract reconciled after the Sprint 26 lifecycle work and #302, #304, #307, #308 and #309. See [current implementation status](development-roadmap.md#sprint-26--contributor-lifecycle-and-exchange-simplification) and [historical Sprint 24 verification](design/sprint-24-offline-exchange.md). Source changes and release publication are separate checkpoints; consult the release notes for installer availability.

## One application, independent data roots

Coordinator, contributor (worker) and Head of Department (HoD) describe responsibilities, not separate applications, accounts or selectable roles. The same Corpus Dashboard is used in all installations. Capabilities depend on persisted Subject authority and active Work Assignment context.

- A locally authoritative Subject may be maintained by its installation. An imported Subject is read-only; subsequent approved snapshots from its originating authority update it.
- Each contributor works in an independent local data root. A live SQLite database must not be shared or concurrently edited between installations.
- Exchange packages use `.examwork` files. Transfer packages outside the managed data root using an approved means of file transfer. The sender and receiver need not be online at the same time.
- Treat packages as educational data containing records and potentially source PDFs. Only distribute them to authorised recipients. Keep production, testing and development data roots separate.

For development and acceptance testing, prepare synthetic data in a disposable coordinator root and empty contributor and HoD roots. Never use production data for development testing. Do not pre-create Subjects in empty receiving banks. In Eclipse, the JVM argument `-Deqb.config.file="D:/ExamTesting/contributor.properties"` selects an existing alternate properties file containing, for example, `data.root=D:/ExamTesting/Contributor`. Use a different configuration and root for each instance. This is a development/test convenience, not an application role switch.

## Coordinator: issue a Work Assignment

1. Select the locally authoritative Working Subject and the Exam in the Corpus Dashboard.
2. Choose **Create Contributor Assignment** and complete the contributor details and package destination prompts. Preflight validates the assignment and required source assets before publication.
3. Transfer the resulting Work Assignment to the contributor. The Exam is now assigned/locked (blue row and ASSIGNED status). It remains inspectable, but ordinary protected capture, asset, metadata, classification and lifecycle changes are prohibited.

A Work Assignment represents a whole Exam, including the relevant curriculum, booklets, source assets and issued baseline. Each assignment has a unique immutable identity. Only one active assignment per Exam is allowed. Complete or otherwise ineligible Exams cannot be issued.

The coordinator may explicitly cancel an outstanding assignment without accepting a return. This unlocks the Exam. A later return for that cancelled assignment must not mutate the authoritative bank. Further work requires a new assignment.

## Contributor: install, capture and submit

1. In the receiving installation, choose **Import → Import Work Assignment** and select the package. The application validates the archive and installs the assigned Exam and dependencies. An empty bank is supported.
2. Use the Dashboard to capture new work. Selecting another active assignment switches context automatically. Issued metadata, existing content and authoritative structure are protected. An unchanged issued Question with no content may receive its initial capture while preserving its identity, classification, marks and relationships (#340). This does not grant general editing or recapture permission for issued Questions. The contributor may also complete or correct their own unsent additions and capture a missing Answer for an issued Question. Classify new Questions against the issued curriculum, not by changing issued classifications.
3. Choose **Export → Export Assignment Contribution** once the work is complete. An unchanged assignment cannot produce an empty Contribution. Save the validated final archive outside the managed data root and transfer it back to the coordinator.

Successful publication records the assignment as SUBMITTED. It disappears from the active assignment selector and Dashboard workspace; the same assignment cannot be reopened for additional work or exported again. Keep the original exported archive so it can be resent without generating another return. Do not treat submission as confirmation that the coordinator has received or accepted it.

An unchanged assignment can instead be removed from active use and reimported. Initial capture of an empty issued Question counts as saved work. Removal of an assignment with saved work is refused; submit the work rather than discard it through that control.

When a newer assignment carries changed curriculum, installation can release obsolete caches from removed, unchanged assignments for the same Subject and coordinator. This requires every affected assignment to be removed and unchanged, with no independent local or imported Subject data depending on the curriculum. Disposal retains the original immutable baselines and replay evidence. The disposed packages cannot be reactivated; ask the coordinator to issue fresh assignments for any of those Exams still requiring work. Unchanged curriculum continues to permit ordinary removal and reactivation.

For the baseline-mismatch error reported on 1.3.4 (#375), retain the data root and original assignment archives, update the application and retry the incoming package. No database reset, manual SQL or prior Contribution return is required for eligible removed caches. Active work or independent Subject data still blocks incompatible curriculum changes: submit saved work through the normal workflow or resolve the Subject version with the coordinator. Expanded errors identify the dependency UUID, differing field names and revisions without including question or curriculum text. If rejection persists, retain those details for investigation. Failed installation rolls back its new graph and published files; disposal already completed for unchanged removed assignments remains recorded and recoverable, so retry the new package rather than reopening a disposed one.

The assignment corpus is disposable. Durable final publication releases assignment-exclusive working records and unreferenced managed assets through recoverable cleanup, without waiting for coordinator receipt or acceptance. Detached baseline, submission and replay evidence remains; the original exported archive is retained for resend. Failed or cancelled publication must not discard unsent work. Other assignments, independently owned local/imported content and shared assets remain protected.

Search and inspection in contributor context are limited to the selected active assignment; HTML/SCORM, Exam Builder and examination output are unavailable in that context. Submitted or removed assignment-only content is excluded from ordinary browsing and output. Independent locally authoritative and HoD content retains its ordinary browsing/output permissions when contributor context ends, including after restart or switching assignments.

A replacement assignment is independent: it installs its complete authoritative baseline without requiring acceptance or identity-mapping evidence from the previous return, including after an unreceived/rejected return or coordinator cancellation/reissue. This does not authorise overwriting unsent work or conflicting shared dependencies; unsafe replacements still fail closed.

## Coordinator: accept a Contribution

1. Choose **Import → Import Contribution** and select the returned `.examwork` file.
2. Inspect the review dialog. It presents the returned work and summary counts, including initial completions of issued Questions as well as new records. Only the matching outstanding assignment may be accepted; invalid, unrelated, duplicate or closed-assignment returns must not mutate the authoritative data.
3. Choose **Merge Contribution** to accept the validated return as a whole, or **Cancel** to leave the authoritative corpus unchanged. The valid pending review can be reopened while the assignment remains active.
4. A successful merge creates the automatic full pre-import backup, applies the return transactionally, records its outcome and unlocks the Exam. Confirm the completed issued Questions, new Questions, Answers and associated content are available through ordinary inspection.

There is one final return per assignment. Operational import-receipt export, worker receipt acknowledgement/rebase and general two-way Subject reconciliation have been removed. Coordinator intake/review/incorporation, canonical identity mappings, revision evidence, import outcomes and recovery information remain active. Subject Snapshot initial import and explicitly approved authoritative refresh remain supported; arbitrary same-Subject merging is not a supported workflow.

Import Contribution availability is gated by outstanding coordinator assignments (#306). Service validation independently requires matching active authoritative lineage.

## HoD: initial Subject Snapshot

1. The coordinator selects a locally authoritative Working Subject and chooses **Export → Export Working Subject Snapshot**. Save the complete `.examwork` snapshot outside the managed data root.
2. The HoD chooses **Import → Import Subject Snapshot** and selects that archive. An entirely empty installation is supported; additional independent Subjects may coexist in the same bank.
3. Review the proposed import and approve it. The application automatically creates the full pre-import backup, validates the archive and installs the Subject, curriculum, Exams, Question/Answer content and managed assets. The ordinary Dashboard is refreshed.
4. Use the Working Subject selector and Search/inspection for the imported Subject. The Subject is read-only. Do not attempt to edit its authoritative Exam/curriculum data or originate assignments or another authoritative Subject Snapshot from it.

Ordinary assessment, capture, asset, legacy-import and curriculum mutation APIs enforce imported-Subject authority in addition to the UI. Ownership is resolved from persisted records rather than trusting stale or forged object associations. Approved import/refresh remains the authorised replacement route.

Choose **View Exam / Assets** to inspect Question and Answer booklets, metadata, associations and source PDFs in an imported Subject. The same read-only route supports active contributors and assigned coordinator Exams. Structural edits and capture activation remain unavailable in inspection mode. Editable coordinator Exams retain **Manage Exam / Assets**. Redundant standalone Open PDF / Close PDF menu actions have been removed (#304).

## HoD: subsequent Subject refresh

Keep the HoD bank and its accepted Subject intact between imports.

1. The authoritative coordinator adds or corrects data in the Subject and exports a newer complete Subject Snapshot.
2. The HoD imports it through **Import Subject Snapshot**. The application distinguishes an existing imported Subject from a new Subject and validates originating authority and freshness.
3. Inspect the proposed comparison and approve or cancel. Cancel leaves the existing accepted Subject unchanged. Approval is bound to the exact archive and comparison; a changed archive or changed destination is not silently accepted.
4. The application creates a verified full backup before mutation, applies the supported authoritative graph and managed-asset changes, records accepted freshness and reloads the Dashboard. Other Subjects must remain unchanged.
5. An exact already-accepted archive is a non-duplicating replay. Older or foreign snapshots cannot rewind accepted authority. A newer identical snapshot can advance accepted freshness without duplicating content.

Refresh supports additions, corrections, removals and managed-file replacement within its validated scope. Complex natural-key conflicts involving surviving dependencies and shared-resource conflicts can be refused safely; do not resolve such failures by overwriting files or directly editing SQLite. The comparison presents grouped, human-readable Exam, Booklet, Question, curriculum and asset changes with summary counts (#308). Approval remains bound to the exact archive and inspected destination.

## Backup, migration and recovery

The current database schema is v55 and `.examwork` package format remains v1. The #317 simplification itself did not change the then-current v52 schema or package format. Upgrade through the application migration path; never downgrade a database in place. Existing locally authoritative Subjects remain local unless authority is deliberately recorded by import. Earlier Subject-first layout migration is a separate prerequisite where applicable.

Historical compatibility is distinct from operational support: `IMPORT_RECEIPT` archives remain recognisable and validated, but receipt acknowledgement is explicitly unavailable. Historical receipt tables, immutable triggers, migrations and multiple-return lineage remain preserved. Older assignments' optional `reconciliation_evidence` is still validated without applying its mappings; new assignments omit it. Active coordinator arrival receipts are durable intake evidence, not exchanged receipt packages.

Back up production data before upgrading or transferring it to a new installation. Imports that mutate a corpus create automatic full pre-import backups under `backups/pre-import/` in the receiving data root. Publication journals and validated recovery protect database and managed-file consistency across failures; do not delete journal or staging evidence to force an operation through. Backups are not substitutes for retaining original exchange archives.

Whole-Exam deletion is available only for locally authoritative, ACTIVE Exams with no relevant active Work Assignment or live mock-exam dependency. It creates a verified full backup under `backups/pre-exam-deletion/<operation UUID>/` before removing the Exam and its exclusively owned data and managed files. It permanently retires the deleted identities while preserving aliases and immutable assignment/package history. Recreating the same Exam uses new identities; it does not authorise retired-identity reinstatement or replay of previously applied packages. Recovering deleted identities requires a full pre-deletion backup restore, which replaces the entire installation and can replace later work. This differs from contributor cache disposal and whole imported-Subject reinstallation.

After verified successful import, the application may offer **Delete imported file** for the exact, unchanged incoming local copy; **Keep file** is the default. Preview, cancellation, failed import and already-imported replay do not authorise cleanup. Unsafe paths, managed data, locally originated outbound archives and files whose identity or content changed are protected. A deletion failure does not undo or misrepresent a committed import. Keep the sender's original published Contribution for resend, and retain an unchanged assignment archive if it may need reimporting (#309).

## Accepted release limitations and follow-up

The former initial-deployment findings #302, #304, #307, #308 and #309 are implemented. Dashboard activation was measured under #302; its accepted coordinator timing variation remains recorded in that issue. Read-only asset inspection, mixed-Exam MCQ completion, meaningful refresh comparisons and optional incoming-file cleanup are included in the current source. Source integration does not establish installed-release acceptance; see the final #321 verification and release decision.

For mixed-Exam MCQs, Answer and Explanation work remains explicit: a missing Answer does not hide an outstanding Explanation. Dashboard counts and continuation distinguish unanswered, answered-but-unexplained and completed Questions (#307).

Do not bypass integrity validation to force a conflicting assignment installation. Preserve unsent work and original published Contributions, and use the issue tracker for any unanticipated failure.
