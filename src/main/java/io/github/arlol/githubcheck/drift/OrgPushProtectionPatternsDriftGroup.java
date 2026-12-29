package io.github.arlol.githubcheck.drift;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualPushProtectionPatterns;
import io.github.arlol.githubcheck.actual.ActualPushProtectionPatterns.Pattern;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.PatternConfigurationsRequest;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Which kinds of secret push protection blocks, each compared only when
 * declared.
 * <p>
 * The PATCH keeps a provider pattern it leaves out (tried on 2026-12-29).
 * GitHub's description does not say so, and custom patterns were not tried, so
 * it carries every kind the organization has decided on, and the list is read
 * again: a fix fails if another kind has changed along with it. The version, an
 * opaque text, guards against undoing what somebody else changed in the
 * meantime: GitHub answers an outdated one with 409. A refused request is not
 * repeated kind by kind, since a write that went through makes that version an
 * old one.
 */
public class OrgPushProtectionPatternsDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private static final String PROVIDER = "provider.";
	private static final String CUSTOM = "custom.";

	private final Map<String, String> desired;
	private final @Nullable ActualPushProtectionPatterns actual;
	private final GitHubClient client;
	private final String org;

	/** @param actual null if nothing is declared */
	public OrgPushProtectionPatternsDriftGroup(
			Drifty.PushProtectionPatterns desired,
			@Nullable ActualPushProtectionPatterns actual,
			GitHubClient client,
			String org
	) {
		var byPath = new LinkedHashMap<String, String>();
		desired.provider.forEach(
				(type, setting) -> byPath
						.put(PROVIDER + type, setting.toString())
		);
		desired.custom.forEach(
				(type, setting) -> byPath.put(CUSTOM + type, setting.toString())
		);
		this.desired = Collections.unmodifiableMap(byPath);
		this.actual = actual;
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_PUSH_PROTECTION_PATTERNS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var patterns = actual;
		if (patterns == null) {
			return List.of();
		}
		var unavailable = patterns.unavailable();
		if (unavailable != null) {
			return desired.entrySet()
					.stream()
					.map(
							it -> DriftFix.reported(
									new DriftItem.Unavailable(
											it.getKey(),
											it.getValue(),
											unavailable
									),
									unavailable
							)
					)
					.toList();
		}
		var known = byPath(patterns);
		var fixes = new ArrayList<DriftFix>();
		var rows = new ArrayList<SettingTable.Setting<Map<String, String>, ActualPushProtectionPatterns>>();
		desired.forEach((path, wanted) -> {
			var pattern = known.get(path);
			if (pattern == null) {
				String reason = unknown(path, known);
				fixes.add(
						DriftFix.failed(
								new DriftItem.OutOfReach(path, reason),
								reason
						)
				);
			} else {
				rows.add(row(path, wanted, pattern));
			}
		});
		fixes.addAll(
				new SettingTable<Map<String, String>, ActualPushProtectionPatterns>(
						HashMap::new,
						changes -> send(patterns, changes),
						patterns,
						rows
				).detectAllOrNothing()
		);
		return fixes;
	}

	private static SettingTable.Setting<Map<String, String>, ActualPushProtectionPatterns> row(
			String path,
			String wanted,
			Pattern pattern
	) {
		Function<ActualPushProtectionPatterns, @Nullable Object> read = state -> {
			var current = byPath(state).get(path);
			return current == null ? null : current.setting();
		};
		if (!writable(path, pattern)) {
			return SettingTable.Setting.checkOnly(
					path,
					wanted,
					read,
					"GitHub states no version of this pattern, which a change needs; it may not be published"
			);
		}
		Consumer<Map<String, String>> write = changes -> changes
				.put(path, wanted);
		return SettingTable.Setting.of(path, wanted, read, write);
	}

	private static boolean writable(String path, Pattern pattern) {
		String version = pattern.version();
		return path.startsWith(PROVIDER)
				|| version != null && !version.isBlank();
	}

	private static String unknown(String path, Map<String, Pattern> known) {
		String prefix = path.startsWith(PROVIDER) ? PROVIDER : CUSTOM;
		String type = path.substring(prefix.length());
		return "GitHub lists no such pattern" + known.entrySet()
				.stream()
				.filter(it -> it.getKey().startsWith(prefix))
				.map(Map.Entry::getValue)
				.filter(
						it -> type.equals(it.slug())
								|| type.equalsIgnoreCase(it.type())
				)
				.findFirst()
				.map(it -> "; declare it as \"" + it.type() + "\"")
				.orElse("");
	}

	private static Map<String, Pattern> byPath(
			ActualPushProtectionPatterns patterns
	) {
		var byPath = new LinkedHashMap<String, Pattern>();
		patterns.provider().forEach(it -> byPath.put(PROVIDER + it.type(), it));
		patterns.custom().forEach(it -> byPath.put(CUSTOM + it.type(), it));
		return byPath;
	}

	private ActualPushProtectionPatterns send(
			ActualPushProtectionPatterns before,
			Map<String, String> changes
	) {
		var provider = new ArrayList<PatternConfigurationsRequest.ProviderPattern>();
		var custom = new ArrayList<PatternConfigurationsRequest.CustomPattern>();
		byPath(before).forEach((path, pattern) -> {
			String setting = changes.getOrDefault(
					path,
					pattern.decided() ? pattern.setting() : null
			);
			if (setting == null || !writable(path, pattern)) {
				return;
			}
			if (path.startsWith(PROVIDER)) {
				provider.add(
						new PatternConfigurationsRequest.ProviderPattern(
								pattern.type(),
								setting
						)
				);
			} else {
				custom.add(
						new PatternConfigurationsRequest.CustomPattern(
								pattern.type(),
								Objects.requireNonNull(
										pattern.version(),
										"writable() asks for it"
								),
								setting
						)
				);
			}
		});
		client.updatePatternConfigurations(
				org,
				new PatternConfigurationsRequest(
						before.version(),
						provider,
						custom
				)
		);
		var after = ActualTypes
				.pushProtectionPatterns(client.getPatternConfigurations(org));
		requireOthersUnchanged(before, after, changes);
		return after;
	}

	private static void requireOthersUnchanged(
			ActualPushProtectionPatterns before,
			ActualPushProtectionPatterns after,
			Map<String, String> changes
	) {
		var now = byPath(after);
		var changed = new ArrayList<String>();
		byPath(before).forEach((path, pattern) -> {
			var current = now.get(path);
			String setting = current == null ? "missing" : current.setting();
			if (!changes.containsKey(path)
					&& !pattern.setting().equals(setting)) {
				changed.add(
						path + " from " + pattern.setting() + " to " + setting
				);
			}
		});
		if (!changed.isEmpty()) {
			throw new GitHubApiException(
					"GitHub changed other patterns along with it: "
							+ String.join(", ", changed)
			);
		}
	}

}
