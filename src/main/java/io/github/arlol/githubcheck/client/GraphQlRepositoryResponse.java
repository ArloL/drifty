package io.github.arlol.githubcheck.client;

import java.util.Objects;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What one GraphQL query answers about a repository, in the shapes the REST
 * reads it replaces returned, the names of its workflow files, and the settings
 * REST does not have.
 * <p>
 * Each of the eight is asked for as its own aliased {@code repository}
 * selection, because GitHub nulls the whole {@code repository} object when a
 * field inside it is forbidden — one alias each is what keeps a token that may
 * not read branch protection from losing the rulesets too. A section GitHub
 * refused throws when it is read, so the group asking for it records the
 * failure and the others do not, which is the granularity separate requests
 * had.
 */
public final class GraphQlRepositoryResponse {

	private final Section<Rulesets> rulesets;
	private final Section<ProtectionRules> branchProtections;
	private final Section<Map<String, ProtectionBeyondRest>> protectionsBeyondRest;
	private final Section<Boolean> classicMergeQueue;
	private final Section<Collaborators> collaborators;
	private final Section<Boolean> vulnerabilityAlerts;
	private final Section<Set<String>> workflowFiles;
	private final Map<GraphQlSetting, Section<RepositorySetting<JsonNode>>> settings;

	GraphQlRepositoryResponse(
			Section<Rulesets> rulesets,
			Section<ProtectionRules> branchProtections,
			Section<Map<String, ProtectionBeyondRest>> protectionsBeyondRest,
			Section<Boolean> classicMergeQueue,
			Section<Collaborators> collaborators,
			Section<Boolean> vulnerabilityAlerts,
			Section<Set<String>> workflowFiles,
			Map<GraphQlSetting, Section<RepositorySetting<JsonNode>>> settings
	) {
		this.rulesets = rulesets;
		this.branchProtections = branchProtections;
		this.protectionsBeyondRest = protectionsBeyondRest;
		this.classicMergeQueue = classicMergeQueue;
		this.collaborators = collaborators;
		this.vulnerabilityAlerts = vulnerabilityAlerts;
		this.workflowFiles = workflowFiles;
		this.settings = Map.copyOf(settings);
	}

	public List<RulesetDetailsResponse> rulesets() {
		return rulesets.get().all();
	}

	/**
	 * The ids of the rulesets whose rules or bypass actors are only the first
	 * hundred.
	 */
	public Set<Long> cutOffRulesets() {
		return rulesets.get().cutOff();
	}

	/** Those of {@link #cutOffRulesets} whose bypass list is cut off. */
	public Set<Long> cutOffBypassLists() {
		return rulesets.get().bypassCutOff();
	}

	/** The protections of the branches that have a rule of their own. */
	public Map<String, BranchProtectionResponse> branchProtections() {
		return branchProtections.get().byBranch();
	}

	/** What REST does not have of each rule, by its pattern. */
	public Map<String, ProtectionBeyondRest> protectionsBeyondRest() {
		return protectionsBeyondRest.get();
	}

	/** Whether the default branch has a merge queue from no ruleset. */
	public boolean classicMergeQueue() {
		return classicMergeQueue.get();
	}

	/** The branches each rule for a pattern matches, by that pattern. */
	public Map<String, Set<String>> patternProtections() {
		return branchProtections.get().byPattern();
	}

	/** The branches that have a rule of their own but do not exist. */
	public Set<String> absentBranches() {
		return branchProtections.get().absentBranches();
	}

	/**
	 * Whether a rule for a pattern matches more branches than
	 * {@link #patternProtections} names.
	 */
	public boolean patternMatchesCutOff() {
		return branchProtections.get().matchesCutOff();
	}

	/**
	 * Whether no rule is listed and GitHub did not say of every branch that it
	 * has none, because there are more than a hundred.
	 */
	public boolean branchesCutOff() {
		return branchProtections.get().branchesCutOff();
	}

	public List<CollaboratorResponse> collaborators() {
		return collaborators.get().all();
	}

	/** Whether {@link #collaborators} are only the first hundred. */
	public boolean collaboratorsCutOff() {
		return collaborators.get().cutOff();
	}

	public boolean vulnerabilityAlerts() {
		return vulnerabilityAlerts.get();
	}

	/**
	 * What {@code .github/workflows} holds on the default branch, by name.
	 * Empty where there is no such directory.
	 */
	public Set<String> workflowFiles() {
		return workflowFiles.get();
	}

	/** Who may open issues, by the name GitHub has for it. */
	public RepositorySetting<String> issueCreationPolicy() {
		var setting = setting(GraphQlSetting.ISSUE_CREATION_POLICY);
		return new RepositorySetting<>(
				setting.repositoryId(),
				setting.value().asText()
		);
	}

	/** Whether the repository shows a Sponsor button. */
	public RepositorySetting<Boolean> sponsorships() {
		var setting = setting(GraphQlSetting.SPONSORSHIPS);
		return new RepositorySetting<>(
				setting.repositoryId(),
				setting.value().asBoolean()
		);
	}

	private RepositorySetting<JsonNode> setting(GraphQlSetting setting) {
		return Objects
				.requireNonNull(
						settings.get(setting),
						"only what was asked for can be read"
				)
				.get();
	}

	record Rulesets(
			List<RulesetDetailsResponse> all,
			Set<Long> cutOff,
			Set<Long> bypassCutOff
	) {

		Rulesets {
			all = List.copyOf(all);
			cutOff = Set.copyOf(cutOff);
			bypassCutOff = Set.copyOf(bypassCutOff);
		}

	}

	record Collaborators(
			List<CollaboratorResponse> all,
			boolean cutOff
	) {

		Collaborators {
			all = List.copyOf(all);
		}

	}

	record ProtectionRules(
			Map<String, BranchProtectionResponse> byBranch,
			Map<String, Set<String>> byPattern,
			Set<String> absentBranches,
			boolean matchesCutOff,
			boolean branchesCutOff
	) {

		ProtectionRules {
			byBranch = Map.copyOf(byBranch);
			byPattern = Map.copyOf(byPattern);
			absentBranches = Set.copyOf(absentBranches);
		}

	}

	enum Failure {

		/** The answer names no error, and drifty cannot read it. */
		UNREADABLE,
		/** GitHub does not show this section to the token, or has none. */
		REFUSED,
		/** Whatever else GitHub names, such as a rate limit. */
		OTHER

	}

	/**
	 * One aliased selection: what it answered, or why it did not.
	 *
	 * @param failure what kind of error it is
	 */
	record Section<T>(
			@Nullable T value,
			@Nullable String error,
			Failure failure
	) {

		static <T> Section<T> of(T value) {
			return new Section<>(value, null, Failure.OTHER);
		}

		static <T> Section<T> failed(String error, Failure failure) {
			return new Section<>(null, error, failure);
		}

		/** The same with another text. */
		Section<T> saying(String text) {
			return new Section<>(value, text, failure);
		}

		T get() {
			if (error != null) {
				throw switch (failure) {
				case UNREADABLE -> new UnreadableAnswerException(error);
				case REFUSED -> new ReadRefusedException(error);
				case OTHER -> new GitHubApiException(error);
				};
			}
			return Objects.requireNonNull(value);
		}

	}

}
