package io.github.arlol.githubcheck.client;

import java.util.Objects;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What one GraphQL query answers about a repository, in the shapes the REST
 * reads it replaces returned, and the names of its workflow files.
 * <p>
 * Each of the five is asked for as its own aliased {@code repository}
 * selection, because GitHub nulls the whole {@code repository} object when a
 * field inside it is forbidden — one alias each is what keeps a token that may
 * not read branch protection from losing the rulesets too. A section GitHub
 * refused throws when it is read, so the group asking for it records the
 * failure and the others do not, which is the granularity separate requests
 * had.
 */
public final class GraphQlRepositoryResponse {

	private final Section<List<RulesetDetailsResponse>> rulesets;
	private final Section<Map<String, BranchProtectionResponse>> branchProtections;
	private final Section<List<CollaboratorResponse>> collaborators;
	private final Section<Boolean> vulnerabilityAlerts;
	private final Section<Set<String>> workflowFiles;

	GraphQlRepositoryResponse(
			Section<List<RulesetDetailsResponse>> rulesets,
			Section<Map<String, BranchProtectionResponse>> branchProtections,
			Section<List<CollaboratorResponse>> collaborators,
			Section<Boolean> vulnerabilityAlerts,
			Section<Set<String>> workflowFiles
	) {
		this.rulesets = rulesets;
		this.branchProtections = branchProtections;
		this.collaborators = collaborators;
		this.vulnerabilityAlerts = vulnerabilityAlerts;
		this.workflowFiles = workflowFiles;
	}

	public List<RulesetDetailsResponse> rulesets() {
		return rulesets.get();
	}

	/**
	 * The protections by branch name, not by the pattern GraphQL keys them on.
	 */
	public Map<String, BranchProtectionResponse> branchProtections() {
		return branchProtections.get();
	}

	public List<CollaboratorResponse> collaborators() {
		return collaborators.get();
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

	/** One aliased selection: what it answered, or why it did not. */
	record Section<T>(
			@Nullable T value,
			@Nullable String error
	) {

		static <T> Section<T> of(T value) {
			return new Section<>(value, null);
		}

		static <T> Section<T> failed(String error) {
			return new Section<>(null, error);
		}

		T get() {
			if (error != null) {
				throw new GitHubApiException(error);
			}
			return Objects.requireNonNull(value);
		}

	}

}
