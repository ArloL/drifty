package io.github.arlol.githubcheck.testsupport;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2;
import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;

/**
 * GitHub's side of a repository's secrets outside of Actions. It keeps the
 * names in upper case and when each was last written, and never says a value.
 */
public final class SecretsServer implements ResponseDefinitionTransformerV2 {

	/** 32 zero bytes base64-encoded — a valid-length curve25519 public key. */
	private static final String PUBLIC_KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";

	/** Path of the store and the name, to when it was last written. */
	private final Map<String, String> secrets = new TreeMap<>();
	private final List<String> requests = new ArrayList<>();
	private int listStatus;
	private int putStatus;
	private int publicKeyStatus;
	private int writes;

	public synchronized void reset() {
		secrets.clear();
		requests.clear();
		listStatus = 200;
		putStatus = 201;
		publicKeyStatus = 200;
		writes = 0;
	}

	/** Somebody writes a secret. */
	public synchronized void has(String store, String name) {
		writes++;
		secrets.put(
				store + "/" + name.toUpperCase(Locale.ROOT),
				"2024-01-01T00:00:%02dZ".formatted(writes)
		);
	}

	public synchronized void answerListWith(int status) {
		listStatus = status;
	}

	public synchronized void answerPutWith(int status) {
		putStatus = status;
	}

	public synchronized void answerPublicKeyWith(int status) {
		publicKeyStatus = status;
	}

	/** Every request to a store so far, as {@code PUT codespaces/NAME}. */
	public synchronized List<String> requests() {
		return List.copyOf(requests);
	}

	/** What the repository has, as {@code codespaces/NAME}. */
	public synchronized List<String> secrets() {
		return List.copyOf(secrets.keySet());
	}

	@Override
	public synchronized ResponseDefinition transform(ServeEvent event) {
		var request = event.getRequest();
		String[] path = request.getUrl().replaceAll("\\?.*", "").split("/");
		// "", repos, owner, repo, store, secrets, name
		if (path.length < 6 || !path[5].equals("secrets")
				|| path[4].equals("actions") || path[4].equals("dependabot")) {
			return event.getResponseDefinition();
		}
		String store = path[4];
		String name = path.length > 6 ? path[6] : "";
		requests.add(
				request.getMethod() + " " + store
						+ (name.isEmpty() ? "" : "/" + name)
		);
		if (RequestMethod.PUT.equals(request.getMethod())) {
			return put(store, name).build();
		}
		if (RequestMethod.DELETE.equals(request.getMethod())) {
			boolean removed = secrets.remove(key(store, name)) != null;
			return aResponse().withStatus(removed ? 204 : 404).build();
		}
		return get(store, name).build();
	}

	private ResponseDefinitionBuilder put(String store, String name) {
		if (putStatus != 201) {
			return aResponse().withStatus(putStatus)
					.withBody("{\"message\": \"GitHub refuses this one\"}");
		}
		boolean existed = secrets.containsKey(key(store, name));
		has(store, name);
		return aResponse().withStatus(existed ? 204 : 201);
	}

	private ResponseDefinitionBuilder get(String store, String name) {
		if (name.equals("public-key")) {
			if (publicKeyStatus != 200) {
				return aResponse().withStatus(publicKeyStatus)
						.withBody("{\"message\": \"No key for this token\"}");
			}
			return okJson(
					"{\"key_id\": \"" + store + "-key\", \"key\": \""
							+ PUBLIC_KEY + "\"}"
			);
		}
		if (!name.isEmpty()) {
			return secrets.containsKey(key(store, name))
					? okJson(json(key(store, name)))
					: aResponse().withStatus(404);
		}
		if (listStatus != 200) {
			return aResponse().withStatus(listStatus)
					.withBody("{\"message\": \"Not for this token\"}");
		}
		return okJson(
				secrets.keySet()
						.stream()
						.filter(key -> key.startsWith(store + "/"))
						.map(this::json)
						.collect(
								Collectors
										.joining(", ", "{\"secrets\": [", "]}")
						)
		);
	}

	private static String key(String store, String name) {
		return store + "/" + name.toUpperCase(Locale.ROOT);
	}

	private String json(String key) {
		String at = secrets.get(key);
		return "{\"name\": \"" + key.substring(key.indexOf('/') + 1)
				+ "\", \"created_at\": \"" + at + "\", \"updated_at\": \"" + at
				+ "\"}";
	}

	@Override
	public String getName() {
		return "secrets";
	}

}
