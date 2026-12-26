package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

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
		answersPolicy("none", "local_only", true);
		stubFor(
				put(urlPathEqualTo("/orgs/my-org/actions/permissions"))
						.willReturn(aResponse().withStatus(204))
		);
		var group = new OrgActionsPermissionsDriftGroup(
				Desired.actionsPermissions()
						.withEnabledRepositories(
								Drifty.ActionsEnabledRepositories.NONE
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
						  "enabled_repositories": "none",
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

}
