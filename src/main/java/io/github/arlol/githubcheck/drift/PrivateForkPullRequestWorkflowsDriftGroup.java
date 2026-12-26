package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualPrivateForkPullRequestWorkflows;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.PrivateForkPullRequestWorkflows;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.drift.SettingTable.Setting;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * What pull requests from a fork may do with the workflows of a private or
 * internal repository, compared field by field where the config declares one.
 * <p>
 * Switching workflows off clears the other three on GitHub, whatever the PUT
 * says of them, so switching them on starts without approval unless the config
 * asks for it. For the same reason only {@code runWorkflows} is compared where
 * the config or, if that leaves it unset, GitHub has them off. The PUT answers
 * without a body, so the settings are read again to see what was applied.
 */
public class PrivateForkPullRequestWorkflowsDriftGroup
		extends DriftGroup<Drifty.GroupName> {

	private static final String SEND_WRITE_TOKENS = "send_write_tokens";
	private static final String SEND_SECRETS = "send_secrets_and_variables";
	private static final String REQUIRE_APPROVAL = "require_approval";

	private final Drifty.PrivateForkPullRequestWorkflows desired;
	private final @Nullable ActualPrivateForkPullRequestWorkflows actual;
	private final @Nullable String unavailable;
	private final GitHubClient client;
	private final RepoRef ref;

	/**
	 * @param actual      null when nobody asked GitHub, because the config
	 *                    declares none of the fields or the repository cannot
	 *                    have them
	 * @param unavailable why the repository cannot have them, or null
	 */
	public PrivateForkPullRequestWorkflowsDriftGroup(
			Drifty.PrivateForkPullRequestWorkflows desired,
			@Nullable ActualPrivateForkPullRequestWorkflows actual,
			@Nullable String unavailable,
			GitHubClient client,
			RepoRef ref
	) {
		this.desired = desired;
		this.actual = actual;
		this.unavailable = unavailable;
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.PRIVATE_FORK_PULL_REQUEST_WORKFLOWS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (unavailable != null) {
			return unavailable(unavailable);
		}
		if (actual == null
				|| desired.runWorkflows == null && !actual.runWorkflows()) {
			return List.of();
		}
		var rows = rows();
		var fixes = new ArrayList<DriftFix>();
		String undeclared = undeclared(actual);
		if (undeclared != null) {
			var refused = rows.stream()
					.filter(row -> row.drifted(actual) && givesForksMore(row))
					.toList();
			rows.removeAll(refused);
			fixes.add(refused(refused, actual, undeclared));
		}
		// When GitHub refuses the whole request the table retries field by
		// field, and each retry has to keep what the one before it changed.
		var latest = new AtomicReference<>(actual);
		var table = new SettingTable<>(
				() -> new Workflows(latest.get()),
				workflows -> {
					client.updatePrivateForkPullRequestWorkflows(
							ref,
							workflows.request()
					);
					latest.set(
							ActualTypes.privateForkPullRequestWorkflows(
									client.getPrivateForkPullRequestWorkflows(
											ref
									)
							)
					);
					return latest.get();
				},
				actual,
				rows
		);
		// Retried on its own, a field that gives forks more would be applied
		// without the approval GitHub has just refused. One that takes
		// something away has nothing to wait for.
		fixes.addAll(table.detectAllOrOnly(row -> !givesForksMore(row)));
		return fixes;
	}

	/**
	 * A public repository gives pull requests from forks a read-only token and
	 * no secrets, so a config that wants either off has what it wants.
	 */
	private List<DriftFix> unavailable(String reason) {
		return List.of(
				DriftFix.reported(
						rows().stream()
								.filter(
										row -> !(isRight(row) && Boolean.FALSE
												.equals(row.wanted()))
								)
								.<DriftItem>map(
										row -> new DriftItem.Unavailable(
												row.path(),
												row.wanted(),
												reason
										)
								)
								.toList(),
						reason
				)
		);
	}

	private static DriftFix refused(
			List<Setting<Workflows, ActualPrivateForkPullRequestWorkflows>> rows,
			ActualPrivateForkPullRequestWorkflows actual,
			String reason
	) {
		return DriftFix.reported(
				rows.stream()
						.<DriftItem>map(
								row -> new DriftItem.FieldMismatch(
										row.path(),
										row.wanted(),
										row.read().apply(actual)
												+ " (left alone by --fix: "
												+ reason + ")"
								)
						)
						.toList(),
				reason
		);
	}

	/**
	 * Why a fix would give forks something nobody reads about in the config, or
	 * null: a right GitHub has on, or a run nobody has to approve.
	 */
	private @Nullable String undeclared(
			ActualPrivateForkPullRequestWorkflows actual
	) {
		boolean starts = startsWorkflows(actual);
		var reasons = new ArrayList<String>();
		String rights = undeclaredRights(actual);
		if (rights != null && (starts || liftsApproval(actual))) {
			reasons.add(
					"GitHub has on what the config leaves unset, and forks would get it: declare "
							+ rights
			);
		}
		if (starts && desired.requireApproval == null) {
			reasons.add(
					"the workflows would run without approval: declare requireApproval"
			);
		}
		return reasons.isEmpty() ? null : String.join("; ", reasons);
	}

	private @Nullable String undeclaredRights(
			ActualPrivateForkPullRequestWorkflows actual
	) {
		var undeclared = new ArrayList<String>();
		if (desired.sendWriteTokens == null && actual.sendWriteTokens()) {
			undeclared.add("sendWriteTokens");
		}
		if (desired.sendSecretsAndVariables == null
				&& actual.sendSecretsAndVariables()) {
			undeclared.add("sendSecretsAndVariables");
		}
		return undeclared.isEmpty() ? null : String.join(", ", undeclared);
	}

	private boolean startsWorkflows(
			ActualPrivateForkPullRequestWorkflows actual
	) {
		return Boolean.TRUE.equals(desired.runWorkflows)
				&& !actual.runWorkflows();
	}

	private boolean liftsApproval(
			ActualPrivateForkPullRequestWorkflows actual
	) {
		return !Boolean.FALSE.equals(desired.runWorkflows)
				&& Boolean.FALSE.equals(desired.requireApproval)
				&& actual.requireApproval();
	}

	/** Whether writing a drifted row gives forks more than they had. */
	private static boolean givesForksMore(Setting<?, ?> row) {
		return Boolean.valueOf(!row.path().equals(REQUIRE_APPROVAL))
				.equals(row.wanted());
	}

	private static boolean isRight(Setting<?, ?> row) {
		return row.path().equals(SEND_WRITE_TOKENS)
				|| row.path().equals(SEND_SECRETS);
	}

	private List<Setting<Workflows, ActualPrivateForkPullRequestWorkflows>> rows() {
		var rows = new ArrayList<Setting<Workflows, ActualPrivateForkPullRequestWorkflows>>();
		Boolean run = desired.runWorkflows;
		if (run != null) {
			rows.add(
					row(
							"run_workflows",
							run,
							ActualPrivateForkPullRequestWorkflows::runWorkflows,
							workflows -> workflows.run = run
					)
			);
			if (!run) {
				return rows;
			}
		}
		Boolean writeTokens = desired.sendWriteTokens;
		if (writeTokens != null) {
			rows.add(
					row(
							SEND_WRITE_TOKENS,
							writeTokens,
							ActualPrivateForkPullRequestWorkflows::sendWriteTokens,
							workflows -> workflows.writeTokens = writeTokens
					)
			);
		}
		Boolean secrets = desired.sendSecretsAndVariables;
		if (secrets != null) {
			rows.add(
					row(
							SEND_SECRETS,
							secrets,
							ActualPrivateForkPullRequestWorkflows::sendSecretsAndVariables,
							workflows -> workflows.secrets = secrets
					)
			);
		}
		Boolean approval = desired.requireApproval;
		if (approval != null) {
			rows.add(
					row(
							REQUIRE_APPROVAL,
							approval,
							ActualPrivateForkPullRequestWorkflows::requireApproval,
							workflows -> workflows.approval = approval
					)
			);
		}
		return rows;
	}

	private static Setting<Workflows, ActualPrivateForkPullRequestWorkflows> row(
			String path,
			Boolean wanted,
			Function<ActualPrivateForkPullRequestWorkflows, @Nullable Object> read,
			Consumer<Workflows> write
	) {
		return Setting.of(path, wanted, read, write);
	}

	/** The settings to PUT, starting from the ones GitHub has. */
	private static final class Workflows {

		private boolean run;
		private boolean writeTokens;
		private boolean secrets;
		private boolean approval;

		private Workflows(ActualPrivateForkPullRequestWorkflows from) {
			run = from.runWorkflows();
			writeTokens = from.sendWriteTokens();
			secrets = from.sendSecretsAndVariables();
			approval = from.requireApproval();
		}

		private PrivateForkPullRequestWorkflows request() {
			return new PrivateForkPullRequestWorkflows(
					run,
					writeTokens,
					secrets,
					approval
			);
		}

	}

}
