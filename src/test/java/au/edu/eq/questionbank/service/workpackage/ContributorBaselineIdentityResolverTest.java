package au.edu.eq.questionbank.service.workpackage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableAliasRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;

class ContributorBaselineIdentityResolverTest {

	@TempDir
	Path directory;

	@Test
	void resolvesIssuedQuestionsSeparatelyFromAnswersWithoutChangingBaseline() throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory);
		var db = fixture.contributorDatabase();
		var sessions = new SqliteContributorAssignmentSessionRepository(db);
		var before = sessions.readBaseline(fixture.assignment());
		var resolver = new ContributorBaselineIdentityResolver(db);
		var expected = new SqliteQuestionRepository(db).findAll().stream().map(q -> q.getId())
				.collect(Collectors.toSet());
		assertEquals(expected, resolver.resolve(fixture.assignment(), EntityType.QUESTION));
		assertEquals(Set.of(), resolver.resolve(fixture.assignment(), EntityType.ANSWER));
		assertThrows(UnsupportedOperationException.class,
				() -> resolver.resolve(fixture.assignment(), EntityType.QUESTION).clear());
		var after = sessions.readBaseline(fixture.assignment());
		assertArrayEquals(before.records(), after.records());
		assertArrayEquals(before.assets(), after.assets());
		assertThrows(SQLException.class, () -> resolver.resolve(UUID.randomUUID(), EntityType.QUESTION));
	}

	@Test
	void resolvesCoordinatorAliasesBeforeLookingUpLocalQuestionIds() throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory);
		var db = fixture.contributorDatabase();
		var sessions = new SqliteContributorAssignmentSessionRepository(db);
		var original = sessions.readBaseline(fixture.assignment());
		long localId = LegacyAssignmentCaptureFixture.question(db, "6").getId();
		UUID canonicalId = new SqlitePortableIdentityRepository(db).findByLocalId(EntityType.QUESTION, localId)
				.orElseThrow().portableId();
		UUID issuedId = UUID.randomUUID();
		UUID origin = sessions.find(fixture.assignment()).orElseThrow().masterInstallationId();
		new SqlitePortableAliasRepository(db).approveAlias(origin, EntityType.QUESTION, issuedId, canonicalId,
				"Synthetic previously reconciled coordinator identity");
		var codec = new ExamWorkJsonlCodec();
		var records = codec.readRecords(new ByteArrayInputStream(original.records())).stream()
				.map(record -> record.recordType().equals("QUESTION") && record.recordId().equals(canonicalId)
						? new ExchangeRecord(record.recordVersion(), record.recordType(), issuedId, record.revisionId(),
								record.baselineRevisionId(), record.values())
						: record)
				.toList();
		var bytes = new ByteArrayOutputStream();
		codec.writeRecords(records, bytes);
		replaceBaseline(db, bytes.toByteArray());
		assertTrue(new ContributorBaselineIdentityResolver(db).resolve(fixture.assignment(), EntityType.QUESTION)
				.contains(localId));
		assertArrayEquals(bytes.toByteArray(), sessions.readBaseline(fixture.assignment()).records());
	}

	@Test
	void malformedBaselineCannotBecomeAnEmptyPermissionSet() throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory);
		replaceBaseline(fixture.contributorDatabase(), "not JSON\n".getBytes(StandardCharsets.UTF_8));
		var resolver = new ContributorBaselineIdentityResolver(fixture.contributorDatabase());
		assertThrows(IOException.class, () -> resolver.resolve(fixture.assignment(), EntityType.QUESTION));
	}

	private void replaceBaseline(SqliteDatabase database, byte[] records) throws Exception {

		// Corrupt or re-identify only the disposable fixture, with an internally
		// matching digest so decoding/projection is actually exercised.
		try (var connection = database.openConnection();
				var statement = connection.prepareStatement(
						"UPDATE contributor_assignment_sessions SET baseline_records = ?, records_sha256 = ?")) {
			try (var fault = connection.createStatement()) {
				fault.execute("DROP TRIGGER trg_contributor_assignment_session_no_update");
			}
			statement.setBytes(1, records);
			statement.setString(2, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(records)));
			assertEquals(1, statement.executeUpdate());
		}
	}
}
