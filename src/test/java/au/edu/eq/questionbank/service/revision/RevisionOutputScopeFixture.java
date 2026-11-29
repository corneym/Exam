package au.edu.eq.questionbank.service.revision;

import java.util.function.Function;
import java.util.stream.Collectors;

import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.service.retrieval.QuestionRetrievalService;
import au.edu.eq.questionbank.service.workpackage.ContributorCorpusScope;

/**
 * Explicit ordinary authority for in-memory rendering fixtures, not production
 * wiring.
 */
public final class RevisionOutputScopeFixture {

	private RevisionOutputScopeFixture() {
	}

	/**
	 * Supplies the fixture's own Exam identities without involving application
	 * data.
	 */
	public static Function<Subject, ContributorCorpusScope> forRetrieval(QuestionRetrievalService retrieval) {
		return subject -> new ContributorCorpusScope(subject.getId(), ContributorCorpusScope.Context.COORDINATOR, null,
				retrieval.findQuestionsApplicableTo(subject).stream()
						.map(result -> result.getQuestion().getExam().getId()).collect(Collectors.toSet()));
	}
}
