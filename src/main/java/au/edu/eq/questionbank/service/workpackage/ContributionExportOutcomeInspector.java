package au.edu.eq.questionbank.service.workpackage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;

/**
 * Classifies the durable outcome of one attempted Contribution export.
 *
 * <p>
 * Classification is read-only. It distinguishes an unpublished attempt,
 * unresolved publication, terminal publication awaiting database disposal,
 * terminal publication awaiting managed-file cleanup, and complete disposal.
 */
public final class ContributionExportOutcomeInspector {

	private final SqliteDatabase database;
	private final ManagedDataLayout layout;

	/**
	 * Creates an outcome inspector for one contributor installation.
	 *
	 * @param database contributor's initialised SQLite database
	 * @param layout   contributor's managed-data layout
	 * @throws NullPointerException if either argument is null
	 */
	public ContributionExportOutcomeInspector(SqliteDatabase database, ManagedDataLayout layout) {
		this.database = Objects.requireNonNull(database, "database");
		this.layout = Objects.requireNonNull(layout, "layout");
	}

	/**
	 * Reads the durable publication and disposal state for an export attempt.
	 *
	 * <p>
	 * The selected destination is returned only when its current bytes match the
	 * durable archive digest. A missing, moved or modified file therefore never
	 * masquerades as the retained published archive.
	 *
	 * @param assignmentId assignment whose final Contribution was attempted
	 * @param destination  destination selected for that attempt
	 * @return durable outcome and any authenticated archive location
	 * @throws IOException          if an existing candidate archive cannot be read
	 * @throws SQLException         if durable evidence cannot be read or is invalid
	 * @throws NullPointerException if either argument is null
	 */
	public Outcome inspect(UUID assignmentId, Path destination) throws IOException, SQLException {
		Objects.requireNonNull(assignmentId, "assignmentId");
		Path target = Objects.requireNonNull(destination, "destination").toAbsolutePath().normalize();
		var published = new SqliteContributionReturnLedger(database).findLatest(assignmentId);
		if (published.isPresent()) {
			Optional<Path> archive = authenticatedArchive(target, published.orElseThrow().archiveSha256());
			String disposalState = readDisposalState(assignmentId);
			if (disposalState == null || disposalState.equals("PLANNED")) {
				return new Outcome(State.PUBLISHED_DATABASE_DISPOSAL_REQUIRED, archive);
			}
			if (disposalState.equals("DATABASE_RELEASED")) {
				return new Outcome(State.PUBLISHED_MANAGED_FILE_CLEANUP_REQUIRED, archive);
			}
			if (disposalState.equals("VERIFIED")) {
				return new Outcome(State.COMPLETED, archive);
			}
			throw new SQLException("Unknown contributor corpus disposal state: " + disposalState);
		}
		var attempt = new ContributionPublicationJournal(database, layout).find(assignmentId);
		if (attempt.isEmpty() || attempt.orElseThrow().state() == ContributionPublicationJournal.State.PREPARED) {
			return new Outcome(State.PUBLICATION_FAILED, Optional.empty());
		}
		ContributionPublicationJournal.Attempt unresolved = attempt.orElseThrow();
		Optional<Path> archive = target.toString().equals(unresolved.destinationPath())
				? authenticatedArchive(target, unresolved.archiveSha256())
				: Optional.empty();
		return new Outcome(State.PUBLICATION_UNCERTAIN, archive);
	}

	private Optional<Path> authenticatedArchive(Path candidate, String expectedSha256) throws IOException {
		if (!Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
			return Optional.empty();
		}
		return expectedSha256.equals(sha256(candidate)) ? Optional.of(candidate) : Optional.empty();
	}

	private String readDisposalState(UUID assignmentId) throws SQLException {
		try (Connection connection = database.openConnection();
				PreparedStatement statement = connection.prepareStatement("""
						SELECT state
						FROM corpus_disposal_operations
						WHERE policy = 'CONTRIBUTOR_ASSIGNMENT'
						  AND policy_version = 1
						  AND scope_id = ?
						""")) {
			statement.setString(1, assignmentId.toString());
			try (ResultSet result = statement.executeQuery()) {
				if (!result.next()) {
					return null;
				}
				String state = result.getString("state");
				if (result.next()) {
					throw new SQLException("Duplicate contributor corpus disposal operation");
				}
				return state;
			}
		}
	}

	private String sha256(Path path) throws IOException {
		MessageDigest digest;
		try {
			digest = MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException failure) {
			throw new IllegalStateException("SHA-256 is unavailable", failure);
		}
		try (InputStream input = Files.newInputStream(path)) {
			byte[] buffer = new byte[8192];
			for (int count; (count = input.read(buffer)) != -1;) {
				digest.update(buffer, 0, count);
			}
		}
		return HexFormat.of().formatHex(digest.digest());
	}

	/** Durable Contribution publication and disposal outcome. */
	public enum State {
		/** Publication did not begin or was safely cancelled. */
		PUBLICATION_FAILED,
		/** Publication may have begun but terminal evidence is not yet durable. */
		PUBLICATION_UNCERTAIN,
		/** Publication is durable but the live database corpus remains. */
		PUBLISHED_DATABASE_DISPOSAL_REQUIRED,
		/** Database disposal is durable but managed-file cleanup remains. */
		PUBLISHED_MANAGED_FILE_CLEANUP_REQUIRED,
		/** Publication and contributor-corpus disposal are complete. */
		COMPLETED
	}

	/**
	 * One classified export outcome.
	 *
	 * @param state       durable lifecycle state
	 * @param archivePath authenticated current archive location, when available
	 */
	public record Outcome(State state, Optional<Path> archivePath) {

		/**
		 * Validates and defensively normalises an outcome.
		 *
		 * @throws NullPointerException if a required value is null
		 */
		public Outcome {
			Objects.requireNonNull(state, "state");
			archivePath = Objects.requireNonNull(archivePath, "archivePath")
					.map(path -> path.toAbsolutePath().normalize());
		}
	}
}
