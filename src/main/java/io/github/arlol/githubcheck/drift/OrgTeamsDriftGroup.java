package io.github.arlol.githubcheck.drift;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;

import io.github.arlol.githubcheck.Names;
import io.github.arlol.githubcheck.actual.ActualTeam;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.TeamCreateRequest;
import io.github.arlol.githubcheck.client.TeamRequest;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Teams on an organization, matched by slug. A missing team is POSTed and then
 * given its members; an existing one's settings go to one PATCH and each role's
 * missing members to their own fix, one membership PUT per login. Members on
 * GitHub the config does not list, and teams the config does not declare, are
 * reported and left alone, except for the membership the POST itself gives (see
 * {@link #removeCreator}). A parent is named by slug and resolved to the id
 * GitHub wants from the teams already read, or with one request when the parent
 * was created in the same run.
 */
public class OrgTeamsDriftGroup extends DriftGroup<Drifty.OrgGroupName> {

	/**
	 * An older export, made before drifty told a child team's people apart,
	 * lists them under the parent team. Added there, they would keep it after
	 * leaving the child team.
	 */
	private static final String THROUGH_CHILD_TEAM = "is in this team only through a child team, so --fix does not add them yet. Take them out of this team's entry, because once they leave the child team, --fix adds them here. If they are meant to stay, add them to this team on GitHub once";

	/** The report of a move names the undeclared people it reaches. */
	private static final String MEMBERS_UNREAD = "not moved while drifty cannot read org_members, which says whether undeclared members would get what the new parent has";

	private final Map<String, Drifty.Team> desired;
	private final Map<String, Drifty.Team> desiredBySlug;
	private final Map<String, ActualTeam> actual;
	private final Set<String> owners;
	private final Set<String> undeclaredMembers;
	private final boolean membersUnread;
	private final GitHubClient client;
	private final String org;

	public OrgTeamsDriftGroup(
			Map<String, Drifty.Team> desired,
			List<ActualTeam> actual,
			Set<String> owners,
			Set<String> undeclaredMembers,
			GitHubClient client,
			String org
	) {
		this(desired, actual, owners, undeclaredMembers, false, client, org);
	}

	/**
	 * @param undeclaredMembers of the organization, whom this run reports
	 * @param membersUnread     whether there may be more of them, because
	 *                          drifty could not read GitHub's answer
	 */
	public OrgTeamsDriftGroup(
			Map<String, Drifty.Team> desired,
			List<ActualTeam> actual,
			Set<String> owners,
			Set<String> undeclaredMembers,
			boolean membersUnread,
			GitHubClient client,
			String org
	) {
		this.desired = Collections
				.unmodifiableMap(new LinkedHashMap<>(desired));
		this.desiredBySlug = Names.map(desired);
		var bySlug = new LinkedHashMap<String, ActualTeam>();
		for (ActualTeam team : actual) {
			bySlug.put(team.slug(), team);
		}
		this.actual = Names.map(bySlug);
		this.owners = Names.set(owners);
		this.undeclaredMembers = Names.set(undeclaredMembers);
		this.membersUnread = membersUnread;
		this.client = client;
		this.org = org;
	}

	@Override
	public Drifty.OrgGroupName name() {
		return Drifty.OrgGroupName.ORG_TEAMS;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		var fixes = new ArrayList<DriftFix>();

		for (var entry : parentsFirst()) {
			String slug = entry.getKey();
			Drifty.Team wanted = entry.getValue();
			ActualTeam current = actual.get(slug);
			String shown = shownByParent(wanted, current);
			if (current == null) {
				var item = new DriftItem.SectionMissing(slug);
				fixes.add(
						shown == null
								? new DriftFix(item, () -> create(slug, wanted))
								: notShown(List.of(item), wanted, shown)
				);
				continue;
			}
			var settings = compareSettings(slug, wanted, current);
			List<DriftItem> parent = Names.same(wanted.parent, current.parent())
					? List.of()
					: List.of(parentDrift(slug, wanted, current));
			String held = shown == null && membersUnread
					&& wanted.parent != null ? MEMBERS_UNREAD : shown;
			if (held != null && !parent.isEmpty()) {
				fixes.add(
						shown == null ? DriftFix.failed(parent, held)
								: notShown(parent, wanted, held)
				);
				fixes.add(
						new DriftFix(
								settings,
								() -> update(slug, wanted, current.parent())
						)
				);
			} else {
				fixes.add(
						new DriftFix(
								combine(settings, parent),
								() -> update(slug, wanted, wanted.parent)
						)
				);
			}
			fixes.addAll(compareMembers(slug, wanted, current));
		}

		Set<String> declared = Names.set(desired.keySet());
		for (ActualTeam team : actual.values()) {
			if (!declared.contains(team.slug())) {
				var item = new DriftItem.SectionExtra(team.slug());
				fixes.add(
						DriftFix.reported(
								item,
								"drifty does not delete teams: deleting one takes the access it gives from its members, and its child teams go with it"
						)
				);
			}
		}

		return fixes;
	}

	private DriftItem parentDrift(
			String slug,
			Drifty.Team wanted,
			ActualTeam current
	) {
		String path = slug + ".parent";
		List<String> undeclared = undeclaredIn(current);
		return wanted.parent == null || undeclared.isEmpty()
				? new DriftItem.FieldMismatch(
						path,
						wanted.parent,
						current.parent()
				)
				: new DriftItem.NewParent(
						path,
						wanted.parent,
						current.parent(),
						undeclared
				);
	}

	/** Whom this run reports in the team or in one below it. */
	private List<String> undeclaredIn(ActualTeam top) {
		var family = new ArrayList<>(List.of(top));
		var undeclared = new ArrayList<String>();
		// Grows while it is read, so that children of children are found too.
		for (int i = 0; i < family.size(); i++) {
			ActualTeam team = family.get(i);
			for (ActualTeam other : actual.values()) {
				if (Names.same(other.parent(), team.slug())) {
					family.add(other);
				}
			}
			Drifty.Team entry = declared(team.slug());
			Set<String> named = entry == null ? Set.of()
					: declaredMembers(entry);
			Stream.of(team.members(), team.maintainers())
					.flatMap(Collection::stream)
					.forEach(login -> {
						if (undeclaredMembers.contains(login)) {
							undeclared.add(
									login + " (" + team.slug()
											+ ", missing from members)"
							);
						} else if (entry != null && !named.contains(login)) {
							undeclared.add(login + " (" + team.slug() + ")");
						}
					});
		}
		return undeclared.stream().sorted().toList();
	}

	/** The declared teams, each after its parent, which has to exist first. */
	private List<Map.Entry<String, Drifty.Team>> parentsFirst() {
		return desired.entrySet()
				.stream()
				.sorted(Comparator.comparingInt(team -> depth(team.getValue())))
				.toList();
	}

	/** How many declared teams are above this one. */
	private int depth(Drifty.Team team) {
		int depth = 0;
		Drifty.Team parent = declared(team.parent);
		// Bounded, since a config may name two teams each other's parent.
		while (parent != null && depth < desired.size()) {
			depth++;
			parent = declared(parent.parent);
		}
		return depth;
	}

	private Drifty.@Nullable Team declared(@Nullable String slug) {
		return slug == null ? null : desiredBySlug.get(slug);
	}

	private DriftFix notShown(
			List<DriftItem> items,
			Drifty.Team wanted,
			String reason
	) {
		String parent = Objects
				.requireNonNull(wanted.parent, "only a parent shows a team");
		// First, or the reason would hide what the config has wrong.
		return actual.containsKey(parent) || declared(parent) != null
				? DriftFix.reported(items, reason)
				: DriftFix.failed(items, "no team " + parent + " in " + org);
	}

	/**
	 * GitHub shows a team with a parent or a child to every member of the
	 * organization. So a parent is not set where a secret team would come out
	 * that the config does not declare closed.
	 *
	 * @return the reason, or null where nothing would come out
	 */
	private @Nullable String shownByParent(
			Drifty.Team wanted,
			@Nullable ActualTeam current
	) {
		if (wanted.parent == null) {
			return null;
		}
		ActualTeam parent = actual.get(wanted.parent);
		ActualTeam secret = isToStaySecret(current, wanted) ? current
				: isToStaySecret(parent, declared(wanted.parent)) ? parent
						: null;
		return secret == null ? null
				: secret.slug()
						+ " is secret, and GitHub shows a team with a parent or a child to every member of the organization. If that is wanted, declare privacy = \"closed\" for "
						+ secret.slug();
	}

	private static boolean isToStaySecret(
			@Nullable ActualTeam team,
			Drifty.@Nullable Team wanted
	) {
		return team != null
				&& Drifty.TeamPrivacy.SECRET.toString().equals(team.privacy())
				&& (wanted == null
						|| wanted.privacy != Drifty.TeamPrivacy.CLOSED);
	}

	private static List<DriftItem> compareSettings(
			String slug,
			Drifty.Team wanted,
			ActualTeam current
	) {
		var items = new ArrayList<DriftItem>();
		if (wanted.name != null) {
			items.addAll(compare(slug + ".name", wanted.name, current.name()));
		}
		items.addAll(
				compare(
						slug + ".description",
						wanted.description,
						current.description()
				)
		);
		if (wanted.privacy != null) {
			items.addAll(
					compare(
							slug + ".privacy",
							wanted.privacy.toString(),
							current.privacy()
					)
			);
		}
		items.addAll(
				compare(
						slug + ".notification_setting",
						wanted.notificationSetting.toString(),
						current.notificationSetting()
				)
		);
		return items;
	}

	/**
	 * Missing logins of one role are one fix, and a declared member with the
	 * other role is one each. Members the config does not name, and declared
	 * ones who are there only through a child team, are reported only.
	 */
	private List<DriftFix> compareMembers(
			String slug,
			Drifty.Team wanted,
			ActualTeam current
	) {
		var fixes = new ArrayList<DriftFix>();
		// Members last, since the token's user may be a maintainer who gives up
		// the role, and with it the right to change anybody else's.
		fixes.addAll(
				compareRole(
						slug + ".maintainers",
						"maintainer",
						wanted.maintainers,
						current.members(),
						"member",
						current
				)
		);
		fixes.addAll(
				compareRole(
						slug + ".members",
						"member",
						wanted.members,
						current.maintainers(),
						"maintainer",
						current
				)
		);
		Set<String> declared = declaredMembers(wanted);
		fixes.addAll(extra(slug + ".members", current.members(), declared));
		fixes.addAll(
				extra(slug + ".maintainers", current.maintainers(), declared)
		);
		return fixes;
	}

	/**
	 * GitHub calls an owner of the organization a maintainer of every team they
	 * are in, so for an owner either list matches. Anybody else's role counts.
	 */
	private List<DriftFix> compareRole(
			String path,
			String role,
			List<String> wanted,
			Set<String> withOtherRole,
			String otherRole,
			ActualTeam current
	) {
		var fixes = new ArrayList<DriftFix>();
		Set<String> absent = Names.without(
				Names.without(wanted, current.members()),
				current.maintainers()
		);
		Set<String> missing = Names
				.without(absent, current.throughChildTeams());
		for (String login : Names.without(absent, missing)) {
			fixes.add(
					DriftFix.failed(
							new DriftItem.OutOfReach(
									path + "." + login,
									THROUGH_CHILD_TEAM
							),
							THROUGH_CHILD_TEAM
					)
			);
		}
		if (!missing.isEmpty()) {
			var added = new DriftItem.SetDrift(path, missing, Set.of());
			fixes.add(
					new DriftFix(
							added,
							() -> setRole(added, current.slug(), missing, role)
					)
			);
		}
		Set<String> other = Names.set(withOtherRole);
		var changes = new LinkedHashMap<String, DriftItem>();
		for (String login : wanted) {
			if (other.contains(login) && !owners.contains(login)) {
				changes.put(
						login,
						new DriftItem.FieldMismatch(
								path + "." + login,
								role,
								otherRole
						)
				);
			}
		}
		fixes.add(
				new DriftFix(
						List.copyOf(changes.values()),
						() -> changeRoles(current.slug(), changes, role)
				)
		);
		return fixes;
	}

	/**
	 * The token's user goes last: once a plain member, they can change nobody.
	 */
	private FixResult changeRoles(
			String slug,
			Map<String, DriftItem> changes,
			String role
	) {
		String self = changes.size() > 1
				? client.getAuthenticatedLogin().orElse(null)
				: null;
		var unfixed = new ArrayList<FixResult.Unfixed>();
		changes.entrySet()
				.stream()
				.sorted(
						Comparator.comparing(
								change -> Names.same(change.getKey(), self)
						)
				)
				.forEach(change -> {
					try {
						client.setTeamMembership(
								org,
								slug,
								change.getKey(),
								role
						);
					} catch (GitHubApiException e) {
						unfixed.add(
								new FixResult.Unfixed(
										change.getValue(),
										e.getMessage()
								)
						);
					}
				});
		return new FixResult(unfixed);
	}

	private static List<DriftFix> extra(
			String path,
			Set<String> logins,
			Set<String> declared
	) {
		return Names.without(logins, declared)
				.stream()
				.map(
						login -> DriftFix.reported(
								new DriftItem.SectionExtra(path + "." + login),
								"drifty does not remove team members: they would lose the access the team gives them"
						)
				)
				.toList();
	}

	private FixResult setRole(
			DriftItem item,
			String slug,
			Collection<String> logins,
			String role
	) {
		var added = new ArrayList<String>();
		for (String login : logins) {
			try {
				client.setTeamMembership(org, slug, login, role);
			} catch (GitHubApiException e) {
				if (added.isEmpty()) {
					throw e;
				}
				return FixResult.failed(
						item,
						"stopped after adding " + String.join(", ", added)
								+ ", since " + login + " was refused: "
								+ e.getMessage()
				);
			}
			added.add(login);
		}
		return FixResult.success();
	}

	private FixResult create(String slug, Drifty.Team wanted) {
		// Asked first: whoever cannot be named could not be taken out again.
		Optional<String> creator = client.getAuthenticatedLogin();
		var created = client.createTeam(
				org,
				new TeamCreateRequest(
						wanted.name == null ? slug : wanted.name,
						wanted.description,
						privacyOfNew(slug, wanted),
						wanted.notificationSetting.toString(),
						parentId(wanted.parent)
				)
		);
		String stays = creator
				.filter(login -> !declaredMembers(wanted).contains(login))
				.map(login -> removeCreator(created.slug(), login))
				.orElse(null);
		try {
			setRoles(created.slug(), wanted, creator.orElse(null));
		} catch (GitHubApiException e) {
			stays = (stays == null
					? "The team was created, but not with all its members"
					: stays) + ". " + e.getMessage();
		}
		return stays == null ? FixResult.success()
				: FixResult.failed(new DriftItem.SectionMissing(slug), stays);
	}

	/**
	 * The creator's own role goes last: if they are no owner of the
	 * organization, they can add nobody once they are a plain member.
	 */
	private void setRoles(
			String slug,
			Drifty.Team wanted,
			@Nullable String creator
	) {
		var roles = new LinkedHashMap<String, String>();
		wanted.maintainers.forEach(login -> roles.put(login, "maintainer"));
		wanted.members.forEach(login -> roles.put(login, "member"));
		roles.entrySet()
				.stream()
				.sorted(
						Comparator.comparing(
								role -> Names.same(role.getKey(), creator)
						)
				)
				.forEach(
						role -> client.setTeamMembership(
								org,
								slug,
								role.getKey(),
								role.getValue()
						)
				);
	}

	/**
	 * GitHub makes whoever creates a team its maintainer. That is no membership
	 * somebody else gave, which drifty would only report: its own request did,
	 * a moment ago. Left there, the next run would report it as extra for good.
	 * Somebody who is no owner of the organization would lose the team with the
	 * role, a secret one even from sight, so they stay.
	 *
	 * @return why the creator is still there, or null
	 */
	private @Nullable String removeCreator(String slug, String login) {
		String reason = "it takes an owner of the organization to change a team without being its maintainer. Declare "
				+ login + " under maintainers";
		if (owners.contains(login)) {
			try {
				client.removeTeamMembership(org, slug, login);
				return null;
			} catch (GitHubApiException e) {
				reason = e.getMessage();
			}
		}
		return "The team was created, but GitHub made " + login
				+ ", whose token this is, its maintainer, and that stays: "
				+ reason;
	}

	private static Set<String> declaredMembers(Drifty.Team team) {
		return Names.set(
				Stream.concat(team.members.stream(), team.maintainers.stream())
						.toList()
		);
	}

	/**
	 * A team without a parent is secret unless the request says otherwise, and
	 * a secret one takes no child, so the parent of a declared team is closed.
	 */
	private @Nullable String privacyOfNew(String slug, Drifty.Team wanted) {
		if (wanted.privacy != null) {
			return wanted.privacy.toString();
		}
		return desired.values()
				.stream()
				.anyMatch(team -> Names.same(team.parent, slug))
						? Drifty.TeamPrivacy.CLOSED.toString()
						: null;
	}

	private FixResult update(
			String slug,
			Drifty.Team wanted,
			@Nullable String parent
	) {
		client.updateTeam(
				org,
				slug,
				new TeamRequest(
						wanted.name,
						wanted.description,
						wanted.privacy == null ? null
								: wanted.privacy.toString(),
						wanted.notificationSetting.toString(),
						parentId(parent)
				)
		);
		return FixResult.success();
	}

	private @Nullable Long parentId(@Nullable String slug) {
		if (slug == null) {
			return null;
		}
		ActualTeam parent = actual.get(slug);
		return parent != null ? parent.id() : client.getTeamId(org, slug);
	}

}
