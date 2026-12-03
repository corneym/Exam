-- Preserve immutable assignment evidence independently of disposable working rows.
-- Existing completed disposals cannot be reconstructed; their original evidence
-- remains unchanged. Installed 1.3.4 sessions are archived when later disposed.
CREATE TABLE disposed_assignment_baselines (
    operation_id TEXT NOT NULL PRIMARY KEY REFERENCES corpus_disposal_operations(operation_id),
    master_installation_id TEXT NOT NULL,
    subject_portable_id TEXT NOT NULL,
    exam_portable_id TEXT NOT NULL,
    issued_at TEXT NOT NULL,
    baseline_snapshot_id TEXT NOT NULL,
    records_sha256 TEXT NOT NULL,
    assets_sha256 TEXT NOT NULL,
    baseline_records BLOB NOT NULL,
    baseline_assets BLOB NOT NULL
);

CREATE TRIGGER trg_disposed_assignment_preserve_session
BEFORE DELETE ON contributor_assignment_sessions
BEGIN
    INSERT INTO disposed_assignment_baselines
    SELECT operation.operation_id, OLD.master_installation_id,
           OLD.subject_portable_id, OLD.exam_portable_id, OLD.issued_at,
           OLD.baseline_snapshot_id, OLD.records_sha256, OLD.assets_sha256,
           OLD.baseline_records, OLD.baseline_assets
    FROM corpus_disposal_operations operation
    WHERE operation.scope_id = OLD.assignment_id
      AND operation.policy = 'CONTRIBUTOR_ASSIGNMENT'
      AND operation.state = 'DATABASE_RELEASING';
END;

CREATE TRIGGER trg_disposed_assignment_insert
BEFORE INSERT ON disposed_assignment_baselines
WHEN NOT EXISTS (
    SELECT 1 FROM contributor_assignment_sessions session
    JOIN corpus_disposal_operations operation ON operation.scope_id = session.assignment_id
    WHERE operation.operation_id = NEW.operation_id
      AND operation.state = 'DATABASE_RELEASING'
      AND operation.assignment_package_id = session.package_id
      AND operation.assignment_archive_sha256 = session.archive_sha256
      AND NEW.master_installation_id = session.master_installation_id
      AND NEW.subject_portable_id = session.subject_portable_id
      AND NEW.exam_portable_id = session.exam_portable_id
      AND NEW.issued_at = session.issued_at
      AND NEW.baseline_snapshot_id = session.baseline_snapshot_id
      AND NEW.records_sha256 = session.records_sha256
      AND NEW.assets_sha256 = session.assets_sha256
      AND NEW.baseline_records = session.baseline_records
      AND NEW.baseline_assets = session.baseline_assets
)
BEGIN
    SELECT RAISE(ABORT, 'Disposed assignment baseline must match its original session');
END;

CREATE TRIGGER trg_disposed_assignment_update
BEFORE UPDATE ON disposed_assignment_baselines
BEGIN
    SELECT RAISE(ABORT, 'Disposed assignment baselines are immutable');
END;

CREATE TRIGGER trg_disposed_assignment_delete
BEFORE DELETE ON disposed_assignment_baselines
BEGIN
    SELECT RAISE(ABORT, 'Disposed assignment baselines are immutable');
END;

UPDATE schema_version SET version = 54 WHERE version = 53;
