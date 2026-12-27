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
import java.util.function.BinaryOperator;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.SettingsServer;

/** An organization's budgets, through the checker. */
class OrgBudgetsTest {

	private static final String BUDGETS = "/settings/billing/budgets";
	private static final String LISTING = BUDGETS + "?per_page=100";
	private static final String GROUP = "org_budgets.";
	/** As a new organization had it on 2026-12-26, with three more like it. */
	private static final String ACTIONS = """
			{"id": "a", "budget_type": "ProductPricing", "budget_product_sku": "actions",
			 "budget_scope": "organization", "budget_entity_name": "acme",
			 "budget_amount": 0, "prevent_further_usage": true,
			 "budget_alerting": {"will_alert": true, "alert_recipients": ["Mona"]}}
			""";
	private static final String PACKAGES = ACTIONS
			.replace("\"actions\"", "\"packages\"")
			.replace("\"a\"", "\"p\"");

	private static final SettingsServer GITHUB = new SettingsServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	@BeforeEach
	void setUp() {
		GITHUB.reset();
		has(ACTIONS, PACKAGES);
		BinaryOperator<JsonNode> merge = (old, body) -> {
			ObjectNode budget = old.path("budget").deepCopy();
			budget.setAll((ObjectNode) body);
			return ((ObjectNode) old.deepCopy()).set("budget", budget);
		};
		GITHUB.serve(BUDGETS + "/a", answer(ACTIONS), 200, merge);
		GITHUB.serve(BUDGETS, answer("{\"id\": \"new\"}"), 200, merge);
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
	}

	private static void has(String... budgets) {
		GITHUB.serve(
				LISTING,
				"{\"budgets\": [" + String.join(",", budgets) + "]}",
				200,
				(old, _) -> old
		);
	}

	private static String answer(String budget) {
		return "{\"message\": \"ok\", \"budget\": " + budget + "}";
	}

	@Test
	void undeclaredSendsNothing() {
		assertThat(run(true, null).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void whatGitHubCreatesWithTheOrganizationNeedsNoEntry() {
		assertThat(run(true, List.of()).status())
				.isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void aFixCarriesTheAlertsNobodyDeclared() {
		var declared = List.of(Desired.budget());

		assertThat(run(false, declared).diffs())
				.containsExactly(GROUP + "actions.amount: want=50 got=0");
		assertThat(messages(run(true, declared)))
				.containsExactly(GROUP + "actions.amount: FIXED");
		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + BUDGETS
						+ "/a {\"budget_amount\":50,\"prevent_further_usage\":true,\"budget_alerting\":{\"will_alert\":true,\"alert_recipients\":[\"Mona\"]}}"
		);
	}

	/** GitHub took the write, and its description promises no part of this. */
	@Test
	void anAnswerThatDoesNotShowTheBudgetIsNoFailure() {
		GITHUB.serve(
				BUDGETS + "/a",
				"{\"message\": \"ok\", \"budget\": {\"id\": \"a\"}}",
				200,
				(old, _) -> old
		);
		GITHUB.serve(BUDGETS, "{\"message\": \"ok\"}", 200, (old, _) -> old);

		assertThat(
				messages(
						run(
								true,
								List.of(
										Desired.budget(),
										Desired.budget()
												.withProduct("codespaces")
								)
						)
				)
		).containsExactlyInAnyOrder(
				GROUP + "actions.amount: FIXED",
				GROUP + "codespaces: FIXED"
		);
	}

	@Test
	void recipientsCountInAnyCase() {
		var budget = Desired.budget().withAmount(0L).withAlerts(true);
		assertThat(
				run(false, List.of(budget.withAlertRecipients(List.of("mona"))))
						.status()
		).isEqualTo(CheckResult.Status.OK);
		assertThat(
				run(
						false,
						List.of(
								budget.withAlertRecipients(
										List.of("mona", "hubot")
								)
						)
				).diffs()
		).containsExactly(GROUP + "actions.alert_recipients missing: [hubot]");
	}

	/** Alone, either could spend more, or stop more, than the two together. */
	@Test
	void aRefusedBudgetIsNotTakenApart() {
		GITHUB.refuse(_ -> true);

		assertThat(
				run(true, List.of(Desired.budget().withStopsUsage(false)))
						.fixReports()
		).hasSize(2).noneMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes()).hasSize(1);
	}

	@Test
	void aMissingBudgetIsCreated() {
		var declared = List.of(
				Desired.budget().withAmount(0L),
				Desired.budget()
						.withProduct(null)
						.withSku("actions_linux")
						.withScope(Drifty.BudgetScope.REPOSITORY)
						.withRepository("web")
						.withStopsUsage(false)
		);

		assertThat(run(false, declared).diffs()).containsExactly(
				GROUP + "actions_linux for repository web: missing"
		);
		assertThat(messages(run(true, declared))).containsExactly(
				GROUP + "actions_linux for repository web: FIXED"
		);
		assertThat(GITHUB.writes()).containsExactly(
				"POST " + BUDGETS
						+ " {\"budget_type\":\"SkuPricing\",\"budget_product_sku\":\"actions_linux\",\"budget_scope\":\"repository\",\"budget_entity_name\":\"web\",\"budget_amount\":50,\"prevent_further_usage\":false}"
		);
	}

	@Test
	void aUsersBudgetForAiCredits() {
		var declared = List.of(
				Desired.budget()
						.withProduct("ai_credits")
						.withScope(Drifty.BudgetScope.USER)
						.withUser("mona")
		);

		assertThat(messages(run(true, declared)))
				.containsExactly(GROUP + "ai_credits for user mona: FIXED");
		assertThat(GITHUB.writes()).containsExactly(
				"POST " + BUDGETS
						+ " {\"budget_type\":\"BundlePricing\",\"budget_product_sku\":\"ai_credits\",\"budget_scope\":\"user\",\"user\":\"mona\",\"budget_amount\":50,\"prevent_further_usage\":true}"
		);
	}

	@Test
	void aNewBudgetUnderAnotherNameIsNotFixed() {
		GITHUB.serve(BUDGETS, "{}", 200, (_, _) -> json(answer(PACKAGES)));

		assertThat(
				messages(
						run(true, List.of(Desired.budget().withProduct("npm")))
				)
		).containsExactly(
				GROUP + "npm: FAILED (created, but GitHub has it as \"packages\": declare it as that, or the next --fix may create another)"
		);
	}

	@Test
	void anExtraBudgetIsReportedAndStays() {
		has(
				ACTIONS,
				PACKAGES.replace("\"budget_amount\": 0", "\"budget_amount\": 9")
		);
		var declared = List.of(Desired.budget().withAmount(0L));

		var check = run(false, declared);
		assertThat(check.diffs()).containsExactly(
				GROUP + "packages: extra (should not exist): amount 9, stops usage"
		);
		assertThat(check.fixPreview()).isEmpty();
		assertThat(messages(run(true, declared))).containsExactly(
				GROUP + "packages: LEFT ALONE (drifty does not delete a budget: that could lift a limit on spending)"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void ofTwoBudgetsForTheSameNoneIsChanged() {
		has(ACTIONS, ACTIONS.replace("\"a\"", "\"b\""));

		assertThat(
				messages(run(true, List.of(Desired.budget())))
		).containsExactly(
				GROUP + "actions: FAILED (GitHub has 2 budgets for this: delete all but one on the website)"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** The type cannot be changed, and a second budget would be created. */
	@Test
	void aBudgetOfAnotherTypeIsNeitherChangedNorDoubled() {
		var declared = List
				.of(Desired.budget().withProduct(null).withSku("actions"));

		assertThat(run(false, declared).diffs()).containsExactly(
				GROUP + "actions: GitHub has it as ProductPricing, which no request can change: declare it as that, or delete it on the website"
		);
		assertThat(messages(run(true, declared))).singleElement()
				.asString()
				.contains(": FAILED (");
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void nothingIsCreatedBesideABudgetDriftyCannotTell() {
		has(ACTIONS.replace("\"budget_product_sku\": \"actions\",", ""));

		assertThat(
				messages(run(true, List.of(Desired.budget())))
		).containsExactlyInAnyOrder(
				GROUP + "a: LEFT ALONE (drifty cannot tell what this budget is for, and creates none while GitHub lists it)",
				GROUP + "actions: FAILED (not created: GitHub lists a budget drifty cannot tell apart, which may be this one)"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void theEnterprisesBudgetIsNotTheOrganizations() {
		has(
				ACTIONS,
				PACKAGES.replace("\"organization\"", "\"cost_center\"")
						.replace("\"budget_amount\": 0", "\"budget_amount\": 9")
		);

		assertThat(run(false, List.of()).status())
				.isEqualTo(CheckResult.Status.OK);
	}

	@Test
	void aRefusedReadIsReportedAndNothingSent() {
		GITHUB.fail(LISTING, 403, "{\"message\": \"Forbidden\"}");
		var declared = List.of(Desired.budget());

		assertThat(run(false, declared).diffs()).containsExactly(
				"org_budgets: want=[actions] unavailable: HTTP 403 GET /settings/billing/budgets on acme: Forbidden"
		);
		run(true, declared);
		assertThat(GITHUB.writes()).isEmpty();
	}

	private static JsonNode json(String text) {
		try {
			return new ObjectMapper().readTree(text);
		} catch (JsonProcessingException e) {
			throw new IllegalStateException(e);
		}
	}

	private static CheckResult.Entry run(
			boolean fix,
			@Nullable List<Drifty.Budget> budgets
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
						.withBudgets(budgets)
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ONLY,
										List.of(Drifty.OrgGroupName.ORG_BUDGETS)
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
