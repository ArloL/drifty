package io.github.arlol.githubcheck.testsupport;

import static com.github.tomakehurst.wiremock.client.WireMock.okJson;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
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
	private final List<String> log = new ArrayList<>();
	private final Set<String> archived = new HashSet<>();
	private final List<String> unarchived = new ArrayList<>();
	private final List<String> workflows;

	public OrgActionsPoliciesServer() {
		this(ActionsPoliciesServer.WORKFLOWS);
	}

	/** @param workflows the paths of those each repository has */
	public OrgActionsPoliciesServer(List<String> workflows) {
		this.workflows = List.copyOf(workflows);
	}

	public synchronized void reset() {
		org.reset();
		repositories.clear();
		open.clear();
		log.clear();
		archived.clear();
		unarchived.clear();
	}

	public void has(String name, String rest) {
		org.has(name, rest);
	}

	/** @see ActionsPoliciesServer#swap */
	public List<String> swap(List<String> policies) {
		return org.swap(policies);
	}

	public void refuse(BiPredicate<String, String> request) {
		org.refuse(request);
	}

	public void refuse(BiPredicate<String, String> request, String message) {
		org.refuse(request, message);
	}

	/** @see ActionsPoliciesServer#lose */
	public void lose(BiPredicate<String, String> request) {
		org.lose(request);
	}

	/** @see ActionsPoliciesServer#refuseReads */
	public void refuseReads(Predicate<String> path) {
		org.refuseReads(path);
	}

	public synchronized void archive(String repository) {
		archived.add(repository);
	}

	/** By hand, on GitHub. */
	public synchronized void unarchive(String repository) {
		archived.remove(repository);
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
										{"id": %d, "name": "%s", "archived": %s,
										 "visibility": "%s"}""".formatted(
										e.getValue().id(),
										e.getKey(),
										archived.contains(e.getKey()),
										e.getValue().isPublic() ? "public"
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

	public synchronized boolean isArchived(String repository) {
		return archived.contains(repository);
	}

	/**
	 * What {@code pull_request_target} started once a repository was no longer
	 * archived, as in {@link #open}.
	 */
	public synchronized List<String> unarchived() {
		return List.copyOf(unarchived);
	}

	/**
	 * Every write to any policy, as {@code web PUT /1 ci}. A DELETE has the
	 * name too.
	 */
	public synchronized List<String> log() {
		return List.copyOf(log);
	}

	/**
	 * After each write to any policy, as {@code repository:workflow}. An
	 * archived repository starts nothing, but counts as if it did not stay so.
	 */
	public synchronized List<List<String>> open() {
		return List.copyOf(open);
	}

	public synchronized List<String> openNow() {
		var started = new ArrayList<String>();
		repositories.forEach((name, repository) -> {
			if (repository.isPublic()) {
				for (String workflow : workflows) {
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
			return answer("org", org, event);
		}
		if (url.startsWith("/orgs/acme/repos")) {
			return okJson(repositories()).build();
		}
		for (var entry : repositories.entrySet()) {
			String repository = "/repos/acme/" + entry.getKey();
			if (url.regionMatches(
					true,
					0,
					repository + "/actions/policies",
					0,
					(repository + "/actions/policies").length()
			)) {
				return answer(entry.getKey(), entry.getValue().own(), event);
			}
			if (url.equalsIgnoreCase(repository)) {
				return details(entry.getKey(), entry.getValue(), event);
			}
		}
		return event.getResponseDefinition();
	}

	private ResponseDefinition answer(
			String whose,
			ActionsPoliciesServer policies,
			ServeEvent event
	) {
		String url = event.getRequest().getUrl();
		String deleted = policies.all()
				.stream()
				.filter(
						policy -> url.endsWith("/" + policy.path("id").asText())
				)
				.map(policy -> " " + policy.path("name").asText())
				.findFirst()
				.orElse("");
		ResponseDefinition answer = policies.transform(event);
		if (!RequestMethod.GET.equals(event.getRequest().getMethod())) {
			open.add(openNow());
			String write = policies.writes().getLast();
			log.add(
					whose + " " + write
							+ (write.startsWith("DELETE") ? deleted : "")
			);
		}
		return answer;
	}

	private ResponseDefinition details(
			String name,
			Repository repository,
			ServeEvent event
	) {
		String body = event.getRequest().getBodyAsString().replace(" ", "");
		if (body.contains("\"archived\":false")) {
			if (archived.remove(name)) {
				openNow().stream()
						.filter(it -> it.startsWith(name + ":"))
						.forEach(unarchived::add);
			}
		} else if (body.contains("\"archived\":true")) {
			archived.add(name);
		}
		return okJson(
				PatchResponse.REPOSITORY
						.replaceFirst(
								"\"name\": \"[^\"]*\"",
								"\"name\": \"" + name + "\""
						)
						.replaceFirst(
								"\"archived\": [a-z]*",
								"\"archived\": " + archived.contains(name)
						)
						.replace(
								"\"visibility\": \"public\"",
								"\"visibility\": \""
										+ (repository.isPublic() ? "public"
												: "private")
										+ "\""
						)
		).build();
	}

	@Override
	public String getName() {
		return "org-actions-policies";
	}

}
