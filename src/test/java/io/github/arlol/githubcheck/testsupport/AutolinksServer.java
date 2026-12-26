package io.github.arlol.githubcheck.testsupport;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
 * GitHub's side of one repository's autolinks, which keeps what a POST creates
 * and refuses a prefix that overlaps one it has, whatever the case.
 */
public final class AutolinksServer implements ResponseDefinitionTransformerV2 {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static final String PATH = "/autolinks";

	private final List<ObjectNode> links = new ArrayList<>();
	private final List<String> requests = new ArrayList<>();
	private Predicate<JsonNode> refused = _ -> false;
	private String refusal = "GitHub refuses this one";
	private UnaryOperator<ObjectNode> kept = body -> body;
	private Runnable afterRefusal = () -> {
	};
	private int listStatus;
	private int deleteStatus;
	private long nextId;

	public synchronized void reset() {
		links.clear();
		requests.clear();
		refused = _ -> false;
		refusal = "GitHub refuses this one";
		kept = body -> body;
		afterRefusal = () -> {
		};
		listStatus = 200;
		deleteStatus = 204;
		nextId = 1;
	}

	/** An autolink the repository already has. */
	public synchronized void has(
			String prefix,
			String urlTemplate,
			boolean alphanumeric
	) {
		add(
				MAPPER.createObjectNode()
						.put("key_prefix", prefix)
						.put("url_template", urlTemplate)
						.put("is_alphanumeric", alphanumeric)
		);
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
	public synchronized void lose(String prefix) {
		links.removeIf(link -> link.path("key_prefix").asText().equals(prefix));
	}

	/** What becomes of the autolinks, or the server, after a refusal. */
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

	/** Every request so far, as {@code DELETE /1} or {@code POST TICKET-}. */
	public synchronized List<String> requests() {
		return List.copyOf(requests);
	}

	/** What the repository has, as {@code JIRA- https://... true}. */
	public synchronized List<String> links() {
		return links.stream()
				.map(
						link -> link.path("key_prefix").asText() + " "
								+ link.path("url_template").asText() + " "
								+ link.path("is_alphanumeric").asBoolean()
				)
				.toList();
	}

	@Override
	public synchronized ResponseDefinition transform(ServeEvent event) {
		var request = event.getRequest();
		int at = request.getUrl().indexOf(PATH);
		if (at < 0) {
			return event.getResponseDefinition();
		}
		String path = request.getUrl().substring(at + PATH.length());
		if (RequestMethod.POST.equals(request.getMethod())) {
			ObjectNode body = json(request.getBodyAsString());
			requests.add("POST " + body.path("key_prefix").asText());
			return post(body).build();
		}
		requests.add(request.getMethod() + " " + path);
		if (RequestMethod.DELETE.equals(request.getMethod())) {
			return delete(path).build();
		}
		return (listStatus == 200 ? okJson(links.toString())
				: error(listStatus, "No admin rights")).build();
	}

	private ResponseDefinitionBuilder post(ObjectNode body) {
		if (refused.test(body)) {
			afterRefusal.run();
			return error(422, refusal);
		}
		String prefix = body.path("key_prefix").asText();
		for (ObjectNode link : links) {
			String other = link.path("key_prefix").asText();
			String a = other.toLowerCase(Locale.ROOT);
			String b = prefix.toLowerCase(Locale.ROOT);
			if (a.startsWith(b) || b.startsWith(a)) {
				return error(422, prefix + " overlaps " + other);
			}
		}
		return okJson(add(kept.apply(body)).toString()).withStatus(201);
	}

	private ResponseDefinitionBuilder delete(String path) {
		if (deleteStatus != 204) {
			afterRefusal.run();
			return error(deleteStatus, "Not deleted");
		}
		boolean removed = links.removeIf(
				link -> ("/" + link.path("id").asLong()).equals(path)
		);
		return aResponse().withStatus(removed ? 204 : 404);
	}

	private ObjectNode add(ObjectNode link) {
		links.add(link.put("id", nextId++));
		return link;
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
		return "autolinks";
	}

}
