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
import java.util.function.Consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;

/**
 * GitHub's side of the private registries of the organization {@code acme}, as
 * it answered on 2026-12-26: it makes up the names, takes an address twice,
 * merges a PATCH, and leaves the repositories out of the listing. That it
 * refuses another {@code auth_type} is in its description only.
 */
public final class PrivateRegistriesServer
		implements ResponseDefinitionTransformerV2 {

	/** 32 zero bytes base64-encoded — a valid-length curve25519 public key. */
	private static final String PUBLIC_KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
	private static final String PATH = "/orgs/acme/private-registries";
	private static final ObjectMapper MAPPER = new ObjectMapper();

	private final Map<String, ObjectNode> registries = new TreeMap<>();
	private final Map<String, Integer> failures = new TreeMap<>();
	private final Map<String, Runnable> before = new TreeMap<>();
	private final List<String> requests = new ArrayList<>();
	private final List<JsonNode> bodies = new ArrayList<>();
	private Consumer<ObjectNode> onCreate = registry -> {
	};
	private int writes;

	public synchronized void reset() {
		registries.clear();
		failures.clear();
		before.clear();
		requests.clear();
		bodies.clear();
		onCreate = registry -> {
		};
		writes = 0;
	}

	/** Somebody creates one. @return the name GitHub gives it */
	public synchronized String has(String body) {
		return create(json(body));
	}

	/** Somebody changes one. */
	public synchronized void change(String name, String body) {
		merge(name, json(body));
	}

	/** Somebody deletes one. */
	public synchronized void remove(String name) {
		registries.remove(name);
	}

	/** Answers a request like {@code GET /NAME} so. */
	public synchronized void fail(String request, int status) {
		failures.put(request, status);
	}

	public synchronized void recover(String request) {
		failures.remove(request);
	}

	/** Somebody is faster than a request like {@code PATCH /NAME}. */
	public synchronized void before(String request, Runnable change) {
		before.put(request, change);
	}

	/** What GitHub makes of a new one. */
	public synchronized void onCreate(Consumer<ObjectNode> change) {
		onCreate = change;
	}

	public synchronized List<String> requests() {
		return List.copyOf(requests);
	}

	public synchronized List<String> writes() {
		return requests.stream().filter(r -> !r.startsWith("GET")).toList();
	}

	/** What the writes sent, in their order. */
	public synchronized List<JsonNode> bodies() {
		return List.copyOf(bodies);
	}

	public synchronized List<String> names() {
		return List.copyOf(registries.keySet());
	}

	public synchronized JsonNode registry(String name) {
		return registries.get(name);
	}

	@Override
	public synchronized ResponseDefinition transform(ServeEvent event) {
		var request = event.getRequest();
		String url = request.getUrl().replaceAll("\\?.*", "");
		if (!url.startsWith(PATH)) {
			return event.getResponseDefinition();
		}
		String name = url.substring(PATH.length()).replaceFirst("^/", "");
		String line = request.getMethod() + (name.isEmpty() ? "" : " /" + name);
		requests.add(line);
		Runnable change = before.remove(line);
		if (change != null) {
			change.run();
		}
		Integer failure = failures.get(line);
		if (failure != null) {
			return aResponse().withStatus(failure)
					.withBody("{\"message\": \"Not for you\"}")
					.build();
		}
		ResponseDefinition answer = answer(
				request.getMethod().getName(),
				name,
				request.getBodyAsString()
		).build();
		if (!"GET".equals(request.getMethod().getName())
				|| answer.getStatus() != 200) {
			return answer;
		}
		String etag = "\"" + answer.getBody().hashCode() + "\"";
		return etag.equals(request.getHeader("If-None-Match"))
				? aResponse().withStatus(304).build()
				: okJson(answer.getBody()).withHeader("ETag", etag).build();
	}

	private ResponseDefinitionBuilder answer(
			String method,
			String name,
			String body
	) {
		if ("POST".equals(method)) {
			bodies.add(json(body));
			String created = create(json(body));
			onCreate.accept(registries.get(created));
			return okJson(shown(registries.get(created), true).toString())
					.withStatus(201);
		}
		if (name.isEmpty()) {
			ObjectNode answer = MAPPER.createObjectNode();
			answer.put("total_count", registries.size());
			var list = answer.putArray("configurations");
			registries.values()
					.forEach(registry -> list.add(shown(registry, false)));
			return okJson(answer.toString());
		}
		if ("public-key".equals(name)) {
			return okJson(
					MAPPER.createObjectNode()
							.put("key_id", "registries-key")
							.put("key", PUBLIC_KEY)
							.toString()
			);
		}
		if (!registries.containsKey(name)) {
			return aResponse().withStatus(404);
		}
		switch (method) {
		case "DELETE" -> registries.remove(name);
		case "PATCH" -> {
			bodies.add(json(body));
			if (json(body).has("auth_type")) {
				return aResponse().withStatus(422);
			}
			merge(name, json(body));
		}
		default -> {
			return okJson(shown(registries.get(name), true).toString());
		}
		}
		return aResponse().withStatus(204);
	}

	private String create(JsonNode body) {
		String auth = body.path("auth_type").asText("token");
		String base = (body.path("registry_type").asText() + "_"
				+ (auth.startsWith("oidc") || "anonymous".equals(auth) ? auth
						: "secret"))
				.toUpperCase(Locale.ROOT);
		String name = base;
		for (int i = 2; registries.containsKey(name); i++) {
			name = base + "_" + i;
		}
		ObjectNode registry = MAPPER.createObjectNode();
		registry.put("name", name);
		registry.put("auth_type", auth);
		registry.put("replaces_base", false);
		registries.put(name, registry);
		merge(name, body);
		return name;
	}

	private void merge(String name, JsonNode body) {
		writes++;
		ObjectNode registry = registries.get(name);
		registry.setAll((ObjectNode) json(body.toString()));
		String at = "2024-01-01T00:00:%02dZ".formatted(writes);
		if (!registry.has("created_at")) {
			registry.put("created_at", at);
		}
		registry.put("updated_at", at);
	}

	private static ObjectNode shown(ObjectNode registry, boolean alone) {
		ObjectNode shown = registry.deepCopy();
		shown.remove(List.of("encrypted_value", "key_id"));
		if (!alone || !"selected".equals(shown.path("visibility").asText())) {
			shown.remove("selected_repository_ids");
		}
		return shown;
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
		return "private-registries";
	}

}
