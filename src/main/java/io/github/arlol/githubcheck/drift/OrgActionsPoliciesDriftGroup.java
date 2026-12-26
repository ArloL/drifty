package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
import io.github.arlol.githubcheck.actual.ActualOrgActionsPolicies;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.actual.RepositoryCondition;
import io.github.arlol.githubcheck.client.ActionsPolicyConditions;
import io.github.arlol.githubcheck.client.ActionsPolicyRequest;
import io.github.arlol.githubcheck.client.ActionsPolicyResponse;
import io.github.arlol.githubcheck.client.ActionsRule;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RulesetRequest;
import io.github.arlol.githubcheck.client.RulesetSourceType;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * An organization's Actions policies, compared only when the config declares
 * them. {@code --fix} deletes those the config does not name, for the reason
 * {@link ActionsPoliciesDriftGroup} gives, but only once it knows that no
 * {@code pull_request_target} starts in their place.
 * <p>
 * A policy that goes or covers less may be all that blocks the event in a
 * repository whose own policies lift GitHub's block. A check cannot afford to
 * read those of every repository, so a fix does once they decide whether a
 * write may go out.
 *
 * @see ActionsPolicyWrites
 * @see PullRequestTargetBlock
 */
public class OrgActionsPoliciesDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private final @Nullable Map<String, Drifty.OrgActionsPolicy> desired;
	private final @Nullable Reading<ActualOrgActionsPolicies> actual;
	private final boolean blockedByDefault;
	private final Set<String> unguarded;
	/** The same --fix unarchives them, after the organization's writes. */
	private final Set<String> wantedActive;
	private final Map<String, List<ActualActionsPolicy>> declaredOwn;
	private final Map<Long, String> repositoryNames;
	private final RepositoryConditions conditions;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param actual {@code null} when not read, which is when undeclared
	 */
	public OrgActionsPoliciesDriftGroup(
			Drifty.Organization organization,
			@Nullable Reading<ActualOrgActionsPolicies> actual,
			Map<String, Long> repositoryIds,
			GitHubClient client,
			String org
	) {
		this.desired = organization.actionsPolicies == null ? null
				: Map.copyOf(organization.actionsPolicies);
		this.actual = actual;
		this.blockedByDefault = !organization.allowUnguardedPullRequestTarget;
		this.unguarded = Names.set(
				organization.repositories.stream()
						.filter(it -> it.allowUnguardedPullRequestTarget)
						.map(it -> it.name)
						.toList()
		);
		this.wantedActive = Names.set(
				organization.repositories.stream()
						.filter(it -> !it.archived)
						.map(it -> it.name)
						.toList()
		);
		this.declaredOwn = Names.map(
				organization.repositories.stream()
						.collect(
								Collectors.toMap(
										it -> it.name,
										it -> ActionsPoliciesDriftGroup
												.declared(it.actionsPolicies),
										(a, _) -> a
								)
						)
		);
		this.repositoryNames = new HashMap<>();
		repositoryIds.forEach((name, id) -> repositoryNames.put(id, name));
		this.conditions = new RepositoryConditions(repositoryIds);
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_ACTIONS_POLICIES;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var policies = desired;
		if (policies == null || actual == null) {
			return List.of();
		}
		return actual
				.fold(
						got -> new ActionsPolicyWrites(
								policies.entrySet()
										.stream()
										.collect(
												Collectors.toMap(
														Map.Entry::getKey,
														e -> request(
																e.getKey(),
																e.getValue()
														)
												)
										),
								got.policies(),
								new Organization(policies, got)
						).detect(),
						reason -> List.of(
								DriftFix.reported(
										new DriftItem.Unavailable(
												"",
												new TreeSet<>(
														policies.keySet()
												),
												reason
										),
										reason
								)
						)
				);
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

	private ActualActionsPolicy policy(ActionsPolicyResponse response) {
		return ActualTypes.orgActionsPolicy(response, repositoryNames);
	}

	private final class Organization implements ActionsPolicyWrites.Scope,
			PullRequestTargetBlock.Others {

		private final Map<String, Drifty.OrgActionsPolicy> policies;
		/** The public ones whose block to keep, with their declared ones. */
		private final Map<String, List<ActualActionsPolicy>> guarded;

		private Organization(
				Map<String, Drifty.OrgActionsPolicy> policies,
				ActualOrgActionsPolicies got
		) {
			this.policies = policies;
			this.guarded = got.publicRepositories()
					.stream()
					.filter(name -> !unguarded.contains(name))
					.filter(
							name -> !got.archivedRepositories().contains(name)
									|| wantedActive.contains(name)
					)
					.collect(
							Collectors.toMap(
									name -> name,
									name -> declaredOwn
											.getOrDefault(name, List.of())
							)
					);
		}

		@Override
		public ActualActionsPolicy policy(
				long id,
				ActionsPolicyRequest request
		) {
			return OrgActionsPoliciesDriftGroup.this
					.policy(request.applied(id));
		}

		@Override
		public ActualActionsPolicy create(ActionsPolicyRequest request) {
			return OrgActionsPoliciesDriftGroup.this
					.policy(client.createOrgActionsPolicy(org, request));
		}

		@Override
		public ActualActionsPolicy update(
				long id,
				ActionsPolicyRequest request
		) {
			return OrgActionsPoliciesDriftGroup.this
					.policy(client.updateOrgActionsPolicy(org, id, request));
		}

		@Override
		public void delete(long id) {
			client.deleteOrgActionsPolicy(org, id);
		}

		/** For the public ones alone: GitHub blocks nothing in the others. */
		@Override
		public ActionsPolicyRequest guard() {
			return ActionsPolicyWrites.guard(
					new ActionsPolicyConditions(
							ActionsPolicyWrites.workflows(List.of(), List.of()),
							null,
							null,
							new RulesetRequest.Conditions.RepositoryProperty(
									List.of(
											new RulesetRequest.Conditions.RepositoryProperty.PropertyCondition(
													"visibility",
													List.of("public"),
													"system"
											)
									),
									List.of()
							)
					)
			);
		}

		@Override
		public ActionsPolicyWrites.Block block(
				List<ActualActionsPolicy> wanted,
				boolean preview
		) {
			if (!blockedByDefault) {
				return ActionsPolicyWrites.NOTHING;
			}
			var known = new HashMap<String, List<ActualActionsPolicy>>();
			if (preview) {
				guarded.keySet().forEach(name -> known.put(name, List.of()));
			}
			return new PullRequestTargetBlock(
					new PullRequestTargetBlock.Config(wanted, guarded, true),
					known,
					this
			);
		}

		@Override
		public List<ActualActionsPolicy> of(String repository) {
			var ref = new RepoRef(org, repository);
			try {
				return client.listActionsPolicies(ref)
						.stream()
						.filter(
								policy -> policy
										.sourceType() == RulesetSourceType.REPOSITORY
						)
						.map(
								policy -> ActualTypes.actionsPolicy(
										client.getActionsPolicy(
												ref,
												policy.id()
										)
								)
						)
						.toList();
			} catch (GitHubApiException e) {
				throw new GitHubApiException(
						"drifty could not read whether " + repository
								+ " has policies of its own, which would lift GitHub's block, and assumes so: "
								+ e.getMessage()
				);
			}
		}

		@Override
		public String remark(@Nullable String refusal) {
			return refusal == null ? "" : ". " + refusal;
		}

		@Override
		public List<DriftItem> compareRepositories(
				String name,
				@Nullable ActualActionsPolicy got
		) {
			var policy = policies.get(name);
			if (policy == null) {
				return List.of();
			}
			var items = new ArrayList<DriftItem>();
			var repositories = got == null ? null : got.repositories();
			if (repositories != null) {
				items.addAll(
						RepositoryConditions.compare(
								name,
								RepositoryConditions.Wanted.of(policy),
								repositories
						)
				);
			}
			Set<String> misspelled = misspelled(policy);
			if (!misspelled.isEmpty()) {
				items.add(
						new DriftItem.OutOfReach(
								name + ".repository_name",
								matchNothing(misspelled)
						)
				);
			}
			return items;
		}

		private Set<String> misspelled(Drifty.OrgActionsPolicy policy) {
			return RepositoryCondition.misspelled(
					Stream.concat(
							policy.repositoryNameInclude.stream(),
							policy.repositoryNameExclude.stream()
					).toList(),
					repositoryNames.values()
			);
		}

		private static String matchNothing(Set<String> names) {
			return "case matters here, and in this one GitHub matches no repository: "
					+ String.join(", ", names);
		}

		@Override
		public @Nullable String notWritten(
				String name,
				@Nullable ActualActionsPolicy got
		) {
			var policy = policies.get(name);
			if (policy == null) {
				return null;
			}
			var missing = conditions
					.missing(RepositoryConditions.Wanted.of(policy));
			if (!missing.isEmpty()) {
				return "no repository " + String.join(", ", missing) + " in "
						+ org;
			}
			Set<String> misspelled = misspelled(policy);
			if (!misspelled.isEmpty()) {
				return matchNothing(misspelled);
			}
			var repositories = got == null ? null : got.repositories();
			String unknown = repositories == null ? null
					: repositories.unknown();
			return unknown == null ? null
					: "an update replaces what the policy covers, and "
							+ unknown
							+ "; change this policy in the organization's settings on GitHub";
		}

		@Override
		public String owner() {
			return "organization";
		}

		@Override
		public String namespaced(String path) {
			return OrgActionsPoliciesDriftGroup.this.namespaced(path);
		}

	}

}
