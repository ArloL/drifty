package io.github.arlol.githubcheck.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * A team's direct members. REST lists those of its child teams with them, and
 * its {@code inherited} field, which tells the two apart, is there "only when
 * the feature is enabled for the organization".
 */
final class GraphQlTeamQuery {

	private static final String QUERY = """
			query($org: String!, $team: String!, $after: String) {
			  organization(login: $org) { team(slug: $team) {
			    members(first: 100, after: $after, membership: IMMEDIATE) {
			      pageInfo { hasNextPage endCursor }
			      edges { role node { login } }
			    }
			  } }
			}""";

	/** @param next where the next page starts, or null on the last one */
	record Page(
			List<TeamMember> members,
			@Nullable String next
	) {
	}

	private GraphQlTeamQuery() {
	}

	static Map<String, Object> body(
			String org,
			String team,
			@Nullable String after
	) {
		var variables = new HashMap<String, Object>();
		variables.put("org", org);
		variables.put("team", team);
		variables.put("after", after);
		return Map.of("query", QUERY, "variables", variables);
	}

	/**
	 * Fails on any error, null or role it does not know: read as "not a
	 * member", {@code --fix} would act on it.
	 */
	static Page read(JsonNode body) {
		JsonNode error = body.path("errors").path(0);
		if (!error.isMissingNode()) {
			throw new GitHubApiException(
					error.path("message").asText("GraphQL error")
			);
		}
		JsonNode team = GraphQlShape.required(
				GraphQlShape.required(body.path("data"), "organization"),
				"team"
		);
		var members = new ArrayList<TeamMember>();
		for (JsonNode edge : GraphQlShape.entries(team, "members", "edges")) {
			members.add(
					new TeamMember(
							GraphQlShape.required(edge.path("node"), "login")
									.asText(),
							role(GraphQlShape.required(edge, "role").asText())
					)
			);
		}
		JsonNode page = GraphQlShape.required(team.path("members"), "pageInfo");
		return new Page(
				members,
				GraphQlShape.required(page, "hasNextPage").asBoolean()
						? GraphQlShape.required(page, "endCursor").asText()
						: null
		);
	}

	private static TeamMember.Role role(String role) {
		return switch (role) {
		case "MEMBER" -> TeamMember.Role.MEMBER;
		case "MAINTAINER" -> TeamMember.Role.MAINTAINER;
		default -> throw new GitHubApiException(
				"drifty does not know the team role " + role
		);
		};
	}

}
