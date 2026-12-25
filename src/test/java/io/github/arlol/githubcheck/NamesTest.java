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

}
