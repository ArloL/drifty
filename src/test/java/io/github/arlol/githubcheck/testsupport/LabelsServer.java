package io.github.arlol.githubcheck.testsupport;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BiPredicate;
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
 * GitHub's side of one repository's labels, which finds a label whatever the
 * case of its name, refuses a new one that differs only in case or accents, and
 * picks the colour of a new one that comes without.
 */
public final class LabelsServer implements ResponseDefinitionTransformerV2 {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static final String PATH = "/labels";

	private final List<ObjectNode> labels = new ArrayList<>();
	private final List<String> requests = new ArrayList<>();
	private BiPredicate<String, JsonNode> refused = (_, _) -> false;
	private UnaryOperator<ObjectNode> kept = body -> body;
	private int listStatus;

	public synchronized void reset() {
		labels.clear();
		requests.clear();
		refused = (_, _) -> false;
		kept = body -> body;
		listStatus = 200;
	}

	/** A label the repository already has. */
	public synchronized void has(
			String name,
			String color,
			String description
	) {
		labels.add(
				MAPPER.createObjectNode()
						.put("name", name)
						.put("color", color)
						.put("description", description)
						.putNull("archived_at")
		);
	}

	public synchronized void hasArchived(String name) {
		has(name, "ededed", null);
		labels.getLast().put("archived_at", "2026-12-01T12:00:00Z");
	}

	/** Answers 422 to every write whose method and body match. */
	public synchronized void refuse(BiPredicate<String, JsonNode> write) {
		refused = write;
	}

	/** Does something other than what was sent, and answers with that. */
	public synchronized void keep(UnaryOperator<ObjectNode> change) {
		kept = change;
	}

	public synchronized void answerListWith(int status) {
		listStatus = status;
	}

	/** Every request so far, as {@code PATCH bug {"color":"d73a4a"}}. */
	public synchronized List<String> requests() {
		return List.copyOf(requests);
	}

	/** What the repository has, as {@code bug d73a4a null}. */
	public synchronized List<String> labels() {
		return labels.stream()
				.map(
						label -> label.path("name").asText() + " "
								+ label.path("color").asText() + " "
								+ label.path("description").asText()
								+ (label.path("archived_at").isNull() ? ""
										: " archived")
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
		if (RequestMethod.GET.equals(request.getMethod())) {
			requests.add("GET");
			return (listStatus == 200 ? okJson(labels.toString())
					: error(listStatus, "Not for you")).build();
		}
		String method = request.getMethod().getName();
		// decode() reads a plus as a space, which it is not in a path.
		String name = URLDecoder.decode(
				request.getUrl()
						.substring(at + PATH.length())
						.replaceFirst("^/", "")
						.replace("+", "%2B"),
				StandardCharsets.UTF_8
		);
		String text = request.getBodyAsString();
		requests.add((method + " " + name).strip() + " " + text);
		if (RequestMethod.DELETE.equals(request.getMethod())) {
			labels.removeIf(label -> hasName(label, name));
			return aResponse().withStatus(204).build();
		}
		ObjectNode body = json(text);
		if (refused.test(method, body)) {
			return error(422, "GitHub refuses this one").build();
		}
		body = kept.apply(body);
		return (RequestMethod.POST.equals(request.getMethod()) ? post(body)
				: patch(name, body)).build();
	}

	private ResponseDefinitionBuilder post(ObjectNode body) {
		String name = body.path("name").asText();
		if (labels.stream()
				.anyMatch(
						label -> hasName(
								label.deepCopy()
										.put(
												"name",
												bare(
														label.path("name")
																.asText()
												)
										),
								bare(name)
						)
				)) {
			return error(422, "already_exists");
		}
		has(
				name,
				body.path("color").asText("ededed"),
				body.path("description").asText(null)
		);
		return okJson(labels.getLast().toString()).withStatus(201);
	}

	private ResponseDefinitionBuilder patch(String name, ObjectNode body) {
		for (ObjectNode label : labels) {
			if (hasName(label, name)) {
				if (body.has("new_name")) {
					label.set("name", body.get("new_name"));
				}
				if (body.has("color")) {
					label.set("color", body.get("color"));
				}
				if (body.has("description")) {
					label.set("description", body.get("description"));
				}
				if (body.has("archived")) {
					label.put(
							"archived_at",
							body.get("archived").asBoolean()
									? "2026-12-25T12:00:00Z"
									: null
					);
				}
				return okJson(label.toString());
			}
		}
		return error(404, "Not Found");
	}

	private static String bare(String name) {
		return Normalizer.normalize(name, Normalizer.Form.NFD)
				.replaceAll("(?!(?<=I)\\x{307})\\p{M}", "");
	}

	private static boolean hasName(ObjectNode label, String name) {
		return label.path("name")
				.asText()
				.toLowerCase(Locale.ROOT)
				.equals(name.toLowerCase(Locale.ROOT));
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
		return "labels";
	}

}
