package io.github.arlol.githubcheck.export;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import io.github.arlol.githubcheck.ConfigSpelling;
import io.github.arlol.githubcheck.FetchFailures;
import io.github.arlol.githubcheck.actual.ActualActionsPolicy;
import io.github.arlol.githubcheck.actual.ActualAiScan;
import io.github.arlol.githubcheck.actual.ActualOrgActionsPolicies;
import io.github.arlol.githubcheck.actual.ActualOrgImmutableReleases;
import io.github.arlol.githubcheck.actual.ActualOrgOidcSubjectClaim;
import io.github.arlol.githubcheck.actual.ActualOrgOptIns;
import io.github.arlol.githubcheck.actual.ActualSelfHostedRunners;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * An organization's {@link ActualOrgOptIns}, each against what the schema
 * declares or, where that leaves it unset, {@link UntouchedActionsPolicy}. One
 * that GitHub refused becomes a note.
 */
final class OrgOptInExporter {

	private static final String UNGUARDED_NOTE = "with these policies GitHub lets pull_request_target start workflows in public repositories, with their secrets and for a pull request from anybody; an active policy with allowedEvents for the same repositories and every workflow ends that";

	private OrgOptInExporter() {
	}

	static List<PklNode.Member> members(
			ActualOrgOptIns actual,
			SchemaDefaults defaults,
			List<FetchFailures.Failure> failures
	) {
		Drifty.Organization base = defaults.organization();
		var members = new ArrayList<PklNode.Member>();
		var approval = value(actual.forkPullRequestApproval());
		if (approval != null) {
			Fields.field(
					"forkPullRequestApproval",
					ConfigSpelling.of(approval),
					Objects.requireNonNullElse(
							base.forkPullRequestApproval,
							UntouchedActionsPolicy.FORK_PULL_REQUEST_APPROVAL
					).toString()
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_FORK_PULL_REQUEST_APPROVAL
		);
		var policies = value(actual.actionsPolicies());
		if (policies != null) {
			members.addAll(actionsPoliciesMembers(policies, defaults));
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_ACTIONS_POLICIES
		);
		var retention = value(actual.artifactAndLogRetention());
		if (retention != null) {
			Long days = base.artifactAndLogRetentionDays;
			Fields.field(
					"artifactAndLogRetentionDays",
					retention.days(),
					days == null
							? UntouchedActionsPolicy.ARTIFACT_AND_LOG_RETENTION_DAYS
							: days.longValue()
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_ARTIFACT_AND_LOG_RETENTION
		);
		var forks = value(actual.privateForkPullRequestWorkflows());
		if (forks != null) {
			Fields.nested(
					"privateForkPullRequestWorkflows",
					RepositoryExporter.privateForkMembers(
							forks,
							base.privateForkPullRequestWorkflows
					)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_PRIVATE_FORK_PULL_REQUEST_WORKFLOWS
		);
		var runners = value(actual.selfHostedRunners());
		if (runners != null) {
			Fields.nested(
					"selfHostedRunners",
					selfHostedRunnersMembers(runners, base.selfHostedRunners)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_SELF_HOSTED_RUNNERS
		);
		var scan = value(actual.aiScan());
		if (scan != null) {
			Fields.nested("aiScan", aiScanMembers(scan, base.aiScan))
					.ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_AI_SCAN
		);
		var releases = value(actual.immutableReleases());
		if (releases != null) {
			Fields.nested(
					"immutableReleases",
					immutableReleasesMembers(releases, base.immutableReleases)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_IMMUTABLE_RELEASES
		);
		var oidc = value(actual.oidcSubjectClaim());
		if (oidc != null) {
			Fields.nested(
					"oidcSubjectClaim",
					oidcSubjectClaimMembers(oidc, base.oidcSubjectClaim)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_OIDC_SUBJECT_CLAIM
		);
		var properties = value(actual.oidcCustomProperties());
		if (properties != null) {
			Fields.strings(
					"oidcCustomProperties",
					properties.own(),
					Objects.requireNonNullElse(
							base.oidcCustomProperties,
							List.of()
					)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_OIDC_CUSTOM_PROPERTIES
		);
		Fields.nested(
				"actionsCacheLimits",
				Fields.members(
						RepositoryExporter.cacheField(
								"maxRetentionDays",
								value(actual.actionsCacheRetentionDays()),
								base.actionsCacheLimits.maxRetentionDays,
								UntouchedActionsPolicy.CACHE_RETENTION_DAYS
						),
						RepositoryExporter.cacheField(
								"maxSizeGb",
								value(actual.actionsCacheSizeGb()),
								base.actionsCacheLimits.maxSizeGb,
								UntouchedActionsPolicy.CACHE_MAX_SIZE_GB
						)
				)
		).ifPresent(members::add);
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_ACTIONS_CACHE_LIMITS
		);
		return members;
	}

	private static List<PklNode.Member> actionsPoliciesMembers(
			ActualOrgActionsPolicies actual,
			SchemaDefaults defaults
	) {
		var members = new ArrayList<PklNode.Member>();
		List<ActualActionsPolicy> policies = actual.policies()
				.stream()
				.filter(policy -> policy.undeclarable() == null)
				.sorted(Comparator.comparing(ActualActionsPolicy::name))
				.toList();
		Fields.mapping(
				"actionsPolicies",
				policies.stream().<PklNode
						.Member>map(
								policy -> new PklNode.Field(
										policy.name(),
										new PklNode.Obj(
												actionsPolicyMembers(
														policy,
														defaults
												)
										)
								)
						).toList()
		).ifPresent(members::add);
		if (!OrgPullRequestTargetCover.covers(policies)) {
			members.add(Fields.note(UNGUARDED_NOTE));
			Fields.field(
					"allowUnguardedPullRequestTarget",
					true,
					defaults.organization().allowUnguardedPullRequestTarget
			).ifPresent(members::add);
		}
		return members;
	}

	private static List<PklNode.Member> actionsPolicyMembers(
			ActualActionsPolicy policy,
			SchemaDefaults defaults
	) {
		Drifty.OrgActionsPolicy base = defaults.orgActionsPolicy();
		var members = new ArrayList<>(
				RepositoryExporter.policyMembers(policy, base)
		);
		var repositories = policy.repositories();
		if (repositories != null) {
			members.addAll(
					RulesetExporter.orgOnlyFields(
							defaults.orgRuleset(),
							repositories,
							defaults.propertyCondition()
					)
			);
		}
		var actors = policy.allowedActors();
		if (actors != null) {
			Fields.objects(
					"allowedActors",
					actors.stream()
							.<PklNode>map(
									actor -> new PklNode.Obj(
											List.of(
													new PklNode.Field(
															"actorId",
															PklNode.Scalar.of(
																	actor.id()
															)
													),
													Fields.entry(
															"actorType",
															actor.type()
													)
											)
									)
							)
							.toList()
			).ifPresent(members::add);
		}
		return members;
	}

	/** The list whole, as {@link AccountExporter} writes the Actions one. */
	private static List<PklNode.Member> selfHostedRunnersMembers(
			ActualSelfHostedRunners actual,
			Drifty.SelfHostedRunners base
	) {
		var list = actual.selectedRepositories();
		return Fields.members(
				Fields.field(
						"enabledRepositories",
						ConfigSpelling.of(actual.enabledRepositories()),
						Objects.requireNonNullElse(
								base.enabledRepositories,
								UntouchedActionsPolicy.SELF_HOSTED_RUNNERS
						).toString()
				),
				list == null ? Optional.empty()
						: Fields.required("selectedRepositories", list)
		);
	}

	private static List<PklNode.Member> immutableReleasesMembers(
			ActualOrgImmutableReleases actual,
			Drifty.OrgImmutableReleases base
	) {
		var list = actual.selectedRepositories();
		return Fields.members(
				Fields.field(
						"enforcedRepositories",
						ConfigSpelling.of(actual.enforcedRepositories()),
						Objects.requireNonNullElse(
								base.enforcedRepositories,
								UntouchedActionsPolicy.IMMUTABLE_RELEASES
						).toString()
				),
				list == null ? Optional.empty()
						: Fields.required("selectedRepositories", list)
		);
	}

	/** Only what somebody has set; the schema refuses empty keys. */
	private static List<PklNode.Member> oidcSubjectClaimMembers(
			ActualOrgOidcSubjectClaim actual,
			Drifty.OrgOidcSubjectClaim base
	) {
		var members = new ArrayList<PklNode.Member>();
		var keys = actual.includeClaimKeys();
		if (keys == null || keys.isEmpty()) {
			if (base.includeClaimKeys != null) {
				members.add(Fields.entry("includeClaimKeys", null));
			}
		} else if (!keys.equals(base.includeClaimKeys)) {
			members.add(RepositoryExporter.claimKeys(keys));
		}
		Fields.whenOn(
				"useImmutableSubject",
				actual.useImmutableSubject(),
				base.useImmutableSubject
		).ifPresent(members::add);
		return members;
	}

	private static List<PklNode.Member> aiScanMembers(
			ActualAiScan actual,
			Drifty.AiScan base
	) {
		return Fields.members(
				Fields.whenOn(
						"pullRequests",
						actual.pullRequests(),
						base.pullRequests
				),
				Fields.whenOn(
						"repositories",
						actual.repositories(),
						base.repositories
				)
		);
	}

	private static <T> @Nullable T value(@Nullable Reading<T> reading) {
		return reading == null ? null : reading.value();
	}

}
