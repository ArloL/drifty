package io.github.arlol.githubcheck.export;

import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.arlol.githubcheck.actual.ActualLabel;

/**
 * The labels nobody chose, which an export leaves out: GitHub's default sets,
 * Dependabot's, and those created without a colour. One that was changed, or
 * archived, is exported.
 * <p>
 * GitHub's <a href=
 * "https://docs.github.com/en/issues/using-labels-and-milestones-to-track-work/managing-labels#about-default-labels">
 * Managing labels</a> names them, but gives no colours and words the
 * descriptions differently. Those are what the API answered on 2026-12-25 for
 * three repositories created the day before or that day. {@code accessibility}
 * is recent; older repositories lack it, and an export has nothing to say about
 * that. An organization can choose other labels for its new repositories, and
 * then they are exported.
 * <p>
 * The older set is what the API answered that day, marked as default, for
 * repositories created between 2012 and 2017.
 */
final class UntouchedLabels {

	private static final Set<ActualLabel> LABELS = Set.of(
			label(
					"accessibility",
					"f143ab",
					"Barrier affecting people with disabilities"
			),
			label("bug", "d73a4a", "Something isn't working"),
			label(
					"documentation",
					"0075ca",
					"Improvements or additions to documentation"
			),
			label(
					"duplicate",
					"cfd3d7",
					"This issue or pull request already exists"
			),
			label("enhancement", "a2eeef", "New feature or request"),
			label("good first issue", "7057ff", "Good for newcomers"),
			label("help wanted", "008672", "Extra attention is needed"),
			label("invalid", "e4e669", "This doesn't seem right"),
			label("question", "d876e3", "Further information is requested"),
			label("wontfix", "ffffff", "This will not be worked on"),
			// 2012 to 2017
			label("bug", "fc2929", ""),
			label("bug", "ee0701", ""),
			label("duplicate", "cccccc", ""),
			label("enhancement", "84b6eb", ""),
			label("good first issue", "7057ff", ""),
			label("help wanted", "159818", ""),
			label("help wanted", "128a0c", ""),
			label("help wanted", "33aa3f", ""),
			label("invalid", "e6e6e6", ""),
			label("question", "cc317c", ""),
			label("wontfix", "ffffff", ""),
			// Dependabot, see below
			label("dependencies", "0366d6", ""),
			label(
					"dependencies",
					"0366d6",
					"Pull requests that update a dependency file"
			)
	);

	/**
	 * The colours of Dependabot's labels per ecosystem, from
	 * {@code register_label_details} in <a href=
	 * "https://github.com/dependabot/dependabot-core">dependabot-core</a> on
	 * 2026-12-25. {@code dependencies} and the descriptions are from its
	 * {@code labeler.rb}. The colour tells a label somebody recoloured; one
	 * missing here is exported.
	 */
	private static final Map<String, String> DEPENDABOT = Map.ofEntries(
			Map.entry(".NET", "7121c6"),
			Map.entry("apm", "0e8a16"),
			Map.entry("bazel", "000000"),
			Map.entry("conda", "44a047"),
			Map.entry("dart", "000000"),
			Map.entry("deno", "70ffaf"),
			Map.entry("devcontainers_package_manager", "2753e3"),
			Map.entry("docker", "21ceff"),
			Map.entry("docker_compose", "e5f2fc"),
			Map.entry("dotnet_sdk_package_manager", "512bd4"),
			Map.entry("elixir", "9380dd"),
			Map.entry("elm", "76d3f2"),
			Map.entry("github_actions", "000000"),
			Map.entry("go", "16e2e2"),
			Map.entry("helm", "e5f2fc"),
			Map.entry("java", "ffa221"),
			Map.entry("javascript", "168700"),
			Map.entry("julia", "a270ba"),
			Map.entry("nix", "3e6399"),
			Map.entry("opentofu", "f9db4e"),
			Map.entry("php", "45229e"),
			Map.entry("pre_commit", "000000"),
			Map.entry("python", "2b67c6"),
			Map.entry("python:uv", "2b67c6"),
			Map.entry("ruby", "ce2d2d"),
			Map.entry("rust", "000000"),
			Map.entry("rust_toolchain_package_manager", "d34516"),
			Map.entry("sbt", "000000"),
			Map.entry("submodules", "000000"),
			Map.entry("swift_package_manager", "f05138"),
			Map.entry("terraform", "5c4ee5"),
			Map.entry("vcpkg_package_manager", "fbca04")
	);

	private static final String DEPENDABOT_DESCRIPTION = "Pull requests that update ";

	/**
	 * What the API gives a label created without a colour, as when a tool adds
	 * one to a pull request by a name the repository lacks. Seen on 2026-12-25
	 * on labels named after Renovate's managers.
	 */
	private static final String AUTOMATIC_COLOR = "ededed";

	private UntouchedLabels() {
	}

	/** The labels somebody chose or changed. */
	static List<ActualLabel> removedFrom(List<ActualLabel> labels) {
		return labels.stream().filter(label -> !isUntouched(label)).toList();
	}

	private static boolean isUntouched(ActualLabel label) {
		if (label.archived()) {
			return false;
		}
		return LABELS.contains(label)
				|| label.color().equals(AUTOMATIC_COLOR)
						&& label.description().isEmpty()
				|| label.color().equals(DEPENDABOT.get(label.name()))
						&& label.description()
								.startsWith(DEPENDABOT_DESCRIPTION);
	}

	private static ActualLabel label(
			String name,
			String color,
			String description
	) {
		return new ActualLabel(name, color, description, false);
	}

}
