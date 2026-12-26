package io.github.arlol.githubcheck;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class RegistryAddressTest {

	@ParameterizedTest
	@CsvSource(
		{ "https://bot:hunter2@x.example/a, https://***@x.example/a",
				"https://hunter2@x.example, https://***@x.example",
				"bot:hunter2@x.example, ***@x.example",
				"//bot:hunter2@x.example, //***@x.example",
				"https:/bot:hunter2@x.example, ***@x.example",
				"https://bot:hunter2/x@x.example, https://***@x.example",
				"https://bot:hunter2#1@x.example, https://***@x.example",
				"https://bot:hunter2?1@x.example, https://***@x.example",
				"https://bot:1/hunter2@x.example, https://***@x.example",
				"https://hunter2/x@x.example, https://***@x.example",
				"https://bot:hunter2/@x.example, https://***@x.example",
				"bot:hunter2/@x.example, ***@x.example",
				"https://bot:h@unter2/x@x.example, https://***@x.example",
				"https://bot:hunter2@x.example/@scope, https://***@x.example/@scope",
				"https://bot:hunter2@x.example:8443/feed@Local, https://***@x.example:8443/feed@Local",
				"https://***@x.example, https://***@x.example" }
	)
	void aLoginIsNotShown(String url, String shown) {
		assertThat(RegistryAddress.hasLogin(url)).isTrue();
		assertThat(RegistryAddress.withoutLogin(url)).isEqualTo(shown);
		assertThat(RegistryAddress.hasLogin(shown)).isTrue();
		assertThat(RegistryAddress.withoutLogin(shown)).isEqualTo(shown);
	}

	@ParameterizedTest
	@ValueSource(
			strings = { "https://x.example", "https://nexus:8081/@scope/a",
					"https://[::1]:80/feed@Local", "x.example:5000/team",
					"https://pkgs.dev.azure.com/org/_packaging/feed@Local/nuget/v3/index.json",
					"https://x.example/?mail=a@b.example", "", "no address" }
	)
	void anotherAtIsNoLogin(String url) {
		assertThat(RegistryAddress.hasLogin(url)).isFalse();
		assertThat(RegistryAddress.withoutLogin(url)).isEqualTo(url);
	}

}
