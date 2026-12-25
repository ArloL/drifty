package io.github.arlol.githubcheck.export;

import java.util.List;
import java.util.Set;

import io.github.arlol.githubcheck.actual.ActualLabel;

/**
 * The labels GitHub gives a new repository, which an export leaves out.
 * <p>
 * GitHub's <a href=
 * "https://docs.github.com/en/issues/using-labels-and-milestones-to-track-work/managing-labels#about-default-labels">
 * Managing labels</a> names them, but gives no colours and words the
 * descriptions differently. Those are what the API answered on 2026-12-25 for
 * three repositories created the day before or that day. {@code accessibility}
 * is recent; older repositories lack it, and an export has nothing to say about
 * that. An organization can choose other labels for its new repositories, and
 * then they are exported.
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
			label("wontfix", "ffffff", "This will not be worked on")
	);

	private UntouchedLabels() {
	}

	/** The labels that are not GitHub's own, unchanged. */
	static List<ActualLabel> removedFrom(List<ActualLabel> labels) {
		return labels.stream()
				.filter(label -> !LABELS.contains(label))
				.toList();
	}

	private static ActualLabel label(
			String name,
			String color,
			String description
	) {
		return new ActualLabel(name, color, description, false);
	}

}
