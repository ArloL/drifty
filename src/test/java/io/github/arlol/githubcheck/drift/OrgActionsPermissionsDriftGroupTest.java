package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.getAllServeEvents;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;

import io.github.arlol.githubcheck.actual.ActualOrgActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualSelectedActions;
import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;
import io.github.arlol.githubcheck.client.AllowedActions;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

@ExtendWith(LoopbackWireMock.class)
class OrgActionsPermissionsDriftGroupTest {

	/** A policy somebody restricted by hand, and a config that says nothing. */
	@Test
	void anUndeclaredPolicyIsLeftAlone() {
		var group = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions(),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.SELECTED,
						AllowedActions.SELECTED,
						true,
						new ActualSelectedActions(false, false, List.of()),
						List.of("one")
				),
				null,
				"my-org"
		);

		assertThat(group.detect()).flatExtracting(DriftFix::items).isEmpty();
	}

	/** The PUT replaces the policy, so the rest has to be in it. */
	@Test
	void aFixKeepsWhatTheConfigDoesNotDeclare(WireMockRuntimeInfo wm) {
		stubFor(
				put(urlPathEqualTo("/orgs/my-org/actions/permissions"))
						.willReturn(aResponse().withStatus(204))
		);
		answersPolicy("selected", "local_only", true);
		var group = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withAllowedActions(Drifty.AllowedActions.LOCAL_ONLY),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.SELECTED,
						AllowedActions.SELECTED,
						true,
						null
				),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				"my-org"
		);

		assertThat(group.detect().getFirst().fix().execute().unfixedItems())
				.isEmpty();
		verify(
				putRequestedFor(
						urlPathEqualTo("/orgs/my-org/actions/permissions")
				).withRequestBody(equalToJson("""
						{
						  "enabled_repositories": "selected",
						  "allowed_actions": "local_only",
						  "sha_pinning_required": true
						}"""))
		);
	}

	@Test
	void anAllowListFixKeepsWhatTheConfigDoesNotDeclare(
			WireMockRuntimeInfo wm
	) {
		stubFor(
				put(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/selected-actions"
						)
				).willReturn(aResponse().withStatus(204))
		);
		answersAllowList(false, false, "\"octo/*\"");
		// allowedActions is not declared either: GitHub says selected.
		var group = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withSelectedActions(
								Desired.selectedActions()
										.withPatternsAllowed(List.of("octo/*"))
						),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.ALL,
						AllowedActions.SELECTED,
						true,
						new ActualSelectedActions(false, false, List.of())
				),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				"my-org"
		);

		assertThat(group.detect().getLast().fix().execute().unfixedItems())
				.isEmpty();
		verify(
				putRequestedFor(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/selected-actions"
						)
				).withRequestBody(equalToJson("""
						{
						  "github_owned_allowed": false,
						  "verified_allowed": false,
						  "patterns_allowed": ["octo/*"]
						}"""))
		);
	}

	/** Tried one by one, Actions would run without the pinning. */
	@Test
	void actionsStaysOffWhenTheRestOfThePolicyIsRefused(
			WireMockRuntimeInfo wm
	) {
		stubFor(
				put(urlPathEqualTo("/orgs/my-org/actions/permissions"))
						.willReturn(aResponse().withStatus(409))
		);
		var group = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withEnabledRepositories(
								Drifty.ActionsEnabledRepositories.ALL
						)
						.withShaPinningRequired(true),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.NONE,
						AllowedActions.ALL,
						false,
						null
				),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				"my-org"
		);

		assertThat(group.detect().getFirst().fix().execute().unfixedItems())
				.hasSize(2);
		verify(
				1,
				putRequestedFor(
						urlPathEqualTo("/orgs/my-org/actions/permissions")
				)
		);
	}

	private static final String POLICY = "/orgs/my-org/actions/permissions";

	private static ActualOrgActionsPermissions switchedOff() {
		return new ActualOrgActionsPermissions(
				ActionsEnabledRepositories.NONE,
				null,
				null,
				null
		);
	}

	/** Ignored, a declared list would read as one that holds. */
	@Test
	void aListGitHubHasNoUseForIsReportedWithWhatToDeclare() {
		var fixes = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withSelectedActions(
								Desired.selectedActions()
										.withVerifiedAllowed(false)
						)
						.withSelectedRepositories(List.of()),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.ALL,
						AllowedActions.LOCAL_ONLY,
						false,
						null
				),
				null,
				"my-org"
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::message)
				.containsExactly(
						"org_actions_permissions.selected_actions: applies only under \"selected\", and GitHub has \"local_only\": declare allowedActions = \"selected\"",
						"org_actions_permissions.selected_repositories: applies only under \"selected\", and GitHub has \"all\": declare enabledRepositories = \"selected\""
				);
		assertThat(fixes).filteredOn(fix -> !fix.items().isEmpty())
				.noneMatch(DriftFix::actionable);
	}

	@Test
	void whileActionsIsOffTheRestIsReportedAsNotCompared() {
		var declared = Desired.actionsPermissions()
				.withAllowedActions(Drifty.AllowedActions.SELECTED)
				.withShaPinningRequired(true)
				.withSelectedActions(
						Desired.selectedActions().withVerifiedAllowed(false)
				)
				.withSelectedRepositories(List.of("one"));

		var fixes = new OrgActionsPermissionsDriftGroup(
				declared,
				switchedOff(),
				null,
				"my-org"
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::message)
				.containsExactly(
						Stream.of(
								"allowed_actions",
								"sha_pinning_required",
								"selected_actions",
								"selected_repositories"
						)
								.map(
										field -> "org_actions_permissions."
												+ field
												+ ": not compared while Actions is off for the organization: declare enabledRepositories, \"none\" to keep it off"
								)
								.toArray(String[]::new)
				);
		assertThat(fixes).noneMatch(DriftFix::actionable);

		// Meant to be off, there is nothing left to say.
		assertThat(
				new OrgActionsPermissionsDriftGroup(
						declared.withEnabledRepositories(
								Drifty.ActionsEnabledRepositories.NONE
						),
						switchedOff(),
						null,
						"my-org"
				).detect()
		).flatExtracting(DriftFix::items).isEmpty();
	}

	/** Turned on with the pinning reset, Actions would run more than before. */
	@Test
	void actionsStaysOffWhereNobodyKnowsWhatWouldApply(WireMockRuntimeInfo wm) {
		var fixes = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withEnabledRepositories(
								Drifty.ActionsEnabledRepositories.SELECTED
						)
						.withAllowedActions(Drifty.AllowedActions.LOCAL_ONLY)
						.withSelectedRepositories(List.of("one")),
				switchedOff(),
				Map.of("one", 10L),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				"my-org"
		).detect();

		assertThat(fixes).noneMatch(DriftFix::actionable)
				.flatExtracting(fix -> fix.fix().execute().unfixedItems())
				.hasSize(3)
				.extracting(FixResult.Unfixed::reason)
				.containsOnly(
						"GitHub does not show shaPinningRequired while Actions is off, and nobody knows what turning it on would apply: declare shaPinningRequired"
				);
		verify(0, anyRequestedFor(anyUrl()));
	}

	/** GitHub answers the pinning with false while Actions is off. */
	@Test
	void turningActionsOnSendsTheDeclaredFalseToo(WireMockRuntimeInfo wm) {
		stubFor(
				put(urlPathEqualTo(POLICY))
						.willReturn(aResponse().withStatus(204))
		);
		answersPolicy("all", "local_only", false);
		var policy = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withEnabledRepositories(
								Drifty.ActionsEnabledRepositories.ALL
						)
						.withAllowedActions(Drifty.AllowedActions.LOCAL_ONLY)
						.withShaPinningRequired(false),
				switchedOff(),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				"my-org"
		).detect().getFirst();

		assertThat(policy.fix().execute().unfixedItems()).isEmpty();
		verify(
				putRequestedFor(urlPathEqualTo(POLICY)).withRequestBody(
						equalToJson(
								"""
										{"enabled_repositories": "all", "allowed_actions": "local_only",
										 "sha_pinning_required": false}
										"""
						)
				)
		);
	}

	/**
	 * Carried along, the policy is safe from a PUT that resets what it leaves
	 * out. A repository refuses that, and keeps what is left out.
	 */
	@Test
	void turningActionsOffKeepsThePolicyOrGoesOutByItself(
			WireMockRuntimeInfo wm
	) {
		stubFor(
				put(urlPathEqualTo(POLICY))
						.willReturn(aResponse().withStatus(409))
		);
		String alone = "{\"enabled_repositories\": \"none\"}";
		stubFor(
				put(urlPathEqualTo(POLICY)).withRequestBody(equalToJson(alone))
						.willReturn(aResponse().withStatus(204))
		);
		stubFor(get(urlPathEqualTo(POLICY)).willReturn(okJson("""
				{"enabled_repositories": "none", "sha_pinning_required": false}
				""")));
		var fixes = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withEnabledRepositories(
								Drifty.ActionsEnabledRepositories.NONE
						)
						.withShaPinningRequired(false),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.ALL,
						AllowedActions.LOCAL_ONLY,
						true,
						null
				),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				"my-org"
		).detect();

		assertThat(fixes).singleElement()
				.satisfies(
						fix -> assertThat(fix.fix().execute().unfixedItems())
								.isEmpty()
				);
		verify(2, putRequestedFor(urlPathEqualTo(POLICY)));
		verify(
				putRequestedFor(urlPathEqualTo(POLICY)).withRequestBody(
						equalToJson(
								"""
										{"enabled_repositories": "none", "allowed_actions": "local_only",
										 "sha_pinning_required": true}
										"""
						)
				)
		);
		verify(
				putRequestedFor(urlPathEqualTo(POLICY))
						.withRequestBody(equalToJson(alone))
		);
	}

	/** Each request is the whole policy, so the second carries the first. */
	@Test
	void aRetryKeepsTheFieldWrittenBefore(WireMockRuntimeInfo wm) {
		stubFor(
				put(urlPathEqualTo(POLICY))
						.willReturn(aResponse().withStatus(409))
		);
		stubFor(put(urlPathEqualTo(POLICY)).withRequestBody(equalToJson("""
				{"enabled_repositories": "all",
				 "allowed_actions": "local_only",
				 "sha_pinning_required": false}
				""")).willReturn(aResponse().withStatus(204)));
		answersPolicy("all", "local_only", false);
		var policy = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withEnabledRepositories(
								Drifty.ActionsEnabledRepositories.SELECTED
						)
						.withAllowedActions(Drifty.AllowedActions.LOCAL_ONLY)
						.withShaPinningRequired(true),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.ALL,
						AllowedActions.ALL,
						false,
						null
				),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				"my-org"
		).detect().getFirst();

		assertThat(policy.fix().execute().unfixedItems())
				.extracting(unfixed -> unfixed.item().path())
				.containsExactly(
						"org_actions_permissions.enabled_repositories",
						"org_actions_permissions.sha_pinning_required"
				);
		verify(
				putRequestedFor(urlPathEqualTo(POLICY)).withRequestBody(
						equalToJson(
								"""
										{"enabled_repositories": "all", "allowed_actions": "local_only",
										 "sha_pinning_required": true}
										"""
						)
				)
		);
	}

	private static final String ALLOW_LIST = """
			{"github_owned_allowed": %s, "verified_allowed": %s,
			 "patterns_allowed": [%s]}
			""";

	private static MappingBuilder allowList() {
		return get(
				urlPathEqualTo(
						"/orgs/my-org/actions/permissions/selected-actions"
				)
		);
	}

	private static void answersAllowList(
			boolean githubOwned,
			boolean verified,
			String patterns
	) {
		stubFor(
				allowList().willReturn(
						okJson(
								ALLOW_LIST.formatted(
										githubOwned,
										verified,
										patterns
								)
						)
				)
		);
	}

	private static void answersPolicy(
			String enabledRepositories,
			String allowedActions,
			boolean shaPinningRequired
	) {
		stubFor(
				get(urlPathEqualTo("/orgs/my-org/actions/permissions"))
						.willReturn(
								okJson(
										"""
												{"enabled_repositories": "%s",
												 "allowed_actions": "%s",
												 "sha_pinning_required": %s}
												""".formatted(
												enabledRepositories,
												allowedActions,
												shaPinningRequired
										)
								)
						)
		);
	}

	@Test
	void detectsAllowedActionsDrift() {
		var group = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withAllowedActions(Drifty.AllowedActions.LOCAL_ONLY),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.ALL,
						AllowedActions.ALL,
						false,
						null
				),
				null,
				"my-org"
		);

		assertThat(group.detect()).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactly("org_actions_permissions.allowed_actions");
	}

	@Test
	void detectsPatternDriftWhenSelected() {
		var group = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withAllowedActions(Drifty.AllowedActions.SELECTED)
						.withSelectedActions(
								Desired.selectedActions()
										.withPatternsAllowed(
												List.of("my-org/*")
										)
						),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.ALL,
						AllowedActions.SELECTED,
						false,
						new ActualSelectedActions(true, false, List.of())
				),
				null,
				"my-org"
		);

		assertThat(group.detect()).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactly(
						"org_actions_permissions.selected_actions.patterns_allowed"
				);
	}

	/**
	 * The selection is compared only when one side is {@code selected}, and is
	 * written as ids resolved through the repository listing.
	 */
	@Test
	void selectedRepositoriesAreComparedAndWrittenAsIds(
			WireMockRuntimeInfo wm
	) {
		var client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		stubFor(
				put(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/repositories"
						)
				).willReturn(aResponse().withStatus(204))
		);
		var unselected = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions(),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.ALL,
						AllowedActions.ALL,
						false,
						null,
						List.of("stale")
				),
				Map.of("one", 10L),
				client,
				"my-org"
		);
		assertThat(unselected.detect()).flatExtracting(DriftFix::items)
				.isEmpty();

		var group = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withEnabledRepositories(
								Drifty.ActionsEnabledRepositories.SELECTED
						)
						.withSelectedRepositories(List.of("one")),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.SELECTED,
						AllowedActions.ALL,
						false,
						null,
						List.of()
				),
				Map.of("one", 10L),
				client,
				"my-org"
		);

		var fixes = group.detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::path)
				.containsExactly(
						"org_actions_permissions.selected_repositories"
				);
		var selection = fixes.stream()
				.filter(f -> !f.items().isEmpty())
				.findFirst()
				.orElseThrow();
		assertThat(selection.fix().execute().unfixedItems()).isEmpty();
		verify(
				putRequestedFor(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/repositories"
						)
				).withRequestBody(
						equalToJson("{\"selected_repository_ids\": [10]}")
				)
		);
	}

	/**
	 * Detecting the drift and writing it are separate halves, and only the
	 * first was tested: the policy fix compared three settings, built the
	 * request and nothing ran it, so dropping the write entirely broke no test.
	 */
	@Test
	void thePolicyFixWritesTheThreeSettingsItCompared(WireMockRuntimeInfo wm) {
		answersPolicy("selected", "local_only", true);
		stubFor(
				put(urlPathEqualTo("/orgs/my-org/actions/permissions"))
						.willReturn(aResponse().withStatus(204))
		);
		var group = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withEnabledRepositories(
								Drifty.ActionsEnabledRepositories.SELECTED
						)
						.withAllowedActions(Drifty.AllowedActions.LOCAL_ONLY)
						.withShaPinningRequired(true),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.ALL,
						AllowedActions.ALL,
						false,
						null,
						List.of()
				),
				Map.of(),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				"my-org"
		);

		var policy = group.detect().getFirst();

		assertThat(policy.items()).extracting(DriftItem::path)
				.containsExactlyInAnyOrder(
						"org_actions_permissions.enabled_repositories",
						"org_actions_permissions.allowed_actions",
						"org_actions_permissions.sha_pinning_required"
				);
		assertThat(policy.fix().execute().unfixedItems()).isEmpty();
		verify(
				putRequestedFor(
						urlPathEqualTo("/orgs/my-org/actions/permissions")
				).withRequestBody(equalToJson("""
						{
						  "enabled_repositories": "selected",
						  "allowed_actions": "local_only",
						  "sha_pinning_required": true
						}"""))
		);
	}

	/**
	 * docs/drift-groups.md: "a name that is not in it fails the whole fix
	 * rather than writing a shorter list and reporting success." The shorter
	 * list is the dangerous half — it would take Actions away from every
	 * repository the config named that drifty could not resolve, and report
	 * FIXED. Nothing tested it.
	 */
	@Test
	void aRepositoryNameWithNoIdFailsTheFixInsteadOfWritingAShorterList(
			WireMockRuntimeInfo wm
	) {
		stubFor(
				put(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/repositories"
						)
				).willReturn(aResponse().withStatus(204))
		);
		var group = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withEnabledRepositories(
								Drifty.ActionsEnabledRepositories.SELECTED
						)
						.withSelectedRepositories(List.of("known", "unknown")),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.SELECTED,
						AllowedActions.ALL,
						false,
						null,
						List.of()
				),
				Map.of("known", 10L),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				"my-org"
		);

		var selection = group.detect()
				.stream()
				.filter(f -> !f.items().isEmpty())
				.findFirst()
				.orElseThrow();
		var result = selection.fix().execute();

		assertThat(result.unfixedItems()).singleElement().satisfies(unfixed -> {
			assertThat(unfixed.item().path())
					.isEqualTo("org_actions_permissions.selected_repositories");
			assertThat(unfixed.reason())
					.isEqualTo("no repository unknown in my-org");
		});
		verify(
				0,
				putRequestedFor(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/repositories"
						)
				)
		);
	}

	/** The selected-actions allow-list is its own endpoint and its own fix. */
	@Test
	void theSelectedActionsFixWritesTheAllowList(WireMockRuntimeInfo wm) {
		answersAllowList(false, true, "\"octo/*@*\"");
		stubFor(
				put(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/selected-actions"
						)
				).willReturn(aResponse().withStatus(204))
		);
		var group = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withAllowedActions(Drifty.AllowedActions.SELECTED)
						.withSelectedActions(
								Desired.selectedActions()
										.withGithubOwnedAllowed(false)
										.withVerifiedAllowed(true)
										.withPatternsAllowed(
												List.of("octo/*@*")
										)
						),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.ALL,
						AllowedActions.SELECTED,
						false,
						new ActualSelectedActions(true, false, List.of()),
						List.of()
				),
				Map.of(),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				"my-org"
		);

		var selectedActions = group.detect()
				.stream()
				.filter(f -> !f.items().isEmpty())
				.findFirst()
				.orElseThrow();

		assertThat(selectedActions.fix().execute().unfixedItems()).isEmpty();
		verify(
				putRequestedFor(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/selected-actions"
						)
				).withRequestBody(equalToJson("""
						{
						  "github_owned_allowed": false,
						  "verified_allowed": true,
						  "patterns_allowed": ["octo/*@*"]
						}"""))
		);
	}

	/**
	 * GitHub pre-fills the list when {@code selected} is turned on, so a
	 * declared list that allows nothing has to be written too.
	 */
	@ParameterizedTest
	@EnumSource(
			value = AllowedActions.class,
			names = "SELECTED",
			mode = EnumSource.Mode.EXCLUDE
	)
	void turningSelectedOnWritesAListThatAllowsNothing(
			AllowedActions before,
			WireMockRuntimeInfo wm
	) {
		answersPolicy("all", "selected", false);
		// What GitHub fills in, and then what the fix makes of it.
		stubFor(
				allowList().inScenario("list")
						.willReturn(
								okJson(ALLOW_LIST.formatted(true, false, ""))
						)
		);
		stubFor(
				allowList().inScenario("list")
						.whenScenarioStateIs("written")
						.willReturn(
								okJson(ALLOW_LIST.formatted(false, false, ""))
						)
		);
		stubFor(
				put(urlPathEqualTo("/orgs/my-org/actions/permissions"))
						.willReturn(aResponse().withStatus(204))
		);
		stubFor(
				put(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/selected-actions"
						)
				).inScenario("list")
						.willSetStateTo("written")
						.willReturn(aResponse().withStatus(204))
		);

		var fixes = allowingNothing(
				Drifty.AllowedActions.SELECTED,
				before,
				new GitHubClient(wm.getHttpBaseUrl(), "test-token")
		).detect();

		// The policy first: GitHub refuses the list until it is applied.
		assertThat(fixes).flatExtracting(DriftFix::items)
				.extracting(DriftItem::message)
				.containsExactly(
						"org_actions_permissions.allowed_actions: want=selected got="
								+ before.name().toLowerCase(Locale.ROOT),
						"org_actions_permissions.selected_actions.github_owned_allowed: want=false got=null",
						"org_actions_permissions.selected_actions.verified_allowed: want=false got=null",
						"org_actions_permissions.selected_actions.patterns_allowed: want=[] got=null"
				);
		for (var fix : fixes) {
			if (!fix.items().isEmpty()) {
				assertThat(fix.fix().execute().unfixedItems()).isEmpty();
			}
		}
		verify(
				putRequestedFor(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/selected-actions"
						)
				).withRequestBody(equalToJson("""
						{
						  "github_owned_allowed": false,
						  "verified_allowed": false,
						  "patterns_allowed": []
						}"""))
		);
	}

	/** GitHub has no list outside {@code selected}, and refuses one. */
	@Test
	void aListThatAllowsNothingIsNoDriftWhereSelectedIsNotWanted() {
		assertThat(
				allowingNothing(
						Drifty.AllowedActions.ALL,
						AllowedActions.ALL,
						null
				).detect()
		).flatExtracting(DriftFix::items).isEmpty();
	}

	private static OrgActionsPermissionsDriftGroup allowingNothing(
			Drifty.AllowedActions wanted,
			AllowedActions actual,
			GitHubClient client
	) {
		return new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withAllowedActions(wanted)
						.withSelectedActions(
								Desired.selectedActions()
										.withGithubOwnedAllowed(false)
										.withVerifiedAllowed(false)
										.withPatternsAllowed(List.of())
						),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.ALL,
						actual,
						false,
						null
				),
				client,
				"my-org"
		);
	}

	@Test
	void aSelectedRepositoryInAnotherCaseIsTheSame(WireMockRuntimeInfo wm) {
		stubFor(
				put(
						urlPathEqualTo(
								"/orgs/my-org/actions/permissions/repositories"
						)
				).willReturn(aResponse().withStatus(204))
		);
		var fixes = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withEnabledRepositories(
								Drifty.ActionsEnabledRepositories.SELECTED
						)
						.withSelectedRepositories(List.of("One")),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.SELECTED,
						AllowedActions.ALL,
						false,
						null,
						List.of("one", "two")
				),
				Map.of("one", 10L),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				"my-org"
		).detect();

		assertThat(fixes).flatExtracting(DriftFix::items)
				.containsExactly(
						new DriftItem.SetDrift(
								"org_actions_permissions.selected_repositories",
								Set.of(),
								Set.of("two")
						)
				);
		assertThat(fixes.getLast().fix().execute().unfixedItems()).isEmpty();
	}

	private static final String SELECTION = POLICY + "/repositories";

	/** The PUTs in the order they went out, as path and body. */
	private static List<String> puts() {
		return getAllServeEvents().stream()
				.map(ServeEvent::getRequest)
				.filter(request -> "PUT".equals(request.getMethod().getName()))
				.map(
						request -> request.getUrl()
								.substring("/orgs/my-org/actions/".length())
								+ " " + request.getBodyAsString()
				)
				.toList()
				.reversed();
	}

	private static void answersSelection(String... names) {
		stubFor(
				get(urlPathEqualTo(SELECTION)).willReturn(
						okJson(
								Stream.of(names)
										.map(
												"{\"name\": \"%s\", \"archived\": false}"::formatted
										)
										.collect(
												Collectors.joining(
														",",
														"{\"repositories\": [",
														"]}"
												)
										)
						)
				)
		);
	}

	private static OrgActionsPermissionsDriftGroup selecting(
			List<String> repositories,
			ActualOrgActionsPermissions actual,
			WireMockRuntimeInfo wm
	) {
		return new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withEnabledRepositories(
								Drifty.ActionsEnabledRepositories.SELECTED
						)
						.withAllowedActions(Drifty.AllowedActions.ALL)
						.withShaPinningRequired(false)
						.withSelectedRepositories(repositories),
				actual,
				Map.of("one", 10L),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				"my-org"
		);
	}

	private static List<FixResult.Unfixed> fixAll(DriftGroup<?> group) {
		return group.detect()
				.stream()
				.filter(fix -> !fix.items().isEmpty())
				.flatMap(fix -> fix.fix().execute().unfixedItems().stream())
				.toList();
	}

	/**
	 * Until the list is written, the one GitHub remembers applies. It must not
	 * get what the repositories on it could not do before.
	 */
	@Test
	void switchingToAnEmptySelectionWritesItBeforeAnythingIsLoosened(
			WireMockRuntimeInfo wm
	) {
		answersPolicy("selected", "local_only", true);
		stubFor(
				put(urlPathEqualTo(POLICY))
						.willReturn(aResponse().withStatus(204))
		);
		stubFor(
				put(urlPathEqualTo(SELECTION))
						.willReturn(aResponse().withStatus(204))
		);
		var group = selecting(
				List.of(),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.ALL,
						AllowedActions.LOCAL_ONLY,
						true,
						null
				),
				wm
		);

		assertThat(group.detect().getFirst().items())
				.extracting(DriftItem::message)
				.containsExactly(
						"org_actions_permissions.enabled_repositories: want=selected got=all",
						"org_actions_permissions.selected_repositories: want=[] got=null"
				);
		fixAll(group);

		assertThat(puts().subList(0, 3)).containsExactly(
				"permissions {\"enabled_repositories\":\"selected\",\"allowed_actions\":\"local_only\",\"sha_pinning_required\":true}",
				"permissions/repositories {\"selected_repository_ids\":[]}",
				"permissions {\"enabled_repositories\":\"selected\",\"allowed_actions\":\"all\",\"sha_pinning_required\":false}"
		);
	}

	@Test
	void turningActionsOnWritesTheSelectionFirst(WireMockRuntimeInfo wm) {
		answersPolicy("selected", "all", false);
		answersSelection();
		stubFor(
				put(urlPathEqualTo(POLICY))
						.willReturn(aResponse().withStatus(204))
		);
		stubFor(
				put(urlPathEqualTo(SELECTION))
						.willReturn(aResponse().withStatus(204))
		);

		assertThat(fixAll(selecting(List.of(), switchedOff(), wm))).isEmpty();

		assertThat(puts()).containsExactly(
				"permissions/repositories {\"selected_repository_ids\":[]}",
				"permissions {\"enabled_repositories\":\"selected\",\"allowed_actions\":\"all\",\"sha_pinning_required\":false}"
		);
	}

	/** A 204 for a list GitHub then does not apply. */
	@Test
	void aSelectionThatDidNotSurviveTurningActionsOnIsWrittenAgain(
			WireMockRuntimeInfo wm
	) {
		answersPolicy("selected", "all", false);
		answersSelection("one", "remembered");
		stubFor(
				put(urlPathEqualTo(POLICY))
						.willReturn(aResponse().withStatus(204))
		);
		stubFor(
				put(urlPathEqualTo(SELECTION))
						.willReturn(aResponse().withStatus(204))
		);

		assertThat(fixAll(selecting(List.of("One"), switchedOff(), wm)))
				.isEmpty();

		assertThat(puts()).hasSize(3)
				.last()
				.isEqualTo(
						"permissions/repositories {\"selected_repository_ids\":[10]}"
				);
	}

	/** The remembered list would run until it is replaced. */
	@Test
	void actionsStaysOffWhenGitHubRefusesTheSelection(WireMockRuntimeInfo wm) {
		stubFor(
				put(urlPathEqualTo(SELECTION))
						.willReturn(aResponse().withStatus(409))
		);

		assertThat(fixAll(selecting(List.of(), switchedOff(), wm))).hasSize(4)
				.extracting(FixResult.Unfixed::reason)
				.allSatisfy(
						reason -> assertThat(reason).startsWith(
								"Actions stays off: GitHub does not take the list of repositories before Actions is on"
						)
				);
		assertThat(puts()).hasSize(1);
	}

	@Test
	void anUnknownRepositoryStopsTheSwitchToTheSelection(
			WireMockRuntimeInfo wm
	) {
		var group = selecting(
				List.of("unknown"),
				new ActualOrgActionsPermissions(
						ActionsEnabledRepositories.ALL,
						AllowedActions.ALL,
						false,
						null
				),
				wm
		);

		assertThat(fixAll(group)).hasSize(2)
				.extracting(FixResult.Unfixed::reason)
				.containsOnly("no repository unknown in my-org");
		assertThat(puts()).isEmpty();
	}

	@Test
	void actionsStaysOffWhereNobodyKnowsTheSelection(WireMockRuntimeInfo wm) {
		var group = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withEnabledRepositories(
								Drifty.ActionsEnabledRepositories.SELECTED
						)
						.withAllowedActions(Drifty.AllowedActions.ALL)
						.withShaPinningRequired(false),
				switchedOff(),
				new GitHubClient(wm.getHttpBaseUrl(), "test-token"),
				"my-org"
		);

		assertThat(group.detect()).noneMatch(DriftFix::actionable);
		assertThat(fixAll(group)).extracting(FixResult.Unfixed::reason)
				.allSatisfy(
						reason -> assertThat(reason)
								.endsWith(": declare selectedRepositories")
				);
	}

}
