# Request shape

- **`GET /orgs/{org}` is sent even when `org_settings` is unmanaged.** It is how
  `OrganizationStateReader.fetchState` learns the organization exists — a 404
  there
  is what makes the entry `MISSING` — and any member can read it. Every other
  org request is guarded by its group.
- **Two repository endpoints exist only under an organization.** `GET
  /repos/{owner}/{repo}/teams` and `GET /repos/{owner}/{repo}/properties/values`
  answer 404 on a user-owned repository whatever the token can do, so
  `RepositoryStateReader.fetchState` guards both on
  `ActualRepository.organizationOwned()` — which is why
  `ActualTypes.repository(details)` is built before them, not after.
  `CustomPropertiesDriftGroup` takes the same flag and reports the properties
  the config names as unfixable there instead of sending a PATCH that 404s,
  the way `CollaboratorsDriftGroup` does for team access. A new
  organization-only endpoint takes that shape too: the guard alone turns an
  abort into false drift and a fix that always fails.
- **`fetchState` fans out; two levels, never three.** `Fanout` starts every
  read that needs nothing at once, and only a few wait: an environment's
  policies/secrets/variables, the Actions allow-list, and `/teams`, `/properties/values` and `/pages`,
  which wait on `GET /repos/{owner}/{repo}` — the owner's type is what says
  whether to send the first two at all, and `has_pages` whether there is a site
  to ask about.
  Issuing them in series made the deepest single repository the
  floor on the whole run — 24 requests and 6.6s of a 9.5s check, with the
  semaphore idle. A group whose read waits on another group's read puts the
  chain back; `RepositoryCheckerRequestShapeTest` fails on a depth over 2 and
  on a per-repository request count that changed. Two things follow: join
  `details` first and outside every `failures.read`, so a repository whose own
  details failed does not report that failure under some group's name, and keep
  `FetchFailures.Collecting` **synchronized**, because one repository's groups
  now fail on different threads and they write that list concurrently.

- **One GraphQL query answers four groups, and it is written as four.**
  `GitHubClient.graphqlRepository` reads a repository's rulesets and their
  rules, its branch protections, its collaborators and its vulnerability-alerts
  flag in one request where REST needed six and two levels of waiting — 268 of
  a 101-repository check's 742 requests. Each of the four is its own aliased
  `repository` selection because GitHub nulls the whole `repository` object
  when one field inside it is forbidden: one alias each is what keeps a token
  that may not read branch protection from losing the rulesets too, and
  `GraphQlQuery.read` fails only the section whose error path names it. Another
  thing to read belongs in an alias of its own, not inside an existing one. The six
  REST reads it replaced are deleted rather than left unused, so there is one
  read path to reason about and nothing to call by accident. The alerts are
  compared only when declared, so by themselves they send the query only then
  (`OptInReads`).
- **No classic rules in the answer can mean hidden rules.** GitHub leaves them
  out of `branchProtectionRules`, without an error, for a token that may not
  administer the repository: cli/cli lists none and has one on `trunk`. The
  alias `br` therefore asks each branch for `refUpdateRule`, which the schema
  calls "viewable by non-admins" and which names the classic rule's pattern.
  Where no rule is listed and a branch has one, the group fails.
  - An empty list alone is a normal answer, also on a private repository of a
    Free account. A ruleset leaves `refUpdateRule` null (apple/pkl), unlike
    REST's `protected` flag.
  - `viewerCanAdminister` is not used: GitHub does not document what it says
    for a GitHub App or for a fine-grained token with Administration read, and
    a wrong `false` would fail every run.
  - The query covers the default branch and the first hundred. Beyond them only
    the declared branches are asked about, in the request the cut-off matches
    below use. An undeclared rule for another branch there goes unnoticed, and
    so does one that matches no branch, which drifty never writes or deletes.
- **What REST lacks of a classic protection has the alias `bx`.** Refused or
  incomplete, it costs the deletion of protections and nothing else, and
  a `FORBIDDEN` there does not make a null list of workflow files suspicious. Only
  the number of force-push bypassers is asked, so there is no list to cut off.
- **The alias `mq` asks for the merge queue of the default branch only.**
  `mergeQueue` takes a branch's name, and which other branches have a rule is known
  only from the same answer: asking about them would be a second request. Refused or
  incomplete, it costs the deletion of the default branch's protection. No queue
  beside an error that is no refusal counts as unread, as with the workflow files.
- **The workflow files are an alias too, and a null there is an
  answer.** GitHub goes on listing a workflow whose file is gone, so
  `RepositoryStateReader.workflows` needs `HEAD:.github/workflows` to know
  which still have one. GitHub answers null without an error for a repository
  without the directory or without a commit, and that means no files. Null
  beside any error, another alias's included ("Resource limits exceeded" on
  `rs`), may mean nobody read the list and fails the group: taken for "no
  files" it would hide a paused workflow. The list is consulted only for a
  workflow that is switched off or when the config names one. A config that
  needs none of the four groups sends no query, so there, and only then,
  `getWorkflowFiles` asks for this alias alone, at the second level.
- **A setting only GraphQL has joins the query where the config declares it.**
  `GraphQlSetting` lists them, each an alias of its own. Where nothing else needs
  the query, `graphqlSettings` asks for them alone, still at the first level.
  - GitHub refuses the whole query over a field its schema lacks (`undefinedField`
    and no data, tried on 2026-12-26). The full query is then asked again
    without it, a third level but only then, so an export keeps the other
    groups. Where a check asks for the settings alone, `graphqlSettings` does not
    ask again: the refusal then counts for all it asked for.
  - Being forbidden such a setting does not make a null list of workflow files
    suspicious, as any other error does.
- **A ruleset with dismissal actors or required reviewers is read twice.**
  GraphQL names both by node id and every write takes a database id, so the
  query asks only `dismissalRestriction { enabled }` and
  `requiredReviewers { minimumApprovals }`, and
  `RepositoryStateReader.rulesets` re-reads just those rulesets with
  `GitHubClient.getRuleset`, at the second level.
  Asking GraphQL for `allowedActors` too fails the parse — `GraphQlShape`
  hands node-id strings to a record expecting objects — and `reviewerId` is
  dropped as an unknown field, so neither can stand in for the re-read.
  REST omits the bypass list for a token that cannot edit the ruleset, so the
  re-read keeps GraphQL's answer where REST has none. It also keeps
  the rules and bypass actors drifty does not know: REST's description lists
  fewer of both than GraphQL names.
- **A ruleset `--fix` would write is read again over REST, and no other.**
  GraphQL answers no node, a `totalCount` of 0 and no error for a rule it does
  not have, such as `require_secret_scanning_alert_resolution` (seen on
  2026-12-28), and the PUT or DELETE would drop the rule. Only the config says
  which rulesets that concerns, so the checker hands the reader
  `RulesetDriftGroup.written`, and the reads go out together at the second level,
  in a check too, so that both modes say the same.
  - Reading them just before the write would cost a check nothing, but it would
    then announce fixes that `--fix` leaves alone.
  - Reading every ruleset would show the hidden rule of one that matches as well,
    for a request per ruleset. Nothing is written there, so it is not worth it.
  - The export hands over none, and cannot tell. The guard sits before the write,
    so a file without the rule removes nothing.
  - A failed read costs the write, not the group (`ActualRuleset.unread`). An answer
    without `rules` is one: read as "no rules" it had `--fix` delete the ruleset. GitHub was never seen to
    send one: a ruleset without rules has `rules: []` (tried on 2026-12-28). The
    bypass list of GraphQL counts as cut off here: where REST withholds it, it is
    withheld.
- **GitHub cuts every list in the query at a hundred, so every list says
  whether it was cut.** What lies beyond read as absent: a declared entry
  looked missing, an extra one stayed unseen, and a PUT dropped whoever it did
  not name. A new `first: 100` needs its `pageInfo { hasNextPage }`, which
  `everyListAsksWhetherItWasCutOff` checks, and a decision about what a cut
  means. A repository with short lists sends nothing extra; one request each,
  all at the second level, reads the rest where one request can:

  | Cut list | What happens |
  | --- | --- |
  | a ruleset's rules or bypass actors | that ruleset is read again over REST |
  | collaborators | listed over REST |
  | branches a pattern rule matches | GraphQL is asked for the rule over each declared branch that no list names, and whether it exists; other branches change nothing |
  | the repository's branches, where no classic rule is listed | the same question about each declared branch |
  | rulesets, protection rules, the actors a rule for a single branch names | the group fails with the reason |

  The last row would take a third level, or cannot happen as far as GitHub
  documents: 75 rulesets a repository, 100 actors a restriction. The rest of a
  bypass list can be withheld by REST; then the whole list counts as withheld,
  never the first hundred as all of it. Where REST does answer, the unknown
  rules and actors among the first hundred are kept, as in any second read.
- **A classic protection with a status check of no app is read again over REST**,
  one request per branch, all sent together at the second level. They wait for the
  query alone, not for the owner's plan or the question about unlisted branches, so
  on a private repository of a Free account they may be sent for nothing. GraphQL
  may answer null for an app the token cannot see, too (`docs/drift-groups.md`).
- **A null in the answer is not an empty list.** The schema lets GitHub answer
  null for `rulesets`, `collaborators`, `rules`, any `nodes` or `edges`, and any
  entry of one, and `--fix` would act on "nothing there". `GraphQlShape.entries`
  and `required` fail the group instead, whether or not an error names the
  section. Read a field without them only where null has a meaning: a ruleset's
  `bypassActors` and their entries (withheld), an allowance or its `actor` (not
  named), a rule's `parameters`, a condition's `refName`, a status check's `app`,
  `requiredApprovingReviewCount`, the `object` that is the workflow directory
  (none, but only in an answer without any error), a branch's `refUpdateRule`
  (no classic rule), `defaultBranchRef` (no commit), and in the question about
  single branches the `ref` (no such branch) and its `branchProtectionRule`
  (none).
- **The GraphQL answer is rewritten as the REST shape, not as new records.**
  `GraphQlShape` turns each node into the JSON `RulesetDetailsResponse`,
  `BranchProtectionResponse` and `CollaboratorResponse` already parse, so
  `ActualTypes` stays the one translator and every test over it still guards
  both routes. Verified against all 45 active repositories of one account: the
  `ActualRuleset` and `ActualBranchProtection` the two routes produce were
  identical for every one. Most of it is camelCase against snake_case and
  `SCREAMING_CASE` against the wire spelling; five things are not, and each has
  produced a wrong answer rather than an error when guessed —
  `lockAllowsFetchAndMerge` is `allow_fork_syncing`, a ruleset's status checks
  name their app as `integrationId` where a branch protection rule's use
  `app { databaseId }`, `MergeQueueParameters` spells two fields `...Minutes`
  that REST does not and has `groupingStrategy` and `mergeMethod` in capitals as
  REST does, and a bypass actor is a union plus five booleans where REST has an
  `actor_type` string.
- **A custom repository role is not in the answer.** An edge's `permission` is
  one of six levels, and `permissionSources { roleName }` needs `admin:org`: a
  token without it got an error and no data for the whole query (tried on
  2026-12-25). A level `GraphQlShape` has no case for goes on under its own name,
  never as `pull`. `CollaboratorsDriftGroup` asks REST for the role's name, one
  request per role `--fix` is about to change and none in a check.
  Where the config declares a custom role for somebody, or an export finds
  collaborators in an organization's repository, REST lists them instead, at the
  second level. The list of teams documents no value for a custom role either,
  so each team in `teamCustomRoles` is asked for alone, also at the second level.
  An export knows no such teams beforehand; asking for each it finds would take a
  third.
- **`GraphQlShape` lowercases the enum fields it names, not what looks like
  one.** A required check `CI` is spelled like an enum value, and lowercasing it
  is drift no fix can clear. A new enum-valued rule parameter goes in
  `ENUM_PARAMETERS`; anything not listed there is kept as GitHub wrote it.
- **The query asks `includeParents: false` and still reads `source`.** An
  organization's ruleset the repository endpoint cannot delete is not the
  repository's to reconcile, and `RepositoryStateReader.rulesets` filters it out
  by
  `sourceType` the way the REST path always did. Hardcoding `source_type` to
  `Repository` would mislabel one and produce a fix that always fails.
- **An organization's budget is three round trips, one more than a
  repository's.** `OrganizationStateReader.fetchState` shares the same
  `Fanout`,
  and the extra level is `GET /orgs/{org}`: it is how the checker learns the
  organization exists, so every group waits on it rather than firing two dozen
  requests at a login GitHub has never heard of. Below it each group's listing
  starts at once, and only a ruleset's rules, a team's members, a
  configuration's repositories and defaults, the repositories behind a
  `selected` secret, variable, runner group or private registry, the allow-list and
  repository selection behind `selected` Actions permissions, and the lists
  behind `selected` self-hosted runners, Copilot's cloud agent and immutable releases
  wait — one round
  trip, never two. `OrganizationCheckerRequestShapeTest` fails on a fourth.
  The defaults listing is the one to be careful with: it looks independent of
  the configuration listing, but starting it eagerly spends a request on every
  organization that has no configuration and fails the group on a token that
  cannot read it, so it hangs off the listing beside the per-configuration
  reads instead. For GitHub's own configurations, of which there is always one,
  `OrgOptInReads` says whether a config asks for either.
- **A team's members come from GraphQL, because REST adds those of its child
  teams.** Read as the team's own, `--fix` gave them the parent team directly,
  which outlives their leaving the child team. REST's `inherited` tells them
  apart, but its description has it only "when the feature is enabled for the
  organization". `GraphQlTeamQuery` therefore asks for `membership: IMMEDIATE`,
  with each role: one request a team where REST took two. The same request lists
  `CHILD_TEAM`, which names somebody who is in both as well, because a declared
  login that is there only through a child team is reported and not added. Each
  further hundred of the longer list costs one more, one after the other, as a
  REST listing's pages do. The owners, whom GitHub calls maintainers everywhere, come
  from the listing `org_members` needs too, sent once for both. Both lists and
  the roles agree with REST (tried on 2026-12-26). An error or a
  null fails the group.
- **The organization is checked before its repositories, and `--fix` needs
  that order.** Each phase is fanned out internally, but they are not run
  against each other: a repository cannot be granted access to a team that
  does not exist yet, cannot carry a value for a custom property whose
  definition does not exist yet, and a code security configuration attaches to
  repositories whose own security groups write the same settings. Overlapping
  the two phases is the obvious next speed-up and it is not available in fix
  mode; doing it for check mode alone would make the two modes send different
  request schedules, which is how a fix-only ordering bug stays invisible.
- **An organization's Actions policies cost one request each at the third trip**,
  because the list leaves out rules and conditions. A check stops there. A fix reads
  the policies of the other level when a write of an Actions policy depends on
  whether they lift GitHub's block of `pull_request_target`, and only once no other
  write is left to send and no temporary policy helps:
  - for the organization's writes, those of each public repository where the event
    would otherwise open, one after the other, and none after the first refusal;
  - for a repository's, those of the organization, once per organization and run
    (`OrganizationPolicies`), whichever repository asks first. The organization's
    own fixes are through by then;
  - for unarchiving a public repository, its own, and the organization's where those
    do not settle it. Both belong to the fix: a check sends nothing for it.
- **The Actions policy is read only where it is declared.** `OptInReads` says
  which of its requests a config needs, and a config that declares none sends
  none. It is not part of `ManagedGroups`, because the report lists unmanaged
  groups and an unset field is not one. An export reads all of them: two more
  requests per active repository (`/actions/permissions` and
  `/artifact-and-log-retention`), thirteen for the Actions policies, the autolinks, the labels, the
  deploy keys, the Codespaces secrets, the secrets and variables of Copilot's
  agent, Copilot's code review, Code Quality, AI Scan, the OIDC subject claim and the two
  limits of the Actions cache, which are opt-in the same way, three for immutable
  releases, private vulnerability reporting and code scanning default setup, one
  more on a public one
  (`/fork-pr-contributor-approval`, which waits on the details for the
  visibility) and two for the limit on pull requests and its exemptions, which
  wait the same way because GitHub answers 405 for both on any other, three more
  on any other (`/access` and
  `/fork-pr-workflows-private-repos`, which wait the same way because GitHub
  answers 422 for both on a public one, and `/dependabot/runner-settings`, which
  says `standard` there whatever was set) and one more where `allowed_actions` is `selected`
  (`/selected-actions`, which waits on the policy because GitHub answers 409
  otherwise). Every Actions policy costs one more, because the list leaves out rules and
  conditions. An organization's repository that has collaborators costs one more
  (`/collaborators`, for the names of custom roles). The exported file declares only what differs from an untouched
  repository (`UntouchedActionsPolicy`), so an untouched one adds no requests to
  a later check. A new setting compared only when declared adds a
  field to `OptInReads`. An organization has `OrgOptInReads`, for its policy,
  the two lists behind it, GitHub's own security configurations and the push
  protection patterns, and for what `ActualOrgOptIns` holds, one request each
  at the second level. Only the lists of `selfHostedRunners` and
  `immutableReleases`, the holders of each organization role and each Actions policy
  wait, at the third. So do the self-hosted runners of each runner group `--fix`
  would delete (`OrgRunnerGroupsDriftGroup.deleted`), beside the groups' repositories.
  As with a repository's rulesets, a check asks too, so that both modes say the same,
  and a failed read costs the deletion, not the group.
  The roles cost two requests each, ten roles on the Free plan: a config that declares
  one role still wants to know who has another.
- **Labels are read over REST although GraphQL has them.** An alias in the
  repository query would cost no request, but every repository's query would
  carry up to a hundred labels nobody declared, and a longer list would still
  need a second level. REST costs one request, a page more per hundred labels,
  and only where the config names a label.
- **Deploy keys are read over REST too.** GraphQL has them, but neither who added
  a key nor when it was last used, which is what tells a forgotten one from one
  in use, and not the id a fix deletes it by.
- **An archived repository costs the check nothing and the export one
  request.** When `desired.archived` is true `checkOne` compares
  `summary.archived()` off the account listing and never calls `fetchState`:
  `createDriftGroups` returns `ArchivedDriftGroup` and no other, and that group
  needs the one boolean the listing already carries. The export cannot follow —
  `RepositoryExporter.entry` writes an archived repository's settings down even
  though it compares none of them, and neither listing carries all of what it
  writes (below) — so
  `ExportRunner` still reads `GET /repos/{owner}/{repo}` under
  `RepositoryStateReader.ARCHIVED_ONLY`, and `collectMissingSecrets` narrows the
  same way so `--fix` is not aborted over a secret nothing will write. The
  check side keys on `desired.archived`, not on `actual`: a repository that is
  archived while the config wants it active still reads everything, because
  unarchiving is about to make all of it apply. The narrowing is not a
  `managed` declaration — the report's `unmanaged` list comes from the config's
  own block, or an `archived = true` repository's report would suddenly list
  every other group. Of one 101-repository account's 1152 requests, 343 went to
  groups nothing compared, and 51 more to details only one field of which was
  read.
- **A per-repository read the details response already answers is not sent.**
  `has_pages` is what `GET /repos/{owner}/{repo}/pages` answers with a 404 — 37
  of one account's 45 active repositories — so `fetchState` asks only when the
  details response says there is a site. It is read there rather than off the
  account listing, which the check no longer waits for.
  `security_and_analysis.dependabot_security_updates` on `GET
  /repos/{owner}/{repo}` is the same bit as `/automated-security-fixes`, which
  is why `SecurityFlags` does not have it; `paused` is the only
  field the endpoint carries that the details do not and nothing compares it.
  Before adding a read for a new group, diff what it returns against
  `schemas/repos/{owner}/{repo}/get/` and against the listing — one request per
  repository is ~0.3s of a run per 90 repositories.
- **An omitted section is not a section of falses.** GitHub leaves
  `security_and_analysis` out altogether on a repository whose account has none
  of the security features — every private repository of a Free-plan
  organization, under a token with full administration — and reading the absent
  section as `false` reported `automated_security_fixes` drift on four
  repositories that had it on, which no `--fix` could clear. So `fetchState`
  falls back to `/automated-security-fixes` exactly where the section is null:
  an account that carries it spends no request, and the fallback waits on the
  details response the way `/pages` does. A value taken off a shared response
  rather than its own endpoint is only as good as the accounts the section is
  sent for — verify against an account that has the feature turned off, not
  only the one it was measured on. The four secret-scanning flags read `false`
  there too and have no endpoint to fall back to.
- **An account's plan is read once per run, and only when it can change a
  comparison.** `AccountPlans` asks for a private repository whose details say its
  wiki is off, which it always is on GitHub Free, or whose config or GitHub names a
  classic branch protection, and nowhere else. An organization's plan comes with
  `GET /orgs/{org}`. `GET /user` had none for a token with the scopes drifty asks
  for (seen on 2026-12-26), so a personal account is told by the 403 to
  `GET /repos/{owner}/{repo}/rulesets`, whose text asks for an upgrade. Every
  repository of the account waits on the same `FutureTask`, so a second
  private repository costs nothing. The read waits on the details at the last
  level, the way `/pages` does; only an organization that withholds its plan takes
  a third, once. A failed read is treated as no plan, because
  an account-level 403 is not one repository's error to report.
- **The config says which repositories to check; the listing runs beside
  them.** `RepositoryChecker.check` submits every repository the config
  declares and does not want archived before it joins
  `GitHubClient.listUserReposAsync`, which is asking for the listing on its own
  virtual thread. Waiting for that listing was 596ms of a traced 3.09s fetch
  with fewer than ten requests in flight. The listing still answers the two
  questions only it can — what GitHub lists that the config does not declare
  (`UNKNOWN`), what it declares that GitHub does not list (`MISSING`) — plus
  `archived` for a repository the config wants archived. Two things follow.
  `fetchState` takes `archived` from the config rather than from a response,
  because every other read depends on it; a declared repository GitHub does not
  have spends its requests on 404s before the listing says so, which is the
  abnormal case. And a failing listing now fails inside `repoChecker.check`, which is why
  `GitHubCheck`'s user arm wraps both calls in one try — `checkOne` catches
  `GitHubApiException` itself, so nothing a repository does reaches that arm.
  The organization path keeps `listOrgRepos`: `OrganizationChecker.check`
  resolves a selected secret's repository ids against the whole listing, and it
  runs before the repositories anyway.
- **The repository listing is not a substitute for `GET
  /repos/{owner}/{repo}`.** Dropping the per-repository details request is the
  obvious way to save one request per repository and it does not work, and the
  two listings block it for opposite reasons. `GET /orgs/{org}/repos` is a
  `Minimal Repository`: 89 properties against the details response's 103, with
  `allow_*_merge`, `allow_auto_merge`, `allow_update_branch`,
  `merge_commit_*` and `squash_merge_commit_*` among the missing — most of what
  `RepoSettingsDriftGroup` compares, so every org-owned repository would report
  drift on all of them. `GET /user/repos` (95 properties) does carry the merge
  fields, and omits `security_and_analysis` instead, which nine groups read;
  only `automated_security_fixes` has an endpoint to fall back to, so the other
  seven secret-scanning flags would read `false` — the omitted-section bug
  above, on every repository instead of four. The organization listing has the
  section in the spec, but GitHub returned it on none of 101 repositories, so
  neither listing supplies it in practice. The check reads only
  `archived` off it now, and only for a repository the config wants archived:
  anything else a repository needs would put the listing back in front of every
  one of them.
- **`RepositoryChecker.entry` catches `GitHubApiException`.** It runs inside
  a virtual thread whose `Future.get()` nothing above `check` handles, so
  without that arm one repository's 403 ends the run for every repository after
  it — the shape of issue #135. `OrganizationChecker.check` has the same arm;
  keep both. The repository side catches `IOException` and
  `InterruptedException` besides, because `RepositoryStateReader.fetchState`
  declares them and the organization's does not — not a discrepancy to
  "fix" by adding unreachable arms to the organization side.

