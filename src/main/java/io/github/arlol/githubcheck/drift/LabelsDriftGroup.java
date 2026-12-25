package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualLabel;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.LabelCreateRequest;
import io.github.arlol.githubcheck.client.LabelUpdateRequest;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * The labels the config names, and of each only the fields it sets. The others
 * are neither deleted nor reported: deleting a label takes it off every issue
 * and pull request, which the config could not undo. They are no mistake
 * either, since Dependabot and other tools add their own and GitHub's default
 * set has changed over time.
 * <p>
 * GitHub finds a label whatever the case of its name, so a label in another
 * case is the same one. Its spelling is corrected by renaming it, which keeps
 * it on its issues. {@link String#equalsIgnoreCase} would go further than
 * GitHub and take the Turkish dotless ı for an i.
 */
public class LabelsDriftGroup extends DriftGroup<Drifty.GroupName> {

	private final @Nullable Map<String, Drifty.Label> desired;
	private final @Nullable List<ActualLabel> actual;
	private final GitHubClient client;
	private final RepoRef ref;

	/**
	 * @param desired by name, {@code null} when undeclared
	 * @param actual  {@code null} when not read, which is when none is declared
	 */
	public LabelsDriftGroup(
			@Nullable Map<String, Drifty.Label> desired,
			@Nullable List<ActualLabel> actual,
			GitHubClient client,
			RepoRef ref
	) {
		// Sorted, because Pkl's mapper hands out a HashMap.
		this.desired = desired == null ? null : new TreeMap<>(desired);
		this.actual = actual == null ? null : List.copyOf(actual);
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.LABELS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desired == null || actual == null) {
			return List.of();
		}
		var byName = new HashMap<String, ActualLabel>();
		actual.forEach(label -> byName.put(key(label.name()), label));
		var fixes = new ArrayList<DriftFix>();
		desired.forEach((name, wanted) -> {
			ActualLabel current = byName.get(key(name));
			if (current == null) {
				var missing = new DriftItem.SectionMissing(name);
				fixes.add(
						new DriftFix(
								missing,
								() -> create(name, wanted, missing)
						)
				);
			} else {
				fixes.addAll(table(name, wanted, current).detect());
			}
		});
		return fixes;
	}

	private static String key(String name) {
		return name.toLowerCase(Locale.ROOT);
	}

	/**
	 * What the config leaves unset is left to GitHub, and what the POST did not
	 * do, archiving above all, follows as an update.
	 */
	private FixResult create(
			String name,
			Drifty.Label wanted,
			DriftItem missing
	) {
		ActualLabel created = ActualTypes
				.label(
						client.createLabel(
								ref,
								new LabelCreateRequest(
										name,
										wanted.color == null ? null
												: ActualLabel
														.color(wanted.color),
										wanted.description
								)
						)
				);
		var left = new ArrayList<FixResult.Unfixed>();
		for (DriftFix rest : table(name, wanted, created).detect()) {
			if (!rest.items().isEmpty()) {
				left.addAll(rest.fix().execute().unfixedItems());
			}
		}
		return left.isEmpty() ? FixResult.success()
				: FixResult.unfixed(
						missing,
						"created, but " + left.stream()
								.map(
										unfixed -> unfixed.item().message()
												+ " (" + unfixed.reason() + ")"
								)
								.collect(Collectors.joining(", "))
				);
	}

	private SettingTable<Update, ActualLabel> table(
			String name,
			Drifty.Label wanted,
			ActualLabel current
	) {
		return new SettingTable<>(
				Update::new,
				update -> ActualTypes.label(
						client.updateLabel(
								ref,
								current.name(),
								update.request()
						)
				),
				current,
				rows(name, wanted)
		);
	}

	private static List<Setting<Update, ActualLabel>> rows(
			String name,
			Drifty.Label wanted
	) {
		var rows = new ArrayList<Setting<Update, ActualLabel>>();
		rows.add(
				Setting.of(
						name + ".name",
						name,
						ActualLabel::name,
						update -> update.newName = name
				)
		);
		if (wanted.color != null) {
			String color = ActualLabel.color(wanted.color);
			rows.add(
					Setting.of(
							name + ".color",
							color,
							ActualLabel::color,
							update -> update.color = color
					)
			);
		}
		String description = wanted.description;
		if (description != null) {
			rows.add(
					Setting.of(
							name + ".description",
							description,
							ActualLabel::description,
							update -> update.description = description
					)
			);
		}
		Boolean archived = wanted.archived;
		if (archived != null) {
			rows.add(
					Setting.of(
							name + ".archived",
							archived,
							ActualLabel::archived,
							update -> update.archived = archived
					)
			);
		}
		return rows;
	}

	private static final class Update {

		private @Nullable String newName;
		private @Nullable String color;
		private @Nullable String description;
		private @Nullable Boolean archived;

		private LabelUpdateRequest request() {
			return new LabelUpdateRequest(
					newName,
					color,
					description,
					archived
			);
		}

	}

}
