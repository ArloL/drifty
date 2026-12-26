package io.github.arlol.githubcheck.drift;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualEnvironment;
import io.github.arlol.githubcheck.client.BranchPolicyType;
import io.github.arlol.githubcheck.client.DeploymentBranchPolicyRequest;
import io.github.arlol.githubcheck.client.EnvironmentReviewerType;
import io.github.arlol.githubcheck.client.EnvironmentUpdateRequest;
import io.github.arlol.githubcheck.client.FeatureUnavailableException;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Deployment environments: their protection rules, reviewers and branch
 * policies.
 * <p>
 * An environment's own settings share one {@link DriftFix} — a single PUT
 * writes them all — while each custom branch policy is its own, because
 * policies are created and deleted one request at a time. The PUT runs first,
 * since a policy cannot be created until {@code custom_branch_policies} is on.
 * An extra policy permits a deployment and protects nothing, so it is deleted,
 * but only after the new ones are created. If the PUT or one of them failed or
 * was held back, it stays unless another declared policy is in place: with none
 * left nothing might deploy.
 * <p>
 * Reviewers are compared by login and slug, which is what the config names, and
 * resolved to the ids the PUT wants only when a fix runs. Environments GitHub
 * has that the config does not declare are reported and left alone: deleting
 * one discards its secrets and deployment history.
 * <p>
 * {@code github-pages} is the one exception. GitHub creates it itself the
 * moment a site is published, so a config that asks for Pages gets an
 * environment it never declared (issue #157), and a site the config does not
 * declare is reported by {@code PagesDriftGroup} already. It is skipped in both
 * cases. Without either it is what a site that was turned off left behind, and
 * worth reporting. Whether the {@code pages} group is managed does not enter
 * into it, except that an unmanaged site is never read. An environment the
 * config declares is compared like any other, this one included.
 */
public class EnvironmentConfigDriftGroup extends DriftGroup<Drifty.GroupName> {

	private static final String GITHUB_PAGES = "github-pages";

	private static final String WAIT_TIMER = "wait_timer";

	private static final String PREVENT_SELF_REVIEW = "prevent_self_review";

	private static final String REVIEWERS = "reviewers";

	/** What became of an environment's writes, for the policies after them. */
	private static final class PutOutcome {

		/**
		 * The PUT that takes an environment off custom policies drops them all
		 * (seen on 2026-12-26), so a policy is then deleted already.
		 */
		private boolean policiesDropped;

		/** Whether it was due and failed or was held back. */
		private boolean notWritten;

		/** Why drifty did not send it without the refused rules. */
		private @Nullable String heldBack;

		/** The declared policies whose own request failed. */
		private final Set<String> notCreated = new TreeSet<>();

		/** Whether GitHub had a declared policy before, or has one by now. */
		private boolean declaredInPlace;

	}

	private final Map<String, Drifty.Environment> desired;
	private final Map<String, ActualEnvironment> actual;
	private final boolean siteAccountedFor;
	private final GitHubClient client;
	private final String owner;
	private final String repo;

	/**
	 * @param siteAccountedFor whether the config declares a Pages site or
	 *                         GitHub has one
	 */
	public EnvironmentConfigDriftGroup(
			Map<String, Drifty.Environment> desired,
			Map<String, ActualEnvironment> actual,
			boolean siteAccountedFor,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = new LinkedHashMap<>(desired);
		this.actual = Names.map(actual);
		this.siteAccountedFor = siteAccountedFor;
		this.client = client;
		this.owner = ref.owner();
		this.repo = ref.name();
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.ENVIRONMENT_CONFIG;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var fixes = new ArrayList<DriftFix>();

		for (var entry : desired.entrySet()) {
			String envName = entry.getKey();
			Drifty.Environment wantEnv = entry.getValue();
			ActualEnvironment actualEnv = actual.get(envName);

			var put = new PutOutcome();
			if (actualEnv == null) {
				fixes.add(
						new DriftFix(
								new DriftItem.SectionMissing(envName),
								updateAction(envName, wantEnv, null, put)
						)
				);
				if (wantEnv.customBranchPolicies) {
					for (String policy : desiredPolicies(wantEnv)) {
						fixes.add(createPolicyFix(envName, policy, put));
					}
				}
				continue;
			}

			fixes.add(
					new DriftFix(
							compareEnvironment(envName, wantEnv, actualEnv),
							updateAction(envName, wantEnv, actualEnv, put)
					)
			);
			if (wantEnv.customBranchPolicies
					|| actualEnv.customBranchPolicies()) {
				fixes.addAll(comparePolicies(envName, wantEnv, actualEnv, put));
			}
		}

		Set<String> declared = Names.set(desired.keySet());
		for (String envName : actual.keySet()) {
			if (declared.contains(envName)) {
				continue;
			}
			if (siteAccountedFor && GITHUB_PAGES.equals(envName)) {
				continue;
			}
			fixes.add(
					DriftFix.reported(
							new DriftItem.SectionExtra(envName),
							"drifty does not delete environments"
					)
			);
		}

		return fixes;
	}

	private static List<DriftItem> compareEnvironment(
			String envName,
			Drifty.Environment wantEnv,
			ActualEnvironment actualEnv
	) {
		return combine(
				compare(
						envName + "." + WAIT_TIMER,
						(int) wantEnv.waitTimer,
						actualEnv.waitTimer()
				),
				compare(
						envName + "." + PREVENT_SELF_REVIEW,
						wantEnv.preventSelfReview,
						actualEnv.preventSelfReview()
				),
				wantEnv.adminsCanBypass == null ? List.of()
						: compare(
								envName + ".admins_can_bypass",
								wantEnv.adminsCanBypass,
								actualEnv.adminsCanBypass()
						),
				compareNames(
						envName + "." + REVIEWERS,
						desiredReviewers(wantEnv),
						actualEnv.reviewers()
				),
				compare(
						envName + ".deployment_branch_policy.protected_branches",
						wantEnv.protectedBranches,
						actualEnv.protectedBranches()
				),
				compare(
						envName + ".deployment_branch_policy.custom_branch_policies",
						wantEnv.customBranchPolicies,
						actualEnv.customBranchPolicies()
				)
		);
	}

	private List<DriftFix> comparePolicies(
			String envName,
			Drifty.Environment wantEnv,
			ActualEnvironment actualEnv,
			PutOutcome put
	) {
		var fixes = new ArrayList<DriftFix>();
		Set<String> wanted = desiredPolicies(wantEnv);
		Set<String> got = new HashSet<>();
		actualEnv.branchPolicies()
				.forEach(policy -> got.add(policy.toString()));
		put.declaredInPlace = wanted.stream().anyMatch(got::contains);
		for (String policy : wanted) {
			if (!got.contains(policy)) {
				fixes.add(createPolicyFix(envName, policy, put));
			}
		}
		for (var policy : actualEnv.branchPolicies()) {
			if (!wanted.contains(policy.toString())) {
				fixes.add(deletePolicyFix(envName, policy, put));
			}
		}
		return fixes;
	}

	private DriftFix deletePolicyFix(
			String envName,
			ActualEnvironment.BranchPolicy policy,
			PutOutcome put
	) {
		var item = new DriftItem.SectionExtra(
				envName + ".branch_policies." + policy
		);
		return new DriftFix(item, () -> {
			if (put.notWritten && !put.declaredInPlace) {
				return FixResult.unfixed(
						item,
						"not deleted, because the environment's other settings were not written: without any policy, nothing might be able to deploy to it"
				);
			}
			if (!put.notCreated.isEmpty() && !put.declaredInPlace
					&& !put.policiesDropped) {
				return FixResult.unfixed(
						item,
						"not deleted, because " + String.join(
								", ",
								put.notCreated
						) + " could not be created: without either, nothing might be able to deploy to the environment"
				);
			}
			boolean found = client.deleteDeploymentBranchPolicy(
					owner,
					repo,
					envName,
					policy.id()
			);
			return found || put.policiesDropped ? FixResult.success()
					: FixResult.unfixed(
							item,
							"HTTP 404: the policy is gone, or the token may not delete it"
					);
		});
	}

	private DriftFix createPolicyFix(
			String envName,
			String policy,
			PutOutcome put
	) {
		var item = new DriftItem.SectionMissing(
				envName + ".branch_policies." + policy
		);
		return new DriftFix(item, () -> {
			// It lets more refs deploy, which the refused rule may have
			// been meant to make up for.
			if (put.heldBack != null) {
				return FixResult.unfixed(item, put.heldBack);
			}
			put.notCreated.add(policy);
			client.createDeploymentBranchPolicy(
					owner,
					repo,
					envName,
					policyRequest(policy)
			);
			put.notCreated.remove(policy);
			put.declaredInPlace = true;
			return FixResult.success();
		});
	}

	/**
	 * The desired policies as {@code branch:<pattern>} and
	 * {@code tag:<pattern>}.
	 */
	private static Set<String> desiredPolicies(Drifty.Environment env) {
		var policies = new HashSet<String>();
		env.deploymentBranchPatterns.forEach(p -> policies.add("branch:" + p));
		env.deploymentTagPatterns.forEach(p -> policies.add("tag:" + p));
		return policies;
	}

	private static DeploymentBranchPolicyRequest policyRequest(String policy) {
		int colon = policy.indexOf(':');
		return new DeploymentBranchPolicyRequest(
				policy.substring(colon + 1),
				policy.startsWith("tag:") ? BranchPolicyType.TAG
						: BranchPolicyType.BRANCH
		);
	}

	private static Set<String> desiredReviewers(Drifty.Environment env) {
		var reviewers = new HashSet<String>();
		env.reviewerUsers.forEach(
				u -> reviewers.add(
						ActualTypes.reviewerKey(EnvironmentReviewerType.USER, u)
				)
		);
		env.reviewerTeams.forEach(
				t -> reviewers.add(
						ActualTypes.reviewerKey(EnvironmentReviewerType.TEAM, t)
				)
		);
		return reviewers;
	}

	private DriftFix.FixAction updateAction(
			String envName,
			Drifty.Environment wantEnv,
			@Nullable ActualEnvironment actualEnv,
			PutOutcome put
	) {
		return () -> {
			put.notWritten = true;
			var request = buildEnvironmentUpdateRequest(wantEnv, actualEnv);
			// What GitHub said of each field that had to be left out.
			var refused = new TreeMap<String, String>();
			while (true) {
				try {
					client.updateEnvironment(owner, repo, envName, request);
					break;
				} catch (GitHubApiException e) {
					Set<String> fields = refusedFields(request, e);
					if (fields.isEmpty()) {
						return refused(
								envName,
								wantEnv,
								actualEnv,
								refused,
								e.getMessage()
						);
					}
					fields.forEach(field -> refused.put(field, e.getMessage()));
					if (actualEnv != null && lifts(wantEnv, actualEnv)) {
						put.heldBack = "not written without " + String.join(
								", ",
								refused.keySet()
						) + ", which GitHub refuses, because the rest may make the environment easier to deploy to";
						return refused(
								envName,
								wantEnv,
								actualEnv,
								refused,
								put.heldBack
						);
					}
					request = without(request, fields);
				}
			}
			put.notWritten = false;
			put.policiesDropped = !wantEnv.customBranchPolicies;
			if (refused.isEmpty()) {
				return FixResult.success();
			}
			if (actualEnv == null) {
				return FixResult.unfixed(
						new DriftItem.SectionMissing(envName),
						"the environment is created, but without "
								+ String.join(", ", refused.keySet()) + ": "
								+ refused.values()
										.stream()
										.distinct()
										.collect(Collectors.joining("; "))
				);
			}
			return refused(envName, wantEnv, actualEnv, refused, null);
		};
	}

	/**
	 * The fields of {@code request} the plan does not have. GitHub names one
	 * rule and takes none of the request, though it would take the rest (seen
	 * on 2026-12-26). It takes self-review only beside reviewers.
	 */
	private static Set<String> refusedFields(
			EnvironmentUpdateRequest request,
			GitHubApiException e
	) {
		String message = e.getMessage();
		var fields = new HashSet<String>();
		if (message == null
				|| !FeatureUnavailableException.namesThePlan(message)) {
			return fields;
		}
		if (message.contains("wait timer") && request.waitTimer() != null) {
			fields.add(WAIT_TIMER);
		}
		if (message.contains("required reviewers")) {
			if (request.reviewers() != null) {
				fields.add(REVIEWERS);
			}
			if (request.preventSelfReview() != null) {
				fields.add(PREVENT_SELF_REVIEW);
			}
		}
		return fields;
	}

	private static EnvironmentUpdateRequest without(
			EnvironmentUpdateRequest request,
			Set<String> fields
	) {
		return new EnvironmentUpdateRequest(
				fields.contains(WAIT_TIMER) ? null : request.waitTimer(),
				fields.contains(PREVENT_SELF_REVIEW) ? null
						: request.preventSelfReview(),
				request.canAdminsBypass(),
				fields.contains(REVIEWERS) ? null : request.reviewers(),
				request.deploymentBranchPolicy()
		);
	}

	/**
	 * Whether the change takes a protection away, which the refused rule may
	 * have been meant to replace. One kind of branch policy for the other
	 * counts, because a custom one may be {@code *}, and the protected branches
	 * may be all of them.
	 */
	private static boolean lifts(
			Drifty.Environment wanted,
			ActualEnvironment got
	) {
		return got.protectedBranches() && !wanted.protectedBranches
				|| got.customBranchPolicies() && !wanted.customBranchPolicies
				|| Boolean.TRUE.equals(wanted.adminsCanBypass)
						&& !Boolean.TRUE.equals(got.adminsCanBypass());
	}

	/**
	 * The drift that is left: what GitHub refused by name, and with
	 * {@code rest} everything else as well.
	 */
	private static FixResult refused(
			String envName,
			Drifty.Environment wantEnv,
			@Nullable ActualEnvironment actualEnv,
			Map<String, String> refused,
			@Nullable String rest
	) {
		if (actualEnv == null) {
			// A 422 over the plan leaves an empty environment behind.
			return FixResult.unfixed(
					new DriftItem.SectionMissing(envName),
					rest + "; GitHub may have created the environment all the same, without these settings"
			);
		}
		var unfixed = new ArrayList<FixResult.Unfixed>();
		var others = new ArrayList<DriftItem>();
		for (var item : compareEnvironment(envName, wantEnv, actualEnv)) {
			String reason = refused
					.get(item.path().substring(envName.length() + 1));
			if (reason != null) {
				unfixed.add(new FixResult.Unfixed(item, reason));
			} else if (rest != null) {
				others.add(item);
			}
		}
		unfixed.addAll(FixResult.Unfixed.together(others, rest));
		return new FixResult(unfixed);
	}

	/**
	 * The deployment branch policy is always sent: the PUT is what removes one
	 * someone added, and GitHub reads an omitted field as "leave it". The
	 * reviewer protections are sent only when the config wants one or GitHub
	 * has one to remove: a plan without required reviewers answers 422 to
	 * {@code wait_timer}, {@code prevent_self_review} or {@code reviewers} even
	 * at their defaults, which left an environment uncreatable on a private
	 * repository of a Free organization (issue #288). A missing environment has
	 * none of them. Whether administrators may bypass goes out only when
	 * declared, since GitHub keeps its value if the field is left out.
	 */
	private EnvironmentUpdateRequest buildEnvironmentUpdateRequest(
			Drifty.Environment args,
			@Nullable ActualEnvironment actualEnv
	) {
		int waitTimer = (int) args.waitTimer;
		boolean sendWaitTimer = waitTimer != 0
				|| actualEnv != null && actualEnv.waitTimer() != 0;
		boolean sendPreventSelfReview = args.preventSelfReview
				|| actualEnv != null && actualEnv.preventSelfReview();
		boolean sendReviewers = !args.reviewerUsers.isEmpty()
				|| !args.reviewerTeams.isEmpty()
				|| actualEnv != null && !actualEnv.reviewers().isEmpty();
		EnvironmentUpdateRequest.DeploymentBranchPolicy dbp = null;
		if (args.protectedBranches || args.customBranchPolicies) {
			dbp = new EnvironmentUpdateRequest.DeploymentBranchPolicy(
					args.protectedBranches,
					args.customBranchPolicies
			);
		}
		return new EnvironmentUpdateRequest(
				sendWaitTimer ? waitTimer : null,
				sendPreventSelfReview ? args.preventSelfReview : null,
				args.adminsCanBypass,
				sendReviewers ? reviewers(args) : null,
				dbp
		);
	}

	private List<EnvironmentUpdateRequest.Reviewer> reviewers(
			Drifty.Environment args
	) {
		var reviewers = new ArrayList<EnvironmentUpdateRequest.Reviewer>();
		for (String login : args.reviewerUsers) {
			reviewers.add(
					new EnvironmentUpdateRequest.Reviewer(
							EnvironmentReviewerType.USER,
							client.getUserId(login)
					)
			);
		}
		for (String slug : args.reviewerTeams) {
			reviewers.add(
					new EnvironmentUpdateRequest.Reviewer(
							EnvironmentReviewerType.TEAM,
							client.getTeamId(owner, slug)
					)
			);
		}
		return reviewers;
	}

}
