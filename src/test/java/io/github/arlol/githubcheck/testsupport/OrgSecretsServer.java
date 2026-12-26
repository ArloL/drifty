package io.github.arlol.githubcheck.testsupport;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2;
import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;

/**
 * GitHub's side of what the organization {@code acme} keeps for all its
 * repositories outside of Actions, as Actions answered on 2026-12-26: names in
 * upper case, a PUT that replaces the visibility and the list, and a list that
 * is empty when left out. Its repositories come without {@code archived}. The
 * value of a secret is never said.
 */
public final class OrgSecretsServer implements ResponseDefinitionTransformerV2 {

	/** 32 zero bytes base64-encoded — a valid-length curve25519 public key. */
	private static final String PUBLIC_KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final Map<Long, String> REPOSITORIES = Map
			.of(1L, "widget", 2L, "gadget");

	/** By path, such as {@code codespaces/secrets/NAME}. */
	private final Map<String, ObjectNode> entries = new TreeMap<>();
	private final Map<String, Integer> failures = new TreeMap<>();
	private final List<String> requests = new ArrayList<>();
	private int writes;

	public synchronized void reset() {
		entries.clear();
		failures.clear();
		requests.clear();
		writes = 0;
	}

	/** Somebody writes one, as {@code codespaces/secrets/NAME}. */
	public synchronized void has(String path, String body) {
		store(path, json(body));
	}

	/** Answers every request like {@code GET codespaces/secrets} so. */
	public synchronized void fail(String request, int status) {
		failures.put(request, status);
	}

	/** Every request so far, as {@code PUT codespaces/secrets/NAME}. */
	public synchronized List<String> requests() {
		return List.copyOf(requests);
	}

	public synchronized List<String> writes() {
		return requests.stream().filter(r -> !r.startsWith("GET ")).toList();
	}

	/** What the organization has, as {@code codespaces/secrets/NAME}. */
	public synchronized List<String> names() {
		return List.copyOf(entries.keySet());
	}

	public synchronized JsonNode entry(String path) {
		return entries.get(path);
	}

	@Override
	public synchronized ResponseDefinition transform(ServeEvent event) {
		var request = event.getRequest();
		String url = request.getUrl().replaceAll("\\?.*", "");
		if (!url.matches(
				"/orgs/acme/(dependabot|codespaces|agents)/(secrets|variables)(/.*)?"
		)) {
			return event.getResponseDefinition();
		}
		String path = url.substring("/orgs/acme/".length());
		String line = request.getMethod() + " " + path;
		requests.add(line);
		Integer failure = failures.get(line);
		if (failure != null) {
			return aResponse().withStatus(failure)
					.withBody("{\"message\": \"Not for you\"}")
					.build();
		}
		return (RequestMethod.GET.equals(request.getMethod()) ? get(path)
				: write(request.getMethod(), path, request.getBodyAsString()))
				.build();
	}

	private ResponseDefinitionBuilder write(
			RequestMethod method,
			String path,
			String body
	) {
		String key = key(path);
		if (RequestMethod.DELETE.equals(method)) {
			return aResponse()
					.withStatus(entries.remove(key) == null ? 404 : 204);
		}
		if (RequestMethod.POST.equals(method)) {
			JsonNode sent = json(body);
			store(path + "/" + sent.path("name").asText(), sent);
			return aResponse().withStatus(201);
		}
		if (RequestMethod.PATCH.equals(method)) {
			ObjectNode merged = entries.get(key).deepCopy();
			merged.setAll((ObjectNode) json(body));
			store(path, merged);
			return aResponse().withStatus(204);
		}
		boolean existed = entries.containsKey(key);
		store(path, json(body));
		return aResponse().withStatus(existed ? 204 : 201);
	}

	private void store(String path, JsonNode body) {
		writes++;
		String at = "2024-01-01T00:00:%02dZ".formatted(writes);
		ObjectNode entry = body.deepCopy();
		String key = key(path);
		entry.put("name", key.substring(key.lastIndexOf('/') + 1));
		entry.put("created_at", at);
		entry.put("updated_at", at);
		entries.put(key, entry);
	}

	private ResponseDefinitionBuilder get(String path) {
		String[] parts = path.split("/");
		if (path.endsWith("/secrets/public-key")) {
			return okJson(
					MAPPER.createObjectNode()
							.put("key_id", parts[0] + "-key")
							.put("key", PUBLIC_KEY)
							.toString()
			);
		}
		ObjectNode answer = MAPPER.createObjectNode();
		if (parts.length == 2) {
			var list = answer.putArray(parts[1]);
			entries.forEach((key, entry) -> {
				if (key.startsWith(path + "/")) {
					list.add(shown(entry));
				}
			});
			return okJson(answer.toString());
		}
		boolean repositories = parts.length == 4;
		ObjectNode entry = entries
				.get(
						key(
								repositories ? path
										.substring(0, path.lastIndexOf('/'))
										: path
						)
				);
		if (entry == null) {
			return aResponse().withStatus(404);
		}
		if (!repositories) {
			return okJson(shown(entry).toString());
		}
		var list = answer.putArray("repositories");
		entry.path("selected_repository_ids")
				.forEach(
						id -> list.addObject()
								.put("id", id.asLong())
								.put("name", REPOSITORIES.get(id.asLong()))
				);
		return okJson(answer.toString());
	}

	private static ObjectNode shown(ObjectNode entry) {
		return entry.deepCopy()
				.without(
						List.of(
								"encrypted_value",
								"key_id",
								"selected_repository_ids"
						)
				);
	}

	private static String key(String path) {
		int name = path.lastIndexOf('/') + 1;
		return path.substring(0, name)
				+ path.substring(name).toUpperCase(Locale.ROOT);
	}

	private static JsonNode json(String text) {
		try {
			return MAPPER.readTree(text);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	@Override
	public String getName() {
		return "org-secrets";
	}

}
