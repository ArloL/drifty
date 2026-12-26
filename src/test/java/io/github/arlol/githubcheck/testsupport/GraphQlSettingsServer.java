package io.github.arlol.githubcheck.testsupport;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.UnaryOperator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;

/**
 * GitHub's side of the settings only GraphQL has: it answers the sections a
 * query asks for, keeps what a mutation sets, and answers both with a 200
 * whatever becomes of them.
 */
public final class GraphQlSettingsServer
		implements ResponseDefinitionTransformerV2 {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final String ID = "R_1";

	private final List<String> queries = new ArrayList<>();
	private final List<JsonNode> mutations = new ArrayList<>();
	private ObjectNode sections = MAPPER.createObjectNode();
	private UnaryOperator<String> query = answer -> answer;
	private UnaryOperator<String> mutation = answer -> answer;
	private int mutationStatus = 200;
	private String unknownField = "";
	private boolean ignoring;

	/** A repository nobody has configured. */
	public synchronized void reset() {
		queries.clear();
		mutations.clear();
		sections = (ObjectNode) json(
				GraphQlStub.sections(null, null, null, true)
		).get("data");
		query = answer -> answer;
		mutation = answer -> answer;
		mutationStatus = 200;
		unknownField = "";
		ignoring = false;
	}

	/** What the repository has, as JSON. */
	public synchronized void has(String field, String value) {
		set(field, json(value));
	}

	/** Changes every answer to a query. */
	public synchronized void answerQueries(UnaryOperator<String> change) {
		query = change;
	}

	/** Answers every mutation like this. */
	public synchronized void answerMutations(int status, String body) {
		mutationStatus = status;
		mutation = _ -> body;
		ignoring = true;
	}

	/** Accepts every mutation and keeps what it had. */
	public synchronized void ignoreMutations() {
		ignoring = true;
	}

	/** Refuses, as GitHub does, every query that names the field. */
	public synchronized void doesNotKnow(String field) {
		unknownField = field;
	}

	public synchronized List<String> queries() {
		return List.copyOf(queries);
	}

	/** The input of every mutation so far. */
	public synchronized List<JsonNode> mutations() {
		return List.copyOf(mutations);
	}

	@Override
	public synchronized ResponseDefinition transform(ServeEvent event) {
		if (!"/graphql".equals(event.getRequest().getUrl())) {
			return event.getResponseDefinition();
		}
		JsonNode body = json(event.getRequest().getBodyAsString());
		String text = body.get("query").asText();
		if (text.startsWith("mutation")) {
			JsonNode input = body.path("variables").path("input");
			mutations.add(input);
			return aResponse().withStatus(mutationStatus)
					.withBody(mutation.apply(mutate(input)))
					.build();
		}
		queries.add(text);
		if (!unknownField.isEmpty() && text.contains(unknownField)) {
			return okJson(
					"""
							{"errors": [{
							  "path": ["query", "xx", "%1$s"],
							  "extensions": {"code": "undefinedField",
							      "typeName": "Repository", "fieldName": "%1$s"},
							  "message": "Field '%1$s' doesn't exist on type 'Repository'"
							}]}
							"""
							.formatted(unknownField)
			).build();
		}
		ObjectNode data = MAPPER.createObjectNode();
		sections.properties().forEach(section -> {
			if (text.contains(section.getKey() + ": repository(")) {
				data.set(section.getKey(), section.getValue());
			}
		});
		return okJson(
				query.apply(
						MAPPER.createObjectNode().set("data", data).toString()
				)
		).build();
	}

	private String mutate(JsonNode input) {
		if (!ID.equals(input.path("repositoryId").asText())) {
			throw new IllegalArgumentException("not the repository: " + input);
		}
		ObjectNode repository = MAPPER.createObjectNode();
		input.properties().forEach(field -> {
			if (field.getKey().equals("repositoryId")) {
				return;
			}
			if (!ignoring) {
				set(field.getKey(), field.getValue());
			}
			repository.set(field.getKey(), section(field.getKey()));
		});
		return "{\"data\": {\"updateRepository\": {\"repository\": "
				+ repository + "}}}";
	}

	private JsonNode section(String field) {
		return holder(field).get(field);
	}

	private void set(String field, JsonNode value) {
		holder(field).set(field, value);
	}

	private ObjectNode holder(String field) {
		for (Iterator<JsonNode> all = sections.elements(); all.hasNext();) {
			JsonNode section = all.next();
			if (section.has(field)) {
				return (ObjectNode) section;
			}
		}
		throw new IllegalArgumentException("no section has " + field);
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
		return "graphql-settings";
	}

}
