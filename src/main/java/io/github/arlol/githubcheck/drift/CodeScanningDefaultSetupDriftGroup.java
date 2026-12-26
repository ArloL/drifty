package io.github.arlol.githubcheck.drift;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualCodeScanningDefaultSetupOptions;
import io.github.arlol.githubcheck.client.CodeScanningDefaultSetupRequest;
import io.github.arlol.githubcheck.client.CodeScanningDefaultSetupResponse;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Code scanning default setup, and how it runs, each where the config says so.
 * The options say nothing about whether it runs, so without that they are
 * compared while GitHub has it on.
 * <p>
 * Everything goes out in one request that is not taken apart when GitHub
 * refuses it: switched on without the runner the config names, the scan would
 * run on GitHub's instead. GitHub may answer 202 and apply the change with a
 * run of its own, so there is nothing to confirm it with right away.
 */
public class CodeScanningDefaultSetupDriftGroup
		extends DriftGroup<Drifty.GroupName> {

	private final @Nullable Boolean desired;
	private final Drifty.RepositoryCodeScanningDefaultSetupOptions options;
	private final @Nullable Boolean actual;
	private final @Nullable ActualCodeScanningDefaultSetupOptions actualOptions;
	private final GitHubClient client;
	private final String owner;
	private final String repo;

	public CodeScanningDefaultSetupDriftGroup(
			@Nullable Boolean desired,
			Drifty.RepositoryCodeScanningDefaultSetupOptions options,
			@Nullable Boolean actual,
			@Nullable ActualCodeScanningDefaultSetupOptions actualOptions,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.options = options;
		this.actual = actual;
		this.actualOptions = actualOptions;
		this.client = client;
		this.owner = ref.owner();
		this.repo = ref.name();
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.CODE_SCANNING_DEFAULT_SETUP;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (desired != null && !desired.equals(actual)) {
			boolean wanted = desired;
			return List.of(
					new DriftFix(
							compare("enabled", wanted, actual),
							() -> send(
									wanted ? request(true, true, true)
											: new CodeScanningDefaultSetupRequest(
													CodeScanningDefaultSetupResponse.State.NOT_CONFIGURED
											)
							)
					)
			);
		}
		// GitHub has options only while default setup is on.
		if (actualOptions == null) {
			return List.of();
		}
		var suite = declared(
				"query_suite",
				options.querySuite,
				actualOptions.querySuite()
		);
		var threats = declared(
				"threat_model",
				options.threatModel,
				actualOptions.threatModel()
		);
		var runner = new ArrayList<>(
				declared(
						"runner_type",
						options.runnerType,
						actualOptions.runnerType()
				)
		);
		runner.addAll(
				declared(
						"runner_label",
						options.runnerLabel,
						actualOptions.runnerLabel()
				)
		);
		var items = new ArrayList<DriftItem>(suite);
		items.addAll(threats);
		items.addAll(runner);
		return List.of(
				new DriftFix(
						items,
						() -> send(
								request(
										!suite.isEmpty(),
										!threats.isEmpty(),
										!runner.isEmpty()
								)
						)
				)
		);
	}

	private List<DriftItem> declared(
			String path,
			@Nullable Object wanted,
			@Nullable String got
	) {
		String want = Objects.toString(wanted, null);
		return want == null || want.equals(got) ? List.of()
				: List.of(new DriftItem.FieldMismatch(path, want, got));
	}

	/** Of what is asked for, only what the config declares. */
	private CodeScanningDefaultSetupRequest request(
			boolean suite,
			boolean threats,
			boolean runner
	) {
		return new CodeScanningDefaultSetupRequest(
				CodeScanningDefaultSetupResponse.State.CONFIGURED,
				suite ? PklTypes.querySuite(options.querySuite) : null,
				threats ? PklTypes.threatModel(options.threatModel) : null,
				runner ? PklTypes.runnerType(options.runnerType) : null,
				runner ? options.runnerLabel : null
		);
	}

	private FixResult send(CodeScanningDefaultSetupRequest request) {
		client.updateCodeScanningDefaultSetup(owner, repo, request);
		return FixResult.success();
	}

}
