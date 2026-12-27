package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.actual.ActualCopilotContentExclusion;
import io.github.arlol.githubcheck.actual.Reading;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * The files Copilot must ignore, compared when the config declares them.
 * <p>
 * GitHub's one request replaces all rules and deletes what its answer never
 * shows: comments, all but the last of a repeated entry, and perhaps rules with
 * conditions, which the request takes and the answer is not described to have.
 * So nothing is written unless the config allows that. A rule the config does
 * not name is reported and written back, since dropping it would show its files
 * to Copilot.
 */
public class OrgCopilotContentExclusionDriftGroup
		extends DriftGroup<Drifty.OrgGroupName> {

	private static final String NOT_ALLOWED = "GitHub would delete comments and repeated entries, and rules with conditions if its answer leaves them out, which would show their files to Copilot: look at the rules on the website, then declare allowOverwrite = true";

	private static final String KEPT = "drifty shows no excluded file to Copilot: remove the rule on the website, or declare it";

	private static final String UNKNOWN = "has a rule in a form drifty does not know";

	/** Of a repository on GitHub, where any other key is an address or "*". */
	private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]+");

	private final Drifty.CopilotContentExclusion desired;
	private final @Nullable Reading<ActualCopilotContentExclusion> actual;
	private final GitHubClient client;
	private final String org;

	/**
	 * @param actual null when the config declares no rules, so nobody asked
	 *               GitHub
	 */
	public OrgCopilotContentExclusionDriftGroup(
			Drifty.CopilotContentExclusion desired,
			@Nullable Reading<ActualCopilotContentExclusion> actual,
			GitHubClient client,
			String org
	) {
		this.desired = desired;
		this.actual = actual;
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_COPILOT_CONTENT_EXCLUSION;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var wanted = desired.rules;
		if (wanted == null || actual == null) {
			return List.of();
		}
		return actual.fold(
				has -> compare(wanted, has),
				reason -> List.of(
						DriftFix.reported(
								new DriftItem.Unavailable(
										"rules",
										new TreeMap<>(wanted),
										reason
								),
								reason
						)
				)
		);
	}

	private List<DriftFix> compare(
			Map<String, List<String>> wanted,
			ActualCopilotContentExclusion has
	) {
		var fixes = new ArrayList<DriftFix>();
		for (String repository : has.unknown()) {
			fixes.add(
					DriftFix.reported(
							new DriftItem.OutOfReach(repository, UNKNOWN),
							UNKNOWN
					)
			);
		}
		lacking(has.rules(), wanted).forEach(
				(repository, paths) -> fixes.add(
						DriftFix.reported(
								new DriftItem.OutOfReach(
										repository,
										"not declared: " + paths
								),
								KEPT
						)
				)
		);
		var missing = lacking(wanted, has.rules());
		if (missing.isEmpty()) {
			return fixes;
		}
		// First, or another reason would hide what the config has wrong.
		String mistake = otherCase(wanted, has);
		String reason = mistake != null ? mistake : doubt(wanted, has);
		if (reason == null && !desired.allowOverwrite) {
			reason = NOT_ALLOWED;
		}
		if (reason != null) {
			String why = reason;
			List<DriftItem> items = missing.entrySet()
					.stream()
					.<DriftItem>map(
							rule -> new DriftItem.OutOfReach(
									rule.getKey(),
									"missing " + rule.getValue()
											+ (mistake != null ? " (not written"
													: " (left alone")
											+ " by --fix: " + why + ")"
							)
					)
					.toList();
			fixes.add(
					mistake != null ? DriftFix.failed(items, mistake)
							: DriftFix.reported(items, why)
			);
			return fixes;
		}
		var items = missing.entrySet()
				.stream()
				.<DriftItem>map(
						rule -> new DriftItem.SetDrift(
								rule.getKey(),
								rule.getValue(),
								Set.of()
						)
				)
				.toList();
		fixes.add(new DriftFix(items, () -> add(items, wanted)));
		return fixes;
	}

	/** Onto what GitHub has now, since the request replaces all of it. */
	private FixResult add(
			List<DriftItem> items,
			Map<String, List<String>> wanted
	) {
		var before = read();
		String doubt = doubt(wanted, before);
		if (doubt != null) {
			return unfixed(items, doubt);
		}
		var rules = new LinkedHashMap<String, List<String>>(before.rules());
		lacking(wanted, before.rules()).forEach(
				(repository, paths) -> rules.merge(
						spelledIn(rules, repository),
						List.copyOf(paths),
						(has, more) -> {
							var all = new ArrayList<>(has);
							all.addAll(more);
							return all;
						}
				)
		);
		client.setOrgCopilotContentExclusion(org, rules);
		var lost = lacking(rules, read().rules());
		return lost.isEmpty() ? FixResult.success(
				"any comments and repeated entries in the rules are gone, and any rules with conditions that GitHub's answer left out: Copilot now sees their files"
		) : unfixed(items, "GitHub accepted the change but now lacks " + lost);
	}

	private ActualCopilotContentExclusion read() {
		return ActualTypes.copilotContentExclusion(
				client.getOrgCopilotContentExclusion(org)
		);
	}

	/** Why a write might delete a rule GitHub shows, or null. */
	private static @Nullable String doubt(
			Map<String, List<String>> wanted,
			ActualCopilotContentExclusion has
	) {
		String undeclarable = has.undeclarable();
		return undeclarable != null
				? undeclarable + ", and a write might delete one"
				: otherCase(wanted, has);
	}

	/** An address the config has in another case than GitHub, or null. */
	private static @Nullable String otherCase(
			Map<String, List<String>> wanted,
			ActualCopilotContentExclusion has
	) {
		for (String repository : new TreeSet<>(wanted.keySet())) {
			// A repository's name alone matches in any case.
			if (has.rules().containsKey(repository)
					|| NAME.matcher(repository).matches()) {
				continue;
			}
			for (String other : has.rules().keySet()) {
				if (other.equalsIgnoreCase(repository)) {
					return "GitHub has " + other + ", which differs from "
							+ repository
							+ " only in case and may be the same: declare it as GitHub has it";
				}
			}
		}
		return null;
	}

	/**
	 * The repository as {@code rules} has it. Case is ignored in a name alone:
	 * an address may be on a host that does not.
	 */
	private static String spelledIn(
			Map<String, List<String>> rules,
			String repository
	) {
		if (rules.containsKey(repository)
				|| !NAME.matcher(repository).matches()) {
			return repository;
		}
		return rules.keySet()
				.stream()
				.filter(repository::equalsIgnoreCase)
				.findFirst()
				.orElse(repository);
	}

	/** The paths of {@code rules} that {@code others} does not have. */
	private static Map<String, Set<String>> lacking(
			Map<String, List<String>> rules,
			Map<String, List<String>> others
	) {
		var lacking = new TreeMap<String, Set<String>>();
		rules.forEach((repository, paths) -> {
			var left = new TreeSet<>(paths);
			others.getOrDefault(spelledIn(others, repository), List.of())
					.forEach(left::remove);
			if (!left.isEmpty()) {
				lacking.put(repository, left);
			}
		});
		return lacking;
	}

	private static FixResult unfixed(List<DriftItem> items, String reason) {
		return new FixResult(FixResult.Unfixed.together(items, reason));
	}

}
