package io.github.arlol.githubcheck.client;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;

import io.github.arlol.githubcheck.client.GraphQlRepositoryResponse.Collaborators;
import io.github.arlol.githubcheck.client.GraphQlRepositoryResponse.ProtectionRules;
import io.github.arlol.githubcheck.client.GraphQlRepositoryResponse.Rulesets;
import io.github.arlol.githubcheck.client.GraphQlRepositoryResponse.Failure;
import io.github.arlol.githubcheck.client.GraphQlRepositoryResponse.Section;

/**
 * The query {@link GitHubClient#graphqlRepository} sends and how its answer is
 * read.
 * <p>
 * Eight aliased {@code repository} selections, and one more for each declared
 * {@link GraphQlSetting}, rather than one with all the fields: GitHub answers a
 * forbidden field by nulling the whole {@code repository} object, so one alias
 * each is what lets a token that may not read branch protection still read the
 * rulesets. Each alias is failed on its own by the error whose path names it.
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
	private static final ObjectMapper MAPPER = WireMapper.reading();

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

	/**
	 * What REST does not have of a classic rule. The count needs no
	 * {@code first}, and drifty no names.
	 */
	private static final String BEYOND_REST = """
			branchProtectionRules(first: 100) { pageInfo { hasNextPage } nodes {
			  pattern requiresDeployments requiredDeploymentEnvironments
			  bypassForcePushAllowances { totalCount }
			} }""";

	/**
	 * The default branch's merge queue, and the types of the ruleset rules that
	 * apply to it, those of other levels included. GitHub shows no queue on a
	 * classic rule, so one that no ruleset explains is how it tells.
	 */
	private static final String MERGE_QUEUE = """
			mergeQueue { id }
			defaultBranchRef { rules(first: 100) { pageInfo { hasNextPage } nodes { type } } }""";

	/**
	 * GitHub leaves classic rules out of {@code branchProtectionRules} without
	 * an error for whoever may not administer the repository, but shows
	 * everybody {@code refUpdateRule}. Rulesets do not appear in it.
	 */
	private static final String BRANCHES = """
			defaultBranchRef { name refUpdateRule { pattern } }
			refs(refPrefix: "refs/heads/", first: 100) { pageInfo { hasNextPage }
			  nodes { name refUpdateRule { pattern } }
			}""";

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

	/** The types of an error about the token's rights or the plan. */
	private static final Set<String> REFUSALS = Set
			.of("FORBIDDEN", "INSUFFICIENT_SCOPES", "NOT_FOUND");

	private GraphQlQuery() {
	}

	static String repository(
			String owner,
			String repo,
			Set<GraphQlSetting> settings
	) {
		return "query { %s %s %s %s %s %s %s %s%s }".formatted(
				alias("rs", owner, repo, RULESETS),
				alias("bp", owner, repo, BRANCH_PROTECTIONS),
				alias("bx", owner, repo, BEYOND_REST),
				alias("mq", owner, repo, MERGE_QUEUE),
				alias("br", owner, repo, BRANCHES),
				alias("co", owner, repo, COLLABORATORS),
				alias("va", owner, repo, VULNERABILITY_ALERTS),
				alias("wf", owner, repo, WORKFLOW_FILES),
				aliases(settings, owner, repo)
		);
	}

	/** The settings alone. */
	static String settings(
			String owner,
			String repo,
			Set<GraphQlSetting> settings
	) {
		return "query {%s }".formatted(aliases(settings, owner, repo));
	}

	private static String aliases(
			Set<GraphQlSetting> settings,
			String owner,
			String repo
	) {
		return settings.stream()
				.sorted()
				.map(
						setting -> " " + alias(
								setting.alias(),
								owner,
								repo,
								"id " + setting.field()
						)
				)
				.collect(Collectors.joining());
	}

	/**
	 * The mutation that writes one setting and names it again in its answer.
	 * The input names no other field, and GitHub leaves those as they are.
	 */
	static Map<String, Object> update(
			String repositoryId,
			GraphQlSetting setting,
			Object value
	) {
		return Map.of(
				"query",
				"mutation($input: UpdateRepositoryInput!) { updateRepository(input: $input) { repository { %s } } }"
						.formatted(setting.field()),
				"variables",
				Map.of(
						"input",
						Map.of(
								"repositoryId",
								repositoryId,
								setting.field(),
								value
						)
				)
		);
	}

	/**
	 * The setting as the mutation left it. Any error is a refusal.
	 */
	static JsonNode updated(JsonNode body, GraphQlSetting setting) {
		String errors = errorMessages(body);
		if (!errors.isEmpty()) {
			throw new GitHubApiException(errors);
		}
		return GraphQlShape.required(
				body.path("data").path("updateRepository").path("repository"),
				setting.field()
		);
	}

	private static String message(JsonNode error) {
		return error.path("message").asText("GraphQL error");
	}

	private static String errorMessages(JsonNode body) {
		List<String> messages = new ArrayList<>();
		for (JsonNode error : body.path("errors")) {
			messages.add(message(error));
		}
		return String.join("; ", messages);
	}

	/**
	 * Those of {@code settings} GitHub refused the query over, each with its
	 * reason. GitHub checks a query against its schema before it reads
	 * anything, and says so with this code and no data.
	 */
	static Map<GraphQlSetting, String> unknownSettings(
			JsonNode body,
			Set<GraphQlSetting> settings
	) {
		Map<GraphQlSetting, String> unknown = new EnumMap<>(
				GraphQlSetting.class
		);
		for (JsonNode error : body.path("errors")) {
			JsonNode extensions = error.path("extensions");
			if (!"undefinedField".equals(extensions.path("code").asText())) {
				continue;
			}
			String field = extensions.path("fieldName").asText();
			for (GraphQlSetting setting : settings) {
				if (setting.field().equals(field)) {
					unknown.put(setting, message(error));
				}
			}
		}
		return unknown;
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
					.append(
							") { branchProtectionRule { pattern } refUpdateRule { pattern } } "
					);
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
			} else {
				refuseWithheldRule(ref, branches.get(i));
			}
		}
		return new GraphQlBranchRules(patterns, absent);
	}

	/**
	 * @param unknown those of {@code settings} GitHub does not know, each with
	 *                its reason
	 */
	static GraphQlRepositoryResponse read(
			JsonNode body,
			Set<GraphQlSetting> settings,
			Map<GraphQlSetting, String> unknown
	) {
		Map<String, SectionError> errors = errorsByAlias(body);
		JsonNode data = body.path("data");
		return new GraphQlRepositoryResponse(
				section(data, errors, "rs", GraphQlQuery::rulesets),
				section(
						data,
						errors,
						"bp",
						node -> branchProtections(node, data, errors)
				),
				section(data, errors, "bx", GraphQlQuery::beyondRest),
				section(
						data,
						errors,
						"mq",
						node -> classicMergeQueue(node, errors)
				),
				section(data, errors, "co", GraphQlQuery::collaborators),
				section(
						data,
						errors,
						"va",
						node -> GraphQlShape
								.required(node, "hasVulnerabilityAlertsEnabled")
								.asBoolean()
				),
				workflowFiles(data, errors, cutShort(body)),
				settings(data, errors, settings, unknown)
		);
	}

	private static Map<GraphQlSetting, Section<RepositorySetting<JsonNode>>> settings(
			JsonNode data,
			Map<String, SectionError> errors,
			Set<GraphQlSetting> settings,
			Map<GraphQlSetting, String> unknown
	) {
		Map<GraphQlSetting, Section<RepositorySetting<JsonNode>>> sections = new EnumMap<>(
				GraphQlSetting.class
		);
		for (GraphQlSetting setting : settings) {
			String refused = unknown.get(setting);
			Section<RepositorySetting<JsonNode>> section = refused != null
					? Section.failed(refused, Failure.REFUSED)
					: section(
							data,
							errors,
							setting.alias(),
							node -> new RepositorySetting<>(
									GraphQlShape.required(node, "id").asText(),
									GraphQlShape.required(node, setting.field())
							)
					);
			sections.put(
					setting,
					section.error() == null ? section
							: section.saying(
									"Cannot read " + setting.field() + ": "
											+ section.error()
							)
			);
		}
		return sections;
	}

	/**
	 * Whether an error may stand for more than its own section. Being forbidden
	 * one of the settings that are read only when declared does not, nor what
	 * REST lacks of a protection.
	 */
	private static boolean cutShort(JsonNode body) {
		Set<String> settings = Arrays.stream(GraphQlSetting.values())
				.map(GraphQlSetting::alias)
				.collect(Collectors.toSet());
		settings.add("va");
		settings.add("bx");
		settings.add("mq");
		for (JsonNode error : body.path("errors")) {
			if (!"FORBIDDEN".equals(error.path("type").asText()) || !settings
					.contains(error.path("path").path(0).asText())) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Null means "no files" only in an answer without any error. One that names
	 * another section may have cut the whole query short, this one included.
	 */
	private static Section<Set<String>> workflowFiles(
			JsonNode data,
			Map<String, SectionError> errors,
			boolean cutShort
	) {
		SectionError named = errors.get("wf");
		String error = named == null ? null : named.message();
		Failure failure = Failure.OTHER;
		if (error == null) {
			try {
				return Section.of(workflowFileNames(data.path("wf"), cutShort));
			} catch (GitHubApiException e) {
				failure = failure(e, errors);
				error = errors.values()
						.stream()
						.findFirst()
						.map(SectionError::message)
						.orElse(e.getMessage());
			}
		}
		return Section.failed(
				"Cannot list the files in .github/workflows: " + error,
				failure
		);
	}

	/** An error, whichever section it names, may have cut short this one. */
	private static Failure failure(
			GitHubApiException failure,
			Map<String, SectionError> errors
	) {
		return errors.isEmpty() && failure instanceof UnreadableAnswerException
				? Failure.UNREADABLE
				: Failure.OTHER;
	}

	private static Set<String> workflowFileNames(
			JsonNode section,
			boolean cutShort
	) {
		if (GraphQlShape.answered(section, "object").isNull() && !cutShort) {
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
	 * it belongs to, which is the whole reason the eight are aliased.
	 */
	private static Map<String, SectionError> errorsByAlias(JsonNode body) {
		Map<String, SectionError> errors = new LinkedHashMap<>();
		for (JsonNode error : body.path("errors")) {
			String alias = error.path("path").path(0).asText("");
			errors.putIfAbsent(
					alias,
					new SectionError(
							message(error),
							REFUSALS.contains(error.path("type").asText())
					)
			);
		}
		return errors;
	}

	/** @param refused whether asking again would get the same answer */
	private record SectionError(
			String message,
			boolean refused
	) {
	}

	private static <T> Section<T> section(
			JsonNode data,
			Map<String, SectionError> errors,
			String alias,
			java.util.function.Function<JsonNode, T> read
	) {
		SectionError error = errors.get(alias);
		if (error != null) {
			return Section.failed(
					error.message(),
					error.refused() ? Failure.REFUSED : Failure.OTHER
			);
		}
		try {
			return Section.of(read.apply(data.path(alias)));
		} catch (GitHubApiException e) {
			// One without a path is for the whole query, a rate limit say.
			SectionError unplaced = errors.get("");
			return Section.failed(
					e.getMessage() + (unplaced == null ? ""
							: ": " + unplaced.message()),
					failure(e, errors)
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
	private static ProtectionRules branchProtections(
			JsonNode node,
			JsonNode data,
			Map<String, SectionError> errors
	) {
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
		boolean branchesCutOff = byBranch.isEmpty() && byPattern.isEmpty()
				&& refuseWithheldRules(section(data, errors, "br", br -> br));
		// Another rule listing the branch is proof that it exists.
		absentBranches.removeAll(listed);
		return new ProtectionRules(
				byBranch,
				byPattern,
				absentBranches,
				matchesCutOff,
				branchesCutOff
		);
	}

	private static Map<String, ProtectionBeyondRest> beyondRest(JsonNode node) {
		Map<String, ProtectionBeyondRest> byPattern = new LinkedHashMap<>();
		for (JsonNode rule : GraphQlShape
				.entries(node, "branchProtectionRules", "nodes")) {
			Set<String> environments = new HashSet<>();
			for (JsonNode name : rule.path("requiredDeploymentEnvironments")) {
				if (!name.isNull()) {
					environments.add(name.asText());
				}
			}
			byPattern.merge(
					GraphQlShape.required(rule, "pattern").asText(),
					new ProtectionBeyondRest(
							GraphQlShape.required(rule, "requiresDeployments")
									.asBoolean(),
							environments,
							GraphQlShape.required(
									rule.path("bypassForcePushAllowances"),
									"totalCount"
							).asInt()
					),
					ProtectionBeyondRest::or
			);
		}
		return Map.copyOf(byPattern);
	}

	private static boolean classicMergeQueue(
			JsonNode node,
			Map<String, SectionError> errors
	) {
		if (GraphQlShape.answered(node, "mergeQueue").isNull()) {
			for (SectionError error : errors.values()) {
				if (!error.refused()) {
					throw new GitHubApiException(error.message());
				}
			}
			return false;
		}
		JsonNode branch = GraphQlShape.required(node, "defaultBranchRef");
		for (JsonNode rule : GraphQlShape.entries(branch, "rules", "nodes")) {
			if ("MERGE_QUEUE"
					.equals(GraphQlShape.required(rule, "type").asText())) {
				return false;
			}
		}
		if (cutOff(branch.path("rules"))) {
			throw new GitHubApiException(
					"more than 100 ruleset rules apply to the default branch, and drifty reads only the first 100"
			);
		}
		return true;
	}

	/**
	 * Fails where no rule is listed but a branch has one.
	 *
	 * @return whether there are more branches than the answer names
	 */
	private static boolean refuseWithheldRules(Section<JsonNode> section) {
		String error = section.error();
		if (error != null) {
			throw new GitHubApiException(
					"Cannot tell whether GitHub hides classic protection rules, because it did not list the branches: "
							+ error + (error.endsWith(".") ? "" : ".")
							+ " A fine-grained token or a GitHub App needs the Contents permission for that. Or leave branch_protection out through managed"
			);
		}
		JsonNode node = section.get();
		JsonNode defaultBranch = GraphQlShape
				.answered(node, "defaultBranchRef");
		if (!defaultBranch.isNull()) {
			refuseWithheldRule(
					defaultBranch,
					GraphQlShape.required(defaultBranch, "name").asText()
			);
		}
		for (JsonNode ref : GraphQlShape.entries(node, "refs", "nodes")) {
			refuseWithheldRule(
					ref,
					GraphQlShape.required(ref, "name").asText()
			);
		}
		return cutOff(node.path("refs"));
	}

	private static void refuseWithheldRule(JsonNode ref, String branch) {
		JsonNode rule = GraphQlShape.answered(ref, "refUpdateRule");
		if (!rule.isNull()) {
			throw new GitHubApiException(
					"GitHub protects " + branch + " with a classic rule for "
							+ GraphQlShape.required(rule, "pattern").asText()
							+ " but does not show the rule to this token. That takes admin access to the repository, and of a fine-grained token or a GitHub App the Administration permission. Or leave branch_protection out through managed"
			);
		}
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
			throw UnreadableAnswer.to("POST /graphql", e);
		}
	}

}
