package io.github.arlol.githubcheck.testsupport;

import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.client.MappingBuilder;

/**
 * The one query {@code fetchState} sends for rulesets, branch protections,
 * collaborators, vulnerability alerts and the workflow files, answered with
 * nothing, and the settings only an export or a declaration asks for as nobody
 * has changed them.
 * <p>
 * Most tests care about some other group and only need this not to fail, so
 * they stub the sections empty; the ones that are about these groups answer
 * with their own payload.
 */
public final class GraphQlStub {

	/** How GitHub answers for a repository without a commit. */
	private static final String NO_BRANCHES = "\"br\": {\"defaultBranchRef\": null, \"refs\": {\"nodes\": []}}";

	private static final List<String> RULE_FLAGS = List.of(
			"isAdminEnforced",
			"requiresLinearHistory",
			"allowsForcePushes",
			"allowsDeletions",
			"blocksCreations",
			"requiresConversationResolution",
			"requiresCommitSignatures",
			"lockBranch",
			"lockAllowsFetchAndMerge",
			"requiresStatusChecks",
			"requiresStrictStatusChecks",
			"requiresApprovingReviews",
			"dismissesStaleReviews",
			"requiresCodeOwnerReviews",
			"requireLastPushApproval",
			"restrictsReviewDismissals",
			"restrictsPushes",
			"requiresDeployments"
	);

	private GraphQlStub() {
	}

	/**
	 * No rulesets, no protections, no collaborators, no workflow files, and
	 * vulnerability alerts off — which is where GitHub leaves a repository
	 * nobody has configured.
	 */
	public static MappingBuilder atDefaults() {
		return answering(sections(null, null, null, false));
	}

	public static MappingBuilder answering(String body) {
		return post(urlPathEqualTo("/graphql")).willReturn(okJson(body));
	}

	/**
	 * The same, for one repository only — the query names it in its body, which
	 * is the only place it appears.
	 */
	public static MappingBuilder answeringFor(String repository, String body) {
		return answering(body).withRequestBody(
				containing("name: \\\"" + repository + "\\\"")
		);
	}

	/** {@code body} with every list of that name cut off at the first page. */
	public static String cutOff(String list, String body) {
		String start = "\"" + list + "\": {";
		if (!body.contains(start)) {
			throw new IllegalArgumentException("no " + list + " in " + body);
		}
		return body.replace(
				start,
				start + "\"pageInfo\": {\"hasNextPage\": true}, "
		);
	}

	/**
	 * {@code body} from a repository with these branches. Each argument is one
	 * branch's JSON, the default branch first.
	 */
	public static String branches(String body, String... branches) {
		if (!body.contains(NO_BRANCHES)) {
			throw new IllegalArgumentException("branches set in " + body);
		}
		return body.replace(
				NO_BRANCHES,
				"\"br\": {\"defaultBranchRef\": " + branches[0]
						+ ", \"refs\": {\"nodes\": ["
						+ String.join(", ", branches) + "]}}"
		);
	}

	/**
	 * A branch, and the pattern of the classic rule GitHub shows anybody who
	 * can read the repository, or null.
	 */
	public static String branch(String name, String pattern) {
		return "{\"name\": \"%s\", \"refUpdateRule\": %s}".formatted(
				name,
				pattern == null ? "null" : "{\"pattern\": \"" + pattern + "\"}"
		);
	}

	/**
	 * The sections with only the ones named filled in. Each argument is the
	 * section's JSON body, or null for empty; the workflow files are those
	 * named, and none leaves the directory out, the way GitHub answers for a
	 * repository without one.
	 */
	public static String sections(
			String rulesets,
			String branchProtections,
			String collaborators,
			boolean vulnerabilityAlerts,
			String... workflowFiles
	) {
		String rules = branchProtections == null ? ""
				: withRuleFlags(branchProtections);
		return """
				{"data": {
				  "rs": {"rulesets": {"nodes": [%s]}},
				  "bp": {"branchProtectionRules": {"nodes": [%s]}},
				  "bx": {"branchProtectionRules": {"nodes": [%s]}},
				  "mq": {"mergeQueue": null, "defaultBranchRef": null},
				  %s,
				  "co": {"collaborators": {"edges": [%s]}},
				  "va": {"hasVulnerabilityAlertsEnabled": %s},
				  "wf": {"object": %s},
				  "ic": {"id": "R_1", "issueCreationPolicy": "ALL"},
				  "sp": {"id": "R_1", "hasSponsorshipsEnabled": false}
				}}
				""".formatted(
				rulesets == null ? "" : rulesets,
				rules,
				rules,
				NO_BRANCHES,
				collaborators == null ? "" : collaborators,
				vulnerabilityAlerts,
				workflowFiles.length == 0 ? "null"
						: Stream.of(workflowFiles)
								.map("{\"name\": \"%s\"}"::formatted)
								.collect(
										Collectors.joining(
												", ",
												"{\"entries\": [",
												"]}"
										)
								)
		);
	}

	/**
	 * {@code body} from a repository with every setting only GraphQL has
	 * changed.
	 */
	public static String restricted(String body) {
		return body
				.replace(
						"\"issueCreationPolicy\": \"ALL\"",
						"\"issueCreationPolicy\": \"COLLABORATORS_ONLY\""
				)
				.replace(
						"\"hasSponsorshipsEnabled\": false",
						"\"hasSponsorshipsEnabled\": true"
				);
	}

	/**
	 * {@code body}, one JSON value or several with commas between, with every
	 * flag of its classic protection rules, off where it does not say. GitHub
	 * never leaves one out.
	 */
	public static String withRuleFlags(String body) {
		try {
			JsonNode values = new ObjectMapper().readTree("[" + body + "]");
			for (JsonNode refs : values.findParents("matchingRefs")) {
				RULE_FLAGS.forEach(
						flag -> ((ObjectNode) refs)
								.putIfAbsent(flag, BooleanNode.FALSE)
				);
				((ObjectNode) refs).putIfAbsent(
						"bypassForcePushAllowances",
						new ObjectMapper().createObjectNode()
								.put("totalCount", 0)
				);
			}
			String json = values.toString().replace("\":{", "\": {");
			return json.substring(1, json.length() - 1);
		} catch (JsonProcessingException e) {
			throw new IllegalArgumentException(body, e);
		}
	}

	/** Nothing but workflow files in the repository. */
	public static MappingBuilder workflowFiles(String... names) {
		return answering(sections(null, null, null, false, names));
	}

}
