package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.CheckResult;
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
 * {@code PUT .../defaults}, one fix for all configurations since the order
 * among them matters, and missing attachments to {@code POST
 * .../attach}. Repositories attached outside the config are reported and left
 * attached, and extra configurations are reported and never deleted: deleting
 * one detaches every repository it covers.
 * <p>
 * Of a configuration GitHub provides, only what the config declares is
 * compared, and only its default and its attachments are written: GitHub
 * refuses any change to it. A missing one is reported.
 * <p>
 * GitHub keeps one default per kind of new repository and takes a kind from the
 * configuration that had it when another one gets it (tried on 2026-12-26). So
 * a configuration that gains a kind goes first and keeps what it had, which
 * GitHub then moves on to the next. A kind nobody took is given up last, and
 * not at all if the configuration that is to have it was refused. No kind is
 * without a default in between. A configuration whose settings were refused
 * neither becomes a default nor gets repositories attached: they would get its
 * old settings. The same holds for one drifty does not send, see
 * {@link #refused}.
 * <p>
 * An attachment switches a repository's settings to the configuration's. So a
 * repository whose own entry declares a switch on that the configuration has
 * off is not attached, and reported. What the repositories have from their
 * configurations, {@link #configurations} says for their own groups.
 * <p>
 * A repository has one configuration, so one the config moves is in its old
 * one's way only until it is attached to the new one.
 * <p>
 * Three option sub-objects — the code scanning default setup runner, the
 * delegated bypass reviewers and {@code code_scanning_options} — are compared
 * and sent only when the config sets them. A config that leaves one out says
 * nothing about it, and GitHub keeps whatever it has; that is what lets a
 * configuration created with only a name report no drift whatever runner GitHub
 * picked for it. {@code dependency_graph_autosubmit_action_options} is not
 * among them: GitHub returns it on every configuration, so its one field is
 * compared and sent like any other setting. Six toggles are nullable:
 * {@code dependabot_reachability}, since GitHub returns and accepts it only for
 * organizations with access to the feature, and secret scanning, its push
 * protection, the two delegated alert dismissals and the extended metadata,
 * which a config that is silent must not switch off.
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

	/** Up to how many repositories are named where it is all of them. */
	private static final int NAMED = 10;

	private static final String NOT_ATTACHED = "not attached, since its settings were refused";

	private static final Set<String> ONLY_DISABLED = Set
			.of("secret_scanning", "secret_scanning_push_protection");

	private static final Set<String> KINDS = Set
			.of("public", "private_and_internal");

	/** A repository attached outside the config of its configuration. */
	private record Stray(
			String repository,
			DriftItem item
	) {
	}

	/** The declared default of a configuration that is there, if it differs. */
	private record DefaultChange(
			String path,
			long id,
			Set<String> wanted,
			List<DriftItem> items
	) {

		private DefaultChange {
			wanted = Set.copyOf(wanted);
			items = List.copyOf(items);
		}

	}

	private final Map<String, Drifty.CodeSecurityConfiguration> desired;
	private final Map<String, ActualCodeSecurityConfiguration> actual;
	private final Map<String, Drifty.GitHubCodeSecurityConfiguration> desiredGithub;
	private final List<ActualGitHubCodeSecurityConfiguration> actualGithub;
	private final Map<String, Long> repositoryIds;
	private final Map<String, Drifty.Repository> repositories;
	private final Map<String, Boolean> publicRepositories;
	private final GitHubClient client;
	private final String org;
	/** Kind of new repository to the path of the configuration it gets. */
	private final Map<String, String> wantedDefaults = new HashMap<>();
	private final Map<String, String> currentDefaults = new HashMap<>();
	private final Set<String> refusedSettings = new HashSet<>();
	/** By repository in lower case, as GitHub has them after each write. */
	private final Map<String, SecurityConfiguration> attached;

	public OrgCodeSecurityConfigurationsDriftGroup(
			Map<String, Drifty.CodeSecurityConfiguration> desired,
			List<ActualCodeSecurityConfiguration> actual,
			Map<String, Drifty.GitHubCodeSecurityConfiguration> desiredGithub,
			List<ActualGitHubCodeSecurityConfiguration> actualGithub,
			Map<String, Long> repositoryIds,
			GitHubClient client,
			String org
	) {
		this(
				desired,
				actual,
				desiredGithub,
				actualGithub,
				repositoryIds,
				List.of(),
				Map.of(),
				client,
				org
		);
	}

	/**
	 * @param repositories       the organization's entries in the config
	 * @param publicRepositories whether each repository is public on GitHub.
	 *                           What its entry says may be wrong, and is not
	 *                           written either
	 */
	public OrgCodeSecurityConfigurationsDriftGroup(
			Map<String, Drifty.CodeSecurityConfiguration> desired,
			List<ActualCodeSecurityConfiguration> actual,
			Map<String, Drifty.GitHubCodeSecurityConfiguration> desiredGithub,
			List<ActualGitHubCodeSecurityConfiguration> actualGithub,
			Map<String, Long> repositoryIds,
			List<Drifty.Repository> repositories,
			Map<String, Boolean> publicRepositories,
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
		this.repositories = Names.map(
				repositories.stream()
						.collect(
								Collectors.toMap(
										it -> it.name,
										Function.identity(),
										(a, _) -> a
								)
						)
		);
		this.publicRepositories = Names.map(publicRepositories);
		this.attached = new HashMap<>();
		SecurityConfiguration.onGitHub(actual, actualGithub)
				.forEach((name, it) -> attached.put(key(name), it));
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
		var defaults = new ArrayList<DefaultChange>();
		wantedDefaults.clear();
		currentDefaults.clear();
		refusedSettings.clear();
		var strays = new ArrayList<Stray>();
		// By repository in lower case, the configuration it is attached to.
		var moving = new HashMap<String, String>();

		for (var entry : desired.entrySet()) {
			String name = entry.getKey();
			Drifty.CodeSecurityConfiguration wanted = entry.getValue();
			ActualCodeSecurityConfiguration current = actual.get(name);
			kinds(wanted.defaultForNewRepos.toString())
					.forEach(kind -> wantedDefaults.put(kind, name));
			var planned = planned(name, wanted, current);
			var attachable = attachable(
					name,
					planned,
					current == null ? wanted.repositories
							: Names.without(
									wanted.repositories,
									current.repositories()
							),
					fixes
			);
			attachable.forEach(it -> moving.put(key(it), name));
			var refused = refused(name, wanted, current);
			if (!refused.isEmpty()) {
				refusedSettings.add(name);
				fixes.add(notWritten(name, wanted, current, refused));
			} else if (current == null) {
				var item = switchingOff(
						new DriftItem.SectionMissing(name),
						planned,
						attachable
				);
				fixes.add(
						new DriftFix(
								item,
								() -> create(
										item,
										name,
										wanted,
										planned,
										attachable
								)
						)
				);
			} else {
				fixes.add(changeSettings(name, wanted, current, planned));
			}
			if (current == null) {
				continue;
			}
			defaults.add(
					compareDefault(
							name,
							current.id(),
							wanted.defaultForNewRepos,
							current.defaultForNewRepos()
					)
			);
			attachMissing(name, current.id(), planned, attachable, fixes);
			strays(name, current.repositories(), wanted.repositories, strays);
		}

		for (var entry : desiredGithub.entrySet()) {
			compareGithub(
					entry.getKey(),
					entry.getValue(),
					fixes,
					defaults,
					strays,
					moving
			);
		}
		defaults.removeIf(it -> it.items().isEmpty());
		if (!defaults.isEmpty()) {
			fixes.add(
					new DriftFix(
							defaults.stream()
									.flatMap(it -> it.items().stream())
									.toList(),
							() -> fixDefaults(defaults)
					)
			);
		}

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

		// Last, since attaching a repository elsewhere is what moves it.
		strays.forEach(
				it -> fixes.add(fixStray(it, moving.get(key(it.repository()))))
		);
		return fixes;
	}

	private DriftFix changeSettings(
			String name,
			Drifty.CodeSecurityConfiguration wanted,
			ActualCodeSecurityConfiguration current,
			SecurityConfiguration planned
	) {
		return new DriftFix(compareSettings(name, wanted, current), () -> {
			try {
				client.updateCodeSecurityConfiguration(
						org,
						current.id(),
						request(name, wanted, current)
				);
			} catch (GitHubApiException e) {
				refusedSettings.add(name);
				throw e;
			}
			attached.replaceAll(
					(_, it) -> it.name().equals(name) ? planned : it
			);
			return FixResult.success();
		});
	}

	private DriftFix fixStray(Stray stray, @Nullable String target) {
		var item = stray.item();
		if (target == null) {
			return DriftFix.reported(
					item,
					"drifty does not detach repositories from a code security configuration"
			);
		}
		String reason = "still in this one, since it was not attached to "
				+ target;
		if (refusedSettings.contains(target)) {
			return DriftFix.failed(item, reason);
		}
		return new DriftFix(item, () -> {
			var now = attached.get(key(stray.repository()));
			return now != null && now.changing() && now.name().equals(target)
					? FixResult.success()
					: FixResult.unfixed(item, reason);
		});
	}

	/**
	 * What decides about the switches of the repositories, by repository in any
	 * case.
	 *
	 * @param fixed whether the fixes of this group have run, and what they
	 *              achieved counts; else what they would
	 */
	public Map<String, SecurityConfiguration> configurations(boolean fixed) {
		return configurations(
				fixed,
				(name, wanted) -> refused(name, wanted, actual.get(name))
						.isEmpty()
		);
	}

	/**
	 * The same where nobody could read what GitHub has: what the config says,
	 * even if GitHub would refuse it.
	 */
	public Map<String, SecurityConfiguration> unreadConfigurations() {
		var byRepository = new HashMap<String, SecurityConfiguration>();
		configurations(false, (_, _) -> true)
				.forEach((name, it) -> byRepository.put(name, it.unread()));
		return byRepository;
	}

	private Map<String, SecurityConfiguration> configurations(
			boolean fixed,
			BiPredicate<String, Drifty.CodeSecurityConfiguration> written
	) {
		var byRepository = new HashMap<>(attached);
		if (!fixed) {
			desired.forEach((name, wanted) -> {
				var current = actual.get(name);
				if (current != null && written.test(name, wanted)
						&& !compareSettings(name, wanted, current).isEmpty()) {
					var planned = planned(name, wanted, current);
					byRepository.replaceAll(
							(_, it) -> it.name().equals(name) ? planned : it
					);
				}
			});
			desired.forEach((name, wanted) -> {
				if (!written.test(name, wanted)) {
					return;
				}
				var current = actual.get(name);
				var planned = planned(name, wanted, current);
				attachable(
						name,
						planned,
						current == null ? wanted.repositories
								: Names.without(
										wanted.repositories,
										current.repositories()
								),
						new ArrayList<>()
				).forEach(it -> byRepository.put(key(it), planned));
			});
			desiredGithub.forEach(
					(name, wanted) -> actualGithub.stream()
							.filter(it -> it.name().equals(name))
							.forEach(
									current -> attachable(
											name,
											planned(current),
											missing(wanted, current),
											new ArrayList<>()
									).forEach(
											it -> byRepository.put(
													key(it),
													planned(current)
											)
									)
							)
			);
		}
		byRepository.replaceAll(
				(repository, it) -> new SecurityConfiguration(
						it.name(),
						it.settings(),
						it.enforced(),
						declares(it.name(), repository),
						it.changing()
				)
		);
		return Names.map(byRepository);
	}

	private boolean declares(String configuration, String repository) {
		var own = desired.get(configuration);
		var github = desiredGithub.get(configuration);
		return own != null && contains(own.repositories, repository)
				|| github != null && github.repositories != null
						&& contains(github.repositories, repository);
	}

	private static boolean contains(
			Collection<String> names,
			String repository
	) {
		return names.stream().anyMatch(it -> Names.same(it, repository));
	}

	private static String key(String repository) {
		return repository.toLowerCase(Locale.ROOT);
	}

	/** A configuration as {@code --fix} leaves it. */
	private static SecurityConfiguration planned(
			String name,
			Drifty.CodeSecurityConfiguration wanted,
			@Nullable ActualCodeSecurityConfiguration current
	) {
		var settings = new HashMap<String, String>();
		if (current != null) {
			settings.putAll(current.settings());
		}
		for (Setting setting : SETTINGS) {
			Object value = setting.wanted().apply(wanted);
			if (value != null) {
				settings.put(setting.wire(), value.toString());
			}
		}
		if (current == null) {
			// What GitHub picks for a new one.
			settings.putIfAbsent(
					"secret_scanning_delegated_alert_dismissal",
					"disabled"
			);
		}
		return new SecurityConfiguration(
				name,
				settings,
				SecurityConfiguration.enforced(wanted.enforcement.toString()),
				true,
				true
		);
	}

	private static SecurityConfiguration planned(
			ActualGitHubCodeSecurityConfiguration current
	) {
		return new SecurityConfiguration(
				current.name(),
				current.settings(),
				SecurityConfiguration.enforced(current.enforcement()),
				true,
				true
		);
	}

	private static Set<String> missing(
			Drifty.GitHubCodeSecurityConfiguration wanted,
			ActualGitHubCodeSecurityConfiguration current
	) {
		var there = current.repositories();
		return wanted.repositories == null || there == null ? Set.of()
				: Names.without(wanted.repositories, there);
	}

	private void compareGithub(
			String name,
			Drifty.GitHubCodeSecurityConfiguration wanted,
			List<DriftFix> fixes,
			List<DefaultChange> defaults,
			List<Stray> strays,
			Map<String, String> moving
	) {
		String path = "github." + name;
		var wantedDefault = wanted.defaultForNewRepos;
		if (wantedDefault != null) {
			kinds(wantedDefault.toString())
					.forEach(kind -> wantedDefaults.put(kind, path));
		}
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
					DriftFix.failed(
							new DriftItem.OutOfReach(path, reason),
							reason
					)
			);
			return;
		}
		if (wantedDefault != null) {
			defaults.add(
					compareDefault(
							path,
							current.id(),
							wantedDefault,
							current.defaultForNewRepos()
					)
			);
		}
		var there = current.repositories();
		if (wanted.repositories != null && there != null) {
			var planned = planned(current);
			var attachable = attachable(
					path,
					planned,
					missing(wanted, current),
					fixes
			);
			attachable.forEach(it -> moving.put(key(it), name));
			attachMissing(path, current.id(), planned, attachable, fixes);
			strays(path, there, wanted.repositories, strays);
		}
	}

	private DefaultChange compareDefault(
			String path,
			long id,
			Drifty.DefaultForNewRepos wanted,
			@Nullable String got
	) {
		if (got != null) {
			kinds(got).forEach(kind -> currentDefaults.put(kind, path));
		}
		return new DefaultChange(
				path,
				id,
				kinds(wanted.toString()),
				compare(path + ".default_for_new_repos", wanted.toString(), got)
		);
	}

	private FixResult fixDefaults(List<DefaultChange> changes) {
		var unfixed = new ArrayList<FixResult.Unfixed>();
		var accepted = new ArrayList<DefaultChange>();
		var gained = new HashSet<DefaultChange>();
		for (DefaultChange change : changes) {
			var kinds = current(change);
			if (!kinds.addAll(change.wanted())) {
				accepted.add(change);
			} else if (refusedSettings.contains(change.path())) {
				leave(
						change,
						"not made the default, since its settings were refused",
						unfixed
				);
			} else if (accepted(change, kinds, unfixed)) {
				accepted.add(change);
				gained.add(change);
			}
		}
		for (DefaultChange change : accepted) {
			var surplus = current(change);
			surplus.removeAll(change.wanted());
			var awaited = new TreeSet<>(surplus);
			awaited.retainAll(wantedDefaults.keySet());
			if (!awaited.isEmpty()) {
				leave(
						change,
						"left as it is for new %s repositories, since these are not their default: %s"
								.formatted(
										String.join(" and ", awaited),
										awaited.stream()
												.map(wantedDefaults::get)
												.collect(
														Collectors.toCollection(
																TreeSet::new
														)
												)
								),
						unfixed
				);
			} else if (!surplus.isEmpty() && !gained.contains(change)) {
				accepted(change, change.wanted(), unfixed);
			} else if (!surplus.isEmpty()) {
				try {
					setDefault(change.path(), change.id(), change.wanted());
				} catch (GitHubApiException e) {
					unfixed.addAll(
							FixResult.failed(change.items(), e.getMessage())
									.unfixedItems()
					);
				}
			}
		}
		return new FixResult(unfixed);
	}

	private Set<String> current(DefaultChange change) {
		var kinds = new TreeSet<String>();
		currentDefaults.forEach((kind, path) -> {
			if (path.equals(change.path())) {
				kinds.add(kind);
			}
		});
		return kinds;
	}

	private boolean accepted(
			DefaultChange change,
			Set<String> kinds,
			List<FixResult.Unfixed> unfixed
	) {
		try {
			setDefault(change.path(), change.id(), kinds);
			return true;
		} catch (GitHubApiException e) {
			leave(change, e.getMessage(), unfixed);
			return false;
		}
	}

	private static void leave(
			DefaultChange change,
			@Nullable String reason,
			List<FixResult.Unfixed> unfixed
	) {
		change.items()
				.forEach(
						item -> unfixed.add(new FixResult.Unfixed(item, reason))
				);
	}

	private void setDefault(String path, long id, Set<String> kinds) {
		client.setCodeSecurityDefaults(
				org,
				id,
				kinds.isEmpty() ? "none"
						: kinds.containsAll(KINDS) ? "all"
								: kinds.iterator().next()
		);
		currentDefaults.values().removeIf(path::equals);
		kinds.forEach(kind -> currentDefaults.put(kind, path));
	}

	private static Set<String> kinds(String defaultForNewRepos) {
		if ("all".equals(defaultForNewRepos)) {
			return KINDS;
		}
		return KINDS.contains(defaultForNewRepos) ? Set.of(defaultForNewRepos)
				: Set.of();
	}

	/**
	 * The switches for which GitHub refuses the configuration, by wire name;
	 * none if there is nothing to write. Without Advanced Security it takes
	 * secret scanning and its push protection only as "disabled", for a new
	 * configuration and for a change (tried on 2026-12-27). drifty does not
	 * send "disabled" by itself: that switches off what nobody declared.
	 */
	private static List<String> refused(
			String name,
			Drifty.CodeSecurityConfiguration wanted,
			@Nullable ActualCodeSecurityConfiguration current
	) {
		if (!SecuritySwitch
				.withoutSecretProtection(wanted.advancedSecurity.toString())
				|| current != null
						&& compareSettings(name, wanted, current).isEmpty()) {
			return List.of();
		}
		return SETTINGS.stream()
				.filter(it -> it.wire().startsWith("secret_scanning"))
				.filter(it -> {
					Object declared = it.wanted().apply(wanted);
					String sent = declared != null ? declared.toString()
							: current == null ? null
									: current.settings().get(it.wire());
					return ONLY_DISABLED.contains(it.wire())
							? !"disabled".equals(sent)
							: "enabled".equals(sent);
				})
				.map(Setting::wire)
				.toList();
	}

	/** Says so in a check and in {@code --fix} alike, and writes nothing. */
	private static DriftFix notWritten(
			String name,
			Drifty.CodeSecurityConfiguration wanted,
			@Nullable ActualCodeSecurityConfiguration current,
			List<String> refused
	) {
		String reason = "not %s, since GitHub accepts secret scanning only as \"disabled\" without Advanced Security. Declare %s, which switches it off in the attached repositories, or advancedSecurity = \"enabled\", which costs money on private ones"
				.formatted(
						current == null ? "created" : "changed",
						refused.stream()
								.map(it -> field(it) + " = \"disabled\"")
								.collect(Collectors.joining(" and "))
				);
		var items = new ArrayList<DriftItem>();
		items.add(new DriftItem.OutOfReach(name, reason));
		if (current != null) {
			items.addAll(compareSettings(name, wanted, current));
		}
		return new DriftFix(
				items,
				() -> new FixResult(
						items.stream()
								.map(
										it -> new FixResult.Unfixed(
												it,
												it.path().equals(name) ? reason
														: "not changed, see "
																+ name,
												CheckResult.Outcome.UNAVAILABLE
										)
								)
								.toList()
				),
				false
		);
	}

	/** The schema's name for a setting. */
	private static String field(String wire) {
		return Pattern.compile("_(.)")
				.matcher(wire)
				.replaceAll(it -> it.group(1).toUpperCase(Locale.ROOT));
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
	 * Those of {@code missing} to attach. One whose entry declares a switch on
	 * that the configuration switches off is reported in {@code fixes} instead.
	 */
	private List<String> attachable(
			String path,
			SecurityConfiguration configuration,
			Collection<String> missing,
			List<DriftFix> fixes
	) {
		var attachable = new ArrayList<String>();
		for (String name : missing) {
			var repository = repositories.get(name);
			boolean isPublic = isPublic(name);
			var lost = repository == null ? List.<String>of()
					: Arrays.stream(SecuritySwitch.values())
							.filter(
									it -> Boolean.TRUE
											.equals(
													it.declared(
															repository,
															isPublic
													)
											)
											&& Boolean.FALSE.equals(
													configuration
															.value(it, isPublic)
											)
							)
							.map(it -> it.field() + " = true")
							.toList();
			if (lost.isEmpty()) {
				attachable.add(name);
				continue;
			}
			String reason = "not attached, since the code security configuration \"%s\" switches off what the repository declares: %s. Change one of the two"
					.formatted(configuration.name(), String.join(", ", lost));
			fixes.add(
					DriftFix.reported(
							new DriftItem.OutOfReach(
									path + ".repositories." + name,
									reason
							),
							reason
					)
			);
		}
		return List.copyOf(attachable);
	}

	/** One GitHub does not list cannot be attached; its entry has to do. */
	private boolean isPublic(String name) {
		Boolean listed = publicRepositories.get(name);
		var repository = repositories.get(name);
		return listed != null ? listed
				: repository == null
						|| repository.visibility == Drifty.Visibility.PUBLIC;
	}

	private void attachMissing(
			String path,
			long id,
			SecurityConfiguration configuration,
			List<String> missing,
			List<DriftFix> fixes
	) {
		if (missing.isEmpty()) {
			return;
		}
		var drift = new DriftItem.SetDrift(
				path + ".repositories",
				Set.copyOf(missing),
				Set.of()
		);
		if (refusedSettings.contains(path)) {
			fixes.add(DriftFix.failed(drift, NOT_ATTACHED));
			return;
		}
		var item = switchingOff(drift, configuration, missing);
		fixes.add(
				new DriftFix(
						item,
						() -> refusedSettings.contains(path)
								? FixResult.unfixed(item, NOT_ATTACHED)
								: attach(item, id, configuration, missing)
				)
		);
	}

	/** Each repository attached outside the config is an item of its own. */
	private static void strays(
			String path,
			Collection<String> there,
			Collection<String> wanted,
			List<Stray> strays
	) {
		for (String repository : Names.without(there, wanted)) {
			strays.add(
					new Stray(
							repository,
							new DriftItem.SectionExtra(
									path + ".repositories." + repository
							)
					)
			);
		}
	}

	private FixResult create(
			DriftItem item,
			String name,
			Drifty.CodeSecurityConfiguration wanted,
			SecurityConfiguration planned,
			List<String> attachable
	) {
		CodeSecurityConfigurationResponse created = client
				.createCodeSecurityConfiguration(
						org,
						request(name, wanted, null)
				);
		var kinds = kinds(wanted.defaultForNewRepos.toString());
		String missing = "its default for new repositories: ";
		try {
			if (!kinds.isEmpty()) {
				setDefault(name, created.id(), kinds);
			}
			missing = "its repositories: ";
			return attachable.isEmpty() ? FixResult.success()
					: attach(item, created.id(), planned, attachable);
		} catch (GitHubApiException e) {
			return FixResult.failed(
					item,
					"created, but without " + missing + e.getMessage()
			);
		}
	}

	private FixResult attach(
			DriftItem item,
			long configurationId,
			SecurityConfiguration configuration,
			List<String> missing
	) {
		var ids = new ArrayList<Long>();
		for (String repository : missing) {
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
		missing.forEach(it -> attached.put(key(it), configuration));
		return FixResult.success();
	}

	/**
	 * {@code item} with what attaching {@code names} switches off and the
	 * config does not mention: a check says so before, and {@code --fix}
	 * afterwards. Repositories that lose the same share one list.
	 */
	private DriftItem switchingOff(
			DriftItem item,
			SecurityConfiguration configuration,
			List<String> names
	) {
		var bySwitches = new TreeMap<String, List<String>>();
		names.stream().sorted().forEach(name -> {
			var repository = repositories.get(name);
			boolean isPublic = isPublic(name);
			String lost = Arrays.stream(SecuritySwitch.values())
					.filter(
							it -> Boolean.FALSE
									.equals(configuration.value(it, isPublic))
					)
					.filter(it -> it.silentlyLost(repository, isPublic))
					.map(SecuritySwitch::field)
					.collect(Collectors.joining(", "));
			if (!lost.isEmpty()) {
				bySwitches.computeIfAbsent(lost, _ -> new ArrayList<>())
						.add(name);
			}
		});
		if (bySwitches.isEmpty()) {
			return item;
		}
		var lines = new ArrayList<String>();
		bySwitches.forEach((lost, who) -> {
			boolean counted = who.size() > NAMED && who.size() == names.size();
			lines.add(
					"in %s: %s".formatted(
							counted ? "all " + who.size()
									+ " repositories attached by this"
									: String.join(", ", who),
							lost
					)
			);
		});
		return new DriftItem.SwitchingOff(item, String.join("; ", lines));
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
				declaredOrCurrentOrNotSet(
						c.secretScanning,
						current,
						"secret_scanning"
				),
				declaredOrCurrentOrNotSet(
						c.secretScanningPushProtection,
						current,
						"secret_scanning_push_protection"
				),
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

	/** A new configuration is not to switch off what nobody mentioned. */
	private static String declaredOrCurrentOrNotSet(
			Drifty.@Nullable SecuritySetting declared,
			@Nullable ActualCodeSecurityConfiguration current,
			String wire
	) {
		String value = declaredOrCurrent(declared, current, wire);
		return value == null ? "not_set" : value;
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
