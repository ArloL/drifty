package io.github.arlol.githubcheck.export;

import java.util.Collections;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.OrganizationState;
import io.github.arlol.githubcheck.actual.ActualAiScan;
import io.github.arlol.githubcheck.RepositoryState;
import io.github.arlol.githubcheck.actual.ActualArtifactAndLogRetention;
import io.github.arlol.githubcheck.actual.ActualOrgActionsPermissions;
import io.github.arlol.githubcheck.actual.ActualPrivateForkPullRequestWorkflows;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.ForkPullRequestApproval;
import io.github.arlol.githubcheck.drift.SecurityConfiguration;
import io.github.arlol.githubcheck.drift.SecuritySwitch;

/**
 * What an organization hands its repositories. GitHub answers a repository
 * without a value of its own with the organization's and does not say which of
 * the two it is, so an export leaves out what is equal. Null is one nobody
 * could read, and then the repository's is written.
 *
 * @param signoffRequired whether GitHub says that the organization requires the
 *                        commit sign-off of all its repositories
 * @param configurations  the code security configuration each repository is
 *                        attached to, by its name in any case; none unless the
 *                        file has them all
 */
public record OrganizationValues(
		boolean signoffRequired,
		@Nullable ActualOrgActionsPermissions permissions,
		ForkPullRequestApproval.@Nullable Policy forkPullRequestApproval,
		@Nullable ActualArtifactAndLogRetention artifactAndLogRetention,
		@Nullable ActualPrivateForkPullRequestWorkflows privateForkPullRequestWorkflows,
		@Nullable ActualAiScan aiScan,
		Map<String, SecurityConfiguration> configurations
) {

	public OrganizationValues {
		configurations = Collections.unmodifiableMap(Names.map(configurations));
	}

	/** One without code security configurations. */
	public OrganizationValues(
			boolean signoffRequired,
			@Nullable ActualOrgActionsPermissions permissions,
			ForkPullRequestApproval.@Nullable Policy forkPullRequestApproval,
			@Nullable ActualArtifactAndLogRetention artifactAndLogRetention,
			@Nullable ActualPrivateForkPullRequestWorkflows privateForkPullRequestWorkflows,
			@Nullable ActualAiScan aiScan
	) {
		this(
				signoffRequired,
				permissions,
				forkPullRequestApproval,
				artifactAndLogRetention,
				privateForkPullRequestWorkflows,
				aiScan,
				Map.of()
		);
	}

	/** A personal account's repositories inherit nothing. */
	public static final OrganizationValues NONE = new OrganizationValues(
			false,
			null,
			null,
			null,
			null,
			null
	);

	/**
	 * @param configurationsRead whether the file has all code security
	 *                           configurations and their repositories
	 */
	public static OrganizationValues of(
			OrganizationState state,
			boolean configurationsRead
	) {
		var optIns = state.optIns();
		var settings = state.settings();
		return new OrganizationValues(
				settings != null && settings.webCommitSignoffRequired(),
				state.actionsPermissions(),
				value(optIns.forkPullRequestApproval()),
				value(optIns.artifactAndLogRetention()),
				value(optIns.privateForkPullRequestWorkflows()),
				value(optIns.aiScan()),
				configurationsRead ? SecurityConfiguration.onGitHub(
						state.codeSecurityConfigurations(),
						state.githubCodeSecurityConfigurations()
				) : Map.of()
		);
	}

	/**
	 * What a file that leaves the switch out says: what the repository's code
	 * security configuration makes of it, or else the schema's default.
	 */
	@Nullable
	Boolean unset(
			SecuritySwitch it,
			RepositoryState repository,
			@Nullable Boolean defaultValue
	) {
		var configuration = configurations.get(repository.name());
		Boolean configured = configuration == null ? null
				: configuration.value(it, repository);
		return configured == null ? defaultValue : configured;
	}

	/**
	 * What the repository has of its own: null where its code security
	 * configuration has switched it like that.
	 */
	@Nullable
	Boolean own(SecuritySwitch it, RepositoryState repository) {
		Boolean actual = it.actual(repository);
		var configuration = configurations.get(repository.name());
		return configuration != null && actual != null
				&& actual.equals(configuration.value(it, repository)) ? null
						: actual;
	}

	private static <T> @Nullable T value(@Nullable Reading<T> reading) {
		return reading == null ? null : reading.value();
	}

}
