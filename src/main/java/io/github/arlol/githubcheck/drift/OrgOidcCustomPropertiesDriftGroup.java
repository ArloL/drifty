package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

import io.github.arlol.githubcheck.actual.ActualOidcCustomProperties;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Which custom properties the OIDC tokens of an organization's workflows carry,
 * compared when the config declares them. One it does not name is reported and
 * left alone: a cloud's trust policy may ask for it, and without it the login
 * fails.
 */
public class OrgOidcCustomPropertiesDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private static final String LEFT_ALONE = "drifty does not take a property out of the token: a cloud login that asks for it would fail";

	private final @Nullable List<String> desired;
	private final @Nullable Reading<ActualOidcCustomProperties> actual;
	private final GitHubClient client;
	private final String org;

	/** @param actual null when {@code desired} is: nobody asked GitHub */
	public OrgOidcCustomPropertiesDriftGroup(
			@Nullable List<String> desired,
			@Nullable Reading<ActualOidcCustomProperties> actual,
			GitHubClient client,
			String org
	) {
		this.desired = desired == null ? null : List.copyOf(desired);
		this.actual = actual;
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_OIDC_CUSTOM_PROPERTIES;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var wanted = desired;
		if (wanted == null || actual == null) {
			return List.of();
		}
		return actual.fold(
				got -> compare(wanted, got),
				reason -> List.of(
						DriftFix.reported(
								new DriftItem.Unavailable("", wanted, reason),
								reason
						)
				)
		);
	}

	private List<DriftFix> compare(
			List<String> wanted,
			ActualOidcCustomProperties got
	) {
		var fixes = new ArrayList<DriftFix>();
		for (String property : wanted) {
			if (!got.own().contains(property)
					&& !got.inherited().contains(property)) {
				fixes.add(
						new DriftFix(
								new DriftItem.SectionMissing(property),
								() -> {
									client.addOrgOidcCustomProperty(
											org,
											property
									);
									return FixResult.success();
								}
						)
				);
			}
		}
		for (String property : got.own()) {
			if (!wanted.contains(property)) {
				fixes.add(
						DriftFix.reported(
								new DriftItem.SectionExtra(property),
								LEFT_ALONE
						)
				);
			}
		}
		return fixes;
	}

}
