package io.github.arlol.githubcheck.export;

import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualWebhook;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * A webhook, as the config lines that differ from the schema's defaults.
 * <p>
 * GitHub gives a webhook no name of its own — every hook is literally called
 * "web", per {@code Webhook}'s class comment in {@code config/drifty.pkl} — so
 * the key is synthesized from the url's host and path rather than read off the
 * entity, the same way its url is what matches an entry to a hook once the
 * config is edited by hand.
 */
public final class WebhookExporter {

	private static final String SECRET_NOTE = "the webhook secret is never returned by GitHub; supply it through DRIFTY_GITHUB_SECRETS";

	private static final String NO_HOST_KEY = "webhook";

	private WebhookExporter() {
	}

	/**
	 * Sorted by url. A key names one hook only: Pkl refuses a file with the
	 * same key twice.
	 * <p>
	 * Of several with the same url only the first of GitHub's answer is
	 * written, the one {@code WebhookReconciler} compares; it refuses a second
	 * entry for a url.
	 */
	public static List<PklNode.Member> entries(
			List<ActualWebhook> webhooks,
			Drifty.Webhook defaults
	) {
		Map<String, List<ActualWebhook>> byUrl = webhooks.stream()
				.collect(
						Collectors.groupingBy(
								ActualWebhook::url,
								TreeMap::new,
								Collectors.toList()
						)
				);
		Map<String, Long> uses = byUrl.values()
				.stream()
				.map(List::getFirst)
				.flatMap(
						webhook -> Stream
								.of(key(webhook.url()), keyWithId(webhook))
				)
				.collect(
						Collectors.groupingBy(
								Function.identity(),
								Collectors.counting()
						)
				);
		return byUrl.values().stream().map(sameUrl -> {
			ActualWebhook webhook = sameUrl.getFirst();
			String key = key(webhook.url());
			return entry(
					Long.valueOf(1).equals(uses.get(key)) ? key
							: keyWithId(webhook),
					webhook,
					sameUrl.subList(1, sameUrl.size()),
					defaults
			);
		}).toList();
	}

	private static PklNode.Member entry(
			String key,
			ActualWebhook actual,
			List<ActualWebhook> others,
			Drifty.Webhook defaults
	) {
		List<PklNode.Member> members = new ArrayList<>(
				Fields.members(
						Fields.required("url", actual.url()),
						Fields.field(
								"contentType",
								actual.contentType(),
								defaults.contentType.toString()
						),
						Fields.field(
								"insecureSsl",
								actual.insecureSsl(),
								defaults.insecureSsl
						),
						Fields.field(
								"active",
								actual.active(),
								defaults.active
						),
						// Without any, the reader leaves the group unmanaged.
						actual.events().isEmpty() ? Optional.empty()
								: Fields.strings(
										"events",
										actual.events(),
										PklTypes.webhookEvents(defaults)
								),
						Fields.field(
								"secret",
								actual.hasSecret(),
								defaults.secret
						)
				)
		);
		if (actual.hasSecret()) {
			members.add(Fields.note(SECRET_NOTE));
		}
		if (!others.isEmpty()) {
			members.add(
					Fields.note(
							"GitHub has more webhooks with this url ("
									+ (others.size() == 1 ? "id " : "ids ")
									+ others.stream()
											.map(ActualWebhook::id)
											.sorted()
											.map(String::valueOf)
											.collect(Collectors.joining(", "))
									+ "). A config can declare only one of them, so this is the first; drifty does not check or change the others"
					)
			);
		}
		return new PklNode.Field(key, new PklNode.Obj(members));
	}

	/**
	 * Every hook that shares host and path gets its id, not just the later
	 * ones: a key that passed from one hook to another would send it the
	 * other's secret from {@code DRIFTY_GITHUB_SECRETS}. What does tell the
	 * urls apart may be a token or a password, and reports print the key.
	 */
	private static String keyWithId(ActualWebhook webhook) {
		return key(webhook.url()) + " (id " + webhook.id() + ")";
	}

	/**
	 * Host and path. Never the url itself, nor an exception over it, where Java
	 * cannot take it apart: either would show a token or a password.
	 */
	private static String key(@Nullable String url) {
		URI uri;
		try {
			uri = URI.create(url);
		} catch (IllegalArgumentException e) {
			return NO_HOST_KEY;
		}
		String host = uri.getHost();
		// Java reads no host with an underscore or an umlaut in it.
		if (host == null && uri.getAuthority() != null) {
			String authority = uri.getAuthority();
			host = authority.substring(authority.lastIndexOf('@') + 1);
			// Else a password with a "/", "?" or "#" cut the authority short.
			if (!host.matches("[^:]+(:\\d*)?")) {
				return NO_HOST_KEY;
			}
		}
		if (host == null) {
			return NO_HOST_KEY;
		}
		String path = uri.getPath();
		return host + (path == null ? "" : path);
	}

}
