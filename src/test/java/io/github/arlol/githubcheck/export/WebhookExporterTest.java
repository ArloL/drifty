package io.github.arlol.githubcheck.export;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.arlol.githubcheck.actual.ActualWebhook;

class WebhookExporterTest {

	private static final SchemaDefaults DEFAULTS = SchemaDefaults
			.of(Path.of("config/drifty.pkl").toAbsolutePath().toString());

	private static List<PklNode.Field> entries(ActualWebhook... webhooks) {
		return WebhookExporter.entries(Arrays.asList(webhooks), DEFAULTS)
				.stream()
				.map(PklNode.Field.class::cast)
				.toList();
	}

	private static List<String> keys(ActualWebhook... webhooks) {
		return entries(webhooks).stream().map(PklNode.Field::name).toList();
	}

	private static ActualWebhook webhook(String url) {
		return webhook(1L, url);
	}

	private static ActualWebhook webhook(long id, String url) {
		return new ActualWebhook(
				id,
				url,
				"form",
				false,
				true,
				Set.of("push"),
				false,
				"2026-01-01T00:00:00Z"
		);
	}

	/**
	 * {@code url} has no schema default and is always written, so "at GitHub's
	 * defaults" means only {@code url} appears rather than nothing at all.
	 */
	@Test
	void aWebhookAtGitHubsDefaultsExportsOnlyItsRequiredUrl() {
		var actual = webhook("https://ci.example.com/hooks/build");

		var field = entries(actual).getFirst();

		assertThat(field.name()).isEqualTo("ci.example.com/hooks/build");
		assertThat(PklWriter.write(field.value())).isEqualTo("""
				url = "https://ci.example.com/hooks/build"
				""");
	}

	@Test
	void activeDifferingFromTheDefaultIsEmitted() {
		var base = webhook("https://ci.example.com/hooks/build");
		var actual = new ActualWebhook(
				base.id(),
				base.url(),
				base.contentType(),
				base.insecureSsl(),
				false,
				base.events(),
				base.hasSecret(),
				base.updatedAt()
		);

		var field = entries(actual).getFirst();

		assertThat(PklWriter.write(field.value())).isEqualTo("""
				url = "https://ci.example.com/hooks/build"
				active = false
				""");
	}

	/**
	 * An older schema named by {@code --schema} has {@code push} in the
	 * default, which {@code events { "pull_request" }} would keep. See
	 * {@code Fields.strings}'s javadoc.
	 */
	@Test
	void eventsExcludingTheDefaultPushEventReplacesRatherThanUnions() {
		var base = webhook("https://ci.example.com/hooks/build");
		var actual = new ActualWebhook(
				base.id(),
				base.url(),
				base.contentType(),
				base.insecureSsl(),
				base.active(),
				Set.of("pull_request"),
				base.hasSecret(),
				base.updatedAt()
		);

		var field = entries(actual).getFirst();

		assertThat(PklWriter.write(field.value())).isEqualTo("""
				url = "https://ci.example.com/hooks/build"
				events = new Listing {
				  "pull_request"
				}
				""");
	}

	@Test
	void aSecretGetsAFieldAndANoteRatherThanAnInventedValue() {
		var base = webhook("https://ci.example.com/hooks/build");
		var actual = new ActualWebhook(
				base.id(),
				base.url(),
				base.contentType(),
				base.insecureSsl(),
				base.active(),
				base.events(),
				true,
				base.updatedAt()
		);

		var field = entries(actual).getFirst();

		assertThat(PklWriter.write(field.value())).isEqualTo(
				"""
						url = "https://ci.example.com/hooks/build"
						secret = true
						// the webhook secret is never returned by GitHub; supply it through
						// DRIFTY_GITHUB_SECRETS, see unknownSecrets above
						"""
		);
	}

	@ParameterizedTest
	@CsvSource(
		{ "https://example.com/hook?token=s3cret, https://example.com/hook?token=other",
				"https://example.com/hook, https://example.com/hook?token=s3cret",
				"https://example.com/hook#a, https://example.com/hook#b",
				"http://example.com/hook, https://example.com/hook",
				"https://me:s3cret@example.com/hook, https://you:s3cret@example.com/hook",
				"https://example.com:8443/hook, https://example.com/hook" }
	)
	void hooksOfOneHostAndPathAreToldApartByTheirId(String one, String other) {
		assertThat(keys(webhook(7L, one), webhook(8L, other)))
				.containsExactlyInAnyOrder(
						"example.com/hook (id 7)",
						"example.com/hook (id 8)"
				);
	}

	@Test
	void theOrderOfGitHubsAnswerChangesNothing() {
		var one = webhook(7L, "https://example.com/hook?a");
		var other = webhook(8L, "https://example.com/hook?b");
		var third = webhook(9L, "https://example.com/else");

		assertThat(entries(third, other, one))
				.isEqualTo(entries(one, other, third));
		assertThat(keys(one, other, third)).containsExactly(
				"example.com/else",
				"example.com/hook (id 7)",
				"example.com/hook (id 8)"
		);
	}

	/** Pkl's keys, drifty's secrets and its state file all count case. */
	@Test
	void hooksThatDifferOnlyInCaseKeepTheirKeys() {
		assertThat(
				keys(
						webhook(7L, "https://example.com/Hook"),
						webhook(8L, "https://example.com/hook"),
						webhook(9L, "https://EXAMPLE.com/hook")
				)
		).containsExactlyInAnyOrder(
				"example.com/Hook",
				"example.com/hook",
				"EXAMPLE.com/hook"
		);
	}

	@Test
	void aPathThatReadsLikeAnIdClashesWithNoOther() {
		assertThat(
				keys(
						webhook(7L, "https://example.com/hook?a"),
						webhook(8L, "https://example.com/hook?b"),
						webhook(9L, "https://example.com/hook%20(id%207)")
				)
		).containsExactlyInAnyOrder(
				"example.com/hook (id 7)",
				"example.com/hook (id 8)",
				"example.com/hook (id 7) (id 9)"
		);
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "https://example.com/hook?token=s3cret|a",
					"https://example.com/{x}", "https://example.com/a b",
					"https://example.com/100%", "mailto:x@example.com",
					"example.com/hook", "", "https://me:s3cret@/hook",
					"https://me:s3cret/more@my_ci.example.com/hook",
					"https://me:s3cret?more@my_ci.example.com/hook",
					"https://me:s3cret#more@my_ci.example.com/hook" }
	)
	void aUrlJavaCannotTakeApartHasAKeyThatSaysNothingOfIt(String url) {
		assertThat(keys(webhook(url))).containsExactly("webhook");
	}

	@ParameterizedTest
	@CsvSource(
		{ "https://my_ci.example.com/hook, my_ci.example.com/hook",
				"https://b\u00fccher.example/hook, b\u00fccher.example/hook",
				"https://me:s3cret@my_ci.example.com:8443/hook?t=s3cret, my_ci.example.com:8443/hook",
				"https://me:s3@cret@example.com/hook, example.com/hook" }
	)
	void aHostJavaDoesNotReadIsTheAuthorityWithoutTheUser(
			String url,
			String key
	) {
		assertThat(keys(webhook(url))).containsExactly(key);
	}

	@Test
	void severalUrlsWithoutAKeyOfTheirOwnAreToldApartByTheirId() {
		assertThat(
				keys(
						webhook(7L, "https://example.com/{x}"),
						webhook(8L, "https://example.com/{y}")
				)
		).containsExactlyInAnyOrder("webhook (id 7)", "webhook (id 8)");
	}

	@Test
	void theNoteAboutOneOtherHookNamesOneId() {
		var url = "https://example.com/hook";

		var entries = entries(webhook(7L, url), webhook(10L, url));

		assertThat(PklWriter.write(entries.getFirst().value()))
				.contains("with this url (id 10).");
	}

	/** A check compares the first of GitHub's answer and no other. */
	@Test
	void hooksWithOneUrlAreTheFirstAndANoteAboutTheOthers() {
		var url = "https://example.com/hook";

		var entries = entries(
				webhook(9L, url),
				webhook(8L, url),
				webhook(7L, url)
		);

		assertThat(entries).singleElement()
				.extracting(PklNode.Field::name)
				.isEqualTo("example.com/hook");
		assertThat(PklWriter.write(entries.getFirst().value())).isEqualTo(
				"""
						url = "https://example.com/hook"
						// GitHub has more webhooks with this url (ids 7, 8). A config can declare only
						// one of them, so this is the first; drifty does not check or change the others
						"""
		);
	}

}
