package io.github.arlol.githubcheck.testsupport;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2;
import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;

/**
 * GitHub's side of one repository's Actions policy, which keeps what a PUT
 * writes and answers the next GET with it.
 * <p>
 * It models what makes a fix go wrong rather than echoing the request: a PUT of
 * the permissions replaces them, so a field it leaves out goes back to GitHub's
 * default, and one of the allow-list turns a field it leaves out off; the
 * allow-list answers 409 unless Actions is on with {@code selected}, and is
 * pre-filled when it first is; and a policy that is off reports nothing else,
 * unless a test says it does.
 */
public final class ActionsPolicyServer
		implements ResponseDefinitionTransformerV2 {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static final String PERMISSIONS = "/actions/permissions";

	/** Also what a PUT that leaves a field out makes of it. */
	private static final String NO_FORK_WORKFLOWS = """
			{"run_workflows_from_fork_pull_requests": false,
			 "send_write_tokens_to_workflows": false,
			 "send_secrets_and_variables": false,
			 "require_approval_for_fork_pr_workflows": false}
			""";

	private JsonNode permissions;
	private JsonNode selectedActions;
	private JsonNode approval;
	private JsonNode access;
	private JsonNode forkWorkflows;
	private int days;
	private int maximumDays;
	private Predicate<JsonNode> refused;
	private String refusal;
	private boolean ignoring;
	private String ignoredForkField;
	private boolean reportingWhileOff;
	private final List<String> requests = new ArrayList<>();

	/** Back to what GitHub answers for a repository nobody has configured. */
	public synchronized void reset() {
		permissions = json("""
				{"enabled": true, "allowed_actions": "all",
				 "sha_pinning_required": false}
				""");
		selectedActions = json("""
				{"github_owned_allowed": true, "verified_allowed": true,
				 "patterns_allowed": ["prefilled/*"]}
				""");
		approval = json("""
				{"approval_policy": "first_time_contributors"}
				""");
		access = json("""
				{"access_level": "none"}
				""");
		forkWorkflows = json(NO_FORK_WORKFLOWS);
		days = 90;
		maximumDays = 90;
		refused = _ -> false;
		refusal = "";
		ignoring = false;
		ignoredForkField = "";
		reportingWhileOff = false;
		requests.clear();
	}

	public synchronized void permissions(String json) {
		permissions = json(json);
	}

	public synchronized void selectedActions(String json) {
		selectedActions = json(json);
	}

	public synchronized void access(String level) {
		access = json("{\"access_level\": \"" + level + "\"}");
	}

	public synchronized void forkWorkflows(String json) {
		forkWorkflows = json(json);
	}

	/** Answers 409 to every PUT whose body matches. */
	public synchronized void refuse(Predicate<JsonNode> body, String message) {
		refused = body;
		refusal = message;
	}

	/** Answers 204 to every PUT and keeps what it had. */
	public synchronized void ignoreWrites() {
		ignoring = true;
	}

	/** Applies every PUT of the fork settings but this field of it. */
	public synchronized void ignoreForkField(String field) {
		ignoredForkField = field;
	}

	/** Answers the whole policy even while Actions is off. */
	public synchronized void reportWhileOff() {
		reportingWhileOff = true;
	}

	/**
	 * Every request for the policy so far, as {@code GET /selected-actions}.
	 */
	public synchronized List<String> requests() {
		return List.copyOf(requests);
	}

	public synchronized JsonNode permissions() {
		return permissions;
	}

	public synchronized JsonNode selectedActions() {
		return selectedActions;
	}

	public synchronized String access() {
		return access.path("access_level").asText();
	}

	public synchronized JsonNode forkWorkflows() {
		return forkWorkflows;
	}

	@Override
	public synchronized ResponseDefinition transform(ServeEvent event) {
		var request = event.getRequest();
		int at = request.getUrl().indexOf(PERMISSIONS);
		if (at < 0) {
			return event.getResponseDefinition();
		}
		String path = request.getUrl().substring(at + PERMISSIONS.length());
		requests.add(request.getMethod() + " " + path);
		if (RequestMethod.PUT.equals(request.getMethod())) {
			return put(path, json(request.getBodyAsString())).build();
		}
		return get(path).build();
	}

	private ResponseDefinitionBuilder get(String path) {
		return switch (path) {
		case "" -> okJson(
				reportingWhileOff || enabled() ? permissions.toString()
						: "{\"enabled\": false}"
		);
		case "/selected-actions" ->
			selecting() ? okJson(selectedActions.toString())
					: error("All actions and workflows are allowed");
		case "/fork-pr-contributor-approval" -> okJson(approval.toString());
		case "/access" -> okJson(access.toString());
		case "/fork-pr-workflows-private-repos" ->
			okJson(forkWorkflows.toString());
		case "/artifact-and-log-retention" -> okJson(
				"{\"days\": " + days + ", \"maximum_allowed_days\": "
						+ maximumDays + "}"
		);
		default -> aResponse().withStatus(404);
		};
	}

	private ResponseDefinitionBuilder put(String path, JsonNode body) {
		if (refused.test(body)) {
			return error(refusal);
		}
		if (path.equals("/selected-actions") && !selecting()) {
			return error("All actions and workflows are allowed");
		}
		if (!ignoring) {
			switch (path) {
			case "" -> permissions = replacing(body, """
					{"allowed_actions": "all", "sha_pinning_required": false}
					""");
			case "/selected-actions" -> selectedActions = replacing(body, """
					{"github_owned_allowed": false,
					 "verified_allowed": false, "patterns_allowed": []}
					""");
			case "/fork-pr-contributor-approval" -> approval = body;
			case "/access" -> access = body;
			case "/fork-pr-workflows-private-repos" -> {
				JsonNode kept = forkWorkflows.get(ignoredForkField);
				forkWorkflows = replacing(body, NO_FORK_WORKFLOWS);
				if (kept != null) {
					((ObjectNode) forkWorkflows).set(ignoredForkField, kept);
				}
			}
			case "/artifact-and-log-retention" ->
				days = body.path("days").asInt();
			default -> {
				return aResponse().withStatus(404);
			}
			}
		}
		return aResponse().withStatus(204);
	}

	private boolean enabled() {
		return permissions.path("enabled").asBoolean();
	}

	private boolean selecting() {
		return enabled() && permissions.path("allowed_actions")
				.asText()
				.equals("selected");
	}

	private static JsonNode replacing(JsonNode body, String defaults) {
		return ((ObjectNode) json(defaults)).setAll((ObjectNode) body);
	}

	private static ResponseDefinitionBuilder error(String message) {
		return aResponse().withStatus(409)
				.withBody(
						"{\"message\": \"Conflict\", \"errors\": \"" + message
								+ "\"}"
				);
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
		return "actions-policy";
	}

}
