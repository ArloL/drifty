package io.github.arlol.githubcheck.client;

/**
 * A repository setting REST does not have. Each is read as an aliased selection
 * of its own and written with the mutation {@code updateRepository}, whose
 * input spells the field the same way.
 */
public enum GraphQlSetting {

	ISSUE_CREATION_POLICY("ic", "issueCreationPolicy"),
	SPONSORSHIPS("sp", "hasSponsorshipsEnabled");

	private final String alias;
	private final String field;

	GraphQlSetting(String alias, String field) {
		this.alias = alias;
		this.field = field;
	}

	String alias() {
		return alias;
	}

	String field() {
		return field;
	}

}
