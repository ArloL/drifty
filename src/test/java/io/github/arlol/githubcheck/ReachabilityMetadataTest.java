package io.github.arlol.githubcheck;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import org.junit.jupiter.api.condition.DisabledInNativeImage;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * An entry that names a constructor its class no longer has registers nothing,
 * and GraalVM says nothing of it: a new field on a record is enough. Unless the
 * entry has {@code allPublicConstructors} too, the shipped binary can then fail
 * where the JVM does not, so the entries are compared here.
 */
@DisabledInNativeImage
class ReachabilityMetadataTest {

	private static final String PROJECT = "io.github.arlol.";

	@ParameterizedTest
	@ValueSource(strings = { "main", "test" })
	void everyEntryOfTheProjectsMatchesItsClass(String scope)
			throws IOException {
		JsonNode reflection = new ObjectMapper().readTree(
				Path.of(
						"src",
						scope,
						"resources/META-INF/native-image/reachability-metadata.json"
				).toFile()
		).path("reflection");
		var entries = stream(reflection)
				.filter(
						entry -> entry.path("type").asText().startsWith(PROJECT)
				)
				.toList();

		assertThat(entries).isNotEmpty();
		assertThat(entries).flatExtracting(ReachabilityMetadataTest::mismatches)
				.isEmpty();
	}

	private static List<String> mismatches(JsonNode entry) {
		String type = entry.path("type").asText();
		Class<?> registered;
		try {
			registered = Class.forName(
					type.replaceAll("(\\[])+$", ""),
					false,
					ReachabilityMetadataTest.class.getClassLoader()
			);
		} catch (ClassNotFoundException _) {
			return List.of(type + " does not exist");
		}
		if (type.endsWith("[]")) {
			return List.of();
		}
		var mismatches = new ArrayList<String>();
		for (JsonNode method : entry.path("methods")) {
			String name = method.path("name").asText();
			List<String> has = executables(registered, name)
					.map(ReachabilityMetadataTest::parameters)
					.toList();
			// Without parameters every overload is registered.
			String named = method.has("parameterTypes")
					? stream(method.path("parameterTypes"))
							.map(JsonNode::asText)
							.toList()
							.toString()
					: null;
			if (named == null ? has.isEmpty() : !has.contains(named)) {
				mismatches.add(
						type + "." + name + " " + named + ", the class has "
								+ has
				);
			}
		}
		List<String> fields = Arrays.stream(registered.getDeclaredFields())
				.map(Field::getName)
				.toList();
		for (JsonNode field : entry.path("fields")) {
			if (!fields.contains(field.path("name").asText())) {
				mismatches.add(type + " has no field " + field.path("name"));
			}
		}
		return mismatches;
	}

	private static Stream<? extends Executable> executables(
			Class<?> type,
			String name
	) {
		return "<init>".equals(name)
				? Arrays.stream(type.getDeclaredConstructors())
				: Arrays.stream(type.getDeclaredMethods())
						.filter(method -> method.getName().equals(name));
	}

	private static String parameters(Executable executable) {
		return Arrays.stream(executable.getParameterTypes())
				.map(Class::getTypeName)
				.toList()
				.toString();
	}

	private static Stream<JsonNode> stream(JsonNode array) {
		return StreamSupport.stream(array.spliterator(), false);
	}

}
