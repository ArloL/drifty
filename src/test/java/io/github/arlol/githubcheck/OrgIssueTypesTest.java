package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.SettingsServer;

/** An organization's issue types, through the checker. */
class OrgIssueTypesTest {

	private static final String TYPES = "/issue-types";
	private static final String LISTING = TYPES + "?per_page=100";
	private static final String BUG = TYPES + "/2";
	private static final String GROUP = "org_issue_types.";

	private static final SettingsServer GITHUB = new SettingsServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	@BeforeEach
	void setUp() {
		GITHUB.reset();
		GITHUB.serve(LISTING, """
				[{"id": 1, "name": "Task", "color": "yellow",
				  "description": "A specific piece of work",
				  "is_enabled": true},
				 {"id": 2, "name": "Bug", "color": "red",
				  "description": "An unexpected problem or behavior",
				  "is_enabled": true}]
				""", 200, (types, _) -> types);
		GITHUB.serve(TYPES, "{}", 200, (_, body) -> replaced(3, body));
		GITHUB.serve(BUG, "{}", 200, (_, body) -> replaced(2, body));
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
	}

	/** What GitHub made of a PUT on 2026-12-26. */
	private static JsonNode replaced(long id, JsonNode body) {
		ObjectNode type = body.deepCopy();
		type.put("id", id);
		if (!type.has("color")) {
			type.put("color", "gray");
		}
		if (!type.has("description")) {
			type.putNull("description");
		}
		return type;
	}

	@Test
	void undeclaredSendsNothing() {
		assertThat(run(true, null).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	/** Only the name counts then, and in no case. */
	@Test
	void aTypeWithoutFieldsIsAcceptedAsItIs() {
		assertThat(
				run(
						true,
						Map.of(
								"Task",
								Desired.issueType(),
								"Bug",
								Desired.issueType()
						)
				).status()
		).isEqualTo(CheckResult.Status.OK);
	}

	/** GitHub resets what the PUT leaves out. */
	@Test
	void aFixCarriesWhatIsNotDeclared() {
		var declared = Map.of(
				"Task",
				Desired.issueType(),
				"bug",
				Desired.issueType().withEnabled(false)
		);

		assertThat(run(false, declared).diffs()).containsExactly(
				GROUP + "bug.name: want=bug got=Bug",
				GROUP + "bug.enabled: want=false got=true"
		);
		assertThat(run(true, declared).fixReports()).hasSize(2)
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes()).containsExactly(
				"PUT " + BUG
						+ " {\"name\":\"bug\",\"is_enabled\":false,\"description\":\"An unexpected problem or behavior\",\"color\":\"red\"}"
		);
	}

	@Test
	void anEmptyDescriptionRemovesIt() {
		var declared = Map.of(
				"Task",
				Desired.issueType(),
				"Bug",
				Desired.issueType()
						.withDescription("")
						.withColor(Drifty.IssueTypeColor.PINK)
		);

		assertThat(run(true, declared).fixReports()).hasSize(2)
				.allMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes()).containsExactly(
				"PUT " + BUG
						+ " {\"name\":\"Bug\",\"is_enabled\":true,\"color\":\"pink\"}"
		);
	}

	/** Each request on its own would undo the one before. */
	@Test
	void aRefusedTypeIsNotTakenApart() {
		GITHUB.refuse(body -> true);

		assertThat(
				run(
						true,
						Map.of(
								"Task",
								Desired.issueType(),
								"Bug",
								Desired.issueType()
										.withDescription("x")
										.withEnabled(false)
						)
				).fixReports()
		).hasSize(2).noneMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes()).hasSize(1);
	}

	@Test
	void aMissingTypeIsCreatedAndAnExtraOneStays() {
		var declared = Map.of(
				"Task",
				Desired.issueType(),
				"Incident",
				Desired.issueType().withColor(Drifty.IssueTypeColor.ORANGE)
		);

		var check = run(false, declared);
		assertThat(check.diffs()).containsExactly(
				GROUP + "Incident: missing",
				GROUP + "Bug: extra (should not exist)"
		);
		assertThat(messages(run(true, declared))).containsExactlyInAnyOrder(
				GROUP + "Incident: FIXED",
				GROUP + "Bug: LEFT ALONE (drifty does not delete an issue type: its issues would lose it)"
		);
		assertThat(GITHUB.writes()).containsExactly(
				"POST " + TYPES
						+ " {\"name\":\"Incident\",\"is_enabled\":true,\"color\":\"orange\"}"
		);
		assertThat(
				run(
						false,
						Map.of(
								"Task",
								Desired.issueType(),
								"Bug",
								Desired.issueType()
						)
				).fixPreview()
		).isEmpty();
	}

	@Test
	void aNewTypeGitHubChangedIsNotFixed() {
		GITHUB.serve(
				TYPES,
				"{}",
				200,
				(_, body) -> ((ObjectNode) replaced(3, body))
						.put("is_enabled", true)
		);

		assertThat(
				messages(
						run(
								true,
								Map.of(
										"Task",
										Desired.issueType(),
										"Bug",
										Desired.issueType(),
										"Incident",
										Desired.issueType().withEnabled(false)
								)
						)
				)
		).containsExactly(
				GROUP + "Incident: FAILED (created, but GitHub did not apply all of it)"
		);
	}

	@Test
	void aRefusedReadIsReportedAndNothingSent() {
		GITHUB.fail(LISTING, 404, "{\"message\": \"Not Found\"}");
		var declared = Map.of("Bug", Desired.issueType());

		assertThat(run(false, declared).diffs()).containsExactly(
				"org_issue_types: want=[Bug] unavailable: HTTP 404 GET /issue-types on acme: Not Found"
		);
		run(true, declared);
		assertThat(GITHUB.writes()).isEmpty();
	}

	private static CheckResult.Entry run(
			boolean fix,
			@Nullable Map<String, Drifty.IssueType> types
	) {
		CheckResult.Entry entry = new OrganizationChecker(
				new GitHubClient(
						wm.getRuntimeInfo().getHttpBaseUrl(),
						"test-token"
				),
				fix,
				Map.of(),
				new DriftyState()
		).check(
				"acme",
				Desired.organization()
						.withIssueTypes(types)
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ONLY,
										List.of(
												Drifty.OrgGroupName.ORG_ISSUE_TYPES
										)
								)
						),
				List.of()
		);
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static List<String> messages(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.map(CheckResult.FixReport::message)
				.toList();
	}

}
