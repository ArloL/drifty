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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

@ExtendWith(LoopbackWireMock.class)
class DirectTeamMembersTest {

	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
	}

	@Test
	void asksForDirectMembersOnlyAndReadsEveryPage() {
		stubFor(
				post(urlPathEqualTo("/graphql")).withRequestBody(
						matchingJsonPath("$.variables[?(@.after == null)]")
				)
						.willReturn(
								okJson(
										"""
												{"data": {"organization": {"team": {"members": {
												  "pageInfo": {"hasNextPage": true, "endCursor": "next"},
												  "edges": [{"role": "MEMBER", "node": {"login": "alice"}}]}}}}}
												"""
								)
						)
		);
		stubFor(
				post(urlPathEqualTo("/graphql")).withRequestBody(
						matchingJsonPath("$.variables.after", equalTo("next"))
				)
						.willReturn(
								okJson(
										"""
												{"data": {"organization": {"team": {"members": {
												  "pageInfo": {"hasNextPage": false, "endCursor": "end"},
												  "edges": [{"role": "MAINTAINER", "node": {"login": "bob"}}]}}}}}
												"""
								)
						)
		);

		assertThat(client.getDirectTeamMembers("acme", "core")).containsExactly(
				new TeamMember("alice", TeamMember.Role.MEMBER),
				new TeamMember("bob", TeamMember.Role.MAINTAINER)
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
					"{\"errors\": [{\"message\": \"no scope\"}], \"data\": null} | no scope" }
	)
	void anAnswerThatDoesNotSayWhoIsAMemberFails(String answer, String reason) {
		stubFor(post(urlPathEqualTo("/graphql")).willReturn(okJson(answer)));

		assertThatThrownBy(() -> client.getDirectTeamMembers("acme", "core"))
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

		assertThatThrownBy(() -> client.getDirectTeamMembers("acme", "core"))
				.isInstanceOf(GitHubApiException.class)
				.hasMessageContaining("HTTP 403");
	}

}
