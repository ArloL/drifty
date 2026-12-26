package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
import io.github.arlol.githubcheck.client.ActionsPolicyConditions;
import io.github.arlol.githubcheck.client.ActionsPolicyRequest;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * A repository's Actions policies, compared only when the config declares them.
 * {@code --fix} deletes those the config does not name, because a policy is
 * nothing but its config, and prints what they were. One with a rule drifty
 * cannot write back is only reported, declared or not.
 *
 * @see ActionsPolicyWrites
 */
public class ActionsPoliciesDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final @Nullable Map<String, ? extends Drifty.ActionsPolicy> desired;
	private final @Nullable List<ActualActionsPolicy> actual;
	private final boolean blockedByDefault;
	private final GitHubClient client;
	private final RepoRef ref;

	/**
	 * @param desired          by name, {@code null} when undeclared
	 * @param actual           {@code null} when not read, which is when
	 *                         undeclared
	 * @param blockedByDefault whether GitHub blocks {@code pull_request_target}
	 *                         here by itself, and the config leaves it that way
	 */
	public ActionsPoliciesDriftGroup(
			@Nullable Map<String, ? extends Drifty.ActionsPolicy> desired,
			@Nullable List<ActualActionsPolicy> actual,
			boolean blockedByDefault,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired == null ? null : Map.copyOf(desired);
		this.actual = actual == null ? null : List.copyOf(actual);
		this.blockedByDefault = blockedByDefault;
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.ACTIONS_POLICIES;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desired == null || actual == null) {
			return List.of();
		}
		return new ActionsPolicyWrites(
				requests(desired),
				actual,
				new Repository()
		).detect();
	}

	private static Map<String, ActionsPolicyRequest> requests(
			Map<String, ? extends Drifty.ActionsPolicy> policies
	) {
		return policies.entrySet()
				.stream()
				.collect(
						Collectors.toMap(
								Map.Entry::getKey,
								e -> request(e.getKey(), e.getValue())
						)
				);
	}

	/** The policies GitHub has once it has all that the config declares. */
	static List<ActualActionsPolicy> declared(
			@Nullable Map<String, ? extends Drifty.ActionsPolicy> policies
	) {
		return policies == null ? List.of()
				: requests(policies).values()
						.stream()
						.map(it -> ActualTypes.actionsPolicy(it.applied(0)))
						.toList();
	}

	private static ActionsPolicyRequest request(
			String name,
			Drifty.ActionsPolicy policy
	) {
		return ActionsPolicyWrites.request(
				name,
				PklTypes.rulesetEnforcement(policy.enforcement),
				new ActionsPolicyConditions(
						ActionsPolicyWrites.workflows(
								policy.includeWorkflows,
								policy.excludeWorkflows
						)
				),
				ActionsPolicyWrites.events(policy),
				policy.requireLockfile,
				null
		);
	}

	private final class Repository implements ActionsPolicyWrites.Scope,
			PullRequestTargetBlock.Others {

		@Override
		public ActualActionsPolicy policy(
				long id,
				ActionsPolicyRequest request
		) {
			return ActualTypes.actionsPolicy(request.applied(id));
		}

		@Override
		public ActualActionsPolicy create(ActionsPolicyRequest request) {
			return ActualTypes
					.actionsPolicy(client.createActionsPolicy(ref, request));
		}

		@Override
		public ActualActionsPolicy update(
				long id,
				ActionsPolicyRequest request
		) {
			return ActualTypes.actionsPolicy(
					client.updateActionsPolicy(ref, id, request)
			);
		}

		@Override
		public void delete(long id) {
			client.deleteActionsPolicy(ref, id);
		}

		@Override
		public ActionsPolicyRequest guard() {
			return ActionsPolicyWrites
					.guard(
							new ActionsPolicyConditions(
									ActionsPolicyWrites
											.workflows(List.of(), List.of())
							)
					);
		}

		@Override
		public ActionsPolicyWrites.Block block(
				List<ActualActionsPolicy> wanted,
				boolean preview
		) {
			return blockedByDefault
					? new PullRequestTargetBlock(
							new PullRequestTargetBlock.Config(
									List.of(),
									Map.of(ref.name(), wanted),
									false,
									false
							),
							Map.of(ref.name(), List.of()),
							this
					)
					: ActionsPolicyWrites.NOTHING;
		}

		@Override
		public List<ActualActionsPolicy> of(String repository) {
			return List.of();
		}

		@Override
		public String remark(@Nullable String refusal) {
			return "";
		}

		@Override
		public String owner() {
			return "repository";
		}

		@Override
		public String namespaced(String path) {
			return ActionsPoliciesDriftGroup.this.namespaced(path);
		}

	}

}
