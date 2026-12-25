package io.github.arlol.githubcheck.client;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.node.TextNode;

import io.github.arlol.githubcheck.client.GraphQlRepositoryResponse.Collaborators;
import io.github.arlol.githubcheck.client.GraphQlRepositoryResponse.ProtectionRules;
import io.github.arlol.githubcheck.client.GraphQlRepositoryResponse.Rulesets;
import io.github.arlol.githubcheck.client.GraphQlRepositoryResponse.Section;

/**
 * The query {@link GitHubClient#graphqlRepository} sends and how its answer is
 * read.
 * <p>
 * Five aliased {@code repository} selections rather than one with five fields:
 * GitHub answers a forbidden field by nulling the whole {@code repository}
 * object, so one alias each is what lets a token that may not read branch
 * protection still read the rulesets. Each alias is failed on its own by the
 * error whose path names it.
 * <p>
 * GitHub cuts every list at a hundred, and a short one reads as "the rest is
 * not there": a declared entry looks missing, and a PUT drops what it does not
 * name. So each list says whether it was cut, and the answer passes that on or
 * fails its section.
 */
final class GraphQlQuery {

	/**
	 * Reads the rewritten JSON back with the same settings {@link GitHubClient}
	 * uses for a REST body, because that is the shape {@link GraphQlShape}
	 * produces.
	 */
	private static final ObjectMapper MAPPER = new ObjectMapper()
			.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
			.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
			.configure(
					DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
					true
			);

	private static final String RULESETS = """
			rulesets(first: 100, includeParents: false) { pageInfo { hasNextPage } nodes {
			  databaseId name target enforcement source { __typename }
			  conditions { refName { include exclude } }
			  bypassActors(first: 100) { pageInfo { hasNextPage } nodes {
			    bypassMode repositoryRoleDatabaseId organizationAdmin deployKey
			    enterpriseOwner enterpriseRole enterpriseRoleDatabaseId
			    actor { __typename ... on App { databaseId } ... on Team { databaseId }
			        ... on User { databaseId } }
			  } }
			  rules(first: 100) { pageInfo { hasNextPage } nodes { type parameters { __typename
			    ... on PullRequestParameters { requiredApprovingReviewCount
			        dismissStaleReviewsOnPush requireCodeOwnerReview
			        requireLastPushApproval requireExtraApprovalForUnattributedChanges
			        requiredReviewThreadResolution allowedMergeMethods
			        dismissalRestriction { enabled } requiredReviewers { minimumApprovals } }
			    ... on RequiredStatusChecksParameters { strictRequiredStatusChecksPolicy
			        doNotEnforceOnCreate
			        requiredStatusChecks { context integrationId } }
			    ... on UpdateParameters { updateAllowsFetchAndMerge }
			    ... on CommitMessagePatternParameters { name negate operator pattern }
			    ... on CommitAuthorEmailPatternParameters { name negate operator pattern }
			    ... on CommitterEmailPatternParameters { name negate operator pattern }
			    ... on BranchNamePatternParameters { name negate operator pattern }
			    ... on TagNamePatternParameters { name negate operator pattern }
			    ... on MergeQueueParameters { checkResponseTimeoutMinutes
			        groupingStrategy maxEntriesToBuild maxEntriesToMerge mergeMethod
			        minEntriesToMerge minEntriesToMergeWaitMinutes }
			    ... on RequiredDeploymentsParameters { requiredDeploymentEnvironments }
			    ... on WorkflowsParameters { doNotEnforceOnCreate
			        workflows { path ref repositoryId sha } }
			    ... on CodeScanningParameters { codeScanningTools { tool
			        alertsThreshold securityAlertsThreshold } }
			    ... on FilePathRestrictionParameters { restrictedFilePaths ignoredFilePaths }
			    ... on MaxFilePathLengthParameters { maxFilePathLength }
			    ... on FileExtensionRestrictionParameters { restrictedFileExtensions }
			    ... on MaxFileSizeParameters { maxFileSize ignoredFilePaths }
			    ... on CodeQualityParameters { severity }
			    ... on CodeCoverageParameters { maxCoverageDrop minimumCoverage }
			    ... on CopilotCodeReviewParameters { reviewOnPush reviewDraftPullRequests }
			  } } }
			} }""";

	private static final String BRANCH_PROTECTIONS = """
			branchProtectionRules(first: 100) { pageInfo { hasNextPage } nodes {
			  pattern matchingRefs(first: 100) { pageInfo { hasNextPage } nodes { name } }
			  isAdminEnforced requiresLinearHistory allowsForcePushes allowsDeletions
			  blocksCreations requiresConversationResolution requiresCommitSignatures
			  lockBranch lockAllowsFetchAndMerge
			  requiresStatusChecks requiresStrictStatusChecks
			  requiredStatusChecks { context app { databaseId } }
			  requiresApprovingReviews requiredApprovingReviewCount
			  dismissesStaleReviews requiresCodeOwnerReviews requireLastPushApproval
			  restrictsPushes pushAllowances(first: 100) { pageInfo { hasNextPage } nodes { actor { __typename
			      ... on User { login } ... on Team { slug } ... on App { slug } } } }
			  restrictsReviewDismissals
			  reviewDismissalAllowances(first: 100) { pageInfo { hasNextPage } nodes { actor { __typename
			      ... on User { login } ... on Team { slug } ... on App { slug } } } }
			  bypassPullRequestAllowances(first: 100) { pageInfo { hasNextPage } nodes { actor { __typename
			      ... on User { login } ... on Team { slug } ... on App { slug } } } }
			} }""";

	private static final String COLLABORATORS = """
			collaborators(affiliation: DIRECT, first: 100) { pageInfo { hasNextPage }
			  edges { permission node { login } }
			}""";

	private static final String VULNERABILITY_ALERTS = "hasVulnerabilityAlertsEnabled";

	/**
	 * {@code HEAD} is the default branch. GitHub answers null, and no error,
	 * where there is no such directory or the repository has no commit.
	 */
	private static final String WORKFLOW_FILES = """
			object(expression: "HEAD:.github/workflows") {
			  ... on Tree { entries { name } }
			}""";

	private GraphQlQuery() {
	}

	static String repository(String owner, String repo) {
		return "query { %s %s %s %s %s }".formatted(
				alias("rs", owner, repo, RULESETS),
				alias("bp", owner, repo, BRANCH_PROTECTIONS),
				alias("co", owner, repo, COLLABORATORS),
				alias("va", owner, repo, VULNERABILITY_ALERTS),
				alias("wf", owner, repo, WORKFLOW_FILES)
		);
	}

	/** The one section, for a check that manages no group of the others. */
	static String workflowFiles(String owner, String repo) {
		return "query { %s }"
				.formatted(alias("wf", owner, repo, WORKFLOW_FILES));
	}

	private static String alias(
			String name,
			String owner,
			String repo,
			String selection
	) {
		return "%s: repository(owner: \"%s\", name: \"%s\") { %s }"
				.formatted(name, owner, repo, selection);
	}

	/**
	 * Which rule protects each of {@code branches}, the n-th under
	 * {@code b}<i>n</i>.
	 */
	static String branchRules(
			String owner,
			String repo,
			List<String> branches
	) {
		StringBuilder refs = new StringBuilder();
		for (int i = 0; i < branches.size(); i++) {
			refs.append("b")
					.append(i)
					.append(": ref(qualifiedName: ")
					// Git allows a quote in a branch name.
					.append(TextNode.valueOf("refs/heads/" + branches.get(i)))
					.append(") { branchProtectionRule { pattern } } ");
		}
		return "query { %s }"
				.formatted(alias("repository", owner, repo, refs.toString()));
	}

	static GraphQlBranchRules readBranchRules(
			JsonNode body,
			List<String> branches
	) {
		JsonNode error = body.path("errors").path(0);
		if (!error.isMissingNode()) {
			throw new GitHubApiException(
					error.path("message").asText("GraphQL error")
			);
		}
		Map<String, String> patterns = new LinkedHashMap<>();
		Set<String> absent = new HashSet<>();
		for (int i = 0; i < branches.size(); i++) {
			// Null is an answer to both: no such branch, and no rule over it.
			JsonNode ref = GraphQlShape
					.answered(body.path("data").path("repository"), "b" + i);
			if (ref.isNull()) {
				absent.add(branches.get(i));
				continue;
			}
			JsonNode rule = GraphQlShape.answered(ref, "branchProtectionRule");
			if (!rule.isNull()) {
				patterns.put(
						branches.get(i),
						GraphQlShape.required(rule, "pattern").asText()
				);
			}
		}
		return new GraphQlBranchRules(patterns, absent);
	}

	static GraphQlRepositoryResponse read(JsonNode body) {
		Map<String, String> errors = errorsByAlias(body);
		JsonNode data = body.path("data");
		return new GraphQlRepositoryResponse(
				section(data, errors, "rs", GraphQlQuery::rulesets),
				section(data, errors, "bp", GraphQlQuery::branchProtections),
				section(data, errors, "co", GraphQlQuery::collaborators),
				section(
						data,
						errors,
						"va",
						node -> GraphQlShape
								.required(node, "hasVulnerabilityAlertsEnabled")
								.asBoolean()
				),
				workflowFiles(data, errors)
		);
	}

	/**
	 * Null means "no files" only in an answer without any error. One that names
	 * another section may have cut the whole query short, this one included.
	 */
	private static Section<Set<String>> workflowFiles(
			JsonNode data,
			Map<String, String> errors
	) {
		String error = errors.get("wf");
		if (error == null) {
			try {
				return Section.of(workflowFileNames(data.path("wf"), errors));
			} catch (GitHubApiException e) {
				error = errors.values()
						.stream()
						.findFirst()
						.orElse(e.getMessage());
			}
		}
		return Section
				.failed("Cannot list the files in .github/workflows: " + error);
	}

	private static Set<String> workflowFileNames(
			JsonNode section,
			Map<String, String> errors
	) {
		if (GraphQlShape.answered(section, "object").isNull()
				&& errors.isEmpty()) {
			return Set.of();
		}
		Set<String> names = new HashSet<>();
		for (JsonNode entry : GraphQlShape
				.entries(section, "object", "entries")) {
			names.add(GraphQlShape.required(entry, "name").asText());
		}
		return Set.copyOf(names);
	}

	/**
	 * The first error naming each alias. An error's path starts with the alias
	 * it belongs to, which is the whole reason the five are aliased.
	 */
	private static Map<String, String> errorsByAlias(JsonNode body) {
		Map<String, String> errors = new LinkedHashMap<>();
		for (JsonNode error : body.path("errors")) {
			String alias = error.path("path").path(0).asText("");
			errors.putIfAbsent(
					alias,
					error.path("message").asText("GraphQL error")
			);
		}
		return errors;
	}

	private static <T> Section<T> section(
			JsonNode data,
			Map<String, String> errors,
			String alias,
			java.util.function.Function<JsonNode, T> read
	) {
		String error = errors.get(alias);
		if (error != null) {
			return Section.failed(error);
		}
		try {
			return Section.of(read.apply(data.path(alias)));
		} catch (GitHubApiException e) {
			// One without a path is for the whole query, a rate limit say.
			String unplaced = errors.get("");
			return Section.failed(
					e.getMessage() + (unplaced == null ? "" : ": " + unplaced)
			);
		}
	}

	private static boolean cutOff(JsonNode list) {
		return list.path("pageInfo").path("hasNextPage").asBoolean();
	}

	private static GitHubApiException tooMany(String what, String group) {
		return new GitHubApiException(
				what + ", and drifty reads only the first 100. Leave " + group
						+ " out through managed"
		);
	}

	private static Rulesets rulesets(JsonNode node) {
		JsonNode rulesets = node.path("rulesets");
		if (cutOff(rulesets)) {
			throw tooMany(
					"the repository has more than 100 rulesets",
					"rulesets"
			);
		}
		List<RulesetDetailsResponse> out = new ArrayList<>();
		Set<Long> cutOff = new HashSet<>();
		Set<Long> bypassCutOff = new HashSet<>();
		for (JsonNode ruleset : GraphQlShape
				.entries(node, "rulesets", "nodes")) {
			RulesetDetailsResponse response = convert(
					GraphQlShape.ruleset(ruleset),
					RulesetDetailsResponse.class
			);
			if (cutOff(ruleset.path("bypassActors"))) {
				bypassCutOff.add(response.id());
				cutOff.add(response.id());
			}
			if (cutOff(ruleset.path("rules"))) {
				cutOff.add(response.id());
			}
			out.add(response);
		}
		return new Rulesets(out, cutOff, bypassCutOff);
	}

	/**
	 * A rule whose pattern is a branch's name is that branch's, as REST has it,
	 * whether or not the branch exists. Any other belongs to all the branches
	 * it matches together, and a per-branch request cannot stand for it.
	 */
	private static ProtectionRules branchProtections(JsonNode node) {
		Map<String, BranchProtectionResponse> byBranch = new LinkedHashMap<>();
		Map<String, Set<String>> byPattern = new LinkedHashMap<>();
		Set<String> absentBranches = new HashSet<>();
		Set<String> listed = new HashSet<>();
		boolean matchesCutOff = false;
		JsonNode rules = node.path("branchProtectionRules");
		if (cutOff(rules)) {
			throw tooMany(
					"the repository has more than 100 classic protection rules",
					"branch_protection"
			);
		}
		for (JsonNode rule : GraphQlShape
				.entries(node, "branchProtectionRules", "nodes")) {
			String pattern = GraphQlShape.required(rule, "pattern").asText();
			Set<String> branches = new LinkedHashSet<>();
			for (JsonNode ref : GraphQlShape
					.entries(rule, "matchingRefs", "nodes")) {
				branches.add(GraphQlShape.required(ref, "name").asText());
			}
			listed.addAll(branches);
			if (BranchPattern.isPattern(pattern)
					|| !Set.of(pattern).containsAll(branches)) {
				byPattern.put(pattern, branches);
				matchesCutOff |= cutOff(rule.path("matchingRefs"));
			} else {
				if (cutOff(rule.path("pushAllowances"))
						|| cutOff(rule.path("reviewDismissalAllowances"))
						|| cutOff(rule.path("bypassPullRequestAllowances"))) {
					throw tooMany(
							"the classic protection rule for " + pattern
									+ " names more than 100 actors in one list",
							"branch_protection"
					);
				}
				byBranch.put(
						pattern,
						convert(
								GraphQlShape.branchProtection(rule),
								BranchProtectionResponse.class
						)
				);
				if (branches.isEmpty()) {
					absentBranches.add(pattern);
				}
			}
		}
		// Another rule listing the branch is proof that it exists.
		absentBranches.removeAll(listed);
		return new ProtectionRules(
				byBranch,
				byPattern,
				absentBranches,
				matchesCutOff
		);
	}

	private static Collaborators collaborators(JsonNode node) {
		List<CollaboratorResponse> out = new ArrayList<>();
		for (JsonNode edge : GraphQlShape
				.entries(node, "collaborators", "edges")) {
			out.add(
					convert(
							GraphQlShape.collaborator(edge),
							CollaboratorResponse.class
					)
			);
		}
		return new Collaborators(out, cutOff(node.path("collaborators")));
	}

	private static <T> T convert(JsonNode node, Class<T> type) {
		try {
			return MAPPER.treeToValue(node, type);
		} catch (JsonProcessingException e) {
			throw new GitHubApiException(
					"Failed to read " + type.getSimpleName() + " from GraphQL",
					e
			);
		}
	}

}
