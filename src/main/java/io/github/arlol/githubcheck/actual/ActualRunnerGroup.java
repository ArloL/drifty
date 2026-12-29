package io.github.arlol.githubcheck.actual;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Set;

/**
 * A self-hosted runner group on an organization. The selected repositories are
 * read only under {@code selected} visibility and are names, resolved from the
 * listing the checker already has; the default group is the one GitHub created
 * and never deletes.
 *
 * @param privateNetwork    whether its larger runners use a private network,
 *                          which no config can declare
 * @param selfHostedRunners the names of those in it, or why GitHub does not
 *                          say; null where nobody asked, since that takes a
 *                          request only a deletion needs
 */
public record ActualRunnerGroup(
		long id,
		String name,
		String visibility,
		boolean isDefault,
		boolean allowsPublicRepositories,
		boolean restrictedToWorkflows,
		Set<String> selectedWorkflows,
		List<String> selectedRepositories,
		boolean privateNetwork,
		@Nullable Reading<List<String>> selfHostedRunners
) {

	/** Without a private network, and its runners not asked for. */
	public ActualRunnerGroup(
			long id,
			String name,
			String visibility,
			boolean isDefault,
			boolean allowsPublicRepositories,
			boolean restrictedToWorkflows,
			Set<String> selectedWorkflows,
			List<String> selectedRepositories
	) {
		this(
				id,
				name,
				visibility,
				isDefault,
				allowsPublicRepositories,
				restrictedToWorkflows,
				selectedWorkflows,
				selectedRepositories,
				false,
				null
		);
	}

	public ActualRunnerGroup {
		selectedWorkflows = Set.copyOf(selectedWorkflows);
		selectedRepositories = List.copyOf(selectedRepositories);
	}

}
