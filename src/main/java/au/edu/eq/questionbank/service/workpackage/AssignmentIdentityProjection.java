package au.edu.eq.questionbank.service.workpackage;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import au.edu.eq.questionbank.repository.identity.SqlitePortableAliasRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.service.workpackage.SubjectRefreshChangeClassifier.RecordKey;
import au.edu.eq.questionbank.service.workpackage.WorkAssignmentInstallationCoordinator.ProviderReconciliation;

/**
 * Operation-local views of immutable issued assignment evidence in the local
 * canonical namespace, and of current work in the issuing Coordinator's
 * namespace.
 *
 * <p>
 * Uses approved origin aliases and explicitly approved shared Exam Provider
 * revision equivalences. All other record revisions remain unchanged.
 *
 * <p>
 * Never writes identities, aliases, revisions or baseline evidence.
 */
public final class AssignmentIdentityProjection {

	private final Map<RecordKey, UUID> canonical;
	private final Map<RecordKey, UUID> issued;
	private final SubjectRefreshIdentityNormaliser normaliser = new SubjectRefreshIdentityNormaliser();
	private final Map<UUID, ProviderReconciliation> providerEquivalences;

	/**
	 * Resolves an issued baseline through existing origin aliases and approved
	 * shared-provider revision evidence.
	 *
	 * @param connection open connection containing the relevant identities
	 * @param origin     issuing Coordinator installation
	 * @param baseline   immutable issued baseline records
	 * @throws SQLException           if identities conflict or resolution fails
	 * @throws PackageFormatException if the baseline contains ambiguous identities
	 *                                or unapproved provider equivalences
	 */
	public AssignmentIdentityProjection(Connection connection, UUID origin, List<ExchangeRecord> baseline)
			throws SQLException, PackageFormatException {
		Map<RecordKey, UUID> forward = new HashMap<>();
		Map<RecordKey, UUID> reverse = new HashMap<>();
		Map<UUID, ProviderReconciliation> equivalences = new HashMap<>();
		for (ExchangeRecord record : baseline) {
			EntityType type = EntityType.valueOf(record.recordType());
			UUID target = SqlitePortableAliasRepository.resolveCanonicalId(connection, origin, type, record.recordId());
			if (type == EntityType.EXAM_PROVIDER) {
				var match = AssignmentProviderReconciliation.inspect(connection, origin, record, target);
				if (match.requiresApproval()) {
					throw new PackageFormatException("Exam Provider reconciliation requires " + "explicit approval: "
							+ match.equivalence().providerName());
				}
				target = match.canonicalId();
				if (match.equivalence() != null) {
					equivalences.put(record.recordId(), match.equivalence());
				}
			}
			if (forward.put(new RecordKey(record.recordType(), record.recordId()), target) != null
					|| reverse.put(new RecordKey(record.recordType(), target), record.recordId()) != null) {
				throw new PackageFormatException("Assignment identities are not one-to-one");
			}
		}
		canonical = Map.copyOf(forward);
		issued = Map.copyOf(reverse);
		providerEquivalences = Map.copyOf(equivalences);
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

	/**
	 * Projects issued records and recognised relationships for local comparison.
	 *
	 * <p>
	 * Revisions remain unchanged except where an exact shared-provider revision
	 * equivalence has been explicitly approved and verified.
	 *
	 * @param records issued baseline records
	 * @return canonical comparison view
	 * @throws PackageFormatException if the record graph or approved revision
	 *                                evidence is inconsistent
	 */
	public List<ExchangeRecord> canonicalRecords(List<ExchangeRecord> records) throws PackageFormatException {
		List<ExchangeRecord> result = new ArrayList<>();
		for (ExchangeRecord record : normaliser.normalise(records, canonical)) {
			result.add(translateProviderRevision(record, true));
		}
		return List.copyOf(result);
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

	/**
	 * Projects current local records into the issuing Coordinator's namespace for
	 * Contribution construction.
	 *
	 * <p>
	 * Newly captured identities remain unchanged. An approved shared provider must
	 * still match its exact approved canonical revision and content before the
	 * issued revision is reconstructed.
	 *
	 * @param records current canonical graph
	 * @return current records in the issued namespace
	 * @throws PackageFormatException if the graph, identity mapping or approved
	 *                                provider revision is inconsistent
	 */
	public List<ExchangeRecord> issuedRecords(List<ExchangeRecord> records) throws PackageFormatException {
		Map<RecordKey, UUID> mappings = new HashMap<>(issued);
		for (ExchangeRecord record : records) {
			mappings.putIfAbsent(new RecordKey(record.recordType(), record.recordId()), record.recordId());
		}
		List<ExchangeRecord> result = new ArrayList<>();
		for (ExchangeRecord record : normaliser.normalise(records, mappings)) {
			result.add(translateProviderRevision(record, false));
		}

		// Retain canonical JSONL ordering after identity translation.
		result.sort(
				Comparator.comparing(ExchangeRecord::recordType).thenComparing(record -> record.recordId().toString()));
		return List.copyOf(result);
	}

	UUID canonicalId(EntityType type, UUID issuedId) throws PackageFormatException {
		UUID target = canonical.get(new RecordKey(type.name(), issuedId));
		if (target == null) {
			throw new PackageFormatException("Identity is outside the issued assignment baseline");
		}
		return target;
	}

	private ExchangeRecord translateProviderRevision(ExchangeRecord record, boolean toCanonical)
			throws PackageFormatException {
		if (!EntityType.EXAM_PROVIDER.name().equals(record.recordType())) {
			return record;
		}
		for (ProviderReconciliation equivalence : providerEquivalences.values()) {
			UUID targetId = toCanonical ? equivalence.canonicalPortableId() : equivalence.issuedPortableId();
			if (!targetId.equals(record.recordId())) {
				continue;
			}
			UUID expectedRevision = toCanonical ? equivalence.issuedRevisionId() : equivalence.canonicalRevisionId();
			UUID targetRevision = toCanonical ? equivalence.canonicalRevisionId() : equivalence.issuedRevisionId();

			// Only the exact approved pair may be translated. Changed
			// content or revisions are not interchangeable.
			if (!expectedRevision.equals(record.revisionId()) || !equivalence.providerName()
					.equals(AssignmentProviderReconciliation.requireProviderName(record))) {
				throw new PackageFormatException(
						"Exam Provider differs from approved " + "revision equivalence: " + equivalence.providerName());
			}
			return new ExchangeRecord(record.recordVersion(), record.recordType(), record.recordId(), targetRevision,
					record.baselineRevisionId(), record.values());
		}
		return record;
	}
}
