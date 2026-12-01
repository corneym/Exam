package au.edu.eq.questionbank.repository.curriculum;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import au.edu.eq.questionbank.model.CurriculumMapping;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.MappingStatus;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;

/**
 * Seeds historical mapping rows in disposable test databases without inventing
 * review evidence. This is not an alternative application write boundary.
 */
public final class HistoricalCurriculumMappingFixture {

	private HistoricalCurriculumMappingFixture() {
	}

	/**
	 * Inserts only the mapping row, including legacy levels and suggested states
	 * that the active review workflow does not create.
	 *
	 * @param database disposable test database
	 * @param source   historical source node
	 * @param target   target node
	 * @param status   stored mapping state
	 * @return inserted mapping with its persistent identity
	 * @throws SQLException if fixture insertion fails
	 */
	public static CurriculumMapping insertWithoutReview(SqliteDatabase database, CurriculumNode source,
			CurriculumNode target, MappingStatus status) throws SQLException {
		try (Connection connection = database.openConnection();
				PreparedStatement statement = connection.prepareStatement("""
						INSERT INTO curriculum_mappings (source_node_id, target_node_id, mapping_status)
						VALUES (?, ?, ?) RETURNING id
						""")) {
			statement.setLong(1, source.getId());
			statement.setLong(2, target.getId());
			statement.setString(3, status.name());
			try (ResultSet result = statement.executeQuery()) {
				if (!result.next()) {
					throw new SQLException("Historical mapping fixture did not return an id");
				}
				return new CurriculumMapping(result.getLong(1), source, target, status);
			}
		}
	}
}
