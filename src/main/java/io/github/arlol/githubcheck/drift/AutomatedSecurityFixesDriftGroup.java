package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.List;

import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.RequestRefusedException;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Dependabot security updates, compared only when declared. GitHub allows them
 * only with Dependabot alerts on, which the config may leave undeclared: a
 * refusal then says so.
 */
public class AutomatedSecurityFixesDriftGroup
		extends DriftGroup<Drifty.GroupName> {

	private final @Nullable Boolean desired;
	private final @Nullable Boolean actual;
	private final @Nullable Boolean desiredAlerts;
	private final GitHubClient client;
	private final String owner;
	private final String repo;

	public AutomatedSecurityFixesDriftGroup(
			@Nullable Boolean desired,
			@Nullable Boolean actual,
			@Nullable Boolean desiredAlerts,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.actual = actual;
		this.desiredAlerts = desiredAlerts;
		this.client = client;
		this.owner = ref.owner();
		this.repo = ref.name();
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.AUTOMATED_SECURITY_FIXES;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desired == null) {
			return List.of();
		}
		boolean wanted = desired;
		var items = compare("enabled", wanted, actual);
		return List.of(new DriftFix(items, () -> {
			if (wanted) {
				enable();
			} else {
				client.disableAutomatedSecurityFixes(owner, repo);
			}
			return FixResult.success();
		}));
	}

	private void enable() {
		try {
			client.enableAutomatedSecurityFixes(owner, repo);
		} catch (RequestRefusedException e) {
			if (Boolean.TRUE.equals(desiredAlerts)) {
				throw e;
			}
			throw new GitHubApiException(
					e.getMessage()
							+ " (security updates need Dependabot alerts: declare vulnerabilityAlerts = true)",
					e
			);
		}
	}

}
