package io.github.arlol.githubcheck;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import io.github.arlol.githubcheck.actual.ActualActionsCache;
import io.github.arlol.githubcheck.actual.ActualArtifactAndLogRetention;
import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
import io.github.arlol.githubcheck.actual.ActualAutolink;
import io.github.arlol.githubcheck.actual.ActualBranchProtection;
import io.github.arlol.githubcheck.actual.ActualCodeQuality;
import io.github.arlol.githubcheck.actual.ActualCodeScanningDefaultSetupOptions;
import io.github.arlol.githubcheck.actual.ActualCollaborators;
import io.github.arlol.githubcheck.actual.ActualCopilotCodeReview;
import io.github.arlol.githubcheck.actual.ActualCustomPropertyValue;
import io.github.arlol.githubcheck.actual.ActualDependabotRunner;
import io.github.arlol.githubcheck.actual.ActualDeployKey;
import io.github.arlol.githubcheck.actual.ActualEnvironment;
import io.github.arlol.githubcheck.actual.ActualIssueCreationPolicy;
import io.github.arlol.githubcheck.actual.ActualLabel;
import io.github.arlol.githubcheck.actual.ActualOidcSubjectClaim;
import io.github.arlol.githubcheck.actual.ActualPages;
import io.github.arlol.githubcheck.actual.ActualPrivateForkPullRequestWorkflows;
import io.github.arlol.githubcheck.actual.ActualPullRequestLimit;
import io.github.arlol.githubcheck.actual.ActualRepository;
import io.github.arlol.githubcheck.actual.ActualRepositoryActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualRepositoryAiScan;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.actual.ActualRuleset;
import io.github.arlol.githubcheck.actual.ActualSecret;
import io.github.arlol.githubcheck.actual.ActualSecurityAndAnalysis;
import io.github.arlol.githubcheck.actual.ActualSponsorships;
import io.github.arlol.githubcheck.actual.ActualVariable;
import io.github.arlol.githubcheck.actual.ActualWebhook;
import io.github.arlol.githubcheck.actual.ActualWorkflow;
import io.github.arlol.githubcheck.actual.ActualWorkflowPermissions;
import io.github.arlol.githubcheck.actual.UnavailableFeatures;
import io.github.arlol.githubcheck.client.ActionsAccessLevel;
import io.github.arlol.githubcheck.client.ForkPullRequestApproval;
import io.github.arlol.githubcheck.client.RepoRef;

/**
 * Everything drifty knows about one repository on GitHub, in drifty's own
 * vocabulary.
 * <p>
 * Nothing here is a GitHub response type: {@link ActualTypes} translates each
 * response at the client boundary, the way {@link PklTypes} translates the
 * config on the desired side. That is what keeps "how GitHub serialises this"
 * out of the drift groups, so a different read path — GraphQL bulk reads, a new
 * API version — changes the translator and
 * {@code RepositoryChecker.fetchState}, not two dozen comparisons.
 * <p>
 * The five booleans after {@code securityAndAnalysis} are the security features
 * GitHub serves from their own endpoints; for an archived repository they are
 * not fetched and read {@code false}.
 * <p>
 * The {@code ref} carries the owner, which the desired state no longer does: a
 * repository is nested under the account that owns it, so the owner reaches the
 * drift groups with the actual state rather than beside it.
 * <p>
 * {@code workflowPermissions} is null when the repository does not manage the
 * {@code workflow_permissions} group: the response is never fetched, and the
 * group that would read it is not built. {@code collaborators} is null the same
 * way.
 * <p>
 * {@code actionsPermissions}, {@code forkPullRequestApproval},
 * {@code artifactAndLogRetention}, {@code actionsAccessLevel},
 * {@code privateForkPullRequestWorkflows}, {@code autolinks}, {@code labels},
 * {@code actionsPolicies}, {@code codespacesSecrets}, {@code agentsSecrets},
 * {@code agentsVariables}, {@code dependabotRunner} and {@code aiScan} are null
 * when nobody asked for them — see {@link OptInReads}. So are
 * {@code vulnerabilityAlerts}, {@code automatedSecurityFixes},
 * {@code immutableReleases}, {@code privateVulnerabilityReporting} and
 * {@code codeScanningDefaultSetup}, and after a read that failed too.
 * <p>
 * {@code unavailable} is what GitHub does not offer this repository, which
 * decides whether a setting it reads as off is drift or simply what the
 * repository can have.
 * <p>
 * {@code patternProtections} are the classic protection rules for a pattern,
 * each with the branches it matches. They are kept apart from
 * {@code branchProtections} because no per-branch request reads or writes one.
 * <p>
 * {@code absentBranches} are the branches known not to exist, out of those with
 * a rule of their own and those the config declares. REST answers a write to
 * one with a 404.
 * <p>
 * {@code codeScanningDefaultSetupOptions} are null while default setup is off.
 */
public record RepositoryState(
		RepoRef ref,
		ActualRepository repository,
		ActualSecurityAndAnalysis securityAndAnalysis,
		@Nullable Boolean vulnerabilityAlerts,
		@Nullable Boolean automatedSecurityFixes,
		@Nullable Boolean immutableReleases,
		@Nullable Boolean privateVulnerabilityReporting,
		@Nullable Boolean codeScanningDefaultSetup,
		Map<String, ActualBranchProtection> branchProtections,
		List<ActualRuleset> rulesets,
		List<ActualSecret> actionSecrets,
		Map<String, ActualEnvironment> environments,
		Map<String, List<ActualSecret>> environmentSecrets,
		ActualWorkflowPermissions workflowPermissions,
		Optional<ActualPages> pages,
		List<ActualVariable> actionVariables,
		Map<String, List<ActualVariable>> environmentVariables,
		List<ActualWebhook> webhooks,
		List<ActualCustomPropertyValue> customPropertyValues,
		@Nullable ActualCollaborators collaborators,
		List<ActualWorkflow> workflows,
		List<ActualSecret> dependabotSecrets,
		UnavailableFeatures unavailable,
		@Nullable ActualRepositoryActionsPermissions actionsPermissions,
		ForkPullRequestApproval.@Nullable Policy forkPullRequestApproval,
		@Nullable ActualArtifactAndLogRetention artifactAndLogRetention,
		ActionsAccessLevel.@Nullable Level actionsAccessLevel,
		@Nullable ActualPrivateForkPullRequestWorkflows privateForkPullRequestWorkflows,
		@Nullable List<ActualAutolink> autolinks,
		@Nullable List<ActualLabel> labels,
		@Nullable ActualOidcSubjectClaim oidcSubjectClaim,
		@Nullable ActualActionsCache actionsCache,
		@Nullable ActualPullRequestLimit pullRequestLimit,
		@Nullable List<ActualDeployKey> deployKeys,
		@Nullable List<ActualSecret> codespacesSecrets,
		@Nullable List<ActualSecret> agentsSecrets,
		@Nullable List<ActualVariable> agentsVariables,
		@Nullable ActualDependabotRunner dependabotRunner,
		@Nullable ActualCopilotCodeReview copilotCodeReview,
		@Nullable ActualCodeQuality codeQuality,
		@Nullable ActualIssueCreationPolicy issueCreationPolicy,
		@Nullable ActualSponsorships sponsorships,
		Map<String, Set<String>> patternProtections,
		Set<String> absentBranches,
		@Nullable ActualCodeScanningDefaultSetupOptions codeScanningDefaultSetupOptions,
		@Nullable List<ActualActionsPolicy> actionsPolicies,
		@Nullable Reading<ActualRepositoryAiScan> aiScan
) {

	public RepositoryState {
		branchProtections = Map.copyOf(branchProtections);
		rulesets = List.copyOf(rulesets);
		actionSecrets = List.copyOf(actionSecrets);
		environments = Map.copyOf(environments);
		environmentSecrets = Map.copyOf(environmentSecrets);
		actionVariables = List.copyOf(actionVariables);
		environmentVariables = Map.copyOf(environmentVariables);
		webhooks = List.copyOf(webhooks);
		autolinks = autolinks == null ? null : List.copyOf(autolinks);
		actionsPolicies = actionsPolicies == null ? null
				: List.copyOf(actionsPolicies);
		deployKeys = deployKeys == null ? null : List.copyOf(deployKeys);
		codespacesSecrets = codespacesSecrets == null ? null
				: List.copyOf(codespacesSecrets);
		agentsSecrets = agentsSecrets == null ? null
				: List.copyOf(agentsSecrets);
		agentsVariables = agentsVariables == null ? null
				: List.copyOf(agentsVariables);
		labels = labels == null ? null : List.copyOf(labels);
		customPropertyValues = List.copyOf(customPropertyValues);
		workflows = List.copyOf(workflows);
		dependabotSecrets = List.copyOf(dependabotSecrets);
		patternProtections = Map.copyOf(patternProtections);
		absentBranches = Set.copyOf(absentBranches);
	}

	/**
	 * A state with nothing in the sections added after the first fifteen — what
	 * a test that exercises the older groups builds.
	 */
	public RepositoryState(
			RepoRef ref,
			ActualRepository repository,
			ActualSecurityAndAnalysis securityAndAnalysis,
			@Nullable Boolean vulnerabilityAlerts,
			@Nullable Boolean automatedSecurityFixes,
			@Nullable Boolean immutableReleases,
			@Nullable Boolean privateVulnerabilityReporting,
			@Nullable Boolean codeScanningDefaultSetup,
			Map<String, ActualBranchProtection> branchProtections,
			List<ActualRuleset> rulesets,
			List<ActualSecret> actionSecrets,
			Map<String, ActualEnvironment> environments,
			Map<String, List<ActualSecret>> environmentSecrets,
			ActualWorkflowPermissions workflowPermissions,
			Optional<ActualPages> pages
	) {
		this(
				ref,
				repository,
				securityAndAnalysis,
				vulnerabilityAlerts,
				automatedSecurityFixes,
				immutableReleases,
				privateVulnerabilityReporting,
				codeScanningDefaultSetup,
				branchProtections,
				rulesets,
				actionSecrets,
				environments,
				environmentSecrets,
				workflowPermissions,
				pages,
				List.of(),
				Map.of(),
				List.of(),
				List.of(),
				null,
				List.of(),
				List.of(),
				UnavailableFeatures.NONE,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				null,
				Map.of(),
				Set.of(),
				null,
				null,
				null
		);
	}

	public String name() {
		return ref.name();
	}

}
