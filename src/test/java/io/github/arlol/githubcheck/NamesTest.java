package io.github.arlol.githubcheck;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

class NamesTest {

	@Test
	void aNameIsFoundInAnyCaseAndKeepsItsSpelling() {
		assertThat(Names.same("Alice", "alice")).isTrue();
		assertThat(Names.same(null, "alice")).isFalse();
		assertThat(Names.same(null, null)).isTrue();
		assertThat(Names.map(new TreeMap<>(Map.of("Alice", 1))).get("aLICE"))
				.isEqualTo(1);
		assertThat(Names.set(List.of("Alice"))).containsExactly("Alice");
		assertThat(Names.set(List.of("Alice")).contains("alice")).isTrue();
		assertThat(Names.without(List.of("Bob", "Alice"), List.of("alice")))
				.containsExactly("Bob");
	}

	@Test
	void theTurkishDotlessIIsNoI() {
		assertThat(Names.same("haz\u0131r", "hazir")).isFalse();
		assertThat(Names.map(Map.of("haz\u0131r", 1)))
				.doesNotContainKey("hazir");
	}

	@Test
	void aLabelsOrRulesetsNameIsFoldedAsGitHubDoesOnACreate() {
		for (String same : List
				.of("Café", "cafe", "CAFÉ", "Cafe\u0301", " café ")) {
			assertThat(Names.folded(same)).isEqualTo("cafe");
		}
		assertThat(Names.folded("STRASSE")).isEqualTo(Names.folded("straße"))
				.isEqualTo(Names.folded("STRA\u1E9EE"));
		assertThat(Names.folded("HAZ\u0130R")).isNotEqualTo("hazir");
		assertThat(Names.folded("í")).isEqualTo("i");
		assertThat(Names.folded("Ж")).isEqualTo("ж");
		assertThat(Names.folded("й")).isEqualTo(Names.folded("и\u0306"))
				.isNotEqualTo(Names.folded("и"));
	}

	@Test
	void aFoldedMatchNeverTakesWhatAnotherNameSpellsOut() {
		assertThat(
				Names.matchFolded(
						List.of("cafe", "Café", "tea"),
						List.of("CAFE", "Café", "coffee"),
						name -> name
				)
		).containsOnly(Map.entry("cafe", "CAFE"), Map.entry("Café", "Café"));
		assertThat(
				Names.matchFolded(
						List.of("cafe", "Café"),
						List.of("Café"),
						name -> name
				)
		).containsOnly(Map.entry("Café", "Café"));
	}

}
