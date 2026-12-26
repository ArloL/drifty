package io.github.arlol.githubcheck.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * A team's direct members and, apart from them, those of its child teams. REST
 * lists both together, and its {@code inherited} field, which tells them apart,
 * is there "only when the feature is enabled for the organization".
 */
final class GraphQlTeamQuery {

	private static final String QUERY = """
			query($org: String!, $team: String!, $withMembers: Boolean!, $after: String,
			    $withChildTeams: Boolean!, $afterChild: String) {
			  organization(login: $org) { team(slug: $team) {
			    members(first: 100, after: $after, membership: IMMEDIATE) @include(if: $withMembers) {
			      pageInfo { hasNextPage endCursor }
			      edges { role node { login } }
			    }
			    childTeams: members(first: 100, after: $afterChild, membership: CHILD_TEAM)
			        @include(if: $withChildTeams) {
			      pageInfo { hasNextPage endCursor }
			      nodes { login }
			    }
			  } }
			}""";

	private final String org;
	private final String slug;
	private final List<TeamMember> direct = new ArrayList<>();
	private final List<String> ofChildTeams = new ArrayList<>();
	private boolean moreMembers = true;
	private boolean moreChildTeams = true;
	private @Nullable String after;
	private @Nullable String afterChild;

	GraphQlTeamQuery(String org, String slug) {
		this.org = org;
		this.slug = slug;
	}

	/** Whether another request is needed. */
	boolean unfinished() {
		return moreMembers || moreChildTeams;
	}

	/** The next request, for the lists that go on. */
	Map<String, Object> body() {
		var variables = new HashMap<String, Object>();
		variables.put("org", org);
		variables.put("team", slug);
		variables.put("withMembers", moreMembers);
		variables.put("after", after);
		variables.put("withChildTeams", moreChildTeams);
		variables.put("afterChild", afterChild);
		return Map.of("query", QUERY, "variables", variables);
	}

	/**
	 * Fails on any error, null or role it does not know: read as "not a
	 * member", {@code --fix} would act on it.
	 */
	void read(JsonNode body) {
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
		if (moreMembers) {
			for (JsonNode edge : GraphQlShape
					.entries(team, "members", "edges")) {
				direct.add(
						new TeamMember(
								login(edge.path("node")),
								role(
										GraphQlShape.required(edge, "role")
												.asText()
								)
						)
				);
			}
			after = next(team.path("members"));
			moreMembers = after != null;
		}
		if (moreChildTeams) {
			for (JsonNode node : GraphQlShape
					.entries(team, "childTeams", "nodes")) {
				ofChildTeams.add(login(node));
			}
			afterChild = next(team.path("childTeams"));
			moreChildTeams = afterChild != null;
		}
	}

	TeamMembers members() {
		return new TeamMembers(direct, ofChildTeams);
	}

	private static String login(JsonNode user) {
		return GraphQlShape.required(user, "login").asText();
	}

	/** Where the next page starts, or null on the last one. */
	private static @Nullable String next(JsonNode list) {
		JsonNode page = GraphQlShape.required(list, "pageInfo");
		return GraphQlShape.required(page, "hasNextPage").asBoolean()
				? GraphQlShape.required(page, "endCursor").asText()
				: null;
	}

	private static TeamMember.Role role(String role) {
		return switch (role) {
		case "MEMBER" -> TeamMember.Role.MEMBER;
		case "MAINTAINER" -> TeamMember.Role.MAINTAINER;
		default -> throw new UnreadableAnswerException(
				"drifty does not know the team role " + role
		);
		};
	}

}
