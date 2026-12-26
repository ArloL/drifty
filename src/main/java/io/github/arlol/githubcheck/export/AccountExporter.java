package io.github.arlol.githubcheck.export;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.ConfigSpelling;
import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.FetchFailures;
import io.github.arlol.githubcheck.OrgOptInReads;
import io.github.arlol.githubcheck.OrganizationState;
import io.github.arlol.githubcheck.actual.ActualCodeSecurityConfiguration;
import io.github.arlol.githubcheck.actual.ActualCustomProperty;
import io.github.arlol.githubcheck.actual.ActualGitHubCodeSecurityConfiguration;
import io.github.arlol.githubcheck.actual.ActualOrgActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualOrgMember;
import io.github.arlol.githubcheck.actual.ActualOrgSecret;
import io.github.arlol.githubcheck.actual.ActualOrgVariable;
import io.github.arlol.githubcheck.actual.ActualPushProtectionPatterns;
import io.github.arlol.githubcheck.actual.ActualRunnerGroup;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.actual.ActualTeam;
import io.github.arlol.githubcheck.actual.ActualWebhook;
import io.github.arlol.githubcheck.actual.ActualWorkflowPermissions;
import io.github.arlol.githubcheck.client.ActionsEnabledRepositories;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * One account's entry in the exported file: an organization keyed under
 * {@code organizations}, or a personal account under {@code users}.
 * <p>
 * Every other exporter builds one section of {@code Organization}; this class
 * is the only one that knows the schema's own field order and turns a group the
 * token could not read into a note sitting where that section would have been.
 * Position is what tells a reader which section is missing rather than empty —
 * an absent keyed section would otherwise read as "delete all of these" to a
 * later {@code --fix} run.
 * <p>
 * It also owns {@link #addUnmanagedGroups}, the other half of what an
 * unreadable group produces: the note says why, the entry's {@code managed}
 * block is what a later run acts on.
 */
public final class AccountExporter {

	private static final String SECRET_VALUES_NOTE = "secret values are never returned by GitHub; supply them through DRIFTY_GITHUB_SECRETS";

	private static final String UNREADABLE_GROUPS_NOTE = "drifty could not export these groups in full; leaving them unmanaged is what makes this file checkable as written. The reason for each is noted below; drop a name once its reason no longer applies.";

	private AccountExporter() {
	}

	public static PklNode.Member organization(
			OrganizationState state,
			List<FetchFailures.Failure> failures,
			List<PklNode> repositories,
			SchemaDefaults defaults
	) {
		return new PklNode.Field(
				state.login(),
				new PklNode.Obj(
						organizationMembers(
								state,
								failures,
								repositories,
								defaults
						)
				)
		);
	}

	/** A personal account has no org-level settings, only its repositories. */
	public static PklNode.Member user(
			String login,
			List<PklNode> repositories
	) {
		List<PklNode.Member> members = new ArrayList<>();
		Fields.objects("repositories", repositories).ifPresent(members::add);
		return new PklNode.Field(login, new PklNode.Obj(members));
	}

	/**
	 * The entry's body without the keyed wrapper — a seam for a test that
	 * checks every schema field is covered without also parsing the rendered
	 * Pkl back apart.
	 */
	static List<PklNode.Member> organizationMembers(
			OrganizationState state,
			List<FetchFailures.Failure> failures,
			List<PklNode> repositories,
			SchemaDefaults defaults
	) {
		var members = new ArrayList<PklNode.Member>();

		// First, as `managed` is Organization's first field in the schema.
		addUnmanagedGroups(
				members,
				failures.stream().filter(leftUnmanaged(defaults)).toList()
		);

		var settings = state.settings();
		if (settings != null) {
			members.addAll(
					OrganizationExporter
							.settings(settings, defaults.organization())
			);
		}
		addFailureNote(members, failures, Drifty.OrgGroupName.ORG_SETTINGS);

		var actionsPermissions = state.actionsPermissions();
		if (actionsPermissions != null) {
			Fields.nested(
					"actionsPermissions",
					actionsPermissionsMembers(actionsPermissions, defaults)
			).ifPresent(members::add);
		}
		addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_ACTIONS_PERMISSIONS
		);

		var workflowPermissions = state.workflowPermissions();
		if (workflowPermissions != null) {
			members.addAll(
					workflowPermissionsMembers(
							workflowPermissions,
							defaults.organization()
					)
			);
		}
		addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_WORKFLOW_PERMISSIONS
		);

		members.addAll(
				OrgOptInExporter.members(state.optIns(), defaults, failures)
		);

		addSecrets(
				members,
				"actionsSecrets",
				state.actionSecrets(),
				defaults.orgSecret()
		);
		addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_ACTION_SECRETS
		);

		addVariables(
				members,
				"actionsVariables",
				state.actionVariables(),
				defaults.orgVariable()
		);
		addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_ACTION_VARIABLES
		);

		Fields.mapping(
				"webhooks",
				state.webhooks()
						.stream()
						.sorted(Comparator.comparing(ActualWebhook::url))
						.map(
								webhook -> WebhookExporter
										.entry(webhook, defaults.webhook())
						)
						.toList()
		).ifPresent(members::add);
		addFailureNote(members, failures, Drifty.OrgGroupName.ORG_WEBHOOKS);

		Fields.mapping(
				"customProperties",
				state.customProperties()
						.stream()
						.sorted(
								Comparator.comparing(ActualCustomProperty::name)
						)
						.map(
								property -> CustomPropertyExporter.entry(
										property,
										defaults.customProperty()
								)
						)
						.toList()
		).ifPresent(members::add);
		addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_CUSTOM_PROPERTIES
		);

		Fields.mapping(
				"rulesets",
				state.rulesets()
						.stream()
						.filter(r -> r.repositories().undeclarable() == null)
						.sorted(Comparator.comparing(ActualRuleset::name))
						.map(
								ruleset -> RulesetExporter
										.entry(ruleset, defaults, true)
						)
						.toList()
		).ifPresent(members::add);
		addFailureNote(members, failures, Drifty.OrgGroupName.ORG_RULESETS);
		String noRulesets = state.rulesetsUnavailable();
		if (noRulesets != null) {
			members.add(
					Fields.note(
							Drifty.OrgGroupName.ORG_RULESETS + ": " + noRulesets
					)
			);
		}

		var attachedTwice = ActualTypes.attachedTwice(
				state.codeSecurityConfigurations(),
				state.githubCodeSecurityConfigurations()
		);
		Fields.mapping(
				"codeSecurityConfigurations",
				state.codeSecurityConfigurations()
						.stream()
						.filter(c -> c.undeclarable() == null)
						.sorted(
								Comparator.comparing(
										ActualCodeSecurityConfiguration::name
								)
						)
						.map(
								configuration -> CodeSecurityConfigurationExporter
										.entry(
												configuration
														.without(attachedTwice),
												defaults
										)
						)
						.toList()
		).ifPresent(members::add);
		Fields.mapping(
				"githubCodeSecurityConfigurations",
				state.githubCodeSecurityConfigurations()
						.stream()
						.sorted(
								Comparator.comparing(
										ActualGitHubCodeSecurityConfiguration::name
								)
						)
						.map(it -> it.without(attachedTwice))
						.map(CodeSecurityConfigurationExporter::githubEntry)
						.flatMap(Optional::stream)
						.toList()
		).ifPresent(members::add);
		addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_CODE_SECURITY_CONFIGURATIONS
		);

		var patterns = state.pushProtectionPatterns();
		if (patterns != null) {
			members.addAll(pushProtectionPatterns(patterns));
		}
		addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_PUSH_PROTECTION_PATTERNS
		);

		Fields.mapping(
				"teams",
				state.teams()
						.stream()
						.sorted(Comparator.comparing(ActualTeam::slug))
						.map(team -> TeamExporter.entry(team, defaults.team()))
						.toList()
		).ifPresent(members::add);
		addFailureNote(members, failures, Drifty.OrgGroupName.ORG_TEAMS);

		Fields.mapping(
				"members",
				state.members()
						.stream()
						.sorted(Comparator.comparing(ActualOrgMember::login))
						.map(AccountExporter::memberEntry)
						.toList()
		).ifPresent(members::add);
		addFailureNote(members, failures, Drifty.OrgGroupName.ORG_MEMBERS);

		Fields.mapping(
				"runnerGroups",
				state.runnerGroups()
						.stream()
						.sorted(Comparator.comparing(ActualRunnerGroup::name))
						.map(
								runnerGroup -> RunnerGroupExporter.entry(
										runnerGroup,
										defaults.runnerGroup()
								)
						)
						.toList()
		).ifPresent(members::add);
		addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_RUNNER_GROUPS
		);

		Fields.objects("repositories", repositories).ifPresent(members::add);

		return List.copyOf(members);
	}

	/** Those the organization has decided differently from GitHub's default. */
	private static List<PklNode.Member> pushProtectionPatterns(
			ActualPushProtectionPatterns patterns
	) {
		if (patterns.unavailable() != null) {
			return List.of(
					Fields.note(
							Drifty.OrgGroupName.ORG_PUSH_PROTECTION_PATTERNS
									+ ": " + patterns.unavailable()
					)
			);
		}
		return Fields.members(
				Fields.nested(
						"pushProtectionPatterns",
						Fields.members(
								Fields.mapping(
										"provider",
										decided(patterns.provider())
								),
								Fields.mapping(
										"custom",
										decided(patterns.custom())
								)
						)
				)
		);
	}

	private static List<PklNode.Member> decided(
			List<ActualPushProtectionPatterns.Pattern> patterns
	) {
		return patterns.stream()
				.filter(ActualPushProtectionPatterns.Pattern::decided)
				.filter(it -> !it.setting().equals(it.defaultSetting()))
				.sorted(
						Comparator.comparing(
								ActualPushProtectionPatterns.Pattern::type
						)
				)
				.map(it -> Fields.entry(it.type(), it.setting()))
				.toList();
	}

	private static PklNode.Member memberEntry(ActualOrgMember member) {
		return Fields.entry(member.login(), member.role());
	}

	private static List<PklNode.Member> actionsPermissionsMembers(
			ActualOrgActionsPermissions actual,
			SchemaDefaults defaults
	) {
		Drifty.ActionsPermissions base = defaults
				.organization().actionsPermissions;
		String allowedActions = Objects
				.requireNonNullElse(
						base.allowedActions,
						UntouchedActionsPolicy.ALLOWED_ACTIONS
				)
				.toString();
		Boolean shaPinningRequired = Objects.requireNonNullElse(
				base.shaPinningRequired,
				UntouchedActionsPolicy.SHA_PINNING_REQUIRED
		);
		var members = new ArrayList<>(
				Fields.members(
						Fields.field(
								"enabledRepositories",
								ConfigSpelling.of(actual.enabledRepositories()),
								Objects.requireNonNullElse(
										base.enabledRepositories,
										UntouchedActionsPolicy.ENABLED_REPOSITORIES
								).toString()
						),
						Fields.field(
								"allowedActions",
								Objects.requireNonNullElse(
										ConfigSpelling
												.of(actual.allowedActions()),
										allowedActions
								),
								allowedActions
						),
						Fields.field(
								"shaPinningRequired",
								Objects.requireNonNullElse(
										actual.shaPinningRequired(),
										shaPinningRequired
								),
								shaPinningRequired
						)
				)
		);
		// Both lists whole, whatever is on them: there is no untouched one to
		// compare with, and a list left out would read as not compared.
		if (actual
				.enabledRepositories() == ActionsEnabledRepositories.SELECTED) {
			Fields.required(
					"selectedRepositories",
					actual.selectedRepositories()
			).ifPresent(members::add);
		}
		var selectedActions = actual.selectedActions();
		if (selectedActions != null) {
			members.add(
					new PklNode.Field(
							"selectedActions",
							new PklNode.Obj(
									RepositoryExporter.selectedActionsMembers(
											selectedActions
									)
							)
					)
			);
		}
		return members;
	}

	/**
	 * {@link RepositoryExporter#leftUnmanaged} for the organization's own
	 * groups.
	 */
	public static Predicate<FetchFailures.Failure> leftUnmanaged(
			SchemaDefaults defaults
	) {
		var declared = OrgOptInReads.declaredBy(defaults.organization());
		var unread = OrgOptInReads.ALL.groups();
		unread.removeAll(declared.groups());
		// An unknown value of it is all that can fail without being partly.
		if (defaults.organization().defaultRepositoryPermission == null) {
			unread.add(Drifty.OrgGroupName.ORG_SETTINGS);
		}
		Set<String> names = unread.stream()
				.map(Drifty.OrgGroupName::toString)
				.collect(Collectors.toSet());
		// Only GitHub's own code security configurations fail as opt-in.
		return failure -> failure.partly()
				|| (failure.optIn() ? declared.githubConfigurationRepositories()
						: !names.contains(failure.group()));
	}

	private static List<PklNode.Member> workflowPermissionsMembers(
			ActualWorkflowPermissions actual,
			Drifty.Organization base
	) {
		return Fields.members(
				Fields.field(
						"defaultWorkflowPermissions",
						ConfigSpelling.of(actual.defaultWorkflowPermissions()),
						base.defaultWorkflowPermissions.toString()
				),
				Fields.field(
						"canApprovePullRequestReviews",
						actual.canApprovePullRequestReviews(),
						base.canApprovePullRequestReviews
				)
		);
	}

	static void addSecrets(
			List<PklNode.Member> members,
			String field,
			List<ActualOrgSecret> secrets,
			Drifty.OrgSecret base
	) {
		if (secrets.isEmpty()) {
			return;
		}
		var entries = new ArrayList<PklNode.Member>();
		secrets.stream()
				.sorted(Comparator.comparing(ActualOrgSecret::name))
				.forEach(secret -> entries.add(orgSecretEntry(secret, base)));
		entries.add(Fields.note(SECRET_VALUES_NOTE));
		Fields.mapping(field, entries).ifPresent(members::add);
	}

	private static PklNode.Member orgSecretEntry(
			ActualOrgSecret secret,
			Drifty.OrgSecret base
	) {
		List<PklNode.Member> fields = Fields.members(
				Fields.field(
						"visibility",
						ConfigSpelling.of(secret.visibility()),
						base.visibility.toString()
				),
				Fields.strings(
						"selectedRepositories",
						secret.selectedRepositories(),
						base.selectedRepositories
				)
		);
		return new PklNode.Field(secret.name(), new PklNode.Obj(fields));
	}

	static void addVariables(
			List<PklNode.Member> members,
			String field,
			List<ActualOrgVariable> variables,
			Drifty.OrgVariable base
	) {
		Fields.mapping(
				field,
				variables.stream()
						.sorted(Comparator.comparing(ActualOrgVariable::name))
						.map(variable -> orgVariableEntry(variable, base))
						.toList()
		).ifPresent(members::add);
	}

	private static PklNode.Member orgVariableEntry(
			ActualOrgVariable variable,
			Drifty.OrgVariable base
	) {
		List<PklNode.Member> fields = Fields.members(
				Fields.required("value", variable.value()),
				Fields.field(
						"visibility",
						ConfigSpelling.of(variable.visibility()),
						base.visibility.toString()
				),
				Fields.strings(
						"selectedRepositories",
						variable.selectedRepositories(),
						base.selectedRepositories
				)
		);
		return new PklNode.Field(variable.name(), new PklNode.Obj(fields));
	}

	/**
	 * The {@code managed} block that leaves these groups, which the export
	 * could not read, unmanaged, so the file can be checked as written.
	 * {@link RepositoryExporter#leftUnmanaged} says which of a repository's.
	 * <p>
	 * A note alone cannot carry this: {@code //} text is the one form a later
	 * run has no way to act on, so an export whose token could not read
	 * {@code custom_properties} produced a file whose very first {@code drifty}
	 * run failed on exactly the request the export had already failed on.
	 * {@code Managed} is the field that says "drifty does not touch this
	 * group", which is precisely the fact the export has just learned.
	 * <p>
	 * {@code mode} is left out because its default is already
	 * {@code "all_except"}, so naming a group excludes it — the same
	 * omit-the-default rule every other exported field follows. The listing is
	 * an amendment ({@code groups &#123; … &#125;}) rather than a replacement
	 * for the reason {@link Fields#objects} is: the schema defaults it to
	 * empty, so the two are equivalent, and amendment needs no element type.
	 * <p>
	 * The per-group notes stay where they are. They say <em>why</em> a group is
	 * unmanaged, beside the section it would have filled; this says
	 * <em>that</em> it is, in the one place a later run reads.
	 */
	static void addUnmanagedGroups(
			List<PklNode.Member> members,
			List<FetchFailures.Failure> failures
	) {
		List<PklNode> groups = failures.stream()
				.map(FetchFailures.Failure::group)
				.distinct()
				.sorted()
				.map(name -> (PklNode) PklNode.Scalar.of(name))
				.toList();
		if (groups.isEmpty()) {
			return;
		}
		members.add(Fields.note(UNREADABLE_GROUPS_NOTE));
		members.add(
				new PklNode.Field(
						"managed",
						new PklNode.Obj(
								List.of(
										new PklNode.Field(
												"groups",
												new PklNode.Listing(
														groups,
														false
												)
										)
								)
						)
				)
		);
	}

	/**
	 * Package-visible rather than {@code private}: {@link RepositoryExporter}
	 * places a repository's own failure notes the same way, so the lookup lives
	 * once instead of twice.
	 * <p>
	 * Takes the config's own {@code Drifty.GroupName}/{@code OrgGroupName}
	 * constant rather than its wire string: {@code Failure.group()} is
	 * {@code Enum.toString()}, so a typo in a hand-typed literal here would
	 * silently drop a note instead of failing to compile.
	 */
	static void addFailureNote(
			List<PklNode.Member> members,
			List<FetchFailures.Failure> failures,
			Enum<?> group
	) {
		String name = group.toString();
		for (FetchFailures.Failure failure : failures) {
			if (failure.group().equals(name)) {
				members.add(
						Fields.note(failure.group() + ": " + failure.reason())
				);
			}
		}
	}

}
