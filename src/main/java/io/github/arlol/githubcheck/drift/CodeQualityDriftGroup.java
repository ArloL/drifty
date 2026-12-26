package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualCodeQuality;
import io.github.arlol.githubcheck.client.CodeQualitySetupRequest;
import io.github.arlol.githubcheck.client.CodeScanningDefaultSetupResponse;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * GitHub Code Quality, and how it runs, compared field by field where the
 * config declares one.
 * <p>
 * How it runs is compared only while it is on, and a fix switches it on only
 * where the config says so, since it costs money. Like
 * {@link CodeScanningDefaultSetupDriftGroup}, everything goes out in one
 * request that is not taken apart: the scan would run on GitHub's runner
 * instead of the declared one, and a second request meets the 409 of the change
 * the first started.
 */
public class CodeQualityDriftGroup extends DriftGroup<Drifty.GroupName> {

	private static final String ENABLED = "enabled";

	private final Drifty.CodeQuality desired;
	private final @Nullable ActualCodeQuality actual;
	private final GitHubClient client;
	private final RepoRef ref;

	/** @param actual null when the config declares none of the fields */
	public CodeQualityDriftGroup(
			Drifty.CodeQuality desired,
			@Nullable ActualCodeQuality actual,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.actual = actual;
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.CODE_QUALITY;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (actual == null) {
			return List.of();
		}
		if (!actual.knownState()) {
			String reason = "GitHub reports the state " + actual.state()
					+ ", which drifty does not know";
			return List.of(
					DriftFix.reported(
							new DriftItem.OutOfReach(ENABLED, reason),
							reason
					)
			);
		}
		List<DriftItem> items = drift(actual);
		String unavailable = actual.unavailable();
		if (unavailable != null && !items.isEmpty()) {
			return List.of(
					DriftFix.reported(
							new DriftItem.Unavailable(
									ENABLED,
									true,
									unavailable
							),
							unavailable
					)
			);
		}
		return List.of(
				new DriftFix(items, () -> send(request(actual, items), items))
		);
	}

	private List<DriftItem> drift(ActualCodeQuality from) {
		Boolean enabled = desired.enabled;
		if (enabled != null && enabled != from.on()) {
			return List.of(
					new DriftItem.FieldMismatch(ENABLED, enabled, from.on())
			);
		}
		if (!from.on()) {
			return List.of();
		}
		var items = new ArrayList<DriftItem>();
		compareDeclared(
				items,
				"runner_type",
				desired.runnerType,
				from.runnerType()
		);
		compareDeclared(
				items,
				"runner_label",
				desired.runnerLabel,
				from.runnerLabel()
		);
		compareDeclared(
				items,
				"ai_findings",
				desired.aiFindings,
				from.aiFindings()
		);
		return items;
	}

	private static void compareDeclared(
			List<DriftItem> items,
			String path,
			@Nullable Object wanted,
			@Nullable String got
	) {
		if (wanted != null && !wanted.toString().equals(got)) {
			items.add(
					new DriftItem.FieldMismatch(path, wanted.toString(), got)
			);
		}
	}

	/**
	 * What differs, the runner's type and label together. Switching it on takes
	 * everything the config declares, and switching it off nothing else.
	 */
	private CodeQualitySetupRequest request(
			ActualCodeQuality from,
			List<DriftItem> items
	) {
		boolean switched = differs(items, ENABLED);
		if (switched && from.on()) {
			return new CodeQualitySetupRequest(
					CodeScanningDefaultSetupResponse.State.NOT_CONFIGURED,
					null,
					null,
					null
			);
		}
		boolean runner = switched || differs(items, "runner_");
		boolean findings = switched || differs(items, "ai_findings");
		return new CodeQualitySetupRequest(
				switched ? CodeScanningDefaultSetupResponse.State.CONFIGURED
						: null,
				runner ? PklTypes.runnerType(desired.runnerType) : null,
				runner ? desired.runnerLabel : null,
				findings ? PklTypes.codeQualityAiFindings(desired.aiFindings)
						: null
		);
	}

	private static boolean differs(List<DriftItem> items, String path) {
		return items.stream().anyMatch(item -> item.path().startsWith(path));
	}

	/**
	 * A change GitHub applies with a run of its own is not there yet, so only
	 * one it says it has made is read again.
	 */
	private FixResult send(
			CodeQualitySetupRequest request,
			List<DriftItem> items
	) {
		if (!client.updateCodeQualitySetup(ref, request)) {
			return FixResult.success();
		}
		ActualCodeQuality after = ActualTypes
				.codeQuality(client.getCodeQualitySetup(ref));
		var left = drift(after);
		if (left.isEmpty()) {
			return FixResult.success();
		}
		Set<String> paths = left.stream()
				.map(DriftItem::path)
				.collect(Collectors.toSet());
		String reason = "GitHub accepted the change but did not apply it: "
				+ left.stream()
						.map(DriftItem::message)
						.collect(Collectors.joining(", "));
		return new FixResult(
				items.stream()
						.filter(
								item -> paths.contains(item.path())
										|| item.path().equals(ENABLED)
						)
						.map(item -> new FixResult.Unfixed(item, reason))
						.toList()
		);
	}

}
