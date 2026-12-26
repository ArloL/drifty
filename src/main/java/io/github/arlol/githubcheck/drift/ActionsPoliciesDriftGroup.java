package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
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
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RulesetSourceType;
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

	/** Those of its own that a repository has on GitHub. */
	static List<ActualActionsPolicy> read(GitHubClient client, RepoRef ref) {
		return client.listActionsPolicies(ref)
				.stream()
				.filter(
						policy -> policy
								.sourceType() == RulesetSourceType.REPOSITORY
				)
				.map(
						policy -> ActualTypes.actionsPolicy(
								client.getActionsPolicy(ref, policy.id())
						)
				)
				.toList();
	}

	/**
	 * Why the archived repository has to stay so, or null: unarchived,
	 * {@code pull_request_target} would start what the config does not ask for.
	 * Its policies cannot be repaired first, because GitHub writes nothing to
	 * an archived repository. This reads the policies GitHub has, so only a fix
	 * may ask.
	 */
	public @Nullable String objectionToUnarchiving() {
		if (!blockedByDefault) {
			return null;
		}
		String refusal = null;
		List<ActualActionsPolicy> own;
		try {
			own = read(client, ref);
		} catch (GitHubApiException e) {
			refusal = String.valueOf(e.getMessage());
			own = PullRequestTargetBlock.A_LIFTED_BLOCK;
		}
		var before = PullRequestTargetBlock.ALL_BLOCKED;
		var block = new Unarchived().block(declared(desired), false);
		String opened = block.opens(before, own);
		while (!opened.isEmpty() && block.learn(before, own)) {
			opened = block.opens(before, own);
		}
		if (opened.isEmpty()) {
			return null;
		}
		String lifting = own.stream()
				.filter(policy -> policy.allowedEvents() != null)
				.map(ActualActionsPolicy::name)
				.sorted()
				.collect(Collectors.joining(", "));
		String because = "";
		if (refusal != null) {
			because = ". drifty could not read whether the repository's own policies have lifted GitHub's block, and assumes so: "
					+ refusal;
		} else if (!lifting.isEmpty()) {
			because = ". The repository's own policies have lifted GitHub's block: "
					+ lifting;
		}
		return "not unarchived, because GitHub would then let pull_request_target start "
				+ opened + ", which the config does not ask for" + because
				+ block.remark(before, own)
				+ ", or unarchive it on GitHub, where the event "
				+ afterwards(own, refusal != null);
	}

	/**
	 * What becomes of the event if somebody else unarchives the repository. The
	 * organization's policies have had their turn in this {@code --fix}, so one
	 * that is missing now may be missing after the next one too.
	 */
	private String afterwards(List<ActualActionsPolicy> own, boolean refused) {
		var finished = desired == null || refused ? own
				: ActionsPolicyWrites.finished(declared(desired), own);
		var above = organization == null ? List.<ActualActionsPolicy>of()
				: organization.readable();
		boolean shut = isShut(finished, above);
		boolean unsure = refused || above == null
				|| organization != null && organization.areDeclared()
						&& isShut(finished, organization.declared())
				|| above.stream()
						.map(ActualActionsPolicy::repositories)
						.anyMatch(it -> it != null && it.byProperty() != null);
		return shut ? "is open until the next --fix that goes through"
				: (unsure ? "may stay" : "stays")
						+ " open until the policies that lifted the block are deleted or --fix writes actionsPolicies for the repository that block it for every workflow";
	}

	private boolean isShut(
			List<ActualActionsPolicy> own,
			@Nullable List<ActualActionsPolicy> above
	) {
		return new Repository().block(declared(desired), above)
				.opens(PullRequestTargetBlock.ALL_BLOCKED, own)
				.isEmpty();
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
				ActionsPolicyWrites.actors(policy)
		);
	}

	private class Repository implements ActionsPolicyWrites.Scope,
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
			return block(
					wanted,
					organization == null ? List.of()
							: preview ? organization.declared() : null
			);
		}

		/** @param others the organization's on GitHub, null where not read */
		PullRequestTargetBlock block(
				List<ActualActionsPolicy> wanted,
				@Nullable List<ActualActionsPolicy> others
		) {
			return organization == null
					? block(ref.name(), wanted, List.of(), false, others)
					: block(
							organization.spelled(ref.name()),
							wanted,
							organization.declared(),
							organization.unguarded(),
							others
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
						+ (refusal == null ? PullRequestTargetBlock.wayOut(held)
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

	/** What helps where the repository's own policies cannot be written. */
	private final class Unarchived extends Repository {

		@Override
		public String remark(
				@Nullable String refusal,
				Map<String, PullRequestTargetBlock.Held> held
		) {
			var text = new StringBuilder();
			var help = new ArrayList<String>();
			var waiting = new TreeSet<String>();
			held.values().forEach(it -> waiting.addAll(it.waiting()));
			if (organization != null) {
				String org = organization.org();
				var lifting = new TreeSet<String>();
				held.values().forEach(it -> lifting.addAll(it.lifting()));
				if (refusal != null) {
					text.append(". drifty could not read the policies of ")
							.append(org)
							.append(", and assumes that they block nothing: ")
							.append(refusal);
					help.add("let the token read the policies of " + org);
				} else {
					help.add(
							"block the event for every workflow with an active policy of "
									+ org
					);
				}
				if (!lifting.isEmpty()) {
					text.append(". Policies of ")
							.append(org)
							.append(" that lift GitHub's block: ")
							.append(String.join(", ", lifting));
				}
				if (!waiting.isEmpty()) {
					text.append(". Policies of ")
							.append(org)
							.append(
									" that would block the event and have yet to be written: "
							)
							.append(String.join(", ", waiting));
				}
			}
			if (waiting.isEmpty() && held.values()
					.stream()
					.anyMatch(PullRequestTargetBlock.Held::lasting)) {
				help.add(
						"accept the event with allowUnguardedPullRequestTarget = true for the repository"
				);
			}
			return text.append(". To go on, ")
					.append(String.join(", or ", help))
					.toString();
		}

	}

}
