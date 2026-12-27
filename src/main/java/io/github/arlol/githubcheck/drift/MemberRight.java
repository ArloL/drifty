package io.github.arlol.githubcheck.drift;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.actual.ActualOrganization;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.OrganizationUpdateRequest;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;

/**
 * A right of every member of an organization that GitHub splits into kinds:
 * creating repositories, and Pages sites. Switching the whole right switches
 * the kinds with it, on as well as off (tried on 2026-12-26). So a kind that
 * goes off is a row of its own, and the right is not switched on if that gives
 * members a kind the config does not name.
 *
 * @param neededByKinds the right as the config calls it, if GitHub ignores a
 *                      kind while the right is off, or null
 */
record MemberRight(
		Switch whole,
		@Nullable String neededByKinds,
		Function<OrganizationUpdateRequest, @Nullable Boolean> sent,
		List<Switch> kinds
) {

	/**
	 * @param wanted    null where the config is silent
	 * @param sentAlong whether GitHub takes a {@code false} for it everywhere
	 */
	record Switch(
			String path,
			@Nullable Boolean wanted,
			Predicate<ActualOrganization> read,
			BiConsumer<OrganizationUpdateRequest.Builder, Boolean> write,
			boolean sentAlong
	) {

		private boolean wantedOrActual(ActualOrganization actual) {
			return wanted != null ? wanted : read.test(actual);
		}

		private Setting<OrganizationUpdateRequest.Builder, ActualOrganization> row(
				boolean value
		) {
			return Setting.of(
					path,
					value,
					read::test,
					builder -> write.accept(builder, value)
			);
		}

		private Setting<OrganizationUpdateRequest.Builder, ActualOrganization> unwritable(
				boolean value,
				String reason
		) {
			return Setting.checkOnly(path, value, read::test, reason);
		}

		private Setting<OrganizationUpdateRequest.Builder, ActualOrganization> mistaken(
				boolean value,
				String reason
		) {
			return Setting.mistaken(path, value, read::test, reason);
		}

	}

	MemberRight {
		kinds = List.copyOf(kinds);
	}

	List<Setting<OrganizationUpdateRequest.Builder, ActualOrganization>> rows(
			ActualOrganization actual
	) {
		Boolean wanted = whole.wanted();
		var rows = declaredKinds(actual);
		if (wanted == null) {
			return rows;
		}
		if (wanted == whole.read().test(actual)) {
			rows.addFirst(whole.row(wanted));
		} else if (wanted) {
			rows.addFirst(on(actual));
		} else {
			var given = kinds.stream()
					.filter(kind -> Boolean.TRUE.equals(kind.wanted()))
					.toList();
			if (given.isEmpty()) {
				return off(actual);
			}
			rows.addFirst(
					whole.mistaken(
							false,
							"it would switch off " + paths(given)
									+ " too, which the config gives to members"
					)
			);
		}
		return rows;
	}

	private ArrayList<Setting<OrganizationUpdateRequest.Builder, ActualOrganization>> declaredKinds(
			ActualOrganization actual
	) {
		boolean ignored = neededByKinds != null && !whole.wantedOrActual(actual)
				&& !whole.read().test(actual);
		return kinds.stream()
				.filter(kind -> kind.wanted() != null)
				.map(kind -> {
					boolean wanted = Objects.requireNonNull(kind.wanted());
					return ignored && wanted ? kind.mistaken(
							true,
							"GitHub accepts and ignores it while "
									+ whole.path() + " is off: declare "
									+ neededByKinds + " = true"
					) : kind.row(wanted);
				})
				.collect(Collectors.toCollection(ArrayList::new));
	}

	/** One field does it all, and the answer has to confirm each row. */
	private List<Setting<OrganizationUpdateRequest.Builder, ActualOrganization>> off(
			ActualOrganization actual
	) {
		var rows = new ArrayList<Setting<OrganizationUpdateRequest.Builder, ActualOrganization>>();
		rows.add(whole.row(false));
		for (Switch kind : kinds) {
			if (kind.wanted() != null || kind.read().test(actual)) {
				rows.add(
						Setting.of(
								kind.path(),
								false,
								kind.read()::test,
								builder -> whole.write().accept(builder, false)
						)
				);
			}
		}
		return rows;
	}

	private Setting<OrganizationUpdateRequest.Builder, ActualOrganization> on(
			ActualOrganization actual
	) {
		var along = kinds.stream().filter(Switch::sentAlong).toList();
		if (kinds.stream().noneMatch(kind -> kind.wantedOrActual(actual))) {
			String reason = "it would switch on " + paths(along)
					+ ": declare the ones members should have too";
			// The right without any of its kinds contradicts itself.
			return along.stream().allMatch(kind -> kind.wanted() != null)
					? whole.mistaken(true, reason)
					: whole.unwritable(true, reason);
		}
		boolean oneStaysOff = along.stream()
				.anyMatch(kind -> !kind.wantedOrActual(actual));
		return Setting.of(whole.path(), true, whole.read()::test, builder -> {
			whole.write().accept(builder, true);
			if (oneStaysOff) {
				along.forEach(
						kind -> kind.write()
								.accept(builder, kind.wantedOrActual(actual))
				);
			}
		});
	}

	/**
	 * Fails a request that switched the right if GitHub changed a kind that was
	 * as it should be. No row of the request would notice.
	 */
	void confirm(
			OrganizationUpdateRequest request,
			ActualOrganization before,
			ActualOrganization after
	) {
		Boolean value = sent.apply(request);
		if (value == null) {
			return;
		}
		var changed = kinds.stream()
				.filter(kind -> value || kind.wanted() != null)
				.filter(
						kind -> kind.wantedOrActual(before) == kind.read()
								.test(before)
				)
				.filter(
						kind -> kind.read().test(before) != kind.read()
								.test(after)
				)
				.toList();
		if (!changed.isEmpty()) {
			throw new GitHubApiException(
					"GitHub also switched " + paths(changed)
							+ ", which the config does not ask for"
			);
		}
	}

	private static String paths(List<Switch> switches) {
		return switches.stream()
				.map(Switch::path)
				.collect(Collectors.joining(" and "));
	}

}
