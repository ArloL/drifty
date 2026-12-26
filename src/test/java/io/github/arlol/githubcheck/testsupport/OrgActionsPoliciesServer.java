package io.github.arlol.githubcheck.testsupport;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2;
import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;

/**
 * GitHub's side of the Actions policies of the organization {@code acme} and
 * its repositories, as tried on 2026-12-26. After each write to the
 * organization's it notes what {@code pull_request_target} starts where.
 */
public final class OrgActionsPoliciesServer
		implements ResponseDefinitionTransformerV2 {

	private static final String ORG = "/orgs/acme/actions/policies";

	private record Repository(
			long id,
			boolean isPublic,
			Map<String, String> properties,
			ActionsPoliciesServer own
	) {
	}

	private final ActionsPoliciesServer org = new ActionsPoliciesServer(
			"Organization"
	);
	private final Map<String, Repository> repositories = new LinkedHashMap<>();
	private final List<List<String>> open = new ArrayList<>();

	public synchronized void reset() {
		org.reset();
		repositories.clear();
		open.clear();
	}

	public void has(String name, String rest) {
		org.has(name, rest);
	}

	public void refuse(BiPredicate<String, String> request) {
		org.refuse(request);
	}

	public void keep(UnaryOperator<ObjectNode> change) {
		org.keep(change);
	}

	public void answerListWith(int status) {
		org.answerListWith(status);
	}

	/** @return the repository's own policies */
	public synchronized ActionsPoliciesServer repository(
			String name,
			boolean isPublic,
			Map<String, String> properties
	) {
		var own = new ActionsPoliciesServer();
		own.reset();
		repositories.put(
				name,
				new Repository(
						repositories.size() + 1L,
						isPublic,
						properties,
						own
				)
		);
		return own;
	}

	/** The answer to {@code GET /orgs/acme/repos}. */
	public synchronized String repositories() {
		return "[" + String.join(
				",",
				repositories.entrySet()
						.stream()
						.map(
								e -> """
										{"id": %d, "name": "%s", "archived": false,
										 "visibility": "%s"}"""
										.formatted(
												e.getValue().id(),
												e.getKey(),
												e.getValue().isPublic()
														? "public"
														: "private"
										)
						)
						.toList()
		) + "]";
	}

	public List<String> requests() {
		return org.requests();
	}

	public List<String> writes() {
		return org.writes();
	}

	public List<String> names() {
		return org.names();
	}

	public JsonNode policy(String name) {
		return org.policy(name);
	}

	/** After each write, as {@code repository:workflow}. */
	public synchronized List<List<String>> open() {
		return List.copyOf(open);
	}

	public synchronized List<String> openNow() {
		var started = new ArrayList<String>();
		repositories.forEach((name, repository) -> {
			if (repository.isPublic()) {
				for (String workflow : ActionsPoliciesServer.WORKFLOWS) {
					if (starts(name, repository, workflow)) {
						started.add(
								name + ":"
										+ workflow.substring(
												workflow.lastIndexOf('/') + 1
										)
						);
					}
				}
			}
		});
		return started;
	}

	private boolean starts(
			String name,
			Repository repository,
			String workflow
	) {
		List<ObjectNode> here = Stream
				.concat(
						org.all()
								.stream()
								.filter(
										policy -> !policy.path("enforcement")
												.asText()
												.equals("disabled")
								)
								.filter(
										policy -> matches(
												policy.path("conditions"),
												name,
												repository
										)
								),
						repository.own().all().stream()
				)
				.filter(policy -> ActionsPoliciesServer.events(policy) != null)
				.toList();
		return !here.isEmpty() && here.stream()
				.filter(
						policy -> policy.path("enforcement")
								.asText()
								.equals("active")
				)
				.filter(
						policy -> ActionsPoliciesServer.covers(policy, workflow)
				)
				.allMatch(
						policy -> ActionsPoliciesServer.events(policy)
								.contains("pull_request_target")
				);
	}

	private static boolean matches(
			JsonNode conditions,
			String name,
			Repository repository
	) {
		if (conditions.has("repository_name")) {
			JsonNode names = conditions.path("repository_name");
			return ActionsPoliciesServer
					.matches(
							ActionsPoliciesServer.texts(names.path("include")),
							name
					)
					&& !ActionsPoliciesServer.matches(
							ActionsPoliciesServer.texts(names.path("exclude")),
							name
					);
		}
		if (conditions.has("repository_id")) {
			return ActionsPoliciesServer
					.texts(
							conditions.path("repository_id")
									.path("repository_ids")
					)
					.contains(String.valueOf(repository.id()));
		}
		JsonNode properties = conditions.path("repository_property");
		if (properties.path("include").isEmpty()) {
			return false;
		}
		for (JsonNode property : properties.path("include")) {
			if (!has(repository, property)) {
				return false;
			}
		}
		for (JsonNode property : properties.path("exclude")) {
			if (has(repository, property)) {
				return false;
			}
		}
		return true;
	}

	private static boolean has(Repository repository, JsonNode property) {
		String name = property.path("name").asText();
		String value = name.equals("visibility")
				? repository.isPublic() ? "public" : "private"
				: repository.properties().get(name);
		return ActionsPoliciesServer.texts(property.path("property_values"))
				.contains(value);
	}

	@Override
	public synchronized ResponseDefinition transform(ServeEvent event) {
		String url = event.getRequest().getUrl();
		if (url.startsWith(ORG)) {
			ResponseDefinition answer = org.transform(event);
			if (!RequestMethod.GET.equals(event.getRequest().getMethod())) {
				open.add(openNow());
			}
			return answer;
		}
		for (var entry : repositories.entrySet()) {
			if (url.startsWith(
					"/repos/acme/" + entry.getKey() + "/actions/policies"
			)) {
				return entry.getValue().own().transform(event);
			}
		}
		return event.getResponseDefinition();
	}

	@Override
	public String getName() {
		return "org-actions-policies";
	}

}
