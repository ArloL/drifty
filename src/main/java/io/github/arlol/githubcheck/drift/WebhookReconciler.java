package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualWebhook;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.WebhookRequest;
import io.github.arlol.githubcheck.client.WebhookResponse;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;

/**
 * What the repository and organization webhook groups share: matching config
 * entries to hooks by url, comparing the fields GitHub returns, detecting
 * secret drift through the state file, and writing a hook back in one request.
 * The two groups supply the endpoints and the state accessors.
 * <p>
 * A hook's secret is the one field GitHub never returns, so it is handled the
 * way Actions secrets are: the state file records the {@code updated_at}
 * observed after the last push and the salted hash of the value pushed. Every
 * drift on a hook is fixed with one PATCH carrying the whole desired config,
 * secret included when the config declares one, because the config object
 * replaces what GitHub had and an omitted secret would clear it.
 */
final class WebhookReconciler {

	/** The endpoints and state of one scope, repository or organization. */
	interface Scope {

		/** The DRIFTY_GITHUB_SECRETS key of a hook's secret. */
		String secretKey(String name);

		DriftyState.@Nullable SecretRecord record(String name);

		void record(String name, String updatedAt, String valueHash);

		WebhookResponse create(WebhookRequest request);

		WebhookResponse update(long id, WebhookRequest request);

		void delete(long id);

	}

	private final Map<String, Drifty.Webhook> desired;
	private final Map<String, ActualWebhook> actualByUrl;
	private final SecretValues secretValues;
	private final DriftyState state;
	private final Scope scope;

	WebhookReconciler(
			Map<String, Drifty.Webhook> desired,
			List<ActualWebhook> actual,
			SecretValues secretValues,
			DriftyState state,
			Scope scope
	) {
		this.desired = new LinkedHashMap<>(desired);
		var byUrl = new LinkedHashMap<String, ActualWebhook>();
		for (ActualWebhook hook : actual) {
			byUrl.putIfAbsent(hook.url(), hook);
		}
		this.actualByUrl = byUrl;
		this.secretValues = secretValues;
		this.state = state;
		this.scope = scope;
	}

	List<DriftFix> fixes() {
		var fixes = new ArrayList<DriftFix>();
		var urls = new HashSet<String>();
		Map<String, String> listed = listed();
		String unfound = null;

		for (var entry : desired.entrySet()) {
			String name = entry.getKey();
			Drifty.Webhook wanted = entry.getValue();
			if (!urls.add(wanted.url)) {
				var item = new DriftItem.FieldMismatch(
						name + ".url",
						wanted.url,
						"the url of another webhook in the config"
				);
				fixes.add(
						DriftFix.failed(
								item,
								"two webhooks share a url; the url is what identifies a hook on GitHub"
						)
				);
				continue;
			}
			ActualWebhook current = actualByUrl.get(wanted.url);
			String unknown = listed.get(wanted.url);
			if (unknown != null) {
				fixes.addAll(withoutValue(name, wanted, current, unknown));
				if (current == null || !current.hasSecret()) {
					unfound = name;
				}
				continue;
			}
			List<DriftItem> items = current == null
					? List.of(new DriftItem.SectionMissing(name))
					: compare(name, wanted, current);
			fixes.add(
					new DriftFix(
							items,
							() -> write(name, wanted, current, items)
					)
			);
		}

		for (ActualWebhook hook : actualByUrl.values()) {
			if (!urls.contains(hook.url())) {
				// GitHub's spec requires a webhook's config but not a url
				// inside it. The delete goes by id, so report that rather than
				// a path reading "null".
				String path = hook.url() == null ? "webhook " + hook.id()
						: hook.url();
				if (unfound != null && hook.hasSecret()) {
					String reason = "it may be " + unfound
							+ " with another url, whose secret nobody has the value of";
					fixes.add(
							DriftFix.reported(
									new DriftItem.SectionExtra(
											path,
											describe(hook),
											reason
									),
									reason
							)
					);
					continue;
				}
				var item = new DriftItem.SectionExtra(path, describe(hook));
				fixes.add(new DriftFix(item, () -> delete(hook, item)));
			}
		}
		return fixes;
	}

	/** The keys of the hooks with an unknown secret, by url. */
	private Map<String, String> listed() {
		var listed = new HashMap<String, String>();
		desired.forEach((name, wanted) -> {
			String key = scope.secretKey(name);
			if (wanted.secret && secretValues.isUnknown(key)) {
				listed.put(wanted.url, key);
			}
		});
		return listed;
	}

	/**
	 * No request at all: {@link #write} sends the whole config, and without the
	 * value that would clear the secret. That goes for a hook that has none,
	 * too, since it may have got one since it was read.
	 */
	private static List<DriftFix> withoutValue(
			String name,
			Drifty.Webhook wanted,
			@Nullable ActualWebhook current,
			String key
	) {
		if (current == null) {
			return List.of(UnknownSecret.missing(name, key));
		}
		var fixes = new ArrayList<DriftFix>();
		if (!current.hasSecret()) {
			fixes.add(UnknownSecret.missing(name + ".secret", key));
		}
		List<DriftItem> items = compareFields(name, wanted, current);
		if (!items.isEmpty()) {
			fixes.add(UnknownSecret.leftAlone(items, key));
		}
		return fixes;
	}

	List<UnknownSecret> unknownSecrets() {
		var unknown = new ArrayList<UnknownSecret>();
		desired.forEach((name, wanted) -> {
			String key = scope.secretKey(name);
			ActualWebhook current = actualByUrl.get(wanted.url);
			if (wanted.secret && secretValues.isUnknown(key) && current != null
					&& current.hasSecret()) {
				unknown.add(new UnknownSecret(key, current.updatedAt()));
			}
		});
		return unknown;
	}

	private FixResult delete(ActualWebhook extra, DriftItem item) {
		try {
			scope.delete(extra.id());
			return FixResult.success();
		} catch (GitHubApiException e) {
			// A delete whose answer got lost may have worked.
			return FixResult.unfixed(
					item,
					e.getMessage() + "; it was " + describe(extra)
			);
		}
	}

	/**
	 * What a config needs to bring the hook back, but for its url, which the
	 * item's path has and which may hold a password.
	 */
	private static String describe(ActualWebhook hook) {
		return "a webhook for "
				+ (hook.events().isEmpty() ? "no event"
						: String.join(", ", new TreeSet<>(hook.events())))
				+ "; content type " + hook.contentType()
				+ (hook.active() ? "" : "; switched off")
				+ (hook.insecureSsl() ? "; without checking the TLS certificate"
						: "")
				+ (hook.hasSecret()
						? "; with a secret, which GitHub does not show"
						: "");
	}

	/** All but the secret. */
	private static List<DriftItem> compareFields(
			String name,
			Drifty.Webhook wanted,
			ActualWebhook current
	) {
		return DriftGroup.combine(
				DriftGroup.compare(
						name + ".content_type",
						wanted.contentType.toString(),
						current.contentType()
				),
				DriftGroup.compare(
						name + ".insecure_ssl",
						wanted.insecureSsl,
						current.insecureSsl()
				),
				DriftGroup.compare(
						name + ".active",
						wanted.active,
						current.active()
				),
				compareEvents(
						name + ".events",
						PklTypes.webhookEvents(wanted),
						current.events()
				)
		);
	}

	private List<DriftItem> compare(
			String name,
			Drifty.Webhook wanted,
			ActualWebhook current
	) {
		var items = new ArrayList<DriftItem>(
				compareFields(name, wanted, current)
		);
		String secretPath = name + ".secret";
		if (!wanted.secret) {
			if (current.hasSecret()) {
				items.add(new DriftItem.FieldMismatch(secretPath, false, true));
			}
			return items;
		}
		if (!current.hasSecret()) {
			items.add(new DriftItem.SectionMissing(secretPath));
			return items;
		}
		var record = scope.record(name);
		if (record == null) {
			items.add(new DriftItem.SecretMissingBaseline(secretPath));
		} else if (!Objects.equals(record.updatedAt(), current.updatedAt())) {
			items.add(
					new DriftItem.SecretChanged(
							secretPath,
							record.updatedAt(),
							current.updatedAt()
					)
			);
		} else {
			var value = secretValues.get(scope.secretKey(name));
			if (value != null
					&& !record.valueHash().equals(state.hash(value))) {
				items.add(new DriftItem.SecretValueChanged(secretPath));
			}
		}
		return items;
	}

	private static List<DriftItem> compareEvents(
			String path,
			List<String> wanted,
			Set<String> got
	) {
		var missing = new HashSet<>(wanted);
		missing.removeAll(got);
		var extra = new HashSet<>(got);
		extra.removeAll(wanted);
		return missing.isEmpty() && extra.isEmpty() ? List.of()
				: List.of(new DriftItem.WebhookEvents(path, missing, extra));
	}

	/**
	 * Creates or replaces the hook and, when it carries a secret, records what
	 * was pushed. The items the fix covered are reported unfixed when the
	 * secret value is not available, since nothing can be written without it.
	 */
	private FixResult write(
			String name,
			Drifty.Webhook wanted,
			@Nullable ActualWebhook current,
			List<DriftItem> items
	) {
		String value = null;
		if (wanted.secret) {
			String key = scope.secretKey(name);
			value = secretValues.get(key);
			if (value == null || value.isEmpty()) {
				String reason = "no value for " + key
						+ " in DRIFTY_GITHUB_SECRETS";
				return new FixResult(
						items.stream()
								.map(
										item -> new FixResult.Unfixed(
												item,
												reason
										)
								)
								.toList()
				);
			}
		}
		var request = new WebhookRequest(
				current == null ? "web" : null,
				new WebhookRequest.Config(
						wanted.url,
						wanted.contentType.toString(),
						value,
						wanted.insecureSsl ? "1" : "0"
				),
				PklTypes.webhookEvents(wanted),
				wanted.active
		);
		WebhookResponse written = current == null ? scope.create(request)
				: scope.update(current.id(), request);
		if (value != null) {
			scope.record(name, written.updatedAt(), state.hash(value));
		}
		return FixResult.success();
	}

}
