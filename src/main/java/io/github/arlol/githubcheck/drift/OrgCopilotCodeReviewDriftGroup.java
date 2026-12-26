package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualCopilotCodeReview;
import io.github.arlol.githubcheck.actual.ActualOrgCopilotReviewEffort;
import io.github.arlol.githubcheck.actual.ActualOrgCopilotReviewPolicy;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.CopilotCodeReviewOrgSettingsRequest;
import io.github.arlol.githubcheck.client.CopilotCodeReviewPolicyRequest;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Whether Copilot may review an organization's pull requests, and how
 * thoroughly, each compared when the config declares it. What GitHub does not
 * let the organization change is reported and never sent.
 */
public class OrgCopilotCodeReviewDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private static final String ENABLED = "enabled";
	private static final String EFFORT = "default_review_effort";

	private final Drifty.OrgCopilotCodeReview desired;
	private final @Nullable Reading<ActualOrgCopilotReviewPolicy> policy;
	private final @Nullable Reading<ActualOrgCopilotReviewEffort> effort;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param policy null when the config does not declare it, so nobody asked
	 *               GitHub
	 * @param effort likewise
	 */
	public OrgCopilotCodeReviewDriftGroup(
			Drifty.OrgCopilotCodeReview desired,
			@Nullable Reading<ActualOrgCopilotReviewPolicy> policy,
			@Nullable Reading<ActualOrgCopilotReviewEffort> effort,
			GitHubClient client,
			String org
	) {
		this.desired = desired;
		this.policy = policy;
		this.effort = effort;
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_COPILOT_CODE_REVIEW;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var fixes = new ArrayList<DriftFix>();
		Boolean enabled = desired.enabled;
		if (enabled != null && policy != null) {
			fixes.addAll(
					policy.fold(
							has -> comparePolicy(enabled, has),
							reason -> unavailable(ENABLED, enabled, reason)
					)
			);
		}
		String wanted = desired.defaultReviewEffort;
		if (wanted != null && effort != null) {
			fixes.addAll(
					effort.fold(
							has -> compareEffort(wanted, has),
							reason -> unavailable(EFFORT, wanted, reason)
					)
			);
		}
		return fixes;
	}

	private List<DriftFix> compareEffort(
			String wanted,
			ActualOrgCopilotReviewEffort has
	) {
		Setting<Object, ActualOrgCopilotReviewEffort> row;
		if (!has.editable()) {
			row = Setting.unavailable(
					EFFORT,
					wanted,
					ActualCopilotCodeReview.INHERIT.equals(wanted)
							? ActualOrgCopilotReviewEffort::configured
							: ActualOrgCopilotReviewEffort::effective,
					notEditable(has.effective(), has.managedBy())
			);
		} else if (!has.offers(wanted)) {
			row = Setting.unavailable(
					EFFORT,
					wanted,
					ActualOrgCopilotReviewEffort::configured,
					"GitHub offers this organization only "
							+ String.join(", ", has.available())
			);
		} else {
			row = Setting.of(
					EFFORT,
					wanted,
					ActualOrgCopilotReviewEffort::configured,
					_ -> {
					}
			);
		}
		return write(
				has,
				row,
				() -> ActualTypes.copilotReviewEffort(
						client.updateOrgCopilotCodeReviewSettings(
								org,
								new CopilotCodeReviewOrgSettingsRequest(wanted)
						)
				)
		);
	}

	private List<DriftFix> comparePolicy(
			boolean enabled,
			ActualOrgCopilotReviewPolicy has
	) {
		return write(
				has,
				has.editable() ? Setting.of(
						ENABLED,
						enabled,
						OrgCopilotCodeReviewDriftGroup::own,
						_ -> {
						}
				)
						: Setting.unavailable(
								ENABLED,
								enabled,
								ActualOrgCopilotReviewPolicy::effective,
								notEditable(has.effective(), has.managedBy())
						),
				() -> {
					client.updateOrgCopilotCodeReviewPolicy(
							org,
							new CopilotCodeReviewPolicyRequest(
									CopilotCodeReviewPolicyRequest.State
											.of(enabled)
							)
					);
					return ActualTypes.copilotReviewPolicy(
							client.getOrgCopilotCodeReviewPolicy(org)
					);
				}
		);
	}

	/**
	 * The organization's own value, or a text, which equals no declared value,
	 * where another one or nobody's applies.
	 */
	private static @Nullable Object own(ActualOrgCopilotReviewPolicy has) {
		if (has.configured() == null) {
			return "not set, so " + has.effective();
		}
		return Objects.equals(has.configured(), has.effective())
				? has.configured()
				: has.configured() + ", but " + has.effective() + " applies";
	}

	private static String notEditable(
			@Nullable Object effective,
			@Nullable String managedBy
	) {
		return "GitHub has " + effective
				+ ", and the organization cannot change it"
				+ (managedBy == null ? ""
						: " (managed by the " + managedBy + ")");
	}

	/** One setting and its own request, which needs nothing from the row. */
	private static <A> List<DriftFix> write(
			A has,
			Setting<Object, A> row,
			Supplier<A> send
	) {
		return new SettingTable<>(
				Object::new,
				_ -> send.get(),
				has,
				List.of(row)
		).detect();
	}

	private static List<DriftFix> unavailable(
			String path,
			Object wanted,
			String reason
	) {
		return List.of(
				DriftFix.reported(
						new DriftItem.Unavailable(path, wanted, reason),
						reason
				)
		);
	}

}
