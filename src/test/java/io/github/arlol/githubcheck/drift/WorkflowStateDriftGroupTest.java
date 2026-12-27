package io.github.arlol.githubcheck.drift;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.findAll;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.CheckResult;
import io.github.arlol.githubcheck.actual.ActualWorkflow;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.WorkflowState;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

@ExtendWith(LoopbackWireMock.class)
class WorkflowStateDriftGroupTest {

	private static final String WORKFLOWS = "/repos/owner/repo/actions/workflows/";

	private GitHubClient client;

	@BeforeEach
	void setUp(WireMockRuntimeInfo wm) {
		client = new GitHubClient(wm.getHttpBaseUrl(), "test-token");
		stubFor(any(anyUrl()).willReturn(aResponse().withStatus(204)));
	}

	private WorkflowStateDriftGroup group(
			List<String> disabled,
			ActualWorkflow... actual
	) {
		return new WorkflowStateDriftGroup(
				disabled,
				List.of(actual),
				client,
				new RepoRef("owner", "repo")
		);
	}

	private static List<String> messages(List<DriftFix> fixes) {
		return fixes.stream()
				.flatMap(fix -> fix.items().stream())
				.map(DriftItem::message)
				.toList();
	}

	private static List<String> preview(WorkflowStateDriftGroup group) {
		return DriftFixer.fixPreview(Map.of(group, group.detect()));
	}

	@Test
	void runningWorkflows_areNoDrift() {
		var group = group(
				List.of(),
				new ActualWorkflow(1, "main.yaml", WorkflowState.ACTIVE)
		);

		assertThat(group.detect()).isEmpty();
		assertThat(group.name()).isEqualTo(Drifty.GroupName.WORKFLOW_STATE);
	}

	@Test
	void pausedForInactivity_isEnabled() {
		var group = group(
				List.of(),
				new ActualWorkflow(
						7,
						"nightly.yaml",
						WorkflowState.DISABLED_INACTIVITY
				)
		);

		var fixes = group.detect();

		assertThat(messages(fixes)).containsExactly(
				"workflow_state.nightly.yaml: want=active got=disabled by GitHub for inactivity"
		);
		assertThat(preview(group)).containsExactly("workflow_state");
		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		assertThat(sent()).containsExactly("PUT " + WORKFLOWS + "7/enable");
	}

	/**
	 * GitHub switches a public fork's scheduled workflows off when the fork is
	 * made: nobody there ever switched them on.
	 */
	@Test
	void aForksWorkflows_areNoDrift() {
		assertThat(
				group(
						List.of(),
						new ActualWorkflow(
								7,
								"nightly.yaml",
								WorkflowState.DISABLED_FORK
						)
				).detect()
		).isEmpty();
	}

	@Test
	void switchedOffByHand_isReportedAndLeftAlone() {
		var group = group(
				List.of(),
				new ActualWorkflow(
						7,
						"deploy.yaml",
						WorkflowState.DISABLED_MANUALLY
				)
		);

		var fixes = group.detect();

		assertThat(messages(fixes)).containsExactly(
				"workflow_state.deploy.yaml: want=active got=disabled by hand (left alone by --fix)"
		);
		assertThat(preview(group)).isEmpty();
		assertThat(fixes.getFirst().fix().execute().unfixedItems())
				.singleElement()
				.satisfies(it -> {
					assertThat(it.isLeftAlone()).isTrue();
					assertThat(it.reason()).contains("disabledWorkflows");
				});
		assertThat(sent()).isEmpty();
	}

	@Test
	void namedButRunning_isDisabled() {
		var group = group(
				List.of("legacy.yml"),
				new ActualWorkflow(9, "legacy.yml", WorkflowState.ACTIVE)
		);

		var fixes = group.detect();

		assertThat(messages(fixes)).containsExactly(
				"workflow_state.legacy.yml: want=disabled got=active"
		);
		assertThat(preview(group)).containsExactly("workflow_state");
		assertThat(fixes.getFirst().fix().execute().unfixedItems()).isEmpty();
		assertThat(sent()).containsExactly("PUT " + WORKFLOWS + "9/disable");
	}

	/** Off is off, whoever switched it off. */
	@Test
	void namedAndOff_isNoDriftWhateverSwitchedItOff() {
		for (WorkflowState state : List.of(
				WorkflowState.DISABLED_MANUALLY,
				WorkflowState.DISABLED_INACTIVITY,
				WorkflowState.DISABLED_FORK
		)) {
			assertThat(
					group(
							List.of("legacy.yml"),
							new ActualWorkflow(9, "legacy.yml", state)
					).detect()
			).as(state.name()).isEmpty();
		}
	}

	@Test
	void namedButNotThere_isReportedOnce() {
		var group = group(
				List.of("gone.yaml", "gone.yaml"),
				new ActualWorkflow(1, "main.yaml", WorkflowState.ACTIVE)
		);

		var fixes = group.detect();

		assertThat(messages(fixes))
				.containsExactly("workflow_state.gone.yaml: missing");
		assertThat(preview(group)).isEmpty();
		assertThat(fixes.getFirst().fix().execute().unfixedItems())
				.singleElement()
				.extracting(FixResult.Unfixed::outcome)
				.isEqualTo(CheckResult.Outcome.FAILED);
		assertThat(sent()).isEmpty();
	}

	/**
	 * Applies what {@code --fix} sent to the workflows it was sent for and
	 * compares again. Every state against both wishes: what the first run
	 * offered to fix has to be gone, and what it only reported has to be all
	 * that is left.
	 */
	@Test
	void aSecondRunFindsOnlyWhatTheFirstLeftAlone() {
		var actual = new ArrayList<ActualWorkflow>();
		var disabled = new ArrayList<String>();
		long id = 1;
		for (WorkflowState state : WorkflowState.values()) {
			if (state == WorkflowState.DELETED) {
				continue; // ActualTypes drops it before it reaches a group
			}
			actual.add(new ActualWorkflow(id++, state + "-on.yaml", state));
			actual.add(new ActualWorkflow(id++, state + "-off.yaml", state));
			disabled.add(state + "-off.yaml");
		}
		var first = group(disabled, actual.toArray(ActualWorkflow[]::new));

		DriftFixer.applyFixes(Map.of(first, first.detect()));

		var requests = sent();
		assertThat(requests).hasSize(2);
		var after = actual.stream().map(workflow -> {
			String url = "PUT " + WORKFLOWS + workflow.id();
			WorkflowState state = workflow.state();
			if (requests.contains(url + "/enable")) {
				state = WorkflowState.ACTIVE;
			} else if (requests.contains(url + "/disable")) {
				state = WorkflowState.DISABLED_MANUALLY;
			}
			return new ActualWorkflow(
					workflow.id(),
					workflow.fileName(),
					state
			);
		}).toArray(ActualWorkflow[]::new);
		var second = group(disabled, after);

		assertThat(preview(second)).isEmpty();
		assertThat(messages(second.detect())).containsExactly(
				"workflow_state.DISABLED_MANUALLY-on.yaml: want=active got=disabled by hand (left alone by --fix)"
		);
	}

	private static List<String> sent() {
		return findAll(anyRequestedFor(anyUrl())).stream()
				.filter(request -> request.getMethod() != RequestMethod.GET)
				.map(request -> request.getMethod() + " " + request.getUrl())
				.toList();
	}

}
