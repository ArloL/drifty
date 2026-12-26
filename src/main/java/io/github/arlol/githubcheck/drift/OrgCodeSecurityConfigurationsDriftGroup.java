package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualCodeSecurityConfiguration;
import io.github.arlol.githubcheck.actual.ActualGitHubCodeSecurityConfiguration;
import io.github.arlol.githubcheck.client.CodeSecurityConfigurationRequest;
import io.github.arlol.githubcheck.client.CodeSecurityConfigurationResponse;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Code security configurations on an organization. Three writes per
 * configuration, each its own {@link DriftFix} so a rejected one is not
 * reported as having failed the others: the settings go to a PATCH (a POST for
 * a missing configuration, which then also applies the other two, since they
 * need the id the POST returns), the default-for-new-repositories value to
 * {@code PUT .../defaults}, and missing attachments to {@code POST
 * .../attach}. Repositories attached outside the config are reported and left
 * attached, and extra configurations are reported and never deleted: deleting
 * one detaches every repository it covers.
 * <p>
 * Of a configuration GitHub provides, only what the config declares is
 * compared, and only its default and its attachments are written: GitHub
 * refuses any change to it. A missing one is reported.
 * <p>
 * A default is taken away last, and only if no other configuration was refused
 * as one: new repositories would otherwise start without any.
 * <p>
 * Three option sub-objects — the code scanning default setup runner, the
 * delegated bypass reviewers and {@code code_scanning_options} — are compared
 * and sent only when the config sets them. A config that leaves one out says
 * nothing about it, and GitHub keeps whatever it has; that is what lets a
 * configuration created with only a name report no drift whatever runner GitHub
 * picked for it. {@code dependency_graph_autosubmit_action_options} is not
 * among them: GitHub returns it on every configuration, so its one field is
 * compared and sent like any other setting. Four toggles are nullable:
 * {@code dependabot_reachability}, since GitHub returns and accepts it only for
 * organizations with access to the feature, and the two delegated alert
 * dismissals and the extended metadata, which a config that is silent must not
 * switch off.
 */
public class OrgCodeSecurityConfigurationsDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	/**
	 * One of the nineteen toggles: its wire name and the config's value, null
	 * when the config leaves it to GitHub.
	 */
	private record Setting(
			String wire,
			Function<Drifty.CodeSecurityConfiguration, @Nullable Object> wanted
	) {
	}

	private static final List<Setting> SETTINGS = List.of(
			new Setting("advanced_security", c -> c.advancedSecurity),
			new Setting("dependency_graph", c -> c.dependencyGraph),
			new Setting(
					"dependency_graph_autosubmit_action",
					c -> c.dependencyGraphAutosubmitAction
			),
			new Setting("dependabot_alerts", c -> c.dependabotAlerts),
			new Setting(
					"dependabot_security_updates",
					c -> c.dependabotSecurityUpdates
			),
			new Setting(
					"dependabot_delegated_alert_dismissal",
					c -> c.dependabotDelegatedAlertDismissal
			),
			new Setting(
					"dependabot_reachability",
					c -> c.dependabotReachability
			),
			new Setting(
					"code_scanning_default_setup",
					c -> c.codeScanningDefaultSetup
			),
			new Setting(
					"code_scanning_delegated_alert_dismissal",
					c -> c.codeScanningDelegatedAlertDismissal
			),
			new Setting("secret_scanning", c -> c.secretScanning),
			new Setting(
					"secret_scanning_push_protection",
					c -> c.secretScanningPushProtection
			),
			new Setting(
					"secret_scanning_delegated_bypass",
					c -> c.secretScanningDelegatedBypass
			),
			new Setting(
					"secret_scanning_validity_checks",
					c -> c.secretScanningValidityChecks
			),
			new Setting(
					"secret_scanning_non_provider_patterns",
					c -> c.secretScanningNonProviderPatterns
			),
			new Setting(
					"secret_scanning_generic_secrets",
					c -> c.secretScanningGenericSecrets
			),
			new Setting(
					"secret_scanning_generic_secrets_push_protection",
					c -> c.secretScanningGenericSecretsPushProtection
			),
			new Setting(
					"secret_scanning_delegated_alert_dismissal",
					c -> c.secretScanningDelegatedAlertDismissal
			),
			new Setting(
					"secret_scanning_extended_metadata",
					c -> c.secretScanningExtendedMetadata
			),
			new Setting(
					"private_vulnerability_reporting",
					c -> c.privateVulnerabilityReporting
			)
	);

	private final Map<String, Drifty.CodeSecurityConfiguration> desired;
	private final Map<String, ActualCodeSecurityConfiguration> actual;
	private final Map<String, Drifty.GitHubCodeSecurityConfiguration> desiredGithub;
	private final List<ActualGitHubCodeSecurityConfiguration> actualGithub;
	private final Map<String, Long> repositoryIds;
	private final GitHubClient client;
	private final String org;
	private boolean defaultRefused;

	public OrgCodeSecurityConfigurationsDriftGroup(
			Map<String, Drifty.CodeSecurityConfiguration> desired,
			List<ActualCodeSecurityConfiguration> actual,
			Map<String, Drifty.GitHubCodeSecurityConfiguration> desiredGithub,
			List<ActualGitHubCodeSecurityConfiguration> actualGithub,
			Map<String, Long> repositoryIds,
			GitHubClient client,
			String org
	) {
		this.desired = Collections
				.unmodifiableMap(new LinkedHashMap<>(desired));
		var byName = new LinkedHashMap<String, ActualCodeSecurityConfiguration>();
		for (ActualCodeSecurityConfiguration configuration : actual) {
			byName.put(configuration.name(), configuration);
		}
		this.actual = Collections.unmodifiableMap(byName);
		this.desiredGithub = Collections
				.unmodifiableMap(new LinkedHashMap<>(desiredGithub));
		this.actualGithub = List.copyOf(actualGithub);
		this.repositoryIds = Names.map(repositoryIds);
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_CODE_SECURITY_CONFIGURATIONS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var fixes = new ArrayList<DriftFix>();
		var takenAway = new ArrayList<DriftFix>();

		for (var entry : desired.entrySet()) {
			String name = entry.getKey();
			Drifty.CodeSecurityConfiguration wanted = entry.getValue();
			ActualCodeSecurityConfiguration current = actual.get(name);
			if (current == null) {
				fixes.add(
						new DriftFix(
								new DriftItem.SectionMissing(name),
								() -> create(name, wanted)
						)
				);
				continue;
			}
			fixes.add(
					new DriftFix(compareSettings(name, wanted, current), () -> {
						client.updateCodeSecurityConfiguration(
								org,
								current.id(),
								request(name, wanted, current)
						);
						return FixResult.success();
					})
			);
			(wanted.defaultForNewRepos == Drifty.DefaultForNewRepos.NONE
					? takenAway
					: fixes)
					.add(
							compareDefault(
									name,
									current.id(),
									wanted.defaultForNewRepos,
									current.defaultForNewRepos()
							)
					);
			fixes.addAll(
					compareRepositories(
							name,
							current.id(),
							wanted.repositories,
							current.repositories()
					)
			);
		}

		for (var entry : desiredGithub.entrySet()) {
			compareGithub(entry.getKey(), entry.getValue(), fixes, takenAway);
		}
		fixes.addAll(takenAway);

		for (ActualCodeSecurityConfiguration configuration : actual.values()) {
			if (!desired.containsKey(configuration.name())) {
				var item = new DriftItem.SectionExtra(configuration.name());
				fixes.add(
						DriftFix.reported(
								item,
								"drifty does not delete code security configurations: deleting one detaches every repository it covers"
						)
				);
			}
		}

		return fixes;
	}

	private void compareGithub(
			String name,
			Drifty.GitHubCodeSecurityConfiguration wanted,
			List<DriftFix> fixes,
			List<DriftFix> takenAway
	) {
		String path = "github." + name;
		var wantedDefault = wanted.defaultForNewRepos;
		var current = actualGithub.stream()
				.filter(it -> it.name().equals(name))
				.findFirst()
				.orElse(null);
		if (current == null) {
			String reason = "GitHub provides no such configuration (any more), only "
					+ actualGithub.stream()
							.map(it -> '"' + it.name() + '"')
							.sorted()
							.toList();
			fixes.add(
					DriftFix.reported(
							new DriftItem.OutOfReach(path, reason),
							reason
					)
			);
			defaultRefused |= wantedDefault != null
					&& wantedDefault != Drifty.DefaultForNewRepos.NONE;
			return;
		}
		if (wantedDefault != null) {
			(wantedDefault == Drifty.DefaultForNewRepos.NONE ? takenAway
					: fixes)
					.add(
							compareDefault(
									path,
									current.id(),
									wantedDefault,
									current.defaultForNewRepos()
							)
					);
		}
		var attached = current.repositories();
		if (wanted.repositories != null && attached != null) {
			fixes.addAll(
					compareRepositories(
							path,
							current.id(),
							wanted.repositories,
							attached
					)
			);
		}
	}

	private DriftFix compareDefault(
			String name,
			long id,
			Drifty.DefaultForNewRepos wanted,
			@Nullable String got
	) {
		var items = compare(
				name + ".default_for_new_repos",
				wanted.toString(),
				got
		);
		return new DriftFix(items, () -> {
			if (wanted == Drifty.DefaultForNewRepos.NONE && defaultRefused) {
				return new FixResult(
						items.stream()
								.map(
										item -> new FixResult.Unfixed(
												item,
												"left as it is, since the configuration that is to be the default is not"
										)
								)
								.toList()
				);
			}
			setDefault(id, wanted);
			return FixResult.success();
		});
	}

	private void setDefault(long id, Drifty.DefaultForNewRepos wanted) {
		try {
			client.setCodeSecurityDefaults(org, id, wanted.toString());
		} catch (GitHubApiException e) {
			defaultRefused = true;
			throw e;
		}
	}

	private static List<DriftItem> compareSettings(
			String name,
			Drifty.CodeSecurityConfiguration wanted,
			ActualCodeSecurityConfiguration current
	) {
		var items = new ArrayList<DriftItem>(
				compare(
						name + ".description",
						wanted.description,
						current.description()
				)
		);
		for (Setting setting : SETTINGS) {
			Object value = setting.wanted().apply(wanted);
			if (value == null) {
				continue;
			}
			items.addAll(
					compare(
							name + "." + setting.wire(),
							value.toString(),
							current.settings().get(setting.wire())
					)
			);
		}
		items.addAll(
				compare(
						name + ".dependency_graph_autosubmit_action_options.labeled_runners",
						wanted.dependencyGraphAutosubmitLabeledRunners,
						current.dependencyGraphAutosubmitLabeledRunners()
				)
		);
		items.addAll(
				compare(
						name + ".enforcement",
						wanted.enforcement.toString(),
						current.enforcement()
				)
		);
		compareOptions(name, wanted, current, items);
		return items;
	}

	private static void compareOptions(
			String name,
			Drifty.CodeSecurityConfiguration wanted,
			ActualCodeSecurityConfiguration current,
			List<DriftItem> items
	) {
		var runner = wanted.codeScanningDefaultSetupOptions;
		if (runner != null) {
			String prefix = name + ".code_scanning_default_setup_options";
			items.addAll(
					compare(
							prefix + ".runner_type",
							runner.runnerType.toString(),
							current.codeScanningRunnerType()
					)
			);
			items.addAll(
					compare(
							prefix + ".runner_label",
							runner.runnerLabel,
							current.codeScanningRunnerLabel()
					)
			);
		}
		var codeScanning = wanted.codeScanningOptions;
		if (codeScanning != null) {
			items.addAll(
					compare(
							name + ".code_scanning_options.allow_advanced",
							codeScanning.allowAdvanced,
							current.codeScanningAllowAdvanced()
					)
			);
		}
		var bypass = wanted.secretScanningDelegatedBypassOptions;
		if (bypass != null) {
			Set<String> wantedReviewers = bypass.reviewers.stream()
					.map(
							r -> new ActualCodeSecurityConfiguration.BypassReviewer(
									r.reviewerType.toString(),
									r.reviewerId,
									r.mode.toString()
							).toString()
					)
					.collect(Collectors.toSet());
			var reviewers = current.secretScanningDelegatedBypassReviewers();
			Set<String> gotReviewers = reviewers == null ? Set.of()
					: reviewers.stream()
							.map(Object::toString)
							.collect(Collectors.toSet());
			items.addAll(
					compare(
							name + ".secret_scanning_delegated_bypass_options.reviewers",
							wantedReviewers,
							gotReviewers
					)
			);
		}
	}

	/**
	 * Missing attachments are one fix, the attach call; each repository
	 * attached outside the config is its own reported-only item.
	 */
	private List<DriftFix> compareRepositories(
			String name,
			long id,
			Collection<String> wanted,
			Collection<String> attached
	) {
		var fixes = new ArrayList<DriftFix>();
		Set<String> missing = Names.without(wanted, attached);
		if (!missing.isEmpty()) {
			var item = new DriftItem.SetDrift(
					name + ".repositories",
					missing,
					Set.of()
			);
			fixes.add(new DriftFix(item, () -> attach(item, id, missing)));
		}
		for (String repository : Names.without(attached, wanted)) {
			var item = new DriftItem.SectionExtra(
					name + ".repositories." + repository
			);
			fixes.add(
					DriftFix.reported(
							item,
							"drifty does not detach repositories from a code security configuration"
					)
			);
		}
		return fixes;
	}

	private FixResult create(
			String name,
			Drifty.CodeSecurityConfiguration wanted
	) {
		boolean isDefault = wanted.defaultForNewRepos != Drifty.DefaultForNewRepos.NONE;
		CodeSecurityConfigurationResponse created;
		try {
			created = client.createCodeSecurityConfiguration(
					org,
					request(name, wanted, null)
			);
		} catch (GitHubApiException e) {
			defaultRefused |= isDefault;
			throw e;
		}
		if (isDefault) {
			setDefault(created.id(), wanted.defaultForNewRepos);
		}
		if (!wanted.repositories.isEmpty()) {
			var item = new DriftItem.SectionMissing(name);
			return attach(item, created.id(), wanted.repositories);
		}
		return FixResult.success();
	}

	private FixResult attach(
			DriftItem item,
			long configurationId,
			Iterable<String> repositories
	) {
		var ids = new ArrayList<Long>();
		for (String repository : repositories) {
			Long id = repositoryIds.get(repository);
			if (id == null) {
				return FixResult.unfixed(
						item,
						"no repository " + repository + " in " + org
				);
			}
			ids.add(id);
		}
		client.attachCodeSecurityConfiguration(org, configurationId, ids);
		return FixResult.success();
	}

	/**
	 * The two alert dismissals go back as GitHub has them where the config is
	 * silent: GitHub's description names "disabled" as their default in the
	 * PATCH too, and nobody has tried what leaving them out does. So does the
	 * extended metadata, but only a value GitHub stated: an organization
	 * without the feature might be refused any.
	 */
	private static CodeSecurityConfigurationRequest request(
			String name,
			Drifty.CodeSecurityConfiguration c,
			@Nullable ActualCodeSecurityConfiguration current
	) {
		return new CodeSecurityConfigurationRequest(
				name,
				c.description,
				c.advancedSecurity.toString(),
				c.dependencyGraph.toString(),
				c.dependencyGraphAutosubmitAction.toString(),
				new CodeSecurityConfigurationRequest.DependencyGraphAutosubmitActionOptions(
						c.dependencyGraphAutosubmitLabeledRunners
				),
				c.dependabotAlerts.toString(),
				c.dependabotSecurityUpdates.toString(),
				c.dependabotDelegatedAlertDismissal.toString(),
				c.dependabotReachability == null ? null
						: c.dependabotReachability.toString(),
				c.codeScanningDefaultSetup.toString(),
				runnerOptions(c),
				codeScanningOptions(c),
				declaredOrCurrent(
						c.codeScanningDelegatedAlertDismissal,
						current,
						"code_scanning_delegated_alert_dismissal"
				),
				c.secretScanning.toString(),
				c.secretScanningPushProtection.toString(),
				c.secretScanningDelegatedBypass.toString(),
				bypassOptions(c),
				c.secretScanningValidityChecks.toString(),
				c.secretScanningNonProviderPatterns.toString(),
				c.secretScanningGenericSecrets.toString(),
				c.secretScanningGenericSecretsPushProtection.toString(),
				declaredOrCurrent(
						c.secretScanningDelegatedAlertDismissal,
						current,
						"secret_scanning_delegated_alert_dismissal"
				),
				extendedMetadata(c, current),
				c.privateVulnerabilityReporting.toString(),
				c.enforcement.toString()
		);
	}

	private static @Nullable String extendedMetadata(
			Drifty.CodeSecurityConfiguration c,
			@Nullable ActualCodeSecurityConfiguration current
	) {
		String value = declaredOrCurrent(
				c.secretScanningExtendedMetadata,
				current,
				"secret_scanning_extended_metadata"
		);
		return c.secretScanningExtendedMetadata == null
				&& "not_set".equals(value) ? null : value;
	}

	private static @Nullable String declaredOrCurrent(
			Drifty.@Nullable SecuritySetting declared,
			@Nullable ActualCodeSecurityConfiguration current,
			String wire
	) {
		if (declared != null) {
			return declared.toString();
		}
		return current == null ? null : current.settings().get(wire);
	}

	private static CodeSecurityConfigurationRequest.@Nullable CodeScanningDefaultSetupOptions runnerOptions(
			Drifty.CodeSecurityConfiguration c
	) {
		var options = c.codeScanningDefaultSetupOptions;
		if (options == null) {
			return null;
		}
		return new CodeSecurityConfigurationRequest.CodeScanningDefaultSetupOptions(
				options.runnerType.toString(),
				options.runnerLabel
		);
	}

	private static CodeSecurityConfigurationRequest.@Nullable CodeScanningOptions codeScanningOptions(
			Drifty.CodeSecurityConfiguration c
	) {
		var options = c.codeScanningOptions;
		if (options == null) {
			return null;
		}
		return new CodeSecurityConfigurationRequest.CodeScanningOptions(
				options.allowAdvanced
		);
	}

	private static CodeSecurityConfigurationRequest.@Nullable SecretScanningDelegatedBypassOptions bypassOptions(
			Drifty.CodeSecurityConfiguration c
	) {
		var options = c.secretScanningDelegatedBypassOptions;
		if (options == null) {
			return null;
		}
		return new CodeSecurityConfigurationRequest.SecretScanningDelegatedBypassOptions(
				options.reviewers.stream()
						.map(
								r -> new CodeSecurityConfigurationRequest.BypassReviewer(
										r.reviewerId,
										r.reviewerType.toString(),
										r.mode.toString()
								)
						)
						.toList()
		);
	}

}
