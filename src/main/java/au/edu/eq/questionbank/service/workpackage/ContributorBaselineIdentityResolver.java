package au.edu.eq.questionbank.service.workpackage;

import au.edu.eq.questionbank.diagnostics.DashboardPerformanceScope;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;

/**
 * Resolves immutable issued identities to this installation's local IDs.
 * Membership protects general editing; it does not decide whether an initially
 * empty issued Question may receive content through the dedicated capture path.
 * No baseline or identity result is cached.
 */
public final class ContributorBaselineIdentityResolver {

	private final SqliteDatabase database;
	private final SqliteContributorAssignmentSessionRepository contributorAssignments;

	/**
	 * Creates a resolver for one installation.
	 *
	 * @param database installation database
	 * @throws NullPointerException if database is null
	 */
	public ContributorBaselineIdentityResolver(SqliteDatabase database) {
		this.database = Objects.requireNonNull(database, "database");
		contributorAssignments = new SqliteContributorAssignmentSessionRepository(database);
	}

	/**
	 * Loads issued identities and projects them into the installation's identity
	 * namespace before finding local records of the requested type.
	 *
	 * @param assignmentId installed assignment identity
	 * @param type         entity type to resolve
	 * @return unmodifiable set of matching local IDs
	 * @throws SQLException         if assignment or identity persistence cannot be
	 *                              read
	 * @throws IOException          if baseline records cannot be decoded
	 * @throws NullPointerException if either argument is null
	 */
	public Set<Long> resolve(UUID assignmentId, EntityType type) throws SQLException, IOException {
		Objects.requireNonNull(assignmentId, "assignmentId");
		Objects.requireNonNull(type, "type");
		byte[] baseline = contributorAssignments.readBaseline(assignmentId).records();
		List<ExchangeRecord> records;
		try (var diagnostic = DashboardPerformanceScope.start("dashboard.baseline.decode")) {
			records = new ExamWorkJsonlCodec().readRecords(new ByteArrayInputStream(baseline));
			diagnostic.resultCount(records.size());
		}
		var session = contributorAssignments.find(assignmentId)
				.orElseThrow(() -> new SQLException("Assignment session is missing"));
		try (var diagnostic = DashboardPerformanceScope.start("dashboard.baseline.projection");
				var connection = database.openConnection()) {
			records = new AssignmentIdentityProjection(connection, session.masterInstallationId(), records)
					.canonicalRecords(records);
		}
		Set<UUID> canonicalIds = records.stream().filter(record -> type.name().equals(record.recordType()))
				.map(ExchangeRecord::recordId).collect(Collectors.toUnmodifiableSet());
		return new SqlitePortableIdentityRepository(database).findAllByLocalId(type).entrySet().stream()
				.filter(entry -> canonicalIds.contains(entry.getValue().portableId())).map(Map.Entry::getKey)
				.collect(Collectors.toUnmodifiableSet());
	}
}
