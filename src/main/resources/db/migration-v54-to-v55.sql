-- Permanent Exam deletion; DELETING is transaction-only, cleanup is restartable.
CREATE TABLE exam_deletion_states (
 state TEXT NOT NULL PRIMARY KEY CHECK (state IN ('CLEANUP', 'COMPLETE'))
);
INSERT INTO exam_deletion_states VALUES ('CLEANUP'), ('COMPLETE');
CREATE TABLE exam_deletions (
 operation_id TEXT NOT NULL PRIMARY KEY CHECK (length(operation_id) = 36),
 subject_local_id INTEGER NOT NULL,
 subject_portable_id TEXT NOT NULL CHECK (length(subject_portable_id) = 36),
 subject_name TEXT NOT NULL,
 exam_local_id INTEGER NOT NULL,
 exam_portable_id TEXT NOT NULL CHECK (length(exam_portable_id) = 36),
 exam_directory TEXT NOT NULL,
 backup_path TEXT NOT NULL,
 backup_sha256 TEXT NOT NULL CHECK (length(backup_sha256) = 64 AND backup_sha256 NOT GLOB '*[^0-9a-f]*'),
 deleted_at TEXT NOT NULL,
 state TEXT NOT NULL CHECK (state IN ('DELETING', 'CLEANUP', 'COMPLETE')),
 FOREIGN KEY (state) REFERENCES exam_deletion_states(state) DEFERRABLE INITIALLY DEFERRED
);
CREATE TABLE exam_deletion_entities (
 operation_id TEXT NOT NULL REFERENCES exam_deletions(operation_id),
 entity_type TEXT NOT NULL,
 local_id INTEGER NOT NULL,
 portable_id TEXT NOT NULL,
 revision_id TEXT NOT NULL REFERENCES portable_revision_history(revision_id),
 PRIMARY KEY (operation_id, entity_type, local_id),
 UNIQUE (operation_id, portable_id)
);
CREATE TABLE exam_deletion_assets (
 operation_id TEXT NOT NULL REFERENCES exam_deletions(operation_id),
 relative_path TEXT NOT NULL,
 content_sha256 TEXT NOT NULL CHECK (length(content_sha256) = 64 AND content_sha256 NOT GLOB '*[^0-9a-f]*'),
 PRIMARY KEY (operation_id, relative_path)
);
CREATE TRIGGER trg_exam_deletion_operation_insert BEFORE INSERT ON exam_deletions
WHEN NEW.state <> 'DELETING' OR NOT EXISTS (
 SELECT 1 FROM exams e JOIN subjects s ON s.id = e.subject_id
 JOIN portable_entity_identities i ON i.entity_type = 'EXAM' AND i.local_id = e.id AND i.retired = 0
 JOIN portable_entity_identities si ON si.entity_type = 'SUBJECT' AND si.local_id = s.id AND si.retired = 0
 WHERE e.id = NEW.exam_local_id AND i.portable_id = NEW.exam_portable_id
 AND s.id = NEW.subject_local_id AND s.subject_name = NEW.subject_name AND si.portable_id = NEW.subject_portable_id
 AND NOT EXISTS (SELECT 1 FROM imported_subject_authorities WHERE subject_local_id = s.id)
)
BEGIN SELECT RAISE(ABORT, 'Invalid Exam deletion authority'); END;
CREATE TRIGGER trg_exam_deletion_operation_update BEFORE UPDATE ON exam_deletions
WHEN NEW.operation_id IS NOT OLD.operation_id
 OR NEW.subject_local_id IS NOT OLD.subject_local_id
 OR NEW.subject_portable_id IS NOT OLD.subject_portable_id
 OR NEW.subject_name IS NOT OLD.subject_name
 OR NEW.exam_local_id IS NOT OLD.exam_local_id
 OR NEW.exam_portable_id IS NOT OLD.exam_portable_id
 OR NEW.exam_directory IS NOT OLD.exam_directory
 OR NEW.backup_path IS NOT OLD.backup_path
 OR NEW.backup_sha256 IS NOT OLD.backup_sha256
 OR NEW.deleted_at IS NOT OLD.deleted_at
 OR NOT ((OLD.state = 'DELETING' AND NEW.state = 'CLEANUP') OR (OLD.state = 'CLEANUP' AND NEW.state = 'COMPLETE'))
 OR (NEW.state = 'CLEANUP' AND (NOT EXISTS (
 SELECT 1 FROM portable_entity_retirements WHERE entity_type = 'EXAM' AND portable_id = OLD.exam_portable_id
 ) OR EXISTS (
 SELECT 1 FROM exam_deletion_entities e JOIN portable_entity_identities i ON i.portable_id = e.portable_id
 WHERE e.operation_id = OLD.operation_id)))
BEGIN SELECT RAISE(ABORT, 'Invalid Exam deletion transition'); END;
CREATE TRIGGER trg_exam_deletion_entity_insert BEFORE INSERT ON exam_deletion_entities
WHEN NOT EXISTS (
 SELECT 1 FROM exam_deletions d JOIN portable_entity_identities i
 WHERE d.operation_id = NEW.operation_id AND d.state = 'DELETING'
 AND i.entity_type = NEW.entity_type AND i.local_id = NEW.local_id
 AND i.portable_id = NEW.portable_id AND i.revision_id = NEW.revision_id AND i.retired = 0
)
BEGIN SELECT RAISE(ABORT, 'Invalid Exam deletion inventory'); END;
CREATE TRIGGER trg_exam_deletion_asset_insert BEFORE INSERT ON exam_deletion_assets
WHEN NOT EXISTS (SELECT 1 FROM exam_deletions WHERE operation_id = NEW.operation_id AND state = 'DELETING')
BEGIN SELECT RAISE(ABORT, 'Exam deletion inventory is sealed'); END;
CREATE TRIGGER trg_exam_deletion_exam_deletion_states_insert BEFORE INSERT ON exam_deletion_states
BEGIN SELECT RAISE(ABORT, 'Exam deletion evidence is immutable'); END;
CREATE TRIGGER trg_exam_deletion_exam_deletion_states_update BEFORE UPDATE ON exam_deletion_states
BEGIN SELECT RAISE(ABORT, 'Exam deletion evidence is immutable'); END;
CREATE TRIGGER trg_exam_deletion_exam_deletion_states_delete BEFORE DELETE ON exam_deletion_states
BEGIN SELECT RAISE(ABORT, 'Exam deletion evidence is immutable'); END;
CREATE TRIGGER trg_exam_deletion_exam_deletions_delete BEFORE DELETE ON exam_deletions
BEGIN SELECT RAISE(ABORT, 'Exam deletion evidence is immutable'); END;
CREATE TRIGGER trg_exam_deletion_exam_deletion_entities_update BEFORE UPDATE ON exam_deletion_entities
BEGIN SELECT RAISE(ABORT, 'Exam deletion evidence is immutable'); END;
CREATE TRIGGER trg_exam_deletion_exam_deletion_entities_delete BEFORE DELETE ON exam_deletion_entities
BEGIN SELECT RAISE(ABORT, 'Exam deletion evidence is immutable'); END;
CREATE TRIGGER trg_exam_deletion_exam_deletion_assets_update BEFORE UPDATE ON exam_deletion_assets
BEGIN SELECT RAISE(ABORT, 'Exam deletion evidence is immutable'); END;
CREATE TRIGGER trg_exam_deletion_exam_deletion_assets_delete BEFORE DELETE ON exam_deletion_assets
BEGIN SELECT RAISE(ABORT, 'Exam deletion evidence is immutable'); END;
UPDATE schema_version SET version = 55 WHERE version = 54;

