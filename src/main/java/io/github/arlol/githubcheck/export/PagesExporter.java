package io.github.arlol.githubcheck.export;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Optional;

import io.github.arlol.githubcheck.actual.ActualPages;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * A GitHub Pages site, as the config lines that differ from the schema's
 * defaults.
 * <p>
 * The caller writes the returned node under {@code pages} only when
 * {@code RepositoryState.pages()} is present — the field's own schema default
 * is {@code null}, so a site's mere existence is already the drift from that,
 * the way an empty {@code pullRequest} still means "required" in
 * {@code RulesetExporter}.
 */
public final class PagesExporter {

	private PagesExporter() {
	}

	public static PklNode node(ActualPages actual, Drifty.Pages base) {
		var members = new ArrayList<>(
				Fields.members(buildType(actual.buildType(), base.buildType))
		);
		actual.source().ifPresent(source -> {
			members.addAll(
					Fields.members(
							Fields.field(
									"sourceBranch",
									source.branch(),
									base.sourceBranch
							),
							Fields.field(
									"sourcePath",
									source.path(),
									base.sourcePath
							)
					)
			);
		});
		members.addAll(
				Fields.members(
						cname(actual.cname(), base.cname),
						httpsEnforced(
								actual.httpsEnforced(),
								base.httpsEnforced
						)
				)
		);
		return new PklNode.Obj(members);
	}

	/**
	 * "No domain" is written only over a schema that declares one: an unset
	 * field already leaves the site as it is.
	 */
	private static Optional<PklNode.Member> cname(
			String actual,
			@Nullable String base
	) {
		return actual.isEmpty() && base == null ? Optional.empty()
				: Fields.field("cname", actual, base);
	}

	/** A value GitHub withheld is not written, the schema holds no null. */
	private static Optional<PklNode.Member> httpsEnforced(
			@Nullable Boolean actual,
			boolean base
	) {
		return actual == null ? Optional.empty()
				: Fields.field("httpsEnforced", actual.booleanValue(), base);
	}

	/**
	 * {@code buildType} is a non-nullable union on the schema side, but GitHub
	 * reports no build type at all for a site old enough to predate the concept
	 * — writing {@code null} there would produce a file the schema refuses to
	 * load, so that case is left at the schema's own default instead of forcing
	 * a value onto a field the schema cannot hold null in.
	 */
	private static Optional<PklNode.Member> buildType(
			@Nullable String actual,
			String base
	) {
		if (actual == null) {
			return Optional.empty();
		}
		return Fields.field("buildType", actual, base);
	}

}
