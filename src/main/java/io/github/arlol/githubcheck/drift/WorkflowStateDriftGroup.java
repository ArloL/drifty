package io.github.arlol.githubcheck.drift;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import io.github.arlol.githubcheck.actual.ActualWorkflow;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.WorkflowState;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Which Actions workflows are switched off. The config names those that should
 * be; every other one is expected to run.
 * <p>
 * Who switched a workflow off decides what happens to one the config does not
 * name:
 * <ul>
 * <li>GitHub, for inactivity: drift, and {@code --fix} enables it. Nobody
 * decided this, and usually nobody noticed.</li>
 * <li>GitHub, because the repository is a fork: no drift. Nobody there ever
 * switched the workflow on.</li>
 * <li>Somebody: drift, but {@code --fix} leaves it alone. They may have stopped
 * a workflow that did harm.</li>
 * </ul>
 * One whose file is gone from the default branch never gets here, so a config
 * that names it hears it is missing.
 * <p>
 * Nothing is ever deleted: a workflow is a file in the repository.
 */
public class WorkflowStateDriftGroup extends DriftGroup<Drifty.GroupName> {

	private static final String ENABLED = "active";
	private static final String DISABLED = "disabled";

	private final Set<String> disabled;
	private final List<ActualWorkflow> actual;
	private final GitHubClient client;
	private final RepoRef ref;

	public WorkflowStateDriftGroup(
			List<String> disabled,
			List<ActualWorkflow> actual,
			GitHubClient client,
			RepoRef ref
	) {
		this.disabled = new TreeSet<>(disabled);
		this.actual = List.copyOf(actual);
		this.client = client;
		this.ref = ref;
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.WORKFLOW_STATE;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var fixes = new ArrayList<DriftFix>();
		var missing = new TreeSet<>(disabled);
		for (ActualWorkflow workflow : actual) {
			missing.remove(workflow.fileName());
			if (disabled.contains(workflow.fileName())) {
				if (workflow.state() == WorkflowState.ACTIVE) {
					fixes.add(disable(workflow));
				}
			} else if (workflow.state() == WorkflowState.DISABLED_INACTIVITY) {
				fixes.add(enable(workflow));
			} else if (workflow.state() == WorkflowState.DISABLED_MANUALLY) {
				fixes.add(leaveDisabled(workflow));
			}
		}
		for (String fileName : missing) {
			fixes.add(
					DriftFix.reported(
							new DriftItem.SectionMissing(fileName),
							"the config names it in disabledWorkflows, but the repository has no such workflow"
					)
			);
		}
		return fixes;
	}

	private DriftFix disable(ActualWorkflow workflow) {
		var item = new DriftItem.FieldMismatch(
				workflow.fileName(),
				DISABLED,
				ENABLED
		);
		return new DriftFix(item, () -> {
			client.disableWorkflow(ref.owner(), ref.name(), workflow.id());
			return FixResult.success();
		});
	}

	private DriftFix enable(ActualWorkflow workflow) {
		var item = new DriftItem.FieldMismatch(
				workflow.fileName(),
				ENABLED,
				"disabled by GitHub for inactivity"
		);
		return new DriftFix(item, () -> {
			client.enableWorkflow(ref.owner(), ref.name(), workflow.id());
			return FixResult.success();
		});
	}

	private static DriftFix leaveDisabled(ActualWorkflow workflow) {
		return DriftFix.reported(
				new DriftItem.FieldMismatch(
						workflow.fileName(),
						ENABLED,
						"disabled by hand (left alone by --fix)"
				),
				"somebody switched it off, and drifty does not know why: enable it on GitHub, or name it in disabledWorkflows"
		);
	}

}
