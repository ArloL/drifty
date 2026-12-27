package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

@GitHubEndpoint(
		response = { "GET /repos/{owner}/{repo}/rulesets/{ruleset_id}",
				"GET /orgs/{org}/rulesets/{ruleset_id}" },
		unmanaged = { "_links — navigation, not a setting" }
)
public record RulesetDetailsResponse(
		long id,
		@JsonProperty(required = true) String name,
		RulesetTarget target,
		@JsonProperty(required = true) RulesetEnforcement enforcement,
		String nodeId,
		RulesetSourceType sourceType,
		String source,
		CurrentUserCanBypass currentUserCanBypass,
		String createdAt,
		String updatedAt,
		@Nullable List<BypassActor> bypassActors,
		Conditions conditions,
		List<Rule> rules
) {

	public RulesetDetailsResponse {
		bypassActors = bypassActors == null ? null : List.copyOf(bypassActors);
		rules = rules == null ? null : List.copyOf(rules);
	}

	/** This ruleset with the parts another read of it answered. */
	public RulesetDetailsResponse with(
			@Nullable List<BypassActor> bypassActors,
			List<Rule> rules
	) {
		return new RulesetDetailsResponse(
				id,
				name,
				target,
				enforcement,
				nodeId,
				sourceType,
				source,
				currentUserCanBypass,
				createdAt,
				updatedAt,
				bypassActors,
				conditions,
				rules
		);
	}

	/**
	 * Nothing compares this — it describes the token, not the ruleset — but it
	 * is parsed, and a value with no constant here is an
	 * {@code InvalidFormatException} that ends the repository's check. GitHub
	 * added {@code exempt}; drifty read four values as three until
	 * {@code GitHubApiContractTest} said so.
	 */
	public enum CurrentUserCanBypass {
		@JsonProperty("always")
		ALWAYS, @JsonProperty("pull_requests_only")
		PULL_REQUESTS_ONLY, @JsonProperty("never")
		NEVER, @JsonProperty("exempt")
		EXEMPT
	}

	/**
	 * @param actorType {@link ActorType} as GitHub spells it, or a kind drifty
	 *                  does not know. Text because one such actor would
	 *                  otherwise fail the read of every ruleset with it. Null
	 *                  when GitHub does not name the actor.
	 */
	public record BypassActor(
			@Nullable Long actorId,
			@Nullable String actorType,
			BypassMode bypassMode
	) {

		public enum ActorType {
			@JsonProperty("Integration")
			INTEGRATION, @JsonProperty("OrganizationAdmin")
			ORGANIZATION_ADMIN, @JsonProperty("RepositoryRole")
			REPOSITORY_ROLE, @JsonProperty("Team")
			TEAM, @JsonProperty("DeployKey")
			DEPLOY_KEY, @JsonProperty("User")
			USER
		}

		public enum BypassMode {
			@JsonProperty("always")
			ALWAYS, @JsonProperty("pull_request")
			PULL_REQUEST, @JsonProperty("exempt")
			EXEMPT
		}

	}

	public record Conditions(
			RefName refName,
			RepositoryName repositoryName,
			RepositoryId repositoryId,
			RepositoryProperty repositoryProperty
	) {

		public record RefName(
				List<String> include,
				List<String> exclude
		) {

			public RefName {
				include = include == null ? null : List.copyOf(include);
				exclude = exclude == null ? null : List.copyOf(exclude);
			}

		}

		public record RepositoryName(
				List<String> include,
				List<String> exclude,
				@JsonProperty("protected") Boolean isProtected
		) {

			public RepositoryName {
				include = include == null ? null : List.copyOf(include);
				exclude = exclude == null ? null : List.copyOf(exclude);
			}

		}

		public record RepositoryId(
				List<Long> repositoryIds
		) {

			public RepositoryId {
				repositoryIds = repositoryIds == null ? null
						: List.copyOf(repositoryIds);
			}

		}

		public record RepositoryProperty(
				List<PropertyCondition> include,
				List<PropertyCondition> exclude
		) {

			public RepositoryProperty {
				include = include == null ? null : List.copyOf(include);
				exclude = exclude == null ? null : List.copyOf(exclude);
			}

			public record PropertyCondition(
					@JsonProperty(required = true) String name,
					@JsonProperty(required = true) List<String> propertyValues,
					String source
			) {

				public PropertyCondition {
					propertyValues = propertyValues == null ? null
							: List.copyOf(propertyValues);
				}

			}

		}

	}

}
