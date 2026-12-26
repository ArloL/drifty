package io.github.arlol.githubcheck.export;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import io.github.arlol.githubcheck.actual.ActualBranchProtection;
import io.github.arlol.githubcheck.actual.StatusCheck;

class BranchProtectionExporterTest {

	private static final SchemaDefaults DEFAULTS = SchemaDefaults
			.of(Path.of("config/drifty.pkl").toAbsolutePath().toString());

	/** GitHub's report for a branch with no rules configured at all. */
	private static ActualBranchProtection defaultProtection() {
		return new ActualBranchProtection(
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				Set.of(),
				Optional.empty(),
				Optional.empty()
		);
	}

	private static String render(ActualBranchProtection actual) {
		var field = (PklNode.Field) BranchProtectionExporter
				.entry("main", actual, true, DEFAULTS.branchProtection());
		return PklWriter.write(field.value());
	}

	@Test
	void everyFieldAtItsDefaultExportsNothing() {
		assertThat(render(defaultProtection())).isEqualTo("");
	}

	@Test
	void keyIsThePattern() {
		var field = (PklNode.Field) BranchProtectionExporter.entry(
				"release/*",
				defaultProtection(),
				true,
				DEFAULTS.branchProtection()
		);
		assertThat(field.name()).isEqualTo("release/*");
	}

	@Test
	void aDirectBooleanDifferingFromDefaultIsEmitted() {
		ActualBranchProtection actual = new ActualBranchProtection(
				true,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				Set.of(),
				Optional.empty(),
				Optional.empty()
		);
		assertThat(render(actual)).isEqualTo("""
				enforceAdmins = true
				""");
	}

	@Test
	void requiredStatusChecksAreEmittedSortedAndAnyAppAsMinusOne() {
		ActualBranchProtection actual = new ActualBranchProtection(
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				Set.of(
						new StatusCheck("ci/z", null),
						new StatusCheck("ci/a", 7)
				),
				Optional.empty(),
				Optional.empty()
		);
		assertThat(render(actual)).isEqualTo("""
				requiredStatusChecks {
				  new {
				    context = "ci/a"
				    appId = 7
				  }
				  new {
				    context = "ci/z"
				    appId = -1
				  }
				}
				""");
	}

	/** REST was not asked, so -1 would be a guess. A named app is none. */
	@Test
	void anUnnamedAppOfABranchThatDoesNotExistIsLeftOut() {
		var actual = defaultProtection().withRequiredStatusChecks(
				Set.of(
						new StatusCheck("ci/z", null),
						new StatusCheck("ci/a", 7)
				)
		);
		var field = (PklNode.Field) BranchProtectionExporter
				.entry("main", actual, false, DEFAULTS.branchProtection());

		assertThat(PklWriter.write(field.value())).isEqualTo("""
				requiredStatusChecks {
				  new {
				    context = "ci/a"
				    appId = 7
				  }
				  new {
				    context = "ci/z"
				  }
				}
				""");
	}

	/**
	 * {@code pullRequestReviews} absent must not blank out
	 * {@code restrictions}: a broken implementation sharing one guard between
	 * both sections would drop these fields too, and one that calls
	 * {@code Optional.orElseThrow()} instead of substituting the "not
	 * configured" default would throw rather than reach this assertion at all.
	 */
	@Test
	void absentPullRequestReviewsDoesNotSuppressRestrictions() {
		ActualBranchProtection actual = new ActualBranchProtection(
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				Set.of(),
				Optional.empty(),
				Optional.of(
						new ActualBranchProtection.Restrictions(
								Set.of("alice"),
								Set.of(),
								Set.of()
						)
				)
		);
		assertThat(render(actual)).isEqualTo("""
				users = new Listing {
				  "alice"
				}
				""");
	}

	/**
	 * The mirror of the above: an absent restrictions must not blank reviews.
	 */
	@Test
	void absentRestrictionsDoesNotSuppressPullRequestReviews() {
		ActualBranchProtection actual = new ActualBranchProtection(
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				Set.of(),
				Optional.of(
						new ActualBranchProtection.PullRequestReviews(
								true,
								false,
								null,
								null,
								Optional.empty(),
								ActualBranchProtection.Actors.NONE
						)
				),
				Optional.empty()
		);
		assertThat(render(actual)).isEqualTo("""
				dismissStaleReviews = true
				""");
	}

	/**
	 * Every sub-field of {@code pullRequestReviews} at once, so a
	 * field/accessor mismatch among the ten cannot hide behind another field
	 * happening to cover for it.
	 */
	@Test
	void everyPullRequestReviewsSubFieldIsWrittenWhenDrifted() {
		ActualBranchProtection actual = new ActualBranchProtection(
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				Set.of(),
				Optional.of(
						new ActualBranchProtection.PullRequestReviews(
								true,
								true,
								2,
								true,
								Optional.of(
										new ActualBranchProtection.Actors(
												Set.of("dismiss-user"),
												Set.of("dismiss-team"),
												Set.of("dismiss-app")
										)
								),
								new ActualBranchProtection.Actors(
										Set.of("bypass-user"),
										Set.of("bypass-team"),
										Set.of("bypass-app")
								)
						)
				),
				Optional.empty()
		);
		assertThat(render(actual)).isEqualTo("""
				requiredApprovingReviewCount = 2
				dismissStaleReviews = true
				requireCodeOwnerReviews = true
				requireLastPushApproval = true
				dismissalUsers = new Listing {
				  "dismiss-user"
				}
				dismissalTeams = new Listing {
				  "dismiss-team"
				}
				dismissalApps = new Listing {
				  "dismiss-app"
				}
				bypassPullRequestUsers = new Listing {
				  "bypass-user"
				}
				bypassPullRequestTeams = new Listing {
				  "bypass-team"
				}
				bypassPullRequestApps = new Listing {
				  "bypass-app"
				}
				""");
	}

	@Test
	void everyRestrictionsSubFieldIsWrittenWhenDrifted() {
		ActualBranchProtection actual = new ActualBranchProtection(
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				Set.of(),
				Optional.empty(),
				Optional.of(
						new ActualBranchProtection.Restrictions(
								Set.of("alice"),
								Set.of("platform"),
								Set.of("ci-app")
						)
				)
		);
		assertThat(render(actual)).isEqualTo("""
				users = new Listing {
				  "alice"
				}
				teams = new Listing {
				  "platform"
				}
				apps = new Listing {
				  "ci-app"
				}
				""");
	}

	private static ActualBranchProtection withSections(
			boolean requiredSignatures,
			Optional<ActualBranchProtection.PullRequestReviews> reviews,
			Optional<ActualBranchProtection.Restrictions> restrictions
	) {
		return new ActualBranchProtection(
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				false,
				requiredSignatures,
				false,
				Set.of(),
				reviews,
				restrictions
		);
	}

	@Test
	void requiredSignaturesAreExported() {
		assertThat(
				render(withSections(true, Optional.empty(), Optional.empty()))
		).isEqualTo("""
				requiredSignatures = true
				""");
	}

	/**
	 * Only the empty restriction needs the flag: naming anyone says it, which
	 * {@link #everyRestrictionsSubFieldIsWrittenWhenDrifted} pins.
	 */
	@Test
	void aRestrictionNamingNobodyIsExportedAsRestrictPushes() {
		var nobody = new ActualBranchProtection.Restrictions(
				Set.of(),
				Set.of(),
				Set.of()
		);
		assertThat(
				render(
						withSections(
								false,
								Optional.empty(),
								Optional.of(nobody)
						)
				)
		).isEqualTo("""
				restrictPushes = true
				""");
	}

	/** Not "nobody", which {@code restrictPushes} would say. */
	@Test
	void anActorGitHubDoesNotNameIsANote() {
		var unnamed = new ActualBranchProtection.Restrictions(
				Set.of(),
				Set.of(),
				Set.of(),
				true
		);
		assertThat(
				render(
						withSections(
								false,
								Optional.empty(),
								Optional.of(unnamed)
						)
				)
		).startsWith("// restrictions: GitHub lists an actor")
				.doesNotContain("restrictPushes");
	}

	/** A field so the file round-trips, a note because nothing writes it. */
	@Test
	void aDismissalRestrictionNamingNobodyIsExportedWithANote() {
		var reviews = new ActualBranchProtection.PullRequestReviews(
				false,
				false,
				null,
				null,
				Optional.of(ActualBranchProtection.Actors.NONE),
				ActualBranchProtection.Actors.NONE
		);
		assertThat(
				render(
						withSections(
								false,
								Optional.of(reviews),
								Optional.empty()
						)
				)
		).startsWith("// restrictDismissals")
				.endsWith("restrictDismissals = true\n");
	}

}
