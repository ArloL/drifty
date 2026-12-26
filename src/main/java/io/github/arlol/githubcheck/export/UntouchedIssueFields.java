package io.github.arlol.githubcheck.export;

import static io.github.arlol.githubcheck.client.IssueTypeColor.GREEN;
import static io.github.arlol.githubcheck.client.IssueTypeColor.PINK;
import static io.github.arlol.githubcheck.client.IssueTypeColor.RED;
import static io.github.arlol.githubcheck.client.IssueTypeColor.YELLOW;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.actual.ActualIssueField;
import io.github.arlol.githubcheck.client.IssueFieldDataType;
import io.github.arlol.githubcheck.client.IssueFieldVisibility;
import io.github.arlol.githubcheck.client.IssueTypeColor;

/** The issue fields a new organization had on 2026-12-26. */
final class UntouchedIssueFields {

	private record Field(
			String name,
			String description,
			IssueFieldDataType dataType,
			boolean visibleToAll,
			List<Option> options
	) {
	}

	private record Option(
			String name,
			String description,
			IssueTypeColor color
	) {

		private Option(String name, IssueTypeColor color) {
			this(name, "", color);
		}

	}

	private static final Set<Field> FIELDS = Set.of(
			new Field(
					"Priority",
					"Current importance level assigned to this issue",
					IssueFieldDataType.SINGLE_SELECT,
					false,
					List.of(
							new Option("Urgent", PINK),
							new Option("High", RED),
							new Option("Medium", YELLOW),
							new Option("Low", GREEN)
					)
			),
			new Field(
					"Effort",
					"Relative level of effort for completing this issue",
					IssueFieldDataType.SINGLE_SELECT,
					false,
					List.of(
							new Option("High", RED),
							new Option("Medium", YELLOW),
							new Option("Low", GREEN)
					)
			),
			new Field(
					"Start date",
					"Date when work on issue will begin",
					IssueFieldDataType.DATE,
					false,
					List.of()
			),
			new Field(
					"Target date",
					"Expected completion date for this issue",
					IssueFieldDataType.DATE,
					false,
					List.of()
			)
	);

	private UntouchedIssueFields() {
	}

	static boolean are(List<ActualIssueField> fields) {
		return fields.size() == FIELDS.size() && fields.stream()
				.map(UntouchedIssueFields::field)
				.collect(Collectors.toSet())
				.equals(FIELDS);
	}

	private static Field field(ActualIssueField field) {
		return new Field(
				field.name(),
				field.description(),
				field.dataType(),
				field.visibility() == IssueFieldVisibility.ALL,
				field.options()
						.stream()
						.map(
								option -> new Option(
										option.name(),
										option.description(),
										option.color() == null
												? IssueTypeColor.GRAY
												: option.color()
								)
						)
						.toList()
		);
	}

}
