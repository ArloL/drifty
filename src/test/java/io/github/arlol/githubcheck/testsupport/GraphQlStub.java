package io.github.arlol.githubcheck.testsupport;

import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.github.tomakehurst.wiremock.client.MappingBuilder;

/**
 * The one query {@code fetchState} sends for rulesets, branch protections,
 * collaborators, vulnerability alerts and the workflow files, answered with
 * nothing.
 * <p>
 * Most tests care about some other group and only need this not to fail, so
 * they stub the sections empty; the ones that are about these groups answer
 * with their own payload.
 */
public final class GraphQlStub {

	private GraphQlStub() {
	}

	/**
	 * No rulesets, no protections, no collaborators, no workflow files, and
	 * vulnerability alerts on — which is where GitHub leaves a repository
	 * nobody has configured, and what the four requests this replaced used to
	 * answer.
	 */
	public static MappingBuilder atDefaults() {
		return answering(sections(null, null, null, true));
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
		return """
				{"data": {
				  "rs": {"rulesets": {"nodes": [%s]}},
				  "bp": {"branchProtectionRules": {"nodes": [%s]}},
				  "co": {"collaborators": {"edges": [%s]}},
				  "va": {"hasVulnerabilityAlertsEnabled": %s},
				  "wf": {"object": %s}
				}}
				""".formatted(
				rulesets == null ? "" : rulesets,
				branchProtections == null ? "" : branchProtections,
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

	/** Nothing but workflow files in the repository. */
	public static MappingBuilder workflowFiles(String... names) {
		return answering(sections(null, null, null, true, names));
	}

}
