package io.github.arlol.githubcheck.drift;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.arlol.githubcheck.client.RepoRef;

class TopicsDriftGroupTest {

	private static TopicsDriftGroup group(
			List<String> desired,
			List<String> actual
	) {
		return new TopicsDriftGroup(
				desired,
				actual,
				null,
				new RepoRef("owner", "repo")
		);
	}

	@Test
	void noDrift_topicsMatch() {
		var fixes = group(List.of("java", "maven"), List.of("java", "maven"))
				.detect();
		assertThat(fixes).hasSize(1);
		assertThat(fixes.getFirst().items()).isEmpty();
	}

	@Test
	void detectsMissingTopics() {
		var items = group(List.of("java", "maven"), List.of("java")).detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();
		assertThat(items).hasSize(1);
		assertThat(items.getFirst()).isInstanceOf(DriftItem.SetDrift.class);
		var drift = (DriftItem.SetDrift) items.getFirst();
		assertThat(drift.missing()).hasSize(1);
		assertThat(drift.extra()).isEmpty();
		assertThat(drift.message()).isEqualTo("topics missing: [maven]");
	}

	@Test
	void detectsExtraTopics() {
		var items = group(List.of(), List.of("stale-topic")).detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();
		assertThat(items).hasSize(1);
		assertThat(items.getFirst()).isInstanceOf(DriftItem.SetDrift.class);
		var drift = (DriftItem.SetDrift) items.getFirst();
		assertThat(drift.missing()).isEmpty();
		assertThat(drift.extra()).hasSize(1);
		assertThat(drift.message()).isEqualTo("topics extra: [stale-topic]");
	}

	/** GitHub saves a topic in lower case. */
	@Test
	void anotherCaseIsTheSameTopic() {
		assertThat(group(List.of("Java"), List.of("java", "maven")).detect())
				.flatExtracting(DriftFix::items)
				.extracting(DriftItem::message)
				.containsExactly("topics extra: [maven]");
	}

}
