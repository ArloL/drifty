package io.github.arlol.githubcheck.testsupport;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2;
import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;

/**
 * GitHub's side of one repository's deploy keys, which keeps what a POST
 * creates, refuses a key it has, and creates one that can write unless told
 * otherwise.
 */
public final class DeployKeysServer implements ResponseDefinitionTransformerV2 {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static final String PATH = "/widget/keys";

	private final List<ObjectNode> keys = new ArrayList<>();
	private final List<String> requests = new ArrayList<>();
	private Predicate<JsonNode> refused = _ -> false;
	private String refusal = "GitHub refuses this one";
	private UnaryOperator<ObjectNode> kept = body -> body;
	private Runnable afterRefusal = () -> {
	};
	private boolean disabled;
	private int listStatus;
	private int deleteStatus;
	private long nextId;

	public synchronized void reset() {
		keys.clear();
		requests.clear();
		refused = _ -> false;
		refusal = "GitHub refuses this one";
		kept = body -> body;
		afterRefusal = () -> {
		};
		disabled = false;
		listStatus = 200;
		deleteStatus = 204;
		nextId = 1;
	}

	/** A key the repository already has. */
	public synchronized void has(String title, String key, boolean readOnly) {
		add(
				MAPPER.createObjectNode()
						.put("title", title)
						.put("key", key)
						.put("read_only", readOnly)
		);
	}

	/** The organization switches deploy keys off. */
	public synchronized void disable() {
		disabled = true;
	}

	/** Answers 422 to every POST whose body matches. */
	public synchronized void refuse(Predicate<JsonNode> body) {
		refused = body;
	}

	/** The same, with this text. */
	public synchronized void refuse(Predicate<JsonNode> body, String message) {
		refused = body;
		refusal = message;
	}

	/** Somebody deletes it, or a DELETE whose answer gets lost. */
	public synchronized void lose(String title) {
		keys.removeIf(key -> key.path("title").asText().equals(title));
	}

	/** What becomes of the keys, or the server, after the next refusal. */
	public synchronized void afterRefusal(Runnable action) {
		afterRefusal = action;
	}

	/** Keeps something other than what was sent, and answers with that. */
	public synchronized void keep(UnaryOperator<ObjectNode> change) {
		kept = change;
	}

	public synchronized void answerListWith(int status) {
		listStatus = status;
	}

	public synchronized void answerDeleteWith(int status) {
		deleteStatus = status;
	}

	/** Every request so far, as {@code DELETE /1} or {@code POST ci true}. */
	public synchronized List<String> requests() {
		return List.copyOf(requests);
	}

	/** What the repository has, as {@code ci ssh-ed25519 AAAA... true}. */
	public synchronized List<String> keys() {
		return keys.stream()
				.map(
						key -> key.path("title").asText() + " "
								+ key.path("key").asText() + " "
								+ key.path("read_only").asBoolean()
				)
				.toList();
	}

	@Override
	public synchronized ResponseDefinition transform(ServeEvent event) {
		var request = event.getRequest();
		String url = request.getUrl().replace("?per_page=100", "");
		int at = url.indexOf(PATH);
		if (at < 0) {
			return event.getResponseDefinition();
		}
		String path = url.substring(at + PATH.length());
		if (RequestMethod.POST.equals(request.getMethod())) {
			ObjectNode body = json(request.getBodyAsString());
			requests.add(
					"POST " + body.path("title").asText() + " "
							+ body.path("read_only").asText()
			);
			return post(body).build();
		}
		requests.add(request.getMethod() + " " + path);
		if (RequestMethod.DELETE.equals(request.getMethod())) {
			return delete(path).build();
		}
		return (listStatus == 200 ? okJson(keys.toString())
				: error(listStatus, "Not Found")).build();
	}

	private ResponseDefinitionBuilder post(ObjectNode body) {
		if (disabled) {
			return error(422, "Deploy keys are disabled for this repository");
		}
		if (refused.test(body)) {
			refusal();
			return error(422, refusal);
		}
		if (keys.stream()
				.anyMatch(key -> key.path("key").equals(body.path("key")))) {
			return error(422, "key is already in use");
		}
		return okJson(add(kept.apply(body)).toString()).withStatus(201);
	}

	private ResponseDefinitionBuilder delete(String path) {
		if (deleteStatus != 204) {
			refusal();
			return error(deleteStatus, "Not deleted");
		}
		boolean removed = keys
				.removeIf(key -> ("/" + key.path("id").asLong()).equals(path));
		return aResponse().withStatus(removed ? 204 : 404);
	}

	private void refusal() {
		Runnable action = afterRefusal;
		afterRefusal = () -> {
		};
		action.run();
	}

	private ObjectNode add(ObjectNode key) {
		long id = nextId++;
		keys.add(
				key.put("id", id)
						.put("read_only", key.path("read_only").asBoolean())
						.put(
								"enabled",
								key.path("enabled").asBoolean(!disabled)
						)
						.put("verified", true)
						.put("created_at", "2021-10-15T06:29:16Z")
						.put("added_by", "octocat")
						.put(
								"last_used",
								id == 1 ? "2026-12-10T13:49:54Z" : null
						)
		);
		return key;
	}

	private static ResponseDefinitionBuilder error(int status, String message) {
		return aResponse().withStatus(status)
				.withBody("{\"message\": \"" + message + "\"}");
	}

	private static ObjectNode json(String text) {
		try {
			return (ObjectNode) MAPPER.readTree(text);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	@Override
	public String getName() {
		return "deploy-keys";
	}

}
