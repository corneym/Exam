package au.edu.eq.questionbank.ui;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;

import au.edu.eq.questionbank.service.workpackage.ExamWorkAssetIndex;
import au.edu.eq.questionbank.service.workpackage.ExchangeRecord;
import au.edu.eq.questionbank.service.workpackage.SubjectRefreshChangeClassifier.AssetChange;
import au.edu.eq.questionbank.service.workpackage.SubjectRefreshChangeClassifier.ChangeKind;
import au.edu.eq.questionbank.service.workpackage.SubjectRefreshChangeClassifier.RecordChange;
import au.edu.eq.questionbank.service.workpackage.SubjectRefreshChangeClassifier.RecordKey;
import au.edu.eq.questionbank.service.workpackage.SubjectSnapshotIntakePreview;

/**
 * Builds a human-readable, immutable presentation of an authoritative Subject
 * refresh comparison without modifying its approval evidence.
 */
final class SubjectRefreshReviewModel {

	private SubjectRefreshReviewModel() {
	}

	/**
	 * Converts the complete normalised comparison and validated asset indexes into
	 * summary and detail rows.
	 *
	 * @param review exact comparison and associated asset ownership evidence
	 * @return immutable presentation of the changed content
	 */
	static Preview build(SubjectSnapshotIntakePreview.RefreshReview review) {
		Objects.requireNonNull(review, "review");
		var recordChanges = review.plan().recordChanges();
		var assetChanges = review.plan().assetChanges();

		// Unchanged records are required to resolve the parents of changed records.
		// Separate graphs preserve identities and labels for removed hierarchies.
		Graph before = new Graph(recordChanges.stream().map(RecordChange::current).filter(Objects::nonNull).toList(),
				review.currentAssets());
		Graph after = new Graph(recordChanges.stream().map(RecordChange::incoming).filter(Objects::nonNull).toList(),
				review.incomingAssets());
		List<Detail> details = new ArrayList<>();
		for (RecordChange change : recordChanges) {
			if (change.kind() == ChangeKind.UNCHANGED) {
				continue;
			}
			Graph graph = change.kind() == ChangeKind.REMOVE ? before : after;
			ExchangeRecord record = change.kind() == ChangeKind.REMOVE ? change.current() : change.incoming();
			String description = switch (change.kind()) {
			case UPDATE -> describeUpdate(change, before, after);
			case REVISION_ONLY -> "Authoritative revision changed; content is unchanged";
			default -> "";
			};
			details.add(new Detail(category(record.recordType()), graph.context(record), graph.item(record),
					change.kind(), description));
		}
		for (AssetChange change : assetChanges) {
			if (change.kind() == ChangeKind.UNCHANGED) {
				continue;
			}
			Graph graph = change.kind() == ChangeKind.REMOVE ? before : after;
			AssetLabel label = graph.assetLabel(change.managedPath());
			String description = switch (change.kind()) {
			case ADD -> "New asset";
			case UPDATE -> "File content replaced";
			case REMOVE -> "Asset absent from incoming snapshot";
			default -> "";
			};
			details.add(new Detail("Assets", label.context(), label.item(), change.kind(), description));
		}
		details.sort(Comparator.comparing(Detail::context).thenComparing(Detail::item).thenComparing(Detail::kind)
				.thenComparing(Detail::description));
		List<Summary> summaries = new ArrayList<>();
		for (String category : List.of("Exams", "Booklets", "Questions", "Answers", "Curriculum", "Other records",
				"Assets")) {
			List<Detail> matching = details.stream().filter(detail -> category.equals(detail.category())).toList();
			if (!matching.isEmpty()) {
				summaries.add(summarise(category, matching));
			}
		}
		summaries.add(summarise("Total changes", details));
		return new Preview(summaries, details);
	}

	private static String category(String type) {
		return switch (type) {
		case "EXAM" -> "Exams";
		case "EXAM_BOOKLET" -> "Booklets";
		case "QUESTION" -> "Questions";
		case "ANSWER" -> "Answers";
		case "SYLLABUS_VERSION", "CURRICULUM_NODE", "CURRICULUM_MAPPING" -> "Curriculum";
		default -> "Other records";
		};
	}

	private static long count(List<Detail> details, ChangeKind kind) {
		return details.stream().filter(detail -> detail.kind() == kind).count();
	}

	private static String describeUpdate(RecordChange change, Graph before, Graph after) {
		JsonNode current = change.current().values();
		JsonNode incoming = change.incoming().values();
		Set<String> fields = new TreeSet<>();
		current.fieldNames().forEachRemaining(fields::add);
		incoming.fieldNames().forEachRemaining(fields::add);
		Set<String> descriptions = new LinkedHashSet<>();
		String previousContext = before.context(change.current());
		String incomingContext = after.context(change.incoming());
		String previousItem = before.item(change.current());
		String incomingItem = after.item(change.incoming());
		if (!previousContext.equals(incomingContext)) {
			descriptions.add("Previous location: " + previousContext);
		}
		if (!previousItem.equals(incomingItem)) {
			descriptions.add("Previously: " + previousItem);
		}
		for (String field : fields) {
			JsonNode previous = current.get(field);
			JsonNode replacement = incoming.get(field);
			if (Objects.equals(previous, replacement)) {
				continue;
			}
			String label = fieldLabel(field);
			if ("classification_node_id".equals(field)) {
				ExchangeRecord previousNode = before.reference(previous, "CURRICULUM_NODE");
				ExchangeRecord replacementNode = after.reference(replacement, "CURRICULUM_NODE");
				descriptions.add(label + ": " + before.curriculumLabel(previousNode) + " → "
						+ after.curriculumLabel(replacementNode));
			} else if (field.endsWith("_id") || field.contains("sha256") || field.endsWith("_text")
					|| !isReadableScalar(previous) || !isReadableScalar(replacement)) {

				// Do not expose raw relationship identifiers, binary fingerprints,
				// full captured text or nested portable record structures.
				descriptions.add(label + " changed");
			} else {
				descriptions.add(label + ": " + displayValue(previous) + " → " + displayValue(replacement));
			}
		}
		return descriptions.isEmpty() ? "Authoritative content corrected" : String.join("; ", descriptions);
	}

	private static String displayValue(JsonNode value) {
		if (value == null || value.isNull()) {
			return "Not specified";
		}
		if (value.isBoolean()) {
			return value.asBoolean() ? "Yes" : "No";
		}
		String text = value.asText();
		if (text.isBlank()) {
			return "Not specified";
		}
		return text.replace('\n', ' ').replace('\r', ' ');
	}

	private static String fieldLabel(String field) {
		return switch (field) {
		case "classification_node_id" -> "Descriptor classification";
		case "content_sha256" -> "File content";
		case "image_sha256" -> "Image content";
		case "question_content_parts", "question_regions" -> "Question content";
		case "question_images" -> "Question images";
		case "answer_regions" -> "Answer content";
		case "shared_question_context_regions", "shared_question_context_images",
				"shared_question_context_content_parts" ->
			"Shared context content";
		case "question_output_exclusions" -> "Revision output applicability";
		case "booklet_applicability_reviews" -> "Booklet applicability review";
		case "curriculum_mapping_reviews" -> "Curriculum mapping review";
		case "pending_mcq_shared_context_id" -> "Pending MCQ shared context";
		case "source_pdf_path", "relative_path" -> "File location";
		default -> humanise(field.endsWith("_id") ? field.substring(0, field.length() - 3) : field);
		};
	}

	private static String humanise(String text) {
		String result = text.toLowerCase(Locale.ROOT).replace('_', ' ');
		return Character.toUpperCase(result.charAt(0)) + result.substring(1);
	}

	private static boolean isReadableScalar(JsonNode value) {
		if (value == null || value.isNull()) {
			return true;
		}
		if (!value.isValueNode()) {
			return false;
		}
		String text = value.asText();
		return text.length() <= 120 && !text.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
				&& !text.matches("(?i)[0-9a-f]{64}");
	}

	private static String operationLabel(ChangeKind kind) {
		return switch (kind) {
		case ADD -> "Added";
		case UPDATE -> "Corrected";
		case REMOVE -> "Removed";
		case REVISION_ONLY -> "Revision updated";
		case UNCHANGED -> "Unchanged";
		};
	}

	private static Summary summarise(String category, List<Detail> details) {
		return new Summary(category, count(details, ChangeKind.ADD), count(details, ChangeKind.UPDATE),
				count(details, ChangeKind.REMOVE), count(details, ChangeKind.REVISION_ONLY));
	}

	/**
	 * One changed record or managed asset.
	 */
	record Detail(String category, String context, String item, ChangeKind kind, String description) {
	}

	/**
	 * Immutable presentation of the complete changed-content comparison.
	 */
	record Preview(List<Summary> summaries, List<Detail> details) {

		Preview {
			summaries = List.copyOf(summaries);
			details = List.copyOf(details);
		}

		String detailText() {
			if (details.isEmpty()) {
				return "No changes to Subject content.\n\n" + "Approval will advance the accepted snapshot evidence "
						+ "without modifying existing records or asset bytes.";
			}
			StringBuilder text = new StringBuilder();
			String previousContext = null;

			// Adjacent changes are grouped beneath their domain location.
			for (Detail detail : details) {
				if (!detail.context().equals(previousContext)) {
					if (previousContext != null) {
						text.append('\n');
					}
					text.append(detail.context()).append('\n');
					previousContext = detail.context();
				}
				text.append("    ").append(operationLabel(detail.kind())).append(": ").append(detail.item());
				if (!detail.description().isBlank()) {
					text.append(" — ").append(detail.description());
				}
				text.append('\n');
			}
			return text.toString();
		}

		boolean hasRemovals() {
			return details.stream().anyMatch(detail -> detail.kind() == ChangeKind.REMOVE);
		}

		boolean hasRevisionOnlyChanges() {
			return details.stream().anyMatch(detail -> detail.kind() == ChangeKind.REVISION_ONLY);
		}
	}

	/**
	 * Counts individual changes within one presentation category.
	 */
	record Summary(String category, long added, long corrected, long removed, long revisionOnly) {
	}

	/**
	 * Human-readable identity of an asset and its domain context.
	 */
	private record AssetLabel(String context, String item) {
	}

	/**
	 * Read-only relationship and asset ownership index for one side of the
	 * comparison.
	 */
	private static final class Graph {

		private final Map<String, List<ExchangeRecord>> assetOwners = new HashMap<>();
		private final Map<RecordKey, List<String>> ownerPaths = new HashMap<>();
		private final Map<RecordKey, ExchangeRecord> records = new HashMap<>();
		private final Map<UUID, List<ExchangeRecord>> sourceUses = new HashMap<>();

		private Graph(List<ExchangeRecord> source, ExamWorkAssetIndex assets) {
			for (ExchangeRecord record : source) {
				records.put(new RecordKey(record.recordType(), record.recordId()), record);
			}

			// File paths and their ownership come from the validated asset index,
			// not from portable record values, which deliberately omit paths.
			for (var asset : assets.references()) {
				if (asset.ownerType() == null) {
					continue;
				}
				RecordKey key = new RecordKey(asset.ownerType(), asset.ownerId());
				ExchangeRecord owner = records.get(key);
				if (owner != null) {
					assetOwners.computeIfAbsent(asset.managedPath(), _ -> new ArrayList<>()).add(owner);
					ownerPaths.computeIfAbsent(key, _ -> new ArrayList<>()).add(asset.managedPath());
				}
			}

			// A source PDF can be shared by several Booklets or Answer files.
			for (ExchangeRecord record : source) {
				if ("EXAM_BOOKLET".equals(record.recordType()) || "ANSWER_FILE".equals(record.recordType())) {
					ExchangeRecord document = reference(record, "source_document_id", "SOURCE_DOCUMENT");
					if (document != null) {
						sourceUses.computeIfAbsent(document.recordId(), _ -> new ArrayList<>()).add(record);
					}
				}
			}
		}

		private AssetLabel assetLabel(String path) {
			List<ExchangeRecord> owners = assetOwners.getOrDefault(path, List.of());
			String embeddedMarker = "/exams/_examwork_embedded/";
			if (path.contains(embeddedMarker)) {

				// Use the validated owner, not a guessed owner from a filename.
				if (owners.isEmpty()) {
					return new AssetLabel("Other managed assets", "Embedded image (owner unavailable)");
				}
				ExchangeRecord owner = owners.getFirst();
				String label = item(owner);
				if ("SHARED_QUESTION_CONTEXT".equals(owner.recordType())) {
					String name = fileName(path);
					String prefix = owner.recordId() + "-";
					if (name.startsWith(prefix)) {
						String order = name.substring(prefix.length()).replaceFirst("\\.png$", "");
						label += " — image " + order;
					}
				}
				return new AssetLabel(context(owner), label);
			}
			if (!owners.isEmpty()) {
				String context = String.join("; ", owners.stream().map(this::context).distinct().sorted().toList());
				String role = owners.stream().allMatch(owner -> "SYLLABUS_VERSION".equals(owner.recordType()))
						? "Syllabus PDF"
						: "Source PDF";
				return new AssetLabel(context, role + " — " + fileName(path));
			}

			// Retained managed files may have no owning domain record.
			// Preserve their relative paths without inventing ownership.
			return new AssetLabel("Other managed assets", "File — " + path);
		}

		private String context(ExchangeRecord record) {
			if (record == null) {
				return "Subject-wide";
			}
			return switch (record.recordType()) {
			case "EXAM" -> examLabel(record);
			case "EXAM_BOOKLET" -> context(reference(record, "exam_id", "EXAM")) + " / "
					+ field(record, "booklet_name", "Unnamed Booklet");
			case "QUESTION", "SOURCE_QUESTION", "SHARED_QUESTION_CONTEXT" ->
				context(reference(record, "booklet_id", "EXAM_BOOKLET"));
			case "ANSWER", "QUESTION_IMAGE" -> context(reference(record, "question_id", "QUESTION"));
			case "ANSWER_FILE" -> context(reference(record, "exam_id", "EXAM"));
			case "SOURCE_DOCUMENT" -> sourceDocumentContext(record);
			case "SYLLABUS_VERSION" -> "Curriculum / " + field(record, "syllabus_name", "Syllabus");
			case "CURRICULUM_NODE" -> context(reference(record, "syllabus_version_id", "SYLLABUS_VERSION"));
			case "CURRICULUM_MAPPING" -> "Curriculum mappings";
			case "EXAM_PROVIDER" -> "Examination providers";
			default -> "Subject-wide";
			};
		}

		private String curriculumLabel(ExchangeRecord record) {
			if (record == null) {
				return "Not specified";
			}
			ExchangeRecord syllabus = reference(record, "syllabus_version_id", "SYLLABUS_VERSION");
			return field(syllabus, "syllabus_name", "Syllabus") + " / "
					+ field(record, "curriculum_code", "Curriculum item") + " — "
					+ field(record, "curriculum_name", "Unnamed curriculum item");
		}

		private String examLabel(ExchangeRecord record) {
			ExchangeRecord provider = reference(record, "provider_id", "EXAM_PROVIDER");
			return field(provider, "provider_name", "Unknown provider") + " "
					+ field(record, "exam_year", "Unknown year") + " — " + field(record, "exam_name", "Unnamed Exam");
		}

		private String field(ExchangeRecord record, String field, String fallback) {
			if (record == null) {
				return fallback;
			}
			String value = record.values().path(field).asText("");
			return value.isBlank() ? fallback : value;
		}

		private String fileName(String path) {
			return path.substring(path.lastIndexOf('/') + 1);
		}

		private String item(ExchangeRecord record) {
			if (record == null) {
				return "Unknown item";
			}
			return switch (record.recordType()) {
			case "SUBJECT" -> field(record, "subject_name", "Subject");
			case "EXAM_PROVIDER" -> field(record, "provider_name", "Examination provider");
			case "EXAM" -> examLabel(record);
			case "EXAM_BOOKLET" -> "Booklet " + field(record, "booklet_name", "Unnamed");
			case "QUESTION" -> questionLabel(record);
			case "ANSWER" -> questionLabel(reference(record, "question_id", "QUESTION")) + " — Answer";
			case "QUESTION_IMAGE" -> questionLabel(reference(record, "question_id", "QUESTION")) + " — Question image";
			case "SOURCE_QUESTION" -> "Source Question " + field(record, "source_question_code", "Unknown");
			case "SHARED_QUESTION_CONTEXT" -> "Shared context — " + field(record, "context_label", "Unnamed");
			case "ANSWER_FILE" -> "Answer file — " + field(record, "answer_file_name", "Unnamed");
			case "SOURCE_DOCUMENT" -> sourceDocumentItem(record);
			case "SYLLABUS_VERSION" -> field(record, "syllabus_name", "Syllabus");
			case "CURRICULUM_NODE" -> field(record, "curriculum_code", "Curriculum item") + " — "
					+ field(record, "curriculum_name", "Unnamed");
			case "CURRICULUM_MAPPING" -> curriculumLabel(reference(record, "source_node_id", "CURRICULUM_NODE")) + " → "
					+ curriculumLabel(reference(record, "target_node_id", "CURRICULUM_NODE"));
			default -> humanise(record.recordType());
			};
		}

		private String questionLabel(ExchangeRecord question) {
			return "Question " + field(question, "question_code", "Unknown");
		}

		private ExchangeRecord reference(ExchangeRecord owner, String field, String type) {
			return owner == null ? null : reference(owner.values().get(field), type);
		}

		private ExchangeRecord reference(JsonNode value, String type) {
			if (value == null || !value.isTextual()) {
				return null;
			}
			try {
				return records.get(new RecordKey(type, UUID.fromString(value.asText())));
			} catch (IllegalArgumentException ignored) {
				return null;
			}
		}

		private String sourceDocumentContext(ExchangeRecord record) {
			List<ExchangeRecord> uses = sourceUses.getOrDefault(record.recordId(), List.of());
			if (uses.isEmpty()) {
				return "Subject files";
			}
			return String.join("; ", uses.stream().map(this::context).distinct().sorted().toList());
		}

		private String sourceDocumentItem(ExchangeRecord record) {
			RecordKey key = new RecordKey(record.recordType(), record.recordId());
			List<String> names = ownerPaths.getOrDefault(key, List.of()).stream().map(this::fileName).distinct()
					.sorted().toList();
			return names.isEmpty() ? "Source PDF" : "Source PDF — " + String.join(", ", names);
		}
	}
}
