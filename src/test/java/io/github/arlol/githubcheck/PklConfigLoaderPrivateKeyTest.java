package io.github.arlol.githubcheck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.pkl.core.PklException;

/**
 * A private key pasted into a config is not printed, wherever it ended up. The
 * keys are made here, for one run.
 */
class PklConfigLoaderPrivateKeyTest {

	private static final String PUBLIC_KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIAEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEB";

	private static final SecureRandom RANDOM = new SecureRandom();

	/** A key file, and the part of it nobody may see. */
	private record Pasted(
			String format,
			List<String> file,
			List<String> secret
	) {

		/** The whole file in one string literal. */
		String file(String separator) {
			return String.join(separator, file);
		}

		/** Without the header that gives a private key away. */
		String body(String separator) {
			return String.join(separator, secret);
		}

		String lastLine() {
			return secret.getLast();
		}

	}

	private static final List<Pasted> KEYS = List.of(
			pem("PRIVATE KEY", 1216, 64),
			pem("OPENSSH PRIVATE KEY", 271, 70),
			putty(64)
	);

	/** Where {@link #entry} puts the parts of a key. */
	private static final List<String> TITLES = List.of(
			"title = \"<file>\"; key = \"<public>\"",
			"title = \"<file>\"; key = \"<file>\"",
			"title = \"<body>\"; key = \"<public>\"",
			"title = \"<joined>\"; key = \"<public>\"",
			"title = \"\"\"\n<lines>\n\"\"\"\nkey = \"<public>\""
	);

	private static final List<String> OTHERS = List.of(
			"title = \"ci\"; key = \"<file>\"",
			"title = \"ci\"; key = \"<body>\"",
			"title = \"ci\"; key = \"<joined>\"",
			"title = \"ci\"; key = \"\"\"\n<lines>\n\"\"\"",
			"title = \"ci\"; key: \"<file>\"",
			"title = \"ci\"; key: \"<body>\"",
			"title = \"ci\"; key: \"<joined>\"",
			"title = \"ci\"; key: String = \"<body>\"",
			"title = \"ci\"; key: String = \"<joined>\"",
			"title = \"ci\"; publicKey = \"<body>\"",
			"title = \"ci\"; publicKey = \"<joined>\"",
			"title = \"ci\"; url = \"https://ci.example.com/<body>\"",
			"title = \"ci\"; url = \"https://ci.example.com/<joined>\"",
			"title = \"ci\"; url = \"https://ci.example.com/job/Main/<joined>\"",
			"title = \"ci\"\nKey = \"<body>\"",
			"title = \"ci\"\nKey = \"<joined>\"",
			"title = \"ci\"\nkey =\n  \"<body>\n",
			"title = \"ci\"\nkey =\n  \"<joined>\n",
			"title = \"ci\"\nkey =\n  \"<lines>\"\n",
			"local pasted: Int = \"<body>\"\ntitle = \"ci\"\nkey = \"\\(pasted)\"",
			"local pasted: Int = \"<joined>\"\ntitle = \"ci\"\nkey = \"\\(pasted)\"",
			"title = \"ci\"; readOnly = \"<body>\"; key = \"<public>\"",
			"title = \"ci\"; readOnly = \"<joined>\"; key = \"<public>\"",
			"title = \"ci\"; key = \"<joined>\".missing",
			"title = \"ci\"; [\"<joined>\"] = true",
			"title = \"ci\"\n\"<joined>\"",
			"title = \"ci\"\nkey = <joined>",
			"title = \"ci\"\nkey = <lines>",
			"title = \"ci\"\nkey =\n<bodyLines>",
			"title = \"ci\"\nkey = \"<public>\"\n<last>",
			"title = \"ci\"\nkey = \"<public>\"\n<last>\"",
			"title = \"ci\"\nkey = <last>",
			"title = \"ci\"\nkey = \"<public>\"\n// <lines>",
			"title = \"ci\"\nkey = \"\"\"<lines>\n\"\"\"",
			"title = \"ci\"\nkey = \"\"\"\n<lines>\"\"\"",
			"title = \"ci\"\nkey = \"\"\"\n<lines>\n"
	);

	static Stream<Arguments> titles() {
		return forms(TITLES);
	}

	static Stream<Arguments> others() {
		return forms(OTHERS);
	}

	private static Stream<Arguments> forms(List<String> forms) {
		return forms.stream()
				.flatMap(
						form -> Stream.of(true, false)
								.map(template -> Arguments.of(form, template))
				);
	}

	@ParameterizedTest
	@MethodSource("titles")
	void aKeyInTheTitleIsRefusedAndNotShown(
			String form,
			boolean template,
			@TempDir Path dir
	) throws IOException {
		for (Pasted key : KEYS) {
			assertThat(failure(config(dir, form, key, template), key)).contains(
					"The title of deploy key number 1 has a line break or looks like a private key"
			);
		}
	}

	@ParameterizedTest
	@MethodSource("others")
	void aKeyAnywhereElseIsNotShown(
			String form,
			boolean template,
			@TempDir Path dir
	) throws IOException {
		for (Pasted key : KEYS) {
			assertThat(failure(config(dir, form, key, template), key))
					.as("still says where")
					.containsPattern("(?m)^\\d+ \\| ")
					.contains("/drifty.pkl)");
		}
	}

	/** Pkl names the module twice: as it is written, and as a URI. */
	@ParameterizedTest
	@ValueSource(
			strings = { "<file>", "<body>", "<joined>", "<joined>.pkl",
					"templates/<joined>", "../<joined>", ".../<joined>",
					"file:///<joined>", "https:///<body>", "https:///<joined>",
					"modulepath:/templates/<joined>" }
	)
	void aKeyInAnImportIsNotShown(String module, @TempDir Path dir)
			throws IOException {
		for (Pasted key : KEYS) {
			for (String form : IMPORTS) {
				var config = Files.writeString(
						dir.resolve("drifty.pkl"),
						form.formatted(entry(module, key))
				);

				assertThat(failure(config, key)).as("still says where")
						.containsPattern("(?m)^\\d+ \\| ")
						.contains("/drifty.pkl)");
			}
		}
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "organization/infrastructure/github/templates/Defaults",
					"../Platform/InternalTools/GitHub/SharedTemplates/Defaults.pkl",
					".../organization/infrastructure/github/templates/defaults2",
					"modulepath:/organization/ArgoCD/JDoe/README/x86/v2/github/templates",
					"/organization/infrastructure/github/templates/defaults/",
					"../2024Projects/infrastructure/github/templates/Defaults.pkl",
					"../My Projects/infrastructure/github/templates/Defaults.pkl" }
	)
	void aMistypedImportIsShown(String module, @TempDir Path dir)
			throws IOException {
		for (String form : IMPORTS) {
			var config = Files.writeString(
					dir.resolve("drifty.pkl"),
					form.formatted(module)
			);

			assertThat(catchThrowable(() -> PklConfigLoader.load(config)))
					.message()
					.contains("\"" + module + "\"")
					.containsPattern(
							// The native binary's answer for modulepath:
							"(Cannot find|I/O error loading) module `.*"
									+ Pattern.quote(
											module.replaceFirst("^\\.\\./", "")
													.replace(" ", "%20")
									) + "`"
					);
		}
	}

	private static final List<String> IMPORTS = List
			.of("amends \"%s\"\n", "users = import(\"%s\")\n");

	/** Lines too short to be known without the header. */
	@ParameterizedTest
	@ValueSource(
			strings = { "publicKey = \"<file>\"",
					"publicKey = \"<unfinished>\"" }
	)
	void aHeaderGivesShortLinesAway(String form, @TempDir Path dir)
			throws IOException {
		for (Pasted key : List.of(pem("PRIVATE KEY", 121, 32), putty(32))) {
			failure(config(dir, form, key, false), key);
		}
	}

	/** A message of the schema has the line breaks as they are. */
	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void aKeyTheSchemaQuotesIsNotShown(boolean finished, @TempDir Path dir)
			throws IOException {
		var key = pem("PRIVATE KEY", 121, 32);
		String name = finished ? "<file>" : "<unfinished>";
		if (finished) {
			// An empty line, as an encrypted key has after its headers.
			key.file().add(1, "");
		}

		assertThat(failure(write(dir, """
				users {
				  ["owner"] {
				    repositories {
				      new {
				        name = "repo"
				        labels { ["%s "] {} }
				      }
				    }
				  }
				}
				""".formatted(entry(name, key))), key))
				.contains("Label name \"(not shown)", "/drifty.pkl)");
	}

	/** The name is a part of the place, and its line break ends the line. */
	@Test
	void aKeyInANameIsNoPlace(@TempDir Path dir) throws IOException {
		for (Pasted key : KEYS) {
			var config = write(
					dir,
					"""
							users {
							  ["owner"] {
							    repositories {
							      new {
							        name = "repo"
							        labels { ["CI (https://ci.example.com/%s"] { color = 1 } }
							      }
							    }
							  }
							}
							"""
							.formatted(key.body("\\n"))
			);

			assertThat(failure(config, key)).contains("/drifty.pkl)");
		}
	}

	/** Without quotes, a key is code, and Pkl names what it cannot read. */
	@Test
	void aPartOfAKeyThatPklNamesIsNotShown() {
		var thrown = PklConfigLoader.withoutKeys(
				new PklException(
						"Cannot find property `YphGN1CBZR1E`.\n\n6 | key = YphGN1CBZR1E=="
				)
		);

		assertThat(thrown).hasMessage(
				"Cannot find property `(not shown)`.\n\n6 | key = (not shown)"
		);
	}

	@Test
	void aMisspelledNameIsShown() {
		var thrown = PklConfigLoader.withoutKeys(
				new PklException(
						"Cannot find property `ciKey2`.\n\n6 | key = ciKey2"
				)
		);

		assertThat(thrown).hasMessageContaining("`ciKey2`");
	}

	@Test
	void aCauseDoesNotCarryTheKeyEither() {
		String key = KEYS.getFirst().body("");

		var thrown = PklConfigLoader.withoutKeys(
				new PklException("Cannot load", new IOException(key))
		);

		assertThat(stackTrace(thrown)).contains("Cannot load")
				.doesNotContain(key);
	}

	/** Each is a long run of characters that a key could have too. */
	@ParameterizedTest
	@ValueSource(
			strings = {
					"Cannot find property `secretScanningGenericSecretsPushProtection` in object of type `drifty#Repository`.",
					"at drifty#users (file:///Users/someone/Developer/infrastructure/github/configuration/drifty.pkl)",
					"7 | patternsAllowed { \"actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1\"; 1 }",
					"1 | amends \"https://raw.githubusercontent.com/ArloL/drifty/3d3c42e5aac5ba805825da76410c181273ba90b1/config/drifty.pkl\"",
					"at drifty#users (file:///Users/someone/ArgoCDApps/infrastructure/github/configuration/drifty.pkl)",
					"FileSystemException: C:\\Users\\someone\\ArgoCD\\infrastructure\\github\\configuration\\drifty.pkl: Access is denied",
					"java.lang.IllegalStateException%3A%20%2FC%3A%2FUsers%2Fsomeone%2FArgoCD%2Finfrastructure%2Fgithub%2Fconfiguration%2Fdrifty.pkl",
					"3 | deployKeys {", "3 | }" }
	)
	void whatOnlyResemblesAKeyIsShown(String message) {
		var thrown = new PklException(message);

		assertThat(PklConfigLoader.withoutKeys(thrown)).isSameAs(thrown);
	}

	/**
	 * Too long to match by recursion, or by starting over at every character.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "Ab", "a.", "Ab/", "/" })
	@Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
	void aLongNameHidesTheKeyAndNotTheError(String part) {
		String name = part.repeat(500_000);
		String error = "Cannot find property `" + name + "`.\n\n2 | " + name
				+ " = ";
		var harmless = new PklException(error + "1");
		String key = KEYS.getFirst().body("");

		assertThat(PklConfigLoader.withoutKeys(harmless)).isSameAs(harmless);
		assertThat(PklConfigLoader.withoutKeys(new PklException(error + key)))
				.hasMessage(error + "(not shown)");
	}

	/** GitHub's own titles, and what tools make up, stay declarable. */
	@ParameterizedTest
	@ValueSource(
			strings = { "production server", "me@laptop (2026-12-26)",
					"flux-system-main-flux-system-./clusters/production",
					"https://jenkins.example.com/job/Folder/job/OtherFolder/job/Service/job/main",
					"ArloL/drifty/environments/production/deploymentkey",
					"Jenkins/Production/ServiceBackend/DeployKeyReadOnly",
					"CompanyNameProductionKubernetesClusterArgoCDDeployKey",
					"e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855" }
	)
	void anyOtherTitleLoads(String title, @TempDir Path dir)
			throws IOException {
		var config = PklConfigLoader.load(
				inline(
						dir,
						"title = \"" + title + "\"; key = \"" + PUBLIC_KEY
								+ "\""
				)
		);

		assertThat(config.allRepositories()).singleElement()
				.satisfies(
						repository -> assertThat(repository.deployKeys)
								.extracting(key -> key.title)
								.containsExactly(title)
				);
	}

	/** GitHub makes up a title for the first two and refuses the last. */
	@Test
	void anEmptyOrLongTitleIsRefused(@TempDir Path dir) throws IOException {
		for (String title : List.of("", "  ", "a-".repeat(128))) {
			var config = inline(
					dir,
					"title = \"" + title + "\"; key = \"" + PUBLIC_KEY + "\""
			);

			assertThat(catchThrowable(() -> PklConfigLoader.load(config)))
					.hasMessageContaining("is empty or has more than 255");
		}
		// 255 characters, though 510 of Java's.
		PklConfigLoader.load(
				inline(
						dir,
						"title = \"" + "🔑".repeat(255) + "\"; key = \""
								+ PUBLIC_KEY + "\""
				)
		);
	}

	@Test
	void aTitleWithALineBreakIsRefused(@TempDir Path dir) throws IOException {
		var config = inline(
				dir,
				"title = \"a\\nb\"; key = \"" + PUBLIC_KEY + "\""
		);

		assertThat(catchThrowable(() -> PklConfigLoader.load(config)))
				.hasMessageContaining("has a line break");
	}

	@Test
	void aLineOfAKeyAsTitleIsRefused(@TempDir Path dir) throws IOException {
		var key = pem("PRIVATE KEY", 1216, 64);
		var config = inline(
				dir,
				"title = \"" + key.secret().getFirst() + "\"; key = \""
						+ PUBLIC_KEY + "\""
		);

		assertThat(failure(config, key)).contains("looks like a private key");
	}

	@Test
	void fortyCharactersWithoutAHeaderAreNotShown() {
		var thrown = new PklException(
				"6 | publicKey = \"" + "aB3d".repeat(10) + "\""
		);

		assertThat(PklConfigLoader.withoutKeys(thrown))
				.hasMessage("6 | publicKey = \"(not shown)");
	}

	/** Only the line that names the place may have any URL in brackets. */
	@ParameterizedTest
	@ValueSource(
			strings = { "6 | // at x (https://ci.example.<key>)",
					"at x (https://ci.example.<key>) y",
					"at x (https://ci.example.<key>" }
	)
	void aUrlInBracketsIsNoPlace(String message) {
		var thrown = new PklException(
				message.replace("<key>", "com/" + "aB3d".repeat(10))
		);

		assertThat(PklConfigLoader.withoutKeys(thrown))
				.hasMessage(message.replaceFirst("<key>.*", "(not shown)"));
	}

	/**
	 * No 40 characters in a row without a slash or a plus: as Pkl's bug report
	 * encodes an exception, and as Windows writes a path.
	 */
	@ParameterizedTest
	@ValueSource(
			strings = {
					"java.nio.file.InvalidPathException%3A%20Illegal%20char%20%3C%0A%3E%20at%20index%2067%3A%20%2FC%3A%2FUsers%2Fsomeone%2Fdrifty-config%2F<encoded>%0A<encoded>",
					"java.nio.file.InvalidPathException%3A%20drifty-<encoded>",
					"FileSystemException: C:\\Users\\someone\\drifty-config\\<windows>: The filename, directory name, or volume label syntax is incorrect",
					"FileSystemException: drifty-<windows>: Access is denied" }
	)
	void aKeyWithAnotherSlashIsNotShown(String message) {
		String key = "ProdKey/aB3daB3daB3daB3daB3daB3d+aB3daB3daB3daB3daB3daB3daB3d/aB3d";

		var thrown = PklConfigLoader.withoutKeys(
				new PklException(
						message.replace(
								"<encoded>",
								URLEncoder.encode(key, StandardCharsets.UTF_8)
						).replace("<windows>", key.replace('/', '\\'))
				)
		);

		assertThat(thrown).message()
				.contains("drifty-(not shown)")
				.doesNotContain("ProdKey", "aB3d");
	}

	/** A key may have the one shape, and end in the other. */
	@ParameterizedTest
	@ValueSource(
			strings = {
					"com/e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855/config",
					"com/organization/infrastructure/github/templates=" }
	)
	void whatOnlyResemblesAPathIsNotShown(String path) {
		var thrown = new PklException(
				"1 | amends \"https://ci.example." + path + "\""
		);

		assertThat(PklConfigLoader.withoutKeys(thrown))
				.hasMessage("1 | amends \"https://ci.example.(not shown)");
	}

	@Test
	void anExceptionBelowAKeyIsShown() {
		var thrown = new PklException(
				"aB3d".repeat(10) + "\nIOException: File name too long"
		);

		assertThat(PklConfigLoader.withoutKeys(thrown))
				.hasMessage("(not shown)\nIOException: File name too long");
	}

	/** What a run prints that cannot load the config. */
	private static String failure(Path config, Pasted key) {
		String printed = stackTrace(
				catchThrowable(() -> PklConfigLoader.load(config))
		);
		assertThat(leaks(printed, key)).as(key.format()).isEmpty();
		return printed;
	}

	/** Every line of the key, and any part of one long enough to be missed. */
	private static List<String> leaks(String text, Pasted key) {
		var parts = new ArrayList<String>();
		for (String line : key.secret()) {
			parts.add(line);
			for (int at = 0; at + 12 <= line.length(); at++) {
				parts.add(line.substring(at, at + 12));
			}
		}
		return parts.stream().filter(text::contains).toList();
	}

	private static Path config(
			Path dir,
			String form,
			Pasted key,
			boolean template
	) throws IOException {
		String entry = entry(form, key);
		return template ? template(dir, entry) : inline(dir, entry);
	}

	private static String entry(String form, Pasted key) {
		return form.replace("<public>", PUBLIC_KEY)
				.replace("<file>", key.file("\\n"))
				.replace(
						"<unfinished>",
						key.file("\\n").replaceFirst("-----END.*", "")
				)
				.replace("<body>", key.body("\\n"))
				.replace("<joined>", key.body(""))
				.replace("<lines>", key.file("\n"))
				.replace("<bodyLines>", key.body("\n"))
				.replace("<last>", key.lastLine());
	}

	private static Path inline(Path dir, String entry) throws IOException {
		return write(
				dir,
				"""
						users { ["owner"] { repositories { new { name = "repo"; deployKeys { new { %s } } } } } }
						"""
						.formatted(entry)
		);
	}

	private static Path template(Path dir, String entry) throws IOException {
		return write(dir, """
				local defaultRepo: Repository = new {
				  deployKeys {
				    new {
				%s
				    }
				  }
				}
				users {
				  ["owner"] {
				    repositories {
				      (defaultRepo) { name = "repo" }
				    }
				  }
				}
				""".formatted(entry));
	}

	private static Path write(Path dir, String body) throws IOException {
		return Files.writeString(
				dir.resolve("drifty.pkl"),
				"amends \"%s\"\n%s".formatted(
						Path.of("config/drifty.pkl").toAbsolutePath().toUri(),
						body
				)
		);
	}

	private static String stackTrace(Throwable thrown) {
		var text = new StringWriter();
		thrown.printStackTrace(new PrintWriter(text, true));
		return text.toString();
	}

	/**
	 * Random bytes, since only the shape counts. A length that is one more than
	 * a multiple of three ends the last line, which is short, in "==". Two
	 * slashes would make that line a comment, and the config might load. One at
	 * the start does the same behind the slash of an import, which Pkl then
	 * fails to read without saying where.
	 */
	private static Pasted pem(String label, int length, int width) {
		var body = lines(random(length), width);
		var file = new ArrayList<>(body);
		file.addFirst("-----BEGIN " + label + "-----");
		file.addLast("-----END " + label + "-----");
		return new Pasted(label, file, body);
	}

	private static Pasted putty(int width) {
		var body = lines(random(151), width);
		var file = new ArrayList<>(
				List.of(
						"PuTTY-User-Key-File-3: ssh-rsa",
						"Encryption: none",
						"Comment: me",
						"Public-Lines: 1",
						"AAAAB3NzaC1yc2E=",
						"Private-Lines: " + body.size()
				)
		);
		file.addAll(body);
		file.add("Private-MAC: " + HexFormat.of().formatHex(random(32)));
		return new Pasted("PuTTY", file, body);
	}

	private static List<String> lines(byte[] key, int width) {
		String text = Base64.getEncoder().encodeToString(key);
		return Stream.iterate(0, at -> at < text.length(), at -> at + width)
				.map(
						at -> text.substring(
								at,
								Math.min(at + width, text.length())
						)
				)
				.toList();
	}

	private static byte[] random(int length) {
		byte[] bytes = new byte[length];
		do {
			RANDOM.nextBytes(bytes);
		} while (("/" + Base64.getEncoder().encodeToString(bytes))
				.contains("//"));
		return bytes;
	}

}
