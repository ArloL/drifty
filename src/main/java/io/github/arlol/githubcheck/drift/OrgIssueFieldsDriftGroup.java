package io.github.arlol.githubcheck.drift;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.ConfigSpelling;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualIssueField;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.IssueFieldCreateRequest;
import io.github.arlol.githubcheck.client.IssueFieldUpdateRequest;
import io.github.arlol.githubcheck.client.IssueTypeColor;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * The fields an organization has for its issues, and of each only what the
 * config sets. Issues carry values for them that no config could restore, so
 * neither a field nor an option is ever deleted, and an update that touches the
 * options carries all GitHub has, with their ids.
 */
public class OrgIssueFieldsDriftGroup extends DriftGroup<Drifty.OrgGroupName> {

	private static final String FIELD_LEFT_ALONE = "drifty does not delete an issue field: its values on the issues would go with it";
	private static final String OPTION_LEFT_ALONE = "drifty does not delete an option of an issue field, and sends it along in every update: issues may have it";
	private static final String TYPE_LEFT_ALONE = "GitHub cannot change the type of an issue field, and drifty does not recreate one: its values on the issues would be lost";
	private static final String NO_OPTIONS = "missing, and GitHub creates such a field only with options: declare them";

	private final @Nullable Map<String, Drifty.IssueField> desired;
	private final @Nullable Reading<List<ActualIssueField>> actual;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param desired by name, null when undeclared
	 * @param actual  null when {@code desired} is: nobody asked GitHub
	 */
	public OrgIssueFieldsDriftGroup(
			@Nullable Map<String, Drifty.IssueField> desired,
			@Nullable Reading<List<ActualIssueField>> actual,
			GitHubClient client,
			String org
	) {
		// Sorted, because Pkl's mapper hands out a HashMap.
		this.desired = desired == null ? null : new TreeMap<>(desired);
		this.actual = actual;
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_ISSUE_FIELDS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var wanted = desired;
		if (wanted == null || actual == null) {
			return List.of();
		}
		return actual.fold(
				fields -> compare(wanted, fields),
				reason -> List.of(
						DriftFix.reported(
								new DriftItem.Unavailable(
										"",
										wanted.keySet(),
										reason
								),
								reason
						)
				)
		);
	}

	/**
	 * GitHub refuses a name that differs from another only in case, so names
	 * match in any case. One corrected under its id keeps the values.
	 */
	private List<DriftFix> compare(
			Map<String, Drifty.IssueField> wanted,
			List<ActualIssueField> fields
	) {
		var matches = Names
				.matchFolded(wanted.keySet(), fields, ActualIssueField::name);
		var fixes = new ArrayList<DriftFix>();
		wanted.forEach((name, field) -> {
			ActualIssueField current = matches.get(name);
			fixes.addAll(
					current == null ? List.of(missing(name, field))
							: existing(name, field, current)
			);
		});
		Set<Long> declared = matches.values()
				.stream()
				.map(ActualIssueField::id)
				.collect(Collectors.toSet());
		fields.stream()
				.filter(field -> !declared.contains(field.id()))
				.map(
						field -> DriftFix.reported(
								new DriftItem.SectionExtra(field.name()),
								FIELD_LEFT_ALONE
						)
				)
				.forEach(fixes::add);
		return fixes;
	}

	private DriftFix missing(String name, Drifty.IssueField wanted) {
		boolean select = switch (wanted.dataType) {
		case SINGLE_SELECT, MULTI_SELECT -> true;
		case TEXT, NUMBER, DATE -> false;
		};
		if (select && wanted.options == null) {
			return DriftFix.failed(
					new DriftItem.OutOfReach(name, NO_OPTIONS),
					NO_OPTIONS
			);
		}
		var missing = new DriftItem.SectionMissing(name);
		return new DriftFix(missing, () -> create(name, wanted, missing));
	}

	private List<DriftFix> existing(
			String name,
			Drifty.IssueField wanted,
			ActualIssueField current
	) {
		var type = compare(
				name + ".data_type",
				wanted.dataType.toString(),
				ConfigSpelling.of(current.dataType())
		);
		if (!type.isEmpty()) {
			return List.of(DriftFix.reported(type, TYPE_LEFT_ALONE));
		}
		var fixes = new ArrayList<DriftFix>();
		var items = drift(name, wanted, current);
		if (!items.isEmpty()) {
			fixes.add(
					new DriftFix(
							items,
							() -> update(name, wanted, current.id(), items)
					)
			);
		}
		var options = wanted.options;
		if (options != null) {
			var declared = match(options, current).values();
			current.options()
					.stream()
					.filter(option -> !declared.contains(option))
					.map(
							option -> DriftFix.reported(
									new DriftItem.SectionExtra(
											optionPath(name, option.name())
									),
									OPTION_LEFT_ALONE
							)
					)
					.forEach(fixes::add);
		}
		return fixes;
	}

	/** What an update can settle. */
	private static List<DriftItem> drift(
			String name,
			Drifty.IssueField wanted,
			ActualIssueField current
	) {
		var visibility = wanted.visibility;
		var options = wanted.options;
		return combine(
				compare(name + ".name", name, current.name()),
				compareDeclared(
						name + ".description",
						wanted.description,
						current.description()
				),
				compareDeclared(
						name + ".visibility",
						visibility == null ? null : visibility.toString(),
						ConfigSpelling.of(current.visibility())
				),
				options == null ? List.of()
						: optionDrift(name, options, current)
		);
	}

	private static List<DriftItem> optionDrift(
			String field,
			List<Drifty.IssueFieldOption> wanted,
			ActualIssueField current
	) {
		var matches = match(wanted, current);
		var items = new ArrayList<DriftItem>();
		for (Drifty.IssueFieldOption option : wanted) {
			String path = optionPath(field, option.name);
			ActualIssueField.Option got = matches.get(option.name);
			if (got == null) {
				items.add(new DriftItem.SectionMissing(path));
				continue;
			}
			var color = option.color;
			items.addAll(compare(path + ".name", option.name, got.name()));
			items.addAll(
					compareDeclared(
							path + ".color",
							color == null ? null : color.toString(),
							ConfigSpelling.of(got.color())
					)
			);
			items.addAll(
					compareDeclared(
							path + ".description",
							option.description,
							got.description()
					)
			);
		}
		items.addAll(
				inOrder(
						field + ".options",
						names(existing(wanted, matches)),
						names(
								current.options()
										.stream()
										.filter(matches.values()::contains)
										.toList()
						)
				)
		);
		return items;
	}

	/** The inherited comparison of two lists ignores their order. */
	private static List<DriftItem> inOrder(
			String path,
			List<String> wanted,
			List<String> got
	) {
		return wanted.equals(got) ? List.of()
				: List.of(new DriftItem.FieldMismatch(path, wanted, got));
	}

	private static List<DriftItem> compareDeclared(
			String path,
			@Nullable String wanted,
			@Nullable String got
	) {
		return wanted == null ? List.of() : compare(path, wanted, got);
	}

	private static String optionPath(String field, String option) {
		return field + ".options." + option;
	}

	private static List<String> names(List<ActualIssueField.Option> options) {
		return options.stream().map(ActualIssueField.Option::name).toList();
	}

	private static Map<String, ActualIssueField.Option> match(
			List<Drifty.IssueFieldOption> wanted,
			ActualIssueField current
	) {
		return Names.matchFolded(
				wanted.stream().map(option -> option.name).toList(),
				current.options(),
				ActualIssueField.Option::name
		);
	}

	/** Those of {@code matches}, in the config's order. */
	private static List<ActualIssueField.Option> existing(
			List<Drifty.IssueFieldOption> wanted,
			Map<String, ActualIssueField.Option> matches
	) {
		return wanted.stream()
				.map(option -> matches.get(option.name))
				.filter(Objects::nonNull)
				.toList();
	}

	private FixResult create(
			String name,
			Drifty.IssueField wanted,
			DriftItem missing
	) {
		var visibility = wanted.visibility;
		var options = wanted.options;
		var created = ActualTypes.issueField(
				client.createIssueField(
						org,
						new IssueFieldCreateRequest(
								name,
								PklTypes.issueFieldDataType(wanted.dataType),
								emptyToNull(wanted.description),
								visibility == null ? null
										: PklTypes.issueFieldVisibility(
												visibility
										),
								options == null ? null : newOptions(options)
						)
				)
		);
		var left = drift(name, wanted, created);
		return left.isEmpty() ? FixResult.success()
				: FixResult.failed(
						missing,
						"created, but GitHub did not apply all of it: "
								+ left.stream()
										.map(DriftItem::message)
										.collect(Collectors.joining(", "))
				);
	}

	private static List<IssueFieldCreateRequest.Option> newOptions(
			List<Drifty.IssueFieldOption> options
	) {
		return IntStream.range(0, options.size()).mapToObj(i -> {
			Drifty.IssueFieldOption option = options.get(i);
			return new IssueFieldCreateRequest.Option(
					option.name,
					emptyToNull(option.description),
					newColor(option),
					i + 1L
			);
		}).toList();
	}

	private static IssueTypeColor newColor(Drifty.IssueFieldOption option) {
		var color = option.color;
		return color == null ? IssueTypeColor.GRAY
				: PklTypes.issueTypeColor(color);
	}

	/**
	 * Reads the field again right before it writes: the options replace the
	 * whole list, so one added since the check would be deleted. The answer has
	 * to hold every option there was.
	 */
	private FixResult update(
			String name,
			Drifty.IssueField wanted,
			long id,
			List<DriftItem> items
	) {
		var before = client.getIssueFields(org)
				.stream()
				.filter(field -> field.id() == id)
				.findFirst()
				.map(ActualTypes::issueField)
				.orElse(null);
		if (before == null) {
			return unfixed(items, "the field has been deleted since the check");
		}
		var options = wanted.options;
		List<Choice> choices = options == null
				|| optionDrift(name, options, before).isEmpty() ? List.of()
						: choices(options, before);
		var colorless = choices.stream()
				.filter(choice -> choice.color() == null)
				.map(Choice::name)
				.toList();
		if (!colorless.isEmpty()) {
			return unfixed(
					items,
					"GitHub does not say which color the options " + colorless
							+ " have, and an update has to carry it: declare one"
			);
		}

		var after = ActualTypes.issueField(
				client.updateIssueField(
						org,
						id,
						request(name, wanted, before, choices)
				)
		);

		var kept = after.options()
				.stream()
				.map(ActualIssueField.Option::id)
				.collect(Collectors.toSet());
		var lost = before.options()
				.stream()
				.filter(option -> !kept.contains(option.id()))
				.toList();
		if (!lost.isEmpty()) {
			return FixResult.failed(
					items,
					"GitHub no longer has the options " + names(lost)
							+ " under their old ids: issues may have lost them"
			);
		}
		String visibility = ConfigSpelling.of(after.visibility());
		if (wanted.visibility == null && visibility != null
				&& !visibility.equals(ConfigSpelling.of(before.visibility()))) {
			return FixResult.failed(
					items,
					"GitHub changed the visibility, which nobody asked for, to "
							+ visibility
			);
		}
		return confirmed(items, drift(name, wanted, after));
	}

	/**
	 * What is still different, and what is so only since the write, such as an
	 * order of options GitHub did not keep.
	 */
	private static FixResult confirmed(
			List<DriftItem> items,
			Collection<DriftItem> left
	) {
		return FixResult.failed(
				left.stream()
						.map(
								it -> items.stream()
										.filter(
												item -> item.path()
														.equals(it.path())
										)
										.findFirst()
										.orElse(it)
						)
						.toList(),
				"GitHub accepted the change but did not apply it"
		);
	}

	private static FixResult unfixed(List<DriftItem> items, String reason) {
		return new FixResult(FixResult.Unfixed.together(items, reason));
	}

	/** Undeclared, the description goes back as GitHub has it. */
	private static IssueFieldUpdateRequest request(
			String name,
			Drifty.IssueField wanted,
			ActualIssueField before,
			List<Choice> choices
	) {
		var visibility = wanted.visibility;
		return new IssueFieldUpdateRequest(
				name,
				emptyToNull(
						Objects.requireNonNullElse(
								wanted.description,
								before.description()
						)
				),
				visibility == null || visibility.toString()
						.equals(ConfigSpelling.of(before.visibility())) ? null
								: PklTypes.issueFieldVisibility(visibility),
				choices.isEmpty() ? null
						: IntStream.range(0, choices.size())
								.mapToObj(i -> choices.get(i).at(i + 1L))
								.toList()
		);
	}

	/**
	 * An option to send, with the id of the one GitHub has.
	 *
	 * @param description "" only to remove one: GitHub answers 200 to a null
	 *                    and keeps the text (tried on 2026-12-27)
	 */
	private record Choice(
			@Nullable Long id,
			String name,
			@Nullable String description,
			@Nullable IssueTypeColor color
	) {

		private IssueFieldUpdateRequest.Option at(long priority) {
			return new IssueFieldUpdateRequest.Option(
					id,
					name,
					description,
					Objects.requireNonNull(color, "checked before the write"),
					priority
			);
		}

	}

	/**
	 * Every option GitHub has, and the new ones. An undeclared one keeps its
	 * place, the declared ones share theirs out in the config's order, and a
	 * new one follows the one before it in the config.
	 */
	private static List<Choice> choices(
			List<Drifty.IssueFieldOption> wanted,
			ActualIssueField before
	) {
		var matches = match(wanted, before);
		var declared = wanted.stream()
				.filter(option -> matches.containsKey(option.name))
				.iterator();
		var choices = new ArrayList<Choice>();
		for (ActualIssueField.Option option : before.options()) {
			if (matches.containsValue(option)) {
				Drifty.IssueFieldOption next = declared.next();
				choices.add(
						choice(
								next,
								Objects.requireNonNull(
										matches.get(next.name),
										"only matched ones are iterated"
								)
						)
				);
			} else {
				choices.add(
						new Choice(
								option.id(),
								option.name(),
								emptyToNull(option.description()),
								option.color()
						)
				);
			}
		}
		int place = 0;
		for (Drifty.IssueFieldOption option : wanted) {
			if (matches.containsKey(option.name)) {
				place = indexOf(choices, option.name) + 1;
			} else {
				choices.add(
						place++,
						new Choice(
								null,
								option.name,
								emptyToNull(option.description),
								newColor(option)
						)
				);
			}
		}
		return choices;
	}

	private static Choice choice(
			Drifty.IssueFieldOption wanted,
			ActualIssueField.Option got
	) {
		var description = wanted.description;
		return new Choice(
				got.id(),
				wanted.name,
				description == null || description.equals(got.description())
						? emptyToNull(got.description())
						: description,
				wanted.color == null ? got.color() : newColor(wanted)
		);
	}

	private static int indexOf(List<Choice> choices, String name) {
		return choices.stream().map(Choice::name).toList().indexOf(name);
	}

	private static @Nullable String emptyToNull(@Nullable String text) {
		return text == null || text.isEmpty() ? null : text;
	}

}
