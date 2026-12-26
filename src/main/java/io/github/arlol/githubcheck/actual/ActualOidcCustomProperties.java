package io.github.arlol.githubcheck.actual;

import java.util.List;

/**
 * The custom properties in the OIDC tokens of an organization's workflows.
 *
 * @param inherited those the enterprise includes, which are not the
 *                  organization's to change
 */
public record ActualOidcCustomProperties(
		List<String> own,
		List<String> inherited
) {

	public ActualOidcCustomProperties {
		own = List.copyOf(own);
		inherited = List.copyOf(inherited);
	}

}
