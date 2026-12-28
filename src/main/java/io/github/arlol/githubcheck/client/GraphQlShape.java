package io.github.arlol.githubcheck.client;

import java.util.Locale;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.jspecify.annotations.Nullable;

/**
 * GraphQL's answers rewritten as the REST shape they replace.
 * <p>
 * One query per repository answers what six requests answered — a ruleset
 * listing and each ruleset's rules, a branch listing and each branch's
 * protection, the collaborators and the vulnerability-alerts flag — and the
 * cheapest way to keep that from becoming a second translator is to rewrite the
 * JSON rather than the records. Everything downstream still sees
 * {@code RulesetDetailsResponse} and {@code BranchProtectionResponse}, so
 * {@code ActualTypes} and every test over it are unchanged.
 * <p>
 * Verified against all 45 active repositories of one account on 2026-09-19: the
 * {@code ActualRuleset} and {@code ActualBranchProtection} the two routes
 * produce were identical for every one of them.
 * <p>
 * Three of the differences are not spelling. {@code lockAllowsFetchAndMerge} is
 * REST's {@code allow_fork_syncing}; a ruleset's status checks name their app
 * as {@code integrationId} where a branch protection rule's name it as
 * {@code app { databaseId }}; and a bypass actor is a union plus five booleans
 * where REST has an {@code actor_type} string. Everything else is camelCase
 * against snake_case and {@code SCREAMING_CASE} against the wire spelling.
 */
final class GraphQlShape {

	private static final JsonNodeFactory F = JsonNodeFactory.instance;

	/**
	 * The rule parameters whose value comes from a fixed list, by GraphQL's
	 * name for them. Every other text is one a person chose and is kept as it
	 * is: a status check {@code CI} is spelled like an enum value, so the value
	 * cannot tell the two apart. GitHub's schema types {@code operator} and
	 * both thresholds {@code String}; lowercase is right however they arrive.
	 * Not here are a merge queue's {@code groupingStrategy} and
	 * {@code mergeMethod}, which REST has in capitals as well.
	 */
	private static final Set<String> ENUM_PARAMETERS = Set.of(
			"allowedMergeMethods",
			"severity",
			"operator",
			"alertsThreshold",
			"securityAlertsThreshold"
	);

	private GraphQlShape() {
	}

	/**
	 * The entries of one of GraphQL's lists.
	 * <p>
	 * GraphQL may answer null for a list or an entry it could not produce. Read
	 * on, that is "nothing there", which {@code --fix} would act on. So this
	 * throws, and a null that does mean something is read without it.
	 */
	static JsonNode entries(JsonNode parent, String list, String entries) {
		JsonNode found = connection(parent, list, entries);
		for (JsonNode entry : found) {
			if (entry.isNull()) {
				throw lacks("an entry of " + list);
			}
		}
		return found;
	}

	/** The same where a null entry has a meaning of its own. */
	private static JsonNode connection(
			JsonNode parent,
			String list,
			String entries
	) {
		JsonNode found = parent.path(list).path(entries);
		if (!found.isArray()) {
			throw lacks(list);
		}
		return found;
	}

	/** A field the answer has to carry, though null is one of its values. */
	static JsonNode answered(JsonNode parent, String field) {
		if (!parent.has(field)) {
			throw lacks(field);
		}
		return parent.get(field);
	}

	static JsonNode required(JsonNode parent, String field) {
		if (!parent.hasNonNull(field)) {
			throw lacks(field);
		}
		return parent.get(field);
	}

	private static UnreadableAnswerException lacks(String what) {
		return new UnreadableAnswerException(
				"GitHub's GraphQL answer lacks " + what
		);
	}

	/**
	 * One {@code collaborators} edge as an entry of
	 * {@code GET .../collaborators}.
	 */
	static ObjectNode collaborator(JsonNode edge) {
		ObjectNode out = F.objectNode();
		out.put("login", required(edge.path("node"), "login").asText());
		// The levels imply the ones below them, and Permissions.level() reads
		// the highest that is on — so only the one GraphQL names is set. REST
		// has no boolean for MODERATE, nor for a level GitHub adds later.
		String permission = required(edge, "permission").asText();
		switch (permission) {
		case "ADMIN" -> level(out, "admin");
		case "MAINTAIN" -> level(out, "maintain");
		case "WRITE" -> level(out, "push");
		case "TRIAGE" -> level(out, "triage");
		case "READ" -> level(out, "pull");
		default -> out.put("role_name", permission.toLowerCase(Locale.ROOT));
		}
		return out;
	}

	private static void level(ObjectNode collaborator, String level) {
		collaborator.putObject("permissions").put(level, true);
	}

	/**
	 * One element of {@code branchProtectionRules.nodes} as {@code GET
	 * .../branches/{branch}/protection}. GitHub omits a section rather than
	 * returning it disabled, and ActualTypes reads that omission as false, so
	 * every wrapper here is written only when GraphQL says the setting is on.
	 */
	static ObjectNode branchProtection(JsonNode node) {
		ObjectNode out = F.objectNode();
		enabled(out, "enforce_admins", node, "isAdminEnforced");
		enabled(out, "required_linear_history", node, "requiresLinearHistory");
		enabled(out, "allow_force_pushes", node, "allowsForcePushes");
		enabled(out, "allow_deletions", node, "allowsDeletions");
		enabled(out, "block_creations", node, "blocksCreations");
		enabled(
				out,
				"required_conversation_resolution",
				node,
				"requiresConversationResolution"
		);
		enabled(out, "required_signatures", node, "requiresCommitSignatures");
		enabled(out, "lock_branch", node, "lockBranch");
		enabled(out, "allow_fork_syncing", node, "lockAllowsFetchAndMerge");
		if (flag(node, "requiresStatusChecks")) {
			ObjectNode checks = out.putObject("required_status_checks");
			checks.put("strict", flag(node, "requiresStrictStatusChecks"));
			ArrayNode list = checks.putArray("checks");
			for (JsonNode check : required(node, "requiredStatusChecks")) {
				ObjectNode c = list.addObject();
				c.put("context", check.path("context").asText());
				JsonNode app = check.path("app").path("databaseId");
				if (app.isNumber()) {
					c.put("app_id", app.asInt());
				}
			}
		}
		if (flag(node, "requiresApprovingReviews")) {
			ObjectNode reviews = out.putObject("required_pull_request_reviews");
			reviews.put(
					"dismiss_stale_reviews",
					flag(node, "dismissesStaleReviews")
			);
			reviews.put(
					"require_code_owner_reviews",
					flag(node, "requiresCodeOwnerReviews")
			);
			if (node.hasNonNull("requiredApprovingReviewCount")) {
				reviews.put(
						"required_approving_review_count",
						node.get("requiredApprovingReviewCount").asInt()
				);
			}
			reviews.put(
					"require_last_push_approval",
					flag(node, "requireLastPushApproval")
			);
			if (flag(node, "restrictsReviewDismissals")) {
				reviews.set(
						"dismissal_restrictions",
						actors(node, "reviewDismissalAllowances")
				);
			}
			if (!connection(node, "bypassPullRequestAllowances", "nodes")
					.isEmpty()) {
				reviews.set(
						"bypass_pull_request_allowances",
						actors(node, "bypassPullRequestAllowances")
				);
			}
		}
		if (flag(node, "restrictsPushes")) {
			out.set("restrictions", actors(node, "pushAllowances"));
		}
		return out;
	}

	/**
	 * An allowance list as REST's {@code {users, teams, apps}} triple.
	 * <p>
	 * An actor GraphQL does not name — null, or a type it did not have when the
	 * query was written — becomes a user without a login. Dropping it could
	 * leave the triple empty, which means nobody.
	 */
	private static ObjectNode actors(JsonNode rule, String list) {
		ObjectNode out = F.objectNode();
		ArrayNode users = out.putArray("users");
		ArrayNode teams = out.putArray("teams");
		ArrayNode apps = out.putArray("apps");
		for (JsonNode allowance : connection(rule, list, "nodes")) {
			JsonNode actor = allowance.path("actor");
			String type = actor.path("__typename").asText();
			if ("User".equals(type) && actor.hasNonNull("login")) {
				users.addObject().put("login", actor.get("login").asText());
			} else if ("Team".equals(type) && actor.hasNonNull("slug")) {
				teams.addObject().put("slug", actor.get("slug").asText());
			} else if ("App".equals(type) && actor.hasNonNull("slug")) {
				apps.addObject().put("slug", actor.get("slug").asText());
			} else {
				users.addObject();
			}
		}
		return out;
	}

	/** Off and not answered must differ, and GraphQL never leaves one out. */
	private static boolean flag(JsonNode node, String field) {
		return required(node, field).asBoolean();
	}

	private static void enabled(
			ObjectNode out,
			String section,
			JsonNode node,
			String field
	) {
		if (flag(node, field)) {
			out.putObject(section).put("enabled", true);
		}
	}

	/**
	 * One element of {@code rulesets.nodes} as {@code GET .../rulesets/{id}}.
	 */
	static ObjectNode ruleset(JsonNode node) {
		ObjectNode out = F.objectNode();
		out.put("id", required(node, "databaseId").asLong());
		out.put("name", required(node, "name").asText());
		out.put("target", wire(node.path("target").asText(null)));
		out.put("enforcement", wire(required(node, "enforcement").asText()));
		// includeParents: false already asks for the repository's own rulesets
		// only, but source_type is what RepositoryChecker filters an
		// organization's out by — so it is read rather than assumed.
		out.put(
				"source_type",
				node.path("source").path("__typename").asText("Repository")
		);
		JsonNode conditions = node.path("conditions");
		if (conditions.isObject() && conditions.has("refName")) {
			ObjectNode c = F.objectNode();
			c.set("ref_name", conditions.get("refName"));
			out.set("conditions", c);
		}
		ArrayNode rules = out.putArray("rules");
		for (JsonNode rule : entries(node, "rules", "nodes")) {
			ObjectNode r = F.objectNode();
			r.put("type", wire(rule.path("type").asText(null)));
			JsonNode parameters = rule.path("parameters");
			if (parameters.isObject()) {
				r.set("parameters", snake(parameters));
			}
			rules.add(r);
		}
		JsonNode actors = node.path("bypassActors").path("nodes");
		if (!withheld(actors)) {
			ArrayNode bypass = out.putArray("bypass_actors");
			for (JsonNode actor : actors) {
				bypass.add(bypassActor(actor));
			}
		}
		return out;
	}

	/**
	 * Whether the token may not see who bypasses the ruleset. REST leaves the
	 * field out for a token that cannot edit the ruleset, and so does this.
	 * GraphQL still counts the actors and answers each as null (seen on public
	 * repositories, 2026-12-25). An actor it does answer is not withheld, even
	 * one this class cannot name: blaming the token for that one is wrong.
	 */
	private static boolean withheld(JsonNode actors) {
		if (!actors.isArray()) {
			return true;
		}
		for (JsonNode actor : actors) {
			if (actor.isNull()) {
				return true;
			}
		}
		return false;
	}

	/** An actor GitHub does not name comes out without an actor_type. */
	private static ObjectNode bypassActor(JsonNode actor) {
		ObjectNode out = F.objectNode();
		out.put("bypass_mode", wire(actor.path("bypassMode").asText(null)));
		if (actor.path("organizationAdmin").asBoolean()) {
			out.put("actor_type", "OrganizationAdmin");
			return out;
		}
		if (actor.path("deployKey").asBoolean()) {
			out.put("actor_type", "DeployKey");
			return out;
		}
		if (actor.hasNonNull("repositoryRoleDatabaseId")) {
			out.put("actor_type", "RepositoryRole");
			out.put("actor_id", actor.get("repositoryRoleDatabaseId").asLong());
			return out;
		}
		// REST's description has neither of these, nor an EnterpriseTeam.
		if (actor.path("enterpriseOwner").asBoolean()) {
			out.put("actor_type", "EnterpriseOwner");
			return out;
		}
		if (actor.path("enterpriseRole").asBoolean()) {
			out.put("actor_type", "EnterpriseRole");
			if (actor.hasNonNull("enterpriseRoleDatabaseId")) {
				// A BigInt, which GraphQL answers as text.
				out.put(
						"actor_id",
						actor.get("enterpriseRoleDatabaseId").asLong()
				);
			}
			return out;
		}
		JsonNode inner = actor.path("actor");
		if (!inner.hasNonNull("__typename")) {
			return out;
		}
		out.put(
				"actor_type",
				"App".equals(inner.path("__typename").asText()) ? "Integration"
						: inner.path("__typename").asText()
		);
		if (inner.hasNonNull("databaseId")) {
			out.put("actor_id", inner.get("databaseId").asLong());
		}
		return out;
	}

	/**
	 * Field names to snake_case, and the values of {@link #ENUM_PARAMETERS} to
	 * their wire spelling.
	 */
	private static JsonNode snake(JsonNode node) {
		if (node.isArray()) {
			ArrayNode out = F.arrayNode();
			node.forEach(e -> out.add(snake(e)));
			return out;
		}
		if (!node.isObject()) {
			return node;
		}
		ObjectNode out = F.objectNode();
		node.properties().forEach(e -> {
			if (!"__typename".equals(e.getKey())) {
				out.set(
						snakeCase(e.getKey()),
						ENUM_PARAMETERS.contains(e.getKey())
								? enumValue(e.getValue())
								: snake(e.getValue())
				);
			}
		});
		return out;
	}

	/** An enum value, or a list of them, in the wire spelling. */
	private static JsonNode enumValue(JsonNode node) {
		if (node.isArray()) {
			ArrayNode out = F.arrayNode();
			node.forEach(e -> out.add(enumValue(e)));
			return out;
		}
		return node.isTextual() ? F.textNode(wire(node.asText())) : node;
	}

	private static @Nullable String wire(@Nullable String value) {
		return value == null ? null : value.toLowerCase(Locale.ROOT);
	}

	private static String snakeCase(String name) {
		StringBuilder out = new StringBuilder(name.length() + 4);
		for (int i = 0; i < name.length(); i++) {
			char c = name.charAt(i);
			if (Character.isUpperCase(c)) {
				out.append('_').append(Character.toLowerCase(c));
			} else {
				out.append(c);
			}
		}
		return out.toString();
	}

}
