package io.github.arlol.githubcheck.testsupport;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2;
import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;

import io.github.arlol.githubcheck.Names;

/**
 * GitHub's side of a public repository's Actions policies, as tried on
 * 2026-12-26: names are unique whatever their case and accents, a PUT keeps
 * what it leaves out, and the list has neither rules nor conditions.
 */
public final class ActionsPoliciesServer
		implements ResponseDefinitionTransformerV2 {

	/** The workflows of the repository. */
	public static final List<String> WORKFLOWS = List.of(
			".github/workflows/ci.yaml",
			".github/workflows/label.yaml",
			".github/workflows/release.yaml"
	);

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static final String PATH = "/actions/policies";

	/** The last two are a set such as {@code [ab]} and any one character. */
	private static final Pattern PATH_TOKEN = Pattern
			.compile("(?<![^/])\\*\\*/|\\*|\\?|\\[[^/\\]]+\\]|.");

	private final String source;
	private final Map<Long, ObjectNode> policies = new LinkedHashMap<>();
	private final List<String> requests = new ArrayList<>();
	private final List<List<String>> open = new ArrayList<>();
	private BiPredicate<String, String> refused = (_, _) -> false;
	/** Null for a text that names what was refused. */
	private String refusal;
	private BiPredicate<String, String> lost = (_, _) -> false;
	private Predicate<String> unreadable = _ -> false;
	private UnaryOperator<ObjectNode> kept = body -> body;
	private int listStatus;
	private long nextId;

	public ActionsPoliciesServer() {
		this("Repository");
	}

	/** @param source whose policies they are, as GitHub's source_type */
	ActionsPoliciesServer(String source) {
		this.source = source;
	}

	synchronized List<ObjectNode> all() {
		return List.copyOf(policies.values());
	}

	public synchronized void reset() {
		policies.clear();
		requests.clear();
		open.clear();
		refused = (_, _) -> false;
		refusal = null;
		lost = (_, _) -> false;
		unreadable = _ -> false;
		kept = body -> body;
		listStatus = 200;
		nextId = 1;
	}

	/** @param rest the policy's JSON after the name */
	public synchronized void has(String name, String rest) {
		add(json("{\"name\": \"" + name + "\", " + rest + "}"));
	}

	/**
	 * Replaces all policies, for a look at what would start then.
	 *
	 * @param policies each as GitHub's JSON
	 * @return those from before
	 */
	public synchronized List<String> swap(List<String> policies) {
		var before = this.policies.values()
				.stream()
				.map(ObjectNode::toString)
				.toList();
		this.policies.clear();
		policies.forEach(policy -> add(json(policy)));
		return before;
	}

	/** Answers 500 to a write by its method and the policy's name. */
	public synchronized void refuse(BiPredicate<String, String> request) {
		refused = request;
	}

	/** The same, with this text. */
	public synchronized void refuse(
			BiPredicate<String, String> request,
			String message
	) {
		refused = request;
		refusal = message;
	}

	/** As {@link #refuse}, but GitHub applies the write all the same. */
	public synchronized void lose(BiPredicate<String, String> request) {
		lost = request;
	}

	/** Answers 403 to a read by its path, such as {@code /1}. */
	public synchronized void refuseReads(Predicate<String> path) {
		unreadable = path;
	}

	public synchronized void keep(UnaryOperator<ObjectNode> change) {
		kept = change;
	}

	public synchronized void answerListWith(int status) {
		listStatus = status;
	}

	/** Every request, as {@code GET /1} or {@code PUT /1 ci}. */
	public synchronized List<String> requests() {
		return List.copyOf(requests);
	}

	public synchronized List<String> writes() {
		return requests.stream()
				.filter(request -> !request.startsWith("GET"))
				.toList();
	}

	public synchronized List<String> names() {
		return policies.values()
				.stream()
				.map(policy -> policy.path("name").asText())
				.toList();
	}

	public synchronized JsonNode policy(String name) {
		return policies.values()
				.stream()
				.filter(policy -> policy.path("name").asText().equals(name))
				.findFirst()
				.orElseThrow();
	}

	/**
	 * The workflows {@code pull_request_target} started after each write, its
	 * failure included.
	 */
	public synchronized List<List<String>> open() {
		return List.copyOf(open);
	}

	public synchronized List<String> openNow() {
		List<ObjectNode> restricting = policies.values()
				.stream()
				.filter(policy -> events(policy) != null)
				.toList();
		if (restricting.isEmpty()) {
			return List.of();
		}
		return WORKFLOWS.stream()
				.filter(
						workflow -> restricting.stream()
								.filter(
										policy -> policy.path("enforcement")
												.asText()
												.equals("active")
								)
								.filter(policy -> covers(policy, workflow))
								.allMatch(
										policy -> events(policy)
												.contains("pull_request_target")
								)
				)
				.toList();
	}

	static List<String> events(ObjectNode policy) {
		for (JsonNode rule : policy.path("rules")) {
			if (rule.path("type").asText().equals("restrict_action_events")) {
				return texts(rule.path("parameters").path("allowed_events"));
			}
		}
		return null;
	}

	/** Without an include it is for all that no exclude matches. */
	static boolean covers(ObjectNode policy, String workflow) {
		JsonNode paths = policy.path("conditions").path("workflow_path");
		return (paths.path("include").isEmpty()
				|| matches(texts(paths.path("include")), workflow))
				&& !matches(texts(paths.path("exclude")), workflow);
	}

	static boolean matches(Collection<String> patterns, String workflow) {
		return patterns.stream()
				.anyMatch(
						pattern -> pattern.equals("~ALL")
								|| workflow.matches(regex(pattern))
				);
	}

	/**
	 * Only {@code **}{@code /} crosses folders, braces are ordinary characters.
	 * Of its own, so that it cannot share a mistake with the code under test.
	 */
	private static String regex(String pattern) {
		return PATH_TOKEN.matcher(
				pattern
		).replaceAll(token -> Matcher.quoteReplacement(switch (token.group()) {
		case "**/" -> "(?:[^/]+/)*";
		case "*" -> "[^/]*";
		case "?" -> "[^/]";
		case String set when set.length() > 1 -> set;
		case String literal -> Pattern.quote(literal);
		}));
	}

	static List<String> texts(JsonNode array) {
		return StreamSupport.stream(array.spliterator(), false)
				.map(JsonNode::asText)
				.toList();
	}

	@Override
	public synchronized ResponseDefinition transform(ServeEvent event) {
		var request = event.getRequest();
		String url = request.getUrl();
		int at = url.indexOf(PATH);
		if (at < 0) {
			return event.getResponseDefinition();
		}
		String path = url.substring(at + PATH.length());
		RequestMethod method = request.getMethod();
		if (RequestMethod.GET.equals(method)) {
			requests.add("GET " + path);
			if (unreadable.test(path)) {
				return error(403, "Not to be read").build();
			}
			return (path.startsWith("/") ? one(id(path)) : list()).build();
		}
		ResponseDefinitionBuilder answer = RequestMethod.DELETE.equals(method)
				? delete(path)
				: write(method, path, json(request.getBodyAsString()));
		open.add(openNow());
		return answer.build();
	}

	private ResponseDefinitionBuilder list() {
		if (listStatus != 200) {
			return error(listStatus, "Not Found");
		}
		ObjectNode answer = MAPPER.createObjectNode()
				.put("total_count", policies.size());
		var array = answer.putArray("policies");
		policies.values()
				.forEach(
						policy -> array.add(
								policy.deepCopy()
										.without(List.of("rules", "conditions"))
						)
				);
		return okJson(answer.toString());
	}

	private ResponseDefinitionBuilder one(long id) {
		ObjectNode policy = policies.get(id);
		return policy == null ? error(404, "Not Found")
				: okJson(policy.toString());
	}

	private ResponseDefinitionBuilder write(
			RequestMethod method,
			String path,
			ObjectNode body
	) {
		String name = body.path("name").asText();
		requests.add((method + " " + path).strip() + " " + name);
		if (refused.test(method.getName(), name)) {
			return error(
					500,
					refusal == null ? "GitHub refuses " + name : refusal
			);
		}
		boolean creates = RequestMethod.POST.equals(method);
		long id = creates ? 0 : id(path);
		boolean taken = policies.entrySet()
				.stream()
				.filter(entry -> entry.getKey() != id)
				.anyMatch(
						entry -> Names
								.folded(entry.getValue().path("name").asText())
								.equals(Names.folded(name))
				);
		if (taken) {
			return error(422, "Name must be unique");
		}
		if (creates) {
			ObjectNode added = add(kept.apply(body));
			return lost.test(method.getName(), name) ? lost()
					: okJson(added.toString()).withStatus(201);
		}
		ObjectNode policy = policies.get(id);
		policy.setAll(kept.apply(body));
		return lost.test(method.getName(), name) ? lost()
				: okJson(policy.toString());
	}

	private ResponseDefinitionBuilder delete(String path) {
		requests.add("DELETE " + path);
		ObjectNode policy = policies.get(id(path));
		if (policy == null) {
			return error(404, "Not Found");
		}
		if (refused.test("DELETE", policy.path("name").asText())) {
			return error(500, refusal == null ? "Not deleted" : refusal);
		}
		policies.remove(id(path));
		return lost.test("DELETE", policy.path("name").asText()) ? lost()
				: aResponse().withStatus(204);
	}

	private static ResponseDefinitionBuilder lost() {
		return error(502, "Bad gateway");
	}

	private ObjectNode add(ObjectNode policy) {
		long id = nextId++;
		ObjectNode stored = policy.deepCopy();
		stored.put("id", id).put("target", "actions");
		if (!stored.has("source_type")) {
			stored.put("source_type", source);
		}
		if (!stored.has("conditions")) {
			stored.set("conditions", json("""
					{"workflow_path": {"include": ["~ALL"], "exclude": []}}
					"""));
		}
		policies.put(id, stored);
		return stored;
	}

	private static long id(String path) {
		return Long.parseLong(path.substring(1));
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
		return "actions-policies";
	}

}
