package io.github.arlol.githubcheck.drift;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
import io.github.arlol.githubcheck.client.ActionsPolicyRequest;
import io.github.arlol.githubcheck.client.ActionsPolicyResponse;
import io.github.arlol.githubcheck.client.ActionsRule;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RulesetSourceType;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * An organization's Actions policies as they matter to its repositories, whose
 * own answer never shows them. Read at most once a run, by the first write of a
 * repository's policies they decide, which comes after the organization's own.
 */
public final class OrganizationPolicies {

	private final @Nullable Map<String, Drifty.OrgActionsPolicy> desired;
	private final boolean unguarded;
	private final Map<Long, String> repositoryNames = new HashMap<>();
	private final RepositoryConditions conditions;
	private final GitHubClient client;
	private final String org;
	private @Nullable List<ActualActionsPolicy> read;
	private @Nullable String refusal;

	public OrganizationPolicies(
			Drifty.Organization organization,
			Map<String, Long> repositoryIds,
			GitHubClient client,
			String org
	) {
		this.desired = organization.actionsPolicies == null
				|| !ManagedGroups.of(organization.managed)
						.manages(Drifty.OrgGroupName.ORG_ACTIONS_POLICIES)
								? null
								: Map.copyOf(organization.actionsPolicies);
		this.unguarded = organization.allowUnguardedPullRequestTarget;
		repositoryIds.forEach((name, id) -> repositoryNames.put(id, name));
		this.conditions = new RepositoryConditions(repositoryIds);
		this.client = client;
		this.org = org;
	}

	String org() {
		return org;
	}

	/** Whether the config accepts what the declared ones leave open. */
	boolean unguarded() {
		return unguarded;
	}

	RepositoryConditions conditions() {
		return conditions;
	}

	Set<String> repositoryNames() {
		return Set.copyOf(repositoryNames.values());
	}

	/** The repository as GitHub spells it: its case matters to a policy. */
	String spelled(String repository) {
		return repositoryNames.values()
				.stream()
				.filter(name -> Names.same(name, repository))
				.findFirst()
				.orElse(repository);
	}

	Map<String, ActionsPolicyRequest> requests() {
		return desired == null ? Map.of()
				: desired.entrySet()
						.stream()
						.collect(
								Collectors.toMap(
										Map.Entry::getKey,
										e -> request(e.getKey(), e.getValue())
								)
						);
	}

	/** The policies GitHub has once --fix has written all of the config. */
	List<ActualActionsPolicy> declared() {
		return requests().values()
				.stream()
				.map(it -> policy(it.applied(0)))
				.toList();
	}

	ActualActionsPolicy policy(ActionsPolicyResponse response) {
		return ActualTypes.orgActionsPolicy(response, repositoryNames);
	}

	/** Those GitHub has now, or the refusal of the first who asked. */
	synchronized List<ActualActionsPolicy> read() {
		if (read == null && refusal == null) {
			try {
				read = client.listOrgActionsPolicies(org)
						.stream()
						.filter(
								policy -> policy
										.sourceType() == RulesetSourceType.ORGANIZATION
						)
						.map(
								policy -> policy(
										client.getOrgActionsPolicy(
												org,
												policy.id()
										)
								)
						)
						.toList();
			} catch (GitHubApiException e) {
				refusal = String.valueOf(e.getMessage());
			}
		}
		if (read == null) {
			throw new GitHubApiException(
					refusal == null ? "not read" : refusal
			);
		}
		return read;
	}

	/** The names of those that lift GitHub's block somewhere. */
	synchronized Set<String> lifting() {
		var names = new TreeSet<String>();
		if (read != null) {
			read.stream()
					.filter(it -> it.allowedEvents() != null && !it.disabled())
					.forEach(it -> names.add(it.name()));
		}
		return names;
	}

	private ActionsPolicyRequest request(
			String name,
			Drifty.OrgActionsPolicy policy
	) {
		return ActionsPolicyWrites.request(
				name,
				PklTypes.rulesetEnforcement(policy.enforcement),
				conditions.request(
						ActionsPolicyWrites.workflows(
								policy.includeWorkflows,
								policy.excludeWorkflows
						),
						RepositoryConditions.Wanted.of(policy)
				),
				ActionsPolicyWrites.events(policy),
				policy.requireLockfile,
				policy.allowedActors == null ? null
						: policy.allowedActors.stream()
								.map(
										actor -> new ActionsRule.RestrictActionsActors.Actor(
												actor.actorId,
												actor.actorType.toString()
										)
								)
								.toList()
		);
	}

}
