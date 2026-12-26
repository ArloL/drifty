package io.github.arlol.githubcheck;

import static org.assertj.core.api.Assertions.assertThat;

import org.pkl.core.ModuleSource;
import org.junit.jupiter.api.condition.DisabledInNativeImage;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pkl.core.http.HttpClient;

import io.github.arlol.githubcheck.export.SchemaDefaults;

class BundledSchemaTest {

	/**
	 * {@link HttpClient#dummyClient()} throws on any request, so a config that
	 * loads through it is a config that reached the schema without the network.
	 */
	@Test
	void aConfigAmendingTheMainSchemaNeedsNoNetwork(@TempDir Path dir)
			throws Exception {
		Path config = dir.resolve("drifty.pkl");
		Files.writeString(config, """
				amends "%s"

				users {
				  ["ArloL"] { repositories { new { name = "drifty" } } }
				}
				""".formatted(BundledSchema.MAIN_SCHEMA_URI));

		DriftyConfig loaded;
		try (var evaluator = BundledSchema.evaluatorBuilder()
				.setHttpClient(HttpClient.dummyClient())
				.build()) {
			loaded = PklConfigLoader.load(config, evaluator);
		}

		assertThat(loaded.users()).containsOnlyKeys("ArloL");
	}

	/**
	 * {@code --export} evaluates the schema a second time, for the defaults it
	 * diffs against.
	 */
	@Test
	void theExportDefaultsNeedNoNetworkEither() {
		assertThat(
				SchemaDefaults.of(BundledSchema.MAIN_SCHEMA_URI)
						.repository().archived
		).isFalse();
	}

	/**
	 * The copy the binary answers with has to be the file the repository ships,
	 * or the generated {@code Drifty} records and the schema a config resolves
	 * to are two different things.
	 */
	@Test
	void theBundledSchemaIsTheFileTheRepositoryShips() throws Exception {
		assertThat(BundledSchema.source()).isEqualTo(
				Files.readString(Path.of("config/drifty.pkl"))
						.replace("\r\n", "\n")
		);
	}

	@Test
	void anyOtherModuleUriIsLeftToPkl() throws Exception {
		assertThat(
				BundledSchema.moduleKeyFactory()
						.create(
								URI.create(
										"https://raw.githubusercontent.com/ArloL/drifty/refs/tags/v1/config/drifty.pkl"
								)
						)
		).isEmpty();
	}

	/**
	 * {@code name { "x" }} adds to a default, so a listing or mapping with
	 * entries in it would give the config something it does not say. One that
	 * GitHub fills when it is left out has no default, and {@code PklTypes}
	 * knows what GitHub's is.
	 */
	@Test
	@DisabledInNativeImage
	void noListingOrMappingHasEntriesByDefault() {
		String module = """
				import "pkl:reflect"
				import "pkl:test"
				import "%s" as schema

				local function isCollection(type): Boolean =
				  if (type is reflect.NullableType) isCollection(type.member)
				  else if (type is reflect.DeclaredType)
				    List("Listing", "Mapping").contains(type.referent.name)
				  else false

				local collections = reflect.Module(schema).classes.values.toList()
				  .flatMap((c) -> c.properties.values.toList()
				    .filter((p) -> isCollection(p.type))
				    .map((p) -> Pair(c.name + "." + p.name, p)))

				names = collections.map((it) -> it.first).join(" ")
				filled = collections
				  .filter((it) ->
				    test.catchOrNull(() -> it.second.defaultValue) == null
				      && it.second.defaultValue != null
				      && !it.second.defaultValue.isEmpty)
				  .map((it) -> it.first)
				  .join(" ")
				"""
				.formatted(BundledSchema.MAIN_SCHEMA_URI);

		try (var evaluator = BundledSchema.evaluatorBuilder().build()) {
			var result = evaluator.evaluate(ModuleSource.text(module));

			assertThat(result.get("names").as(String.class))
					.contains("Webhook.events", "Repository.webhooks");
			assertThat(result.get("filled").as(String.class)).isEmpty();
		}
	}

}
