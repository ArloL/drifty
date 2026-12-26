package io.github.arlol.githubcheck.export;

import java.util.List;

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
				Fields.field(
						"privacy",
						actual.privacy(),
						defaults.privacy.toString()
				),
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

}
