package io.github.arlol.githubcheck.drift;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.testsupport.Desired;

class AdvancedSecurityDriftGroupTest {

	@Test
	void noDriftWhenMatches() {
		var desired = Desired.repository("repo").withAdvancedSecurity(true);
		var group = new AdvancedSecurityDriftGroup(
				desired.advancedSecurity,
				null,
				false,
				true,
				null,
				new RepoRef("owner", "repo")
		);

		var fixes = group.detect();
		assertThat(fixes).hasSize(1);
		assertThat(fixes.getFirst().items()).isEmpty();
	}

	@Test
	void detectsDrift() {
		var desired = Desired.repository("repo").withAdvancedSecurity(true);
		var group = new AdvancedSecurityDriftGroup(
				desired.advancedSecurity,
				null,
				false,
				false,
				null,
				new RepoRef("owner", "repo")
		);

		var items = group.detect()
				.stream()
				.flatMap(f -> f.items().stream())
				.toList();

		assertThat(items).hasSize(1);
		assertThat(items.getFirst())
				.isInstanceOf(DriftItem.FieldMismatch.class);
		assertThat(items.getFirst().message())
				.isEqualTo("advanced_security.enabled: want=true got=false");
	}

}
