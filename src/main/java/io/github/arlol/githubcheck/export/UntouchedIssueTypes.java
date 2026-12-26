package io.github.arlol.githubcheck.export;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.actual.ActualIssueType;
import io.github.arlol.githubcheck.client.IssueTypeColor;

/** The issue types a new organization had on 2026-12-26. */
final class UntouchedIssueTypes {

	private record Type(
			String name,
			String description,
			IssueTypeColor color
	) {
	}

	private static final Set<Type> TYPES = Set.of(
			new Type("Task", "A specific piece of work", IssueTypeColor.YELLOW),
			new Type(
					"Bug",
					"An unexpected problem or behavior",
					IssueTypeColor.RED
			),
			new Type(
					"Feature",
					"A request, idea, or new functionality",
					IssueTypeColor.BLUE
			)
	);

	private UntouchedIssueTypes() {
	}

	static boolean are(List<ActualIssueType> types) {
		return types.size() == TYPES.size()
				&& types.stream().allMatch(ActualIssueType::enabled)
				&& types.stream()
						.map(
								type -> new Type(
										type.name(),
										type.description(),
										type.color() == null
												? IssueTypeColor.GRAY
												: type.color()
								)
						)
						.collect(Collectors.toSet())
						.equals(TYPES);
	}

}
