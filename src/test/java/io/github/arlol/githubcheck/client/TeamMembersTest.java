package io.github.arlol.githubcheck.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

@ExtendWith(LoopbackWireMock.class)
class TeamMembersTest {

	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
	}

	/** The lists end at different pages, and each is read to its own end. */
	@Test
	void readsDirectAndChildTeamsMembersToTheEnd() {
		page(
				true,
				true,
				"""
						"members": {"pageInfo": {"hasNextPage": false}, "edges": [
						  {"role": "MEMBER", "node": {"login": "alice"}},
						  {"role": "MAINTAINER", "node": {"login": "bob"}}]},
						"childTeams": {"pageInfo": {"hasNextPage": true, "endCursor": "next"},
						  "nodes": [{"login": "alice"}, {"login": "carol"}]}
						""",
				null
		);
		page(false, true, """
				"childTeams": {"pageInfo": {"hasNextPage": false},
				  "nodes": [{"login": "dave"}]}
				""", "next");

		assertThat(client.getTeamMembers("acme", "core")).isEqualTo(
				new TeamMembers(
						List.of(
								new TeamMember("alice", TeamMember.Role.MEMBER),
								new TeamMember(
										"bob",
										TeamMember.Role.MAINTAINER
								)
						),
						List.of("alice", "carol", "dave")
				)
		);
		verify(
				2,
				postRequestedFor(urlPathEqualTo("/graphql"))
						.withRequestBody(
								matchingJsonPath(
										"$.query",
										containing("membership: IMMEDIATE")
								)
						)
						.withRequestBody(
								matchingJsonPath(
										"$.query",
										containing("membership: CHILD_TEAM")
								)
						)
						.withRequestBody(
								matchingJsonPath(
										"$.variables.org",
										equalTo("acme")
								)
						)
						.withRequestBody(
								matchingJsonPath(
										"$.variables.team",
										equalTo("core")
								)
						)
		);
	}

	@Test
	void readsManyDirectMembersToTheEnd() {
		page(true, true, """
				"members": {"pageInfo": {"hasNextPage": true, "endCursor": "m"},
				  "edges": [{"role": "MEMBER", "node": {"login": "alice"}}]},
				"childTeams": {"pageInfo": {"hasNextPage": false}, "nodes": []}
				""", null);
		page(true, false, """
				"members": {"pageInfo": {"hasNextPage": false},
				  "edges": [{"role": "MEMBER", "node": {"login": "bob"}}]}
				""", null);

		assertThat(client.getTeamMembers("acme", "core").direct())
				.extracting(TeamMember::login)
				.containsExactly("alice", "bob");
		verify(
				1,
				postRequestedFor(urlPathEqualTo("/graphql")).withRequestBody(
						matchingJsonPath("$.variables.after", equalTo("m"))
				)
		);
	}

	/** Answers the request that asks for these lists. */
	private static void page(
			boolean members,
			boolean childTeams,
			String lists,
			String afterChild
	) {
		var request = post(urlPathEqualTo("/graphql"))
				.withRequestBody(
						matchingJsonPath(
								"$.variables.withMembers",
								equalTo("" + members)
						)
				)
				.withRequestBody(
						matchingJsonPath(
								"$.variables.withChildTeams",
								equalTo("" + childTeams)
						)
				);
		if (afterChild != null) {
			request.withRequestBody(
					matchingJsonPath(
							"$.variables.afterChild",
							equalTo(afterChild)
					)
			);
		}
		stubFor(
				request.willReturn(
						okJson(
								"{\"data\": {\"organization\": {\"team\": {"
										+ lists + "}}}}"
						)
				)
		);
	}

	/** Read as an empty list, each would make --fix add everybody anew. */
	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			quoteCharacter = '`',
			value = {
					"{\"data\": {\"organization\": {\"team\": null}}} | lacks team",
					"{\"data\": {\"organization\": null}} | lacks organization",
					"{\"data\": {\"organization\": {\"team\": {\"members\": {\"pageInfo\": {\"hasNextPage\": false}, \"edges\": null}}}}} | lacks members",
					"{\"data\": {\"organization\": {\"team\": {\"members\": {\"pageInfo\": {\"hasNextPage\": false}, \"edges\": [null]}}}}} | an entry of members",
					"{\"data\": {\"organization\": {\"team\": {\"members\": {\"pageInfo\": {\"hasNextPage\": false}, \"edges\": [{\"role\": \"OWNER\", \"node\": {\"login\": \"a\"}}]}}}}} | does not know the team role OWNER",
					"{\"data\": {\"organization\": {\"team\": {\"members\": {\"edges\": []}}}}} | lacks pageInfo",
					"{\"data\": {\"organization\": {\"team\": {\"members\": {\"pageInfo\": {\"hasNextPage\": false}, \"edges\": []}}}}} | lacks childTeams",
					"{\"data\": {\"organization\": {\"team\": {\"members\": {\"pageInfo\": {\"hasNextPage\": false}, \"edges\": []}, \"childTeams\": {\"pageInfo\": {\"hasNextPage\": false}, \"nodes\": [null]}}}}} | an entry of childTeams",
					"{\"errors\": [{\"message\": \"no scope\"}], \"data\": null} | no scope" }
	)
	void anAnswerThatDoesNotSayWhoIsAMemberFails(String answer, String reason) {
		stubFor(post(urlPathEqualTo("/graphql")).willReturn(okJson(answer)));

		assertThatThrownBy(() -> client.getTeamMembers("acme", "core"))
				.isInstanceOf(GitHubApiException.class)
				.hasMessageContaining("members of team core in acme")
				.hasMessageContaining(reason);
	}

	@Test
	void aRefusedRequestFails() {
		stubFor(
				post(urlPathEqualTo("/graphql"))
						.willReturn(aResponse().withStatus(403))
		);

		assertThatThrownBy(() -> client.getTeamMembers("acme", "core"))
				.isInstanceOf(GitHubApiException.class)
				.hasMessageContaining("HTTP 403");
	}

}
