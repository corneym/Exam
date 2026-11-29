package au.edu.eq.questionbank.service.workpackage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import au.edu.eq.questionbank.repository.identity.SqlitePortableAliasRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.service.workpackage.SubjectRefreshChangeClassifier.RecordKey;

/**
 * Operation-local views of immutable issued assignment evidence in the local
 * canonical namespace, and of current work in the issuing Coordinator's
 * namespace. Uses approved origin aliases and the existing refresh normaliser;
 * never writes identities, aliases or baseline evidence.
 */
public final class AssignmentIdentityProjection {

	private final Map<RecordKey, UUID> canonical;
	private final Map<RecordKey, UUID> issued;
	private final SubjectRefreshIdentityNormaliser normaliser = new SubjectRefreshIdentityNormaliser();

	/**
	 * Resolves an issued baseline through the existing origin alias ledger.
	 *
	 * @param connection open connection containing the relevant identities
	 * @param origin     issuing Coordinator installation
	 * @param baseline   immutable issued baseline records
	 * @throws SQLException           if identities conflict or resolution fails
	 * @throws PackageFormatException if the baseline contains ambiguous identities
	 */
	public AssignmentIdentityProjection(Connection connection, UUID origin, List<ExchangeRecord> baseline)
			throws SQLException, PackageFormatException {
		Map<RecordKey, UUID> forward = new HashMap<>();
		Map<RecordKey, UUID> reverse = new HashMap<>();
		for (ExchangeRecord record : baseline) {
			UUID target = SqlitePortableAliasRepository.resolveCanonicalId(connection, origin,
					EntityType.valueOf(record.recordType()), record.recordId());
			if (forward.put(new RecordKey(record.recordType(), record.recordId()), target) != null
					|| reverse.put(new RecordKey(record.recordType(), target), record.recordId()) != null) {
				throw new PackageFormatException("Assignment identities are not one-to-one");
			}
		}
		canonical = Map.copyOf(forward);
		issued = Map.copyOf(reverse);
	}

	/**
	 * Projects issued records and all recognised relationships for local
	 * comparison.
	 *
	 * @param records issued baseline records
	 * @return canonical comparison view preserving revisions and content
	 * @throws PackageFormatException if the record graph is inconsistent
	 */
	public List<ExchangeRecord> canonicalRecords(List<ExchangeRecord> records) throws PackageFormatException {
		return normaliser.normalise(records, canonical);
	}

	/**
	 * Projects issued asset owners for comparison with local assets.
	 *
	 * @param assets issued inventory
	 * @return canonical asset inventory
	 * @throws PackageFormatException if ownership or paths are inconsistent
	 */
	public ExamWorkAssetIndex canonicalAssets(ExamWorkAssetIndex assets) throws PackageFormatException {
		return normaliser.normaliseAssets(assets, canonical);
	}

	UUID canonicalId(EntityType type, UUID issuedId) throws PackageFormatException {
		UUID target = canonical.get(new RecordKey(type.name(), issuedId));
		if (target == null) {
			throw new PackageFormatException("Identity is outside the issued assignment baseline");
		}
		return target;
	}

	/**
	 * Projects current local records for delta construction and Contribution
	 * export. Newly captured identities remain unchanged; baseline relationships
	 * return to their issued namespace. Exact revision and content comparison
	 * remains required.
	 *
	 * @param records current canonical graph
	 * @return current records in the issued namespace
	 * @throws PackageFormatException if the graph or identity mapping is
	 *                                inconsistent
	 */
	public List<ExchangeRecord> issuedRecords(List<ExchangeRecord> records) throws PackageFormatException {
		Map<RecordKey, UUID> mappings = new HashMap<>(issued);
		for (ExchangeRecord record : records) {
			mappings.putIfAbsent(new RecordKey(record.recordType(), record.recordId()), record.recordId());
		}

		// Retain the portable reader's canonical JSONL ordering after translation.
		return normaliser.normalise(records, mappings).stream().sorted(
				Comparator.comparing(ExchangeRecord::recordType).thenComparing(record -> record.recordId().toString()))
				.toList();
	}

	/**
	 * Projects current asset owners for the Contribution archive without changing
	 * bytes.
	 *
	 * @param assets current canonical inventory
	 * @return inventory in the issued namespace
	 * @throws PackageFormatException if asset ownership or paths are inconsistent
	 */
	public ExamWorkAssetIndex issuedAssets(ExamWorkAssetIndex assets) throws PackageFormatException {
		Map<RecordKey, UUID> mappings = new HashMap<>(issued);
		for (ExamWorkAssetIndex.Reference reference : assets.references()) {
			if (reference.ownerId() != null) {
				mappings.putIfAbsent(new RecordKey(reference.ownerType(), reference.ownerId()), reference.ownerId());
			}
		}
		return normaliser.normaliseAssets(assets, mappings);
	}
}
