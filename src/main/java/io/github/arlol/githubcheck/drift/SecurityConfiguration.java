package io.github.arlol.githubcheck.drift;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.RepositoryState;
import io.github.arlol.githubcheck.actual.ActualCodeSecurityConfiguration;
import io.github.arlol.githubcheck.actual.ActualGitHubCodeSecurityConfiguration;
import io.github.arlol.githubcheck.client.RepositoryVisibility;

/**
 * The code security configuration a repository is attached to, which decides
 * about the {@link SecuritySwitch switches} it sets.
 *
 * @param enforced whether GitHub refuses a repository's change of a switch the
 *                 configuration sets. Of any other one the change ends the
 *                 attachment
 * @param declared whether the config attaches the repository to it, and so
 *                 would again after such a change
 * @param changing whether {@code --fix} attaches the repository or changes the
 *                 settings in this run, or would in a check. What GitHub
 *                 answers for the repository may then be out of date
 * @param read     whether drifty could read what GitHub has. If not, this is
 *                 what the config says, and no {@code --fix} makes it so
 */
public record SecurityConfiguration(
		String name,
		Map<String, String> settings,
		boolean enforced,
		boolean declared,
		boolean changing,
		boolean read
) {

	public SecurityConfiguration {
		settings = Map.copyOf(settings);
	}

	/** One that could be read. */
	public SecurityConfiguration(
			String name,
			Map<String, String> settings,
			boolean enforced,
			boolean declared,
			boolean changing
	) {
		this(name, settings, enforced, declared, changing, true);
	}

	/** The same where nobody knows what GitHub has. */
	public SecurityConfiguration unread() {
		return new SecurityConfiguration(
				name,
				settings,
				enforced,
				declared,
				changing,
				false
		);
	}

	/** What it makes of a switch, null if it leaves the repository's alone. */
	public @Nullable Boolean value(
			SecuritySwitch it,
			boolean publicRepository
	) {
		return it.in(settings, publicRepository);
	}

	/** The same for a repository on GitHub. */
	public @Nullable Boolean value(
			SecuritySwitch it,
			RepositoryState repository
	) {
		return value(it, isPublic(repository));
	}

	static boolean isPublic(RepositoryState repository) {
		return repository.repository()
				.visibility() == RepositoryVisibility.PUBLIC;
	}

	/** By repository, in any case, as GitHub has them. */
	public static Map<String, SecurityConfiguration> onGitHub(
			Collection<ActualCodeSecurityConfiguration> own,
			Collection<ActualGitHubCodeSecurityConfiguration> github
	) {
		var byRepository = new LinkedHashMap<String, SecurityConfiguration>();
		for (ActualGitHubCodeSecurityConfiguration it : github) {
			var repositories = it.repositories();
			if (repositories != null) {
				var configuration = new SecurityConfiguration(
						it.name(),
						it.settings(),
						enforced(it.enforcement()),
						false,
						false
				);
				repositories
						.forEach(name -> byRepository.put(name, configuration));
			}
		}
		for (ActualCodeSecurityConfiguration it : own) {
			var configuration = new SecurityConfiguration(
					it.name(),
					it.settings(),
					enforced(it.enforcement()),
					false,
					false
			);
			it.repositories()
					.forEach(name -> byRepository.put(name, configuration));
		}
		return Names.map(byRepository);
	}

	static boolean enforced(String enforcement) {
		return "enforced".equals(enforcement);
	}

}
