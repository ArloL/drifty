package io.github.arlol.githubcheck.export;

import java.util.List;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.actual.ActualTeam;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * A team, as the config lines that differ from the schema's defaults.
 * <p>
 * The name is always there: a check compares it only when declared, and one
 * that equals the slug would otherwise change its case unnoticed.
 */
public final class TeamExporter {

	private TeamExporter() {
	}

	public static PklNode.Member entry(
			ActualTeam actual,
			Drifty.Team defaults
	) {
		List<PklNode.Member> members = Fields.members(
				Fields.required("name", actual.name()),
				Fields.field(
						"description",
						actual.description(),
						defaults.description
				),
				secret(actual.privacy()),
				Fields.field(
						"notificationSetting",
						actual.notificationSetting(),
						defaults.notificationSetting.toString()
				),
				Fields.field("parent", actual.parent(), defaults.parent),
				Fields.strings("members", actual.members(), defaults.members),
				Fields.strings(
						"maintainers",
						actual.maintainers(),
						defaults.maintainers
				)
		);
		return new PklNode.Field(actual.slug(), new PklNode.Obj(members));
	}

	/**
	 * Only {@code secret}, the protection. An exported {@code closed} would
	 * have {@code --fix} show a team that somebody hides later.
	 */
	private static Optional<PklNode.Member> secret(@Nullable String privacy) {
		return Drifty.TeamPrivacy.SECRET.toString().equals(privacy)
				? Fields.required("privacy", privacy)
				: Optional.empty();
	}

}
