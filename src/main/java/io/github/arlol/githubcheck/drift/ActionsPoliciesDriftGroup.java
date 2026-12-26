package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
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
 * <p>
 * Without an event policy of its own, a repository relies on GitHub's block of
 * {@code pull_request_target}, which the organization's policies may have
 * lifted. So a fix reads those before such a write.
 *
 * @see ActionsPolicyWrites
 */
public class ActionsPoliciesDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final @Nullable Map<String, ? extends Drifty.ActionsPolicy> desired;
	private final @Nullable List<ActualActionsPolicy> actual;
	private final boolean blockedByDefault;
	private final boolean unguarded;
	private final @Nullable OrganizationPolicies organization;
	private final GitHubClient client;
	private final RepoRef ref;

	/**
	 * @param desired          by name, {@code null} when undeclared
	 * @param actual           {@code null} when not read, which is when
	 *                         undeclared
	 * @param blockedByDefault whether GitHub blocks {@code pull_request_target}
	 *                         here by itself
	 * @param unguarded        whether the config accepts what no policy blocks
	 *                         in the end
	 * @param organization     the owner's policies, {@code null} for a user's
	 *                         repository
	 */
	public ActionsPoliciesDriftGroup(
			@Nullable Map<String, ? extends Drifty.ActionsPolicy> desired,
			@Nullable List<ActualActionsPolicy> actual,
			boolean blockedByDefault,
			boolean unguarded,
			@Nullable OrganizationPolicies organization,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired == null ? null : Map.copyOf(desired);
		this.actual = actual == null ? null : List.copyOf(actual);
		this.blockedByDefault = blockedByDefault;
		this.unguarded = unguarded;
		this.organization = organization;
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
			if (!blockedByDefault) {
				return ActionsPolicyWrites.NOTHING;
			}
			if (organization == null) {
				return block(ref.name(), wanted, List.of(), false, List.of());
			}
			List<ActualActionsPolicy> above = organization.declared();
			return block(
					organization.spelled(ref.name()),
					wanted,
					above,
					organization.unguarded(),
					preview ? above : null
			);
		}

		/** @param others the organization's on GitHub, null where not read */
		private PullRequestTargetBlock block(
				String name,
				List<ActualActionsPolicy> wanted,
				List<ActualActionsPolicy> above,
				boolean unguardedAbove,
				@Nullable List<ActualActionsPolicy> others
		) {
			return new PullRequestTargetBlock(
					new PullRequestTargetBlock.Config(
							above,
							Map.of(name, wanted),
							false,
							unguardedAbove,
							unguarded ? Set.of(name) : Set.of()
					),
					others == null ? Map.of() : Map.of(name, others),
					this
			);
		}

		@Override
		public List<ActualActionsPolicy> of(String repository) {
			return organization == null ? List.of() : organization.read();
		}

		@Override
		public String remark(
				@Nullable String refusal,
				Map<String, PullRequestTargetBlock.Held> held
		) {
			if (organization == null) {
				return "";
			}
			String org = organization.org();
			var waiting = PullRequestTargetBlock.Held.waiting(held);
			String help = " Keep an active policy with allowedEvents for every workflow in the repository or the organization, or set allowUnguardedPullRequestTarget = true for the repository";
			if (!waiting.isEmpty()) {
				var names = new TreeSet<String>();
				waiting.values().forEach(names::addAll);
				help = " The config blocks that with policies that have yet to be written: "
						+ String.join(", ", names) + " of " + org + "."
						+ (refusal == null
								? PullRequestTargetBlock
										.wayOut(waiting.keySet())
								: " Let the token read them, or keep an active policy with allowedEvents for every workflow in the repository");
			}
			if (refusal != null) {
				return ". drifty could not read whether the policies of " + org
						+ " have lifted GitHub's block, and assumes so: "
						+ refusal + "." + help;
			}
			var lifting = new TreeSet<String>();
			held.values().forEach(it -> lifting.addAll(it.lifting()));
			return lifting.isEmpty() ? waiting.isEmpty() ? "" : "." + help
					: ". The policies of " + org
							+ " have lifted GitHub's block: "
							+ String.join(", ", lifting) + "." + help;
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
