package au.edu.eq.questionbank.service.workpackage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

import au.edu.eq.questionbank.repository.identity.SqliteExamAssignmentGraphReader;
import au.edu.eq.questionbank.repository.identity.SqlitePortableContentRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.service.workpackage.SubjectImportApprovalPlan.Key;

/**
 * Verifies that an installed Exam graph exactly matches its issued baseline.
 */
final class AssignmentBaselineVerifier {

	private AssignmentBaselineVerifier() {
	}

	static String describeMismatch(ExchangeRecord expected, ExchangeRecord actual) {
		var expectedValues = expected.values();
		var actualValues = actual.values();
		var fields = new TreeSet<String>();
		expectedValues.fieldNames().forEachRemaining(fields::add);
		actualValues.fieldNames().forEachRemaining(fields::add);
		fields.removeIf(field -> Objects.equals(expectedValues.get(field), actualValues.get(field)));
		return "Existing contributor record differs from the issued baseline: " + expected.recordType() + ":"
				+ expected.recordId() + "; differing fields: " + (fields.isEmpty() ? "none" : String.join(", ", fields))
				+ "; local revision: " + actual.revisionId() + "; issued revision: " + expected.revisionId() + ".";
	}

	static void requireComplete(Connection connection, SqliteDatabase database, long subjectId, long examId,
			List<ExchangeRecord> expected) throws SQLException {
		Map<Key, ExchangeRecord> actual = readCurrentRecords(connection, database, subjectId, examId);
		Map<Key, ExchangeRecord> required = index(expected);
		if (!required.keySet().equals(actual.keySet())) {
			throw new SQLException("Installed Exam graph has missing or unexpected records");
		}
		for (Key key : required.keySet()) {
			if (!required.get(key).equals(actual.get(key))) {
				throw new SQLException("Installed Exam differs from authoritative baseline: " + key);
			}
		}
	}

	private static Map<Key, ExchangeRecord> index(List<ExchangeRecord> records) throws SQLException {
		Map<Key, ExchangeRecord> result = new LinkedHashMap<>();
		for (ExchangeRecord record : records) {
			Key key = SubjectImportApprovalPlan.recordKey(record.recordType(), record.recordId());
			if (result.putIfAbsent(key, record) != null) {
				throw new SQLException("Duplicate portable record: " + key);
			}
		}
		return result;
	}

	private static Map<Key, ExchangeRecord> readCurrentRecords(Connection connection, SqliteDatabase database,
			long subjectId, long examId) throws SQLException {
		var graph = SqliteExamAssignmentGraphReader.readInTransaction(connection, subjectId, examId);
		var content = new SqlitePortableContentRepository(database);
		List<ExchangeRecord> records = new ArrayList<>();
		for (EntityType type : EntityType.values()) {
			for (long localId : graph.ids(type)) {
				records.add(content.snapshot(connection, type, localId).record());
			}
		}
		return index(records);
	}
}
