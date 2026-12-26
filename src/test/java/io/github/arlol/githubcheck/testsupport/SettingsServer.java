package io.github.arlol.githubcheck.testsupport;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BinaryOperator;
import java.util.function.Predicate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2;
import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;

/**
 * GitHub's side of settings that each have an endpoint of their own: it keeps
 * what a write makes of the value and answers the next GET with it. What a
 * write makes of it is the test's to say, since that is where a fix goes wrong.
 */
public final class SettingsServer implements ResponseDefinitionTransformerV2 {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private record Endpoint(
			BinaryOperator<JsonNode> write,
			int written
	) {
	}

	private record Failure(
			int status,
			String body
	) {
	}

	private final Map<String, Endpoint> endpoints = new HashMap<>();
	private final Map<String, JsonNode> values = new HashMap<>();
	private final Map<String, String> afterNextGet = new HashMap<>();
	private final Map<String, Failure> failures = new HashMap<>();
	private final List<String> requests = new ArrayList<>();
	private Predicate<JsonNode> refused = _ -> false;
	private boolean ignoring;

	public synchronized void reset() {
		endpoints.clear();
		values.clear();
		failures.clear();
		afterNextGet.clear();
		requests.clear();
		refused = _ -> false;
		ignoring = false;
	}

	/**
	 * @param path    what follows the repository in the URL
	 * @param write   the new value, from the old one and the request's body
	 * @param written the status of a write; a 200 or 201 answers the new value
	 */
	public synchronized void serve(
			String path,
			String value,
			int written,
			BinaryOperator<JsonNode> write
	) {
		endpoints.put(path, new Endpoint(write, written));
		has(path, value);
	}

	public synchronized void has(String path, String value) {
		values.put(path, json(value));
	}

	/** For a value somebody else changes once drifty has read it. */
	public synchronized void hasAfterNextGet(String path, String value) {
		afterNextGet.put(path, value);
	}

	/** Answers every GET of {@code path} like this. */
	public synchronized void fail(String path, int status, String body) {
		failures.put(path, new Failure(status, body));
	}

	/** Answers 422 to every write whose body matches. */
	public synchronized void refuse(Predicate<JsonNode> body) {
		refused = body;
	}

	/** Accepts every write and keeps what it had. */
	public synchronized void ignoreWrites() {
		ignoring = true;
	}

	/** Every request so far, as {@code PUT /path {"field":1}}. */
	public synchronized List<String> requests() {
		return List.copyOf(requests);
	}

	/** The writes among them. */
	public synchronized List<String> writes() {
		return requests.stream().filter(r -> !r.startsWith("GET ")).toList();
	}

	@Override
	public synchronized ResponseDefinition transform(ServeEvent event) {
		var request = event.getRequest();
		String path = endpoints.keySet()
				.stream()
				.filter(request.getUrl()::endsWith)
				.findFirst()
				.orElse(null);
		if (path == null) {
			return event.getResponseDefinition();
		}
		if (RequestMethod.GET.equals(request.getMethod())) {
			requests.add("GET " + path);
			Failure failure = failures.get(path);
			String value = values.get(path).toString();
			String next = afterNextGet.remove(path);
			if (next != null) {
				has(path, next);
			}
			return (failure == null ? okJson(value)
					: aResponse().withStatus(failure.status())
							.withBody(failure.body()))
					.build();
		}
		String body = request.getBodyAsString();
		requests.add(request.getMethod() + " " + path + " " + body);
		return write(path, json(body)).build();
	}

	private ResponseDefinitionBuilder write(String path, JsonNode body) {
		if (refused.test(body)) {
			return aResponse().withStatus(422)
					.withBody("{\"message\": \"Validation Failed\"}");
		}
		Endpoint endpoint = endpoints.get(path);
		if (!ignoring) {
			values.put(path, endpoint.write().apply(values.get(path), body));
		}
		return endpoint.written() == 200 || endpoint.written() == 201
				? okJson(values.get(path).toString())
						.withStatus(endpoint.written())
				: aResponse().withStatus(endpoint.written());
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
		return "settings";
	}

}
