-- Whole-Subject deletion has separate authority semantics from contributor disposal.
-- DELETING cannot escape its transaction; only cleanup and completion are durable.
CREATE TABLE subject_deletion_states (
    state TEXT NOT NULL PRIMARY KEY CHECK (state IN ('CLEANUP', 'COMPLETE'))
);
INSERT INTO subject_deletion_states VALUES ('CLEANUP'), ('COMPLETE');

CREATE TABLE subject_deletions (
    operation_id TEXT NOT NULL PRIMARY KEY CHECK (length(operation_id) = 36),
    subject_local_id INTEGER NOT NULL,
    subject_portable_id TEXT NOT NULL CHECK (length(subject_portable_id) = 36),
    subject_name TEXT NOT NULL,
    origin_installation_id TEXT,
    origin_subject_id TEXT,
    latest_package_id TEXT REFERENCES subject_import_packages(package_id),
    backup_path TEXT NOT NULL,
    backup_sha256 TEXT NOT NULL CHECK (length(backup_sha256) = 64),
    deleted_at TEXT NOT NULL,
    state TEXT NOT NULL CHECK (state IN ('DELETING', 'CLEANUP', 'COMPLETE')),
    FOREIGN KEY (state) REFERENCES subject_deletion_states(state) DEFERRABLE INITIALLY DEFERRED,
    CHECK ((origin_installation_id IS NULL AND origin_subject_id IS NULL AND latest_package_id IS NULL)
        OR (length(origin_installation_id) = 36 AND length(origin_subject_id) = 36 AND latest_package_id IS NOT NULL))
);
CREATE TABLE subject_deletion_entities (
    operation_id TEXT NOT NULL REFERENCES subject_deletions(operation_id),
    entity_type TEXT NOT NULL,
    local_id INTEGER NOT NULL,
    portable_id TEXT NOT NULL,
    revision_id TEXT NOT NULL REFERENCES portable_revision_history(revision_id),
    PRIMARY KEY (operation_id, entity_type, local_id),
    UNIQUE (operation_id, portable_id)
);
CREATE TABLE subject_deletion_assets (
    operation_id TEXT NOT NULL REFERENCES subject_deletions(operation_id),
    relative_path TEXT NOT NULL,
    content_sha256 TEXT NOT NULL CHECK (length(content_sha256) = 64),
    PRIMARY KEY (operation_id, relative_path)
);
CREATE INDEX idx_subject_deletion_entity_identity ON subject_deletion_entities(portable_id);
CREATE TABLE subject_reinstallations (
    operation_id TEXT NOT NULL PRIMARY KEY REFERENCES subject_deletions(operation_id),
    package_id TEXT NOT NULL UNIQUE REFERENCES subject_import_packages(package_id)
);
-- Separate evidence preserves legacy package history without rewriting it.
CREATE TABLE subject_deletion_snapshot_evidence (
    operation_id TEXT NOT NULL PRIMARY KEY REFERENCES subject_deletions(operation_id),
    created_at TEXT NOT NULL CHECK (length(trim(created_at)) > 0),
    content_sha256 TEXT NOT NULL CHECK (length(content_sha256) = 64 AND content_sha256 NOT GLOB '*[^0-9a-f]*')
);

CREATE TRIGGER trg_subject_deletion_snapshot_insert
BEFORE INSERT ON subject_deletion_snapshot_evidence
WHEN NOT EXISTS (
 SELECT 1 FROM subject_deletions d JOIN subject_import_packages p ON p.package_id = d.latest_package_id
 WHERE d.operation_id = NEW.operation_id AND d.state = 'DELETING'
 AND p.outcome = 'APPLIED' AND p.origin_installation_id = d.origin_installation_id
 AND p.subject_portable_id = d.origin_subject_id
 AND (p.originating_snapshot_created_at IS NULL
      OR (p.originating_snapshot_created_at = NEW.created_at AND p.originating_snapshot_content_sha256 = NEW.content_sha256))
)
BEGIN SELECT RAISE(ABORT, 'Invalid accepted snapshot evidence'); END;
CREATE TRIGGER trg_subject_deletion_snapshot_update
BEFORE UPDATE ON subject_deletion_snapshot_evidence
BEGIN SELECT RAISE(ABORT, 'Accepted snapshot evidence is immutable'); END;
CREATE TRIGGER trg_subject_deletion_snapshot_delete
BEFORE DELETE ON subject_deletion_snapshot_evidence
BEGIN SELECT RAISE(ABORT, 'Accepted snapshot evidence is immutable'); END;

CREATE TRIGGER trg_subject_deletion_operation_insert
BEFORE INSERT ON subject_deletions
WHEN NEW.state <> 'DELETING' OR NOT EXISTS (
    SELECT 1 FROM subjects s JOIN portable_entity_identities i
      ON i.entity_type = 'SUBJECT' AND i.local_id = s.id AND i.retired = 0
    LEFT JOIN imported_subject_authorities a ON a.subject_local_id = s.id
    WHERE s.id = NEW.subject_local_id AND s.subject_name = NEW.subject_name
      AND i.portable_id = NEW.subject_portable_id
      AND a.origin_installation_id IS NEW.origin_installation_id
      AND a.origin_subject_portable_id IS NEW.origin_subject_id
      AND a.latest_package_id IS NEW.latest_package_id
)
BEGIN SELECT RAISE(ABORT, 'Invalid Subject deletion authority'); END;

CREATE TRIGGER trg_subject_deletion_operation_update
BEFORE UPDATE ON subject_deletions
WHEN NEW.operation_id IS NOT OLD.operation_id
 OR NEW.subject_local_id IS NOT OLD.subject_local_id
 OR NEW.subject_portable_id IS NOT OLD.subject_portable_id
 OR NEW.subject_name IS NOT OLD.subject_name
 OR NEW.origin_installation_id IS NOT OLD.origin_installation_id
 OR NEW.origin_subject_id IS NOT OLD.origin_subject_id
 OR NEW.latest_package_id IS NOT OLD.latest_package_id
 OR NEW.backup_path IS NOT OLD.backup_path OR NEW.backup_sha256 IS NOT OLD.backup_sha256
 OR NEW.deleted_at IS NOT OLD.deleted_at
 OR NOT ((OLD.state = 'DELETING' AND NEW.state = 'CLEANUP')
      OR (OLD.state = 'CLEANUP' AND NEW.state = 'COMPLETE'))
 OR (NEW.state = 'CLEANUP' AND OLD.origin_installation_id IS NOT NULL AND NOT EXISTS (
     SELECT 1 FROM subject_deletion_snapshot_evidence WHERE operation_id = OLD.operation_id
 ))
 OR (NEW.state = 'CLEANUP' AND EXISTS (
     SELECT 1 FROM subject_deletion_entities e JOIN portable_entity_identities i
       ON i.entity_type = e.entity_type AND i.portable_id = e.portable_id
     WHERE e.operation_id = OLD.operation_id
 ))
BEGIN SELECT RAISE(ABORT, 'Invalid Subject deletion transition'); END;

CREATE TRIGGER trg_subject_deletion_entity_insert
BEFORE INSERT ON subject_deletion_entities
WHEN NOT EXISTS (
 SELECT 1 FROM subject_deletions d JOIN portable_entity_identities i
 WHERE d.operation_id = NEW.operation_id AND d.state = 'DELETING'
 AND i.entity_type = NEW.entity_type AND i.local_id = NEW.local_id
 AND i.portable_id = NEW.portable_id AND i.revision_id = NEW.revision_id AND i.retired = 0
)
BEGIN SELECT RAISE(ABORT, 'Invalid Subject deletion inventory'); END;

CREATE TRIGGER trg_subject_deletion_asset_insert
BEFORE INSERT ON subject_deletion_assets
WHEN NOT EXISTS (SELECT 1 FROM subject_deletions WHERE operation_id = NEW.operation_id AND state = 'DELETING')
BEGIN SELECT RAISE(ABORT, 'Subject deletion inventory is sealed'); END;

CREATE TRIGGER trg_subject_deletion_reinstallation_insert
BEFORE INSERT ON subject_reinstallations
WHEN NOT EXISTS (
 SELECT 1 FROM subject_deletions d JOIN subject_import_packages p
 ON p.package_id = NEW.package_id
 WHERE d.operation_id = NEW.operation_id AND d.state = 'COMPLETE'
 AND p.origin_installation_id = d.origin_installation_id
 AND p.subject_portable_id = d.origin_subject_id AND p.outcome = 'APPLIED'
)
BEGIN SELECT RAISE(ABORT, 'Invalid Subject reinstallation evidence'); END;

DROP TRIGGER trg_operating_context_authority_no_delete;
CREATE TRIGGER trg_operating_context_authority_no_delete
BEFORE DELETE ON imported_subject_authorities
WHEN NOT EXISTS (
 SELECT 1 FROM subject_deletions d WHERE d.state = 'DELETING'
 AND d.subject_local_id = OLD.subject_local_id
 AND d.origin_installation_id = OLD.origin_installation_id
 AND d.origin_subject_id = OLD.origin_subject_portable_id
 AND d.latest_package_id = OLD.latest_package_id
)
BEGIN SELECT RAISE(ABORT, 'Imported Subject authority cannot be silently removed'); END;

CREATE TRIGGER trg_subject_deletion_subject_deletion_states_insert
BEFORE INSERT ON subject_deletion_states
BEGIN SELECT RAISE(ABORT, 'Subject deletion evidence is immutable'); END;

CREATE TRIGGER trg_subject_deletion_subject_deletion_states_update
BEFORE UPDATE ON subject_deletion_states
BEGIN SELECT RAISE(ABORT, 'Subject deletion evidence is immutable'); END;

CREATE TRIGGER trg_subject_deletion_subject_deletion_states_delete
BEFORE DELETE ON subject_deletion_states
BEGIN SELECT RAISE(ABORT, 'Subject deletion evidence is immutable'); END;

CREATE TRIGGER trg_subject_deletion_subject_deletions_delete
BEFORE DELETE ON subject_deletions
BEGIN SELECT RAISE(ABORT, 'Subject deletion evidence is immutable'); END;

CREATE TRIGGER trg_subject_deletion_subject_deletion_entities_update
BEFORE UPDATE ON subject_deletion_entities
BEGIN SELECT RAISE(ABORT, 'Subject deletion evidence is immutable'); END;

CREATE TRIGGER trg_subject_deletion_subject_deletion_entities_delete
BEFORE DELETE ON subject_deletion_entities
BEGIN SELECT RAISE(ABORT, 'Subject deletion evidence is immutable'); END;

CREATE TRIGGER trg_subject_deletion_subject_deletion_assets_update
BEFORE UPDATE ON subject_deletion_assets
BEGIN SELECT RAISE(ABORT, 'Subject deletion evidence is immutable'); END;

CREATE TRIGGER trg_subject_deletion_subject_deletion_assets_delete
BEFORE DELETE ON subject_deletion_assets
BEGIN SELECT RAISE(ABORT, 'Subject deletion evidence is immutable'); END;

CREATE TRIGGER trg_subject_deletion_subject_reinstallations_update
BEFORE UPDATE ON subject_reinstallations
BEGIN SELECT RAISE(ABORT, 'Subject deletion evidence is immutable'); END;

CREATE TRIGGER trg_subject_deletion_subject_reinstallations_delete
BEFORE DELETE ON subject_reinstallations
BEGIN SELECT RAISE(ABORT, 'Subject deletion evidence is immutable'); END;

UPDATE schema_version SET version = 53 WHERE version = 52;
