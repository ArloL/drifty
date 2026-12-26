package io.github.arlol.githubcheck.export;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

import io.github.arlol.githubcheck.ConfigSpelling;
import io.github.arlol.githubcheck.FetchFailures;
import io.github.arlol.githubcheck.actual.ActualAiScan;
import io.github.arlol.githubcheck.actual.ActualCopilotCodeReview;
import io.github.arlol.githubcheck.actual.ActualOrgCopilotReviewEffort;
import io.github.arlol.githubcheck.actual.ActualOrgCopilotReviewPolicy;
import io.github.arlol.githubcheck.actual.ActualOrgImmutableReleases;
import io.github.arlol.githubcheck.actual.ActualOrgOidcSubjectClaim;
import io.github.arlol.githubcheck.actual.ActualOrgOptIns;
import io.github.arlol.githubcheck.actual.ActualRepositorySelection;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * An organization's {@link ActualOrgOptIns}, each against what the schema
 * declares or, where that leaves it unset, {@link UntouchedActionsPolicy}. One
 * that GitHub refused becomes a note.
 */
final class OrgOptInExporter {

	private OrgOptInExporter() {
	}

	static List<PklNode.Member> members(
			ActualOrgOptIns actual,
			Drifty.Organization base,
			List<FetchFailures.Failure> failures
	) {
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
					selectionMembers(
							runners,
							Objects.requireNonNullElse(
									base.selfHostedRunners.enabledRepositories,
									UntouchedActionsPolicy.SELF_HOSTED_RUNNERS
							)
					)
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
		Fields.nested(
				"copilotCodeReview",
				copilotReviewMembers(
						value(actual.copilotReviewPolicy()),
						value(actual.copilotReviewEffort()),
						base.copilotCodeReview
				)
		).ifPresent(members::add);
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_COPILOT_CODE_REVIEW
		);
		var agent = value(actual.copilotCloudAgent());
		if (agent != null) {
			Fields.nested(
					"copilotCloudAgent",
					// Nobody knows GitHub's default, and an "all" in the file
					// would have a later --fix open every repository again.
					selectionMembers(
							agent,
							Objects.requireNonNullElse(
									base.copilotCloudAgent.enabledRepositories,
									Drifty.ActionsEnabledRepositories.ALL
							)
					)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_COPILOT_CLOUD_AGENT
		);
		var exclusion = value(actual.copilotContentExclusion());
		if (exclusion != null) {
			Fields.nested(
					"copilotContentExclusion",
					exclusionMembers(
							exclusion.rules(),
							base.copilotContentExclusion
					)
			).ifPresent(members::add);
		}
		AccountExporter.addFailureNote(
				members,
				failures,
				Drifty.OrgGroupName.ORG_COPILOT_CONTENT_EXCLUSION
		);
		return members;
	}

	/** The list whole, as {@link AccountExporter} writes the Actions one. */
	private static List<PklNode.Member> selectionMembers(
			ActualRepositorySelection actual,
			Drifty.ActionsEnabledRepositories base
	) {
		var list = actual.selectedRepositories();
		return Fields.members(
				Fields.field(
						"enabledRepositories",
						ConfigSpelling.of(actual.enabledRepositories()),
						base.toString()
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

	private static List<PklNode.Member> exclusionMembers(
			Map<String, List<String>> rules,
			Drifty.CopilotContentExclusion base
	) {
		if (rules.equals(Objects.requireNonNullElse(base.rules, Map.of()))) {
			return List.of();
		}
		return Fields.members(
				Fields.mapping(
						"rules",
						new TreeMap<>(rules).entrySet()
								.stream()
								.flatMap(
										rule -> Fields
												.required(
														rule.getKey(),
														rule.getValue()
												)
												.stream()
								)
								.toList()
				)
		);
	}

	/** What the organization itself has set, where that is its to set. */
	private static List<PklNode.Member> copilotReviewMembers(
			@Nullable ActualOrgCopilotReviewPolicy policy,
			@Nullable ActualOrgCopilotReviewEffort effort,
			Drifty.OrgCopilotCodeReview base
	) {
		return Fields.members(
				policy == null || !policy.editable()
						|| policy.configured() == null
								? Optional.empty()
								: Fields.field(
										"enabled",
										policy.configured(),
										base.enabled
								),
				effort == null || !effort.editable() ? Optional.empty()
						: Fields.field(
								"defaultReviewEffort",
								effort.configured(),
								Objects.requireNonNullElse(
										base.defaultReviewEffort,
										ActualCopilotCodeReview.INHERIT
								)
						)
		);
	}

	private static <T> @Nullable T value(@Nullable Reading<T> reading) {
		return reading == null ? null : reading.value();
	}

}
