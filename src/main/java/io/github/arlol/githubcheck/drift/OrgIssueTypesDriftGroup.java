package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.ConfigSpelling;
import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualIssueType;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.IssueTypeColor;
import io.github.arlol.githubcheck.client.IssueTypeRequest;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * The types an organization has for its issues, and of each only the fields the
 * config sets. One the config does not name is reported and left in place:
 * deleting it would take it off its issues, which the config could not undo.
 */
public class OrgIssueTypesDriftGroup extends DriftGroup<Drifty.OrgGroupName> {

	private static final String LEFT_ALONE = "drifty does not delete an issue type: its issues would lose it";

	private final @Nullable Map<String, Drifty.IssueType> desired;
	private final @Nullable Reading<List<ActualIssueType>> actual;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param desired by name, null when undeclared
	 * @param actual  null when {@code desired} is: nobody asked GitHub
	 */
	public OrgIssueTypesDriftGroup(
			@Nullable Map<String, Drifty.IssueType> desired,
			@Nullable Reading<List<ActualIssueType>> actual,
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
		return Drifty.OrgGroupName.ORG_ISSUE_TYPES;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var wanted = desired;
		if (wanted == null || actual == null) {
			return List.of();
		}
		return actual.fold(
				types -> compare(wanted, types),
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

	private List<DriftFix> compare(
			Map<String, Drifty.IssueType> wanted,
			List<ActualIssueType> types
	) {
		var byName = new LinkedHashMap<String, ActualIssueType>();
		types.forEach(type -> byName.put(type.name(), type));
		// GitHub refuses a second name that differs in case only.
		Map<String, ActualIssueType> inAnyCase = Names.map(byName);

		var fixes = new ArrayList<DriftFix>();
		wanted.forEach((name, type) -> {
			ActualIssueType current = inAnyCase.get(name);
			if (current == null) {
				var missing = new DriftItem.SectionMissing(name);
				fixes.add(
						new DriftFix(missing, () -> create(name, type, missing))
				);
			} else {
				fixes.addAll(update(name, type, current));
			}
		});
		Names.without(inAnyCase.keySet(), wanted.keySet())
				.forEach(
						name -> fixes.add(
								DriftFix.reported(
										new DriftItem.SectionExtra(name),
										LEFT_ALONE
								)
						)
				);
		return fixes;
	}

	private FixResult create(
			String name,
			Drifty.IssueType wanted,
			DriftItem missing
	) {
		var type = new Type();
		rows(name, wanted).forEach(
				row -> Objects
						.requireNonNull(row.write(), "each row is written")
						.accept(type)
		);
		ActualIssueType created = ActualTypes
				.issueType(client.createIssueType(org, type.request()));
		return rows(name, wanted).stream().anyMatch(row -> row.drifted(created))
				? FixResult.unfixed(
						missing,
						"created, but GitHub did not apply all of it"
				)
				: FixResult.success();
	}

	/**
	 * The PUT replaces the whole type, so it starts from what GitHub has, and
	 * is not retried field by field: each request would undo the one before.
	 */
	private List<DriftFix> update(
			String name,
			Drifty.IssueType wanted,
			ActualIssueType current
	) {
		return new SettingTable<>(
				() -> new Type(current),
				type -> ActualTypes.issueType(
						client.updateIssueType(
								org,
								current.id(),
								type.request()
						)
				),
				current,
				rows(name, wanted)
		).detectAllOrNothing();
	}

	private static List<Setting<Type, ActualIssueType>> rows(
			String name,
			Drifty.IssueType wanted
	) {
		var rows = new ArrayList<Setting<Type, ActualIssueType>>();
		rows.add(
				Setting.of(
						name + ".name",
						name,
						ActualIssueType::name,
						type -> type.name = name
				)
		);
		Drifty.IssueTypeColor color = wanted.color;
		if (color != null) {
			rows.add(
					Setting.of(
							name + ".color",
							color.toString(),
							type -> ConfigSpelling.of(type.color()),
							type -> type.color = PklTypes.issueTypeColor(color)
					)
			);
		}
		String description = wanted.description;
		if (description != null) {
			rows.add(
					Setting.of(
							name + ".description",
							description,
							ActualIssueType::description,
							type -> type.description = description
					)
			);
		}
		Boolean enabled = wanted.enabled;
		if (enabled != null) {
			rows.add(
					Setting.of(
							name + ".enabled",
							enabled,
							ActualIssueType::enabled,
							type -> type.enabled = enabled
					)
			);
		}
		return rows;
	}

	/** One issue type to write, new or starting from the one GitHub has. */
	private static final class Type {

		private String name = "";
		private String description = "";
		private @Nullable IssueTypeColor color;
		private boolean enabled = true;

		private Type() {
		}

		private Type(ActualIssueType from) {
			name = from.name();
			description = from.description();
			color = from.color();
			enabled = from.enabled();
		}

		private IssueTypeRequest request() {
			return new IssueTypeRequest(
					name,
					enabled,
					description.isEmpty() ? null : description,
					color
			);
		}

	}

}
