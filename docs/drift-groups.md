# Comparing and fixing a group

- **Eleven groups PATCH the same `/repos/{owner}/{repo}` resource.** Each
  request carries only its own fields because `RepositoryUpdateRequest` is
  all nullable wrappers under `NON_NULL`; keep it that way.
- **A settings group is a table of rows; `SettingTable` is everything else.**
  Each row pairs a comparison with the builder call that writes it, and the
  PATCH carries the drifted rows alone. Building the body from `desired`
  instead is the shape to avoid: it sent `allow_forking` on every org-owned
  repository, and an org with `members_can_fork_private_repositories` off
  answers that field with a 422 even when it already holds the wanted value,
  failing a description change over a setting that had not drifted.
  `members_can_create_internal_repositories` is the org-side case — a 422 on
  any organization outside Enterprise. A row with a null `write` is reported
  but never sent: `visibility` on the repository side per SPEC.md, and nine
  organization settings `GET /orgs/{org}` returns that the PATCH accepts none
  of. A third settings group supplies rows and a send, and inherits the rest;
  do not copy the machinery again.
  `everyWritableSettingWritesTheFieldItCompared` exists on both group tests and
  reads its cases out of the table, so a new row needs no test change and a row
  whose builder call writes a different setting than it compared fails it.
- **A right of the members takes its kinds with it.** `members_can_create_repositories`
  sent alone switches public and private too, and `members_can_create_pages` its
  two; a kind sent as `false` in the same request stays off (both tried on
  2026-12-26). `MemberRight` makes a kind that goes off a row of its
  own, all written by the one field, and switches nothing on that would give a
  kind nobody declared. A kind of Pages is ignored with a 200 while the whole right is
  off, so it is not sent then; public repositories switch theirs on. `everyWritableSettingWritesTheFieldItCompared` sees only
  the case where every kind goes on.
- **A rejected PATCH is not a failed PATCH.** GitHub applies the fields it
  accepts and rejects the rest, so a 422 attributes to no field. When a
  multi-field request fails, `SettingTable` re-sends each field on its own and
  reports only the ones that fail again. Collapsing that back to
  "the request threw, so nothing was fixed" is what made a run report every
  setting unfixed after GitHub had already changed most of them.
- **An accepted PATCH is not an applied one either.** GitHub answers 200 to
  a field it ignores. For example, `allow_auto_merge` on a private repository
  of a Free account stays off, so a run printed FIXED and the next run
  reported the same drift (issue #203). `updateRepository` and
  `updateOrganization` return the entity GitHub answers with. `SettingTable`
  reads each written row back through the same accessor the comparison used,
  and a row that still differs is unfixed with the value GitHub kept. That is
  why a row's `read` is a function rather than a value. Test stubs answer
  with `testsupport.PatchResponse`, because a `{}` answer now means every
  field is unset. The `security_and_analysis` groups compare the answer too
  (`SecurityAndAnalysisFix`): on the public repository of a personal account GitHub
  answers 200 to five of the secret scanning switches and leaves them off (tried on
  2026-12-26). Not tried is the answer to one that it does switch on.
  A ruleset's POST and PUT answer with the whole ruleset too, and
  `RulesetComparison.confirmed` runs the group's own comparison over it. So whatever
  that comparison forgives, such as an order or a default, stays FIXED. A bypass
  list the PUT left out on purpose is not compared: it has a line of its own.
  `RulesetAnswersTest` holds it to what GitHub answered on 2026-12-28.
- **A merge method's title and message go only with the method.** GitHub answers 422
  to them while it is off (seen on 2026-12-26), so `RepoSettingsDriftGroup` leaves
  them out there while they are at the schema's default, which a config that says
  nothing has as well, and otherwise reports them as unavailable.
- **A repository's Actions policy PUTs merge and answer without a body**, both
  `actions/permissions` and `selected-actions` (tried on 2026-12-26). So
  `ActionsPermissionsDriftGroup` sends the drifted rows of the policy alone, and
  reads the endpoint again for `SettingTable` to confirm. Do not send an
  undeclared field back as GitHub answered it: while Actions is off that is a
  pinning of `false` over a stored `true`, and `allowed_actions` beside
  `enabled: false` is a 409 that kept Actions on.
  A refused policy is retried row by row, except by a fix that turns Actions on:
  it uses `SettingTable.detectAllOrNothing`, because `enabled` sent alone runs
  everything the refused rows forbid.
  `PrivateForkPullRequestWorkflowsFix` never retries a field that gives
  forks more: on its own, `run_workflows` would be applied without the approval
  GitHub refused. The fields that take something away are retried without it
  (`SettingTable.detectAllOrOnly`).
  `run_workflows` off clears the other three on GitHub, whatever the request
  says, so the group starts workflows only where the config declares the
  approval. While the config, or GitHub where that says nothing, has them off, the
  other three are not compared: no fix could settle them.
- **Nobody has tried a partial PUT of an organization's allow-list**, so `AllowListFix`, which writes the
  list of both scopes, sends it whole, starting from what GitHub last answered.
  That is safe because GitHub hands the list out only while it applies. After a
  policy PUT that turned `selected` on, the fix reads the list first. A missing
  list must not compare as one that is off: a declared list allowing nothing would
  match, and GitHub's pre-filled one would apply.
- **An organization's policy PUT keeps a field left out, and GitHub hides the
  policy while Actions is off** (tried on 2026-12-26). It behaves like a
  repository's: `allowed_actions` is missing then, the pinning reads `false`
  whatever is stored, `allowed_actions` beside `none` is a 409, and turning Actions
  on brings all of it back. So in `OrgActionsPermissionsDriftGroup`:
  - What GitHub hides reads as null (`ActualTypes.orgActionsPermissions`), is not
    compared, and is never sent as if it were known.
  - Turning Actions on needs every hidden field declared, the selection too:
    what is stored would apply again unseen.
  - Turning it off sends the policy along and, refused, goes out alone.
  - A switch to `selected` and its selection are one fix, which always writes the
    list. GitHub remembers the old one, even over `none`, and answers 409 to a GET
    or PUT before the switch, so the gap in between cannot be closed. From `all`,
    and where a list that applies loses a repository, the rest of the policy and the
    allow-list wait for the list (`Gate`) and are not sent if anything before them
    failed or could not be confirmed. Each request carries the whole policy, so sent
    on its own the rest would loosen Actions under `all`. A list that applies and gains a
    repository is the other way round: the addition waits for the rest, which may
    tighten something. If it loses one too, it goes out twice, all in one fix
    (`additionsLast`). Opening from `selected` to `all` waits in the same way where the
    allow-list changes (`openingLast`). A runner group has no such gap: it
    forgets its list, and a PUT under `all` is a 204 that does nothing.
  - A declared field that cannot be compared is an `OutOfReach` item with the
    field to declare. Left out of the report it would read as enforced.
- **A refused read of an opt-in setting is an answer.** The plan or an enterprise
  may forbid one, and a refusal thrown out of the reader ends the whole entry as
  ERROR. A group that is opt-in as a whole goes through `Fanout.readDeclared`:
  `FetchFailures.refused` then has the reason, the checker puts an
  `UnavailableDriftGroup` in its place, and `DeclaredSettings` says what the
  config declares of it. A new group needs a line there, or
  `RefusedReadsTest` fails. A refused group is as unknown as an unread one, so a
  group that goes by another's reading has to take the safe side for both. For a
  part of a group `FetchFailures.reading` has the refusal, as for the custom roles
  of `ActualCollaborators`. The client has to throw `ReadRefusedException`
  (`readFailure`), and only for the group's own request: `getRepo` throws a plain
  `GitHubApiException`, since without the details nothing can be compared.
- **An organization's groups keep the refusal per field.** `OrganizationStateReader.optIn` keeps a 402, 403, 404,
  405, 409 or 422 (`ReadRefusedException`, never a rate limit) as the refusal in a
  `Reading`, and the group reports each declared field as `Unavailable`. Any other
  failure still ends the check. The comparison and the write are shared with the
  repository's group in a `...Fix` record, as `AllowListFix` is.
- **`OrgRepositorySelectionDriftGroup` writes the list right after the switch.**
  GitHub remembers the old list and answers 409 to a GET or PUT of it unless
  `selected` is on (tried on 2026-12-26). A check has none to compare an empty one
  with, so the switch and the list are one fix, which writes the list always and
  sends nothing in between: until then the old list applies. It is
  `selfHostedRunners` that was tried; `copilotCloudAgent` shares the class.
- **`OrgImmutableReleasesDriftGroup` sends the list with the switch.** An immutable
  release can't be undone, and GitHub remembers the old list, so a switch to
  `selected` without one is only reported. So is one from `none` with an empty list,
  which GitHub ignores in that request, keeping the old (tried on 2026-12-26). From
  `none`, a switch whose list fails goes back to `none`. The
  list alone goes to its own endpoint, which answers 409 unless `selected` is on: the other one would switch the
  enforcement back on if somebody had just switched it off.
- **`OidcSubjectClaimDriftGroup` checks the fields nobody declared too.** A cloud
  provider admits workflows by this claim, and the PUT drops the stored keys if it
  leaves them out. The group sends each one back as GitHub has it,
  except one GitHub does not state: drifty would have to invent a value. Keys
  GitHub holds beside `use_default: true` are left out as well unless declared.
  GitHub ignores them there, and sent along with `use_default: false` they would
  replace the organization's template. The group then
  fails the fix if an undeclared field changed. `use_immutable_subject: false` is
  answered with 201 and ignored where a repository was created with it on, so
  that failure has a reason of its own. Its items are `DriftItem.Replaced`, as the
  organization's are, and a failure after the PUT names the whole old claim. It never retries field by field:
  `use_default` without its keys is another claim.
- **`OrgOidcSubjectClaimDriftGroup` reports the old value after a fix too.** Its items
  are `DriftItem.Replaced`, whose FIXED line says what was there: the trust policies
  of the cloud may have to go back to it. A first template may state what applied
  without one, `[]` or `[repo, context]` and `false`, and the FIXED line says so
  (`FixResult.note`); anything else undeclared that appears fails the fix. GitHub answers 404 both where no template is set and where
  the token may not read it, and only the message tells them apart.
- **`OrgRolesDriftGroup` gives nothing while a name in the config is unknown.** The
  roles are the widest rights after an owner's. An unknown role, or one of two that share a
  name, shows in the check, an unknown team only in the fix: `OrgTeamsDriftGroup` may create it earlier in the same
  run, so the teams are listed then. `mixed` counts as held directly. Without it a
  person who has the role through a team too would be given it on every run.
  A team waits for its role while it or a team below it has a direct member whom
  neither an entry under `teams` from there up to the team with the role nor one
  below names. Teams without an entry
  don't count: no run reports their people, so the role would wait for good. Whoever
  the run reports under `members` counts in every team, which is everybody where
  `org_members` is managed and `members` empty. An entry
  whose `parent` is not the one GitHub has declares nobody here, nor do those below it:
  its move may fail.
  The check judges by what it has read and the fix reads the team again, because the
  teams' fixes ran in between: GitHub makes whoever creates a team its maintainer.
- **`OrgIssueTypesDriftGroup` sends a type whole and once.** The PUT resets the
  description and the colour if they are left out (tried on 2026-12-26). Retried field
  by field after a refusal, each request would undo the one before.
- **`OrgBudgetsDriftGroup` never creates a second budget for the same thing.** A
  budget has no name, so `BudgetTarget` is made of the product or SKU, the scope and
  the repository or user. The type is not in it: one that differed in the type alone
  would be created beside the other. It is reported, since no request changes it. A
  budget GitHub lists without one of these holds back every create. The PATCH carries
  the alerts GitHub has where nobody declared them.
- **`OrgLargerRunnersDriftGroup` shares the fix unit of the runner groups.** So a
  runner moves out of an extra group before that is deleted, and a runner that could
  not be written keeps it. The deletion looks for larger runners itself, since the
  config may declare none, and keeps a group a declared one names, which GitHub may
  not list there yet. Self-hosted runners move by nobody's fix, so the reader looks
  for them (`docs/request-shape.md`). The runner's group is read again in the fix, after the
  groups' own: one that is missing or not yet as declared gets no runner.
- **`OrgIssueFieldsDriftGroup` never sends a list of options that lacks one.** The PATCH
  replaces the list: an option left out is deleted and its value disappears from the
  issues, one sent without its id is refused with a 422. So the fix lists the fields again before it writes, starts from what
  GitHub has then, and compares the ids afterwards. Do not build the list from the
  config, or from the check's reading. An option without a color stops the update, since
  the request needs one. GitHub lists options by name and orders them by `priority`,
  which every write numbers anew from 1. A refused request is not retried field by field.
  Only `""` removes an option's description: GitHub answers 200 to a null and keeps the
  text, while a field's own description goes with null. Tried on 2026-12-27.
- **`PullRequestLimitDriftGroup` adds exemptions and takes none away.** The list's
  PUT only adds, so it carries the missing logins alone. The
  list is read again, and a login that dropped off it fails the fix. The
  limit itself goes out whole: `enabled` alone would apply the number GitHub has.
  `PullRequestCapFix` is what it shares with `OrgPullRequestLimitDriftGroup`.
  A repository without a limit shows its organization's, and nothing tells the two
  apart, so only the export, which has read both, leaves an equal one out.
- **A labeled Dependabot runner needs Actions on.** Off, GitHub refuses it with a
  422, and shows `standard` for one set before, though it holds on to it. By its
  description the PUT may also answer `standard` with a 200, which
  `DependabotRunnerDriftGroup` turns into a failure that names the reason. The
  group runs after the Actions policy. The PUT replaces
  type, label and group, so every request carries all that is declared, and an
  undeclared group counts as "no group". GitHub's documentation calls runner
  labels case-insensitive and says nothing about group names, which are compared
  exactly.
- **`CopilotCodeReviewDriftGroup` asks GitHub which efforts it takes.** The API
  has no enum for them and answers the list per repository, so the schema takes
  any text, and one that is not on the list is a `Setting.unavailable` row. The
  settings are answered for an organization with no Copilot seat as well (seen
  on 2026-12-26), so no status means "no plan" and a refused read is reported as any other is.
  GitHub answers 422 to a null effort, so one that is set cannot be unset.
- **`OrgCopilotCodeReviewDriftGroup` writes only what GitHub calls `editable`.** An
  enterprise can decide either setting, and a PUT of the policy is then a 409 even if
  it holds the value (GitHub's description; nobody has tried any of it). What is not
  editable is compared by the value in effect, the rest by the organization's own.
- **`OrgCopilotContentExclusionDriftGroup` writes back what it reports.** The PUT
  replaces every rule, so it starts from a fresh read and carries the undeclared ones
  too. What it destroys unseen is the config's to allow with `allowOverwrite`: comments,
  repeated entries, and rules with conditions if the GET leaves them out, which its
  description suggests and nobody has tried. Keys that differ only in case might come
  out as one: a name is matched in any case, and an address in another case, which
  another host may tell apart, stops the write.
- **A GraphQL mutation is refused with a 200.** `GraphQlQuery.updated` therefore
  takes any `errors` for a failure, whatever data comes along, and an answer
  without the field too. The mutation asks for the field it wrote, and
  `SettingTable` compares that. `updateRepository` takes other settings too, and
  a new one here gets a `GraphQlSetting`, a group and a mutation of its own, with
  its field alone in the input. The input names the repository by the node id that
  came with the value.
- **The environment PUT omits reviewer protections nobody wants.**
  `wait_timer`, `prevent_self_review` and `reviewers` are sent only when the
  config sets one or GitHub has one to remove. A plan without required
  reviewers answers 422 to any of them, defaults included, so sending them
  always made an environment uncreatable on a private repository of a Free
  organization (issue #288), and a personal account's answers the same (tried on
  2026-12-26). The text names the rule, "wait timer" or "required reviewers", and
  GitHub takes the bypass and the branch policy without it. So `updateAction` sends
  the PUT again without the rule, self-review along with the reviewers, unless the
  rest `lifts` a protection: a kind of branch policy switched off, or the bypass
  switched on. Then no policy is created either. A PUT refused for good still creates a missing
  environment, empty, which the failure says. `deployment_branch_policy` is always sent, since
  null is how it is cleared. `can_admins_bypass` is sent only when declared:
  GitHub answers 422 to null and keeps its value if the field is left out, for
  whatever else the PUT carries (tried on 2026-12-26).
- **The team POST and PATCH need different bodies.** `TeamRequest` serializes
  `parent_team_id` even when null because that is how the PATCH removes a
  parent, but `POST /orgs/{org}/teams` answers 422 to that null instead of
  reading it as "no parent", so no top-level team could be created.
  `TeamCreateRequest` is the same fields with the field omitted when null, and
  `createTeam` takes only that record. Do not collapse the two back into one.
- **A team gets nothing the config does not say.** `OrgTeamsDriftGroup` leaves an
  undeclared `name` and `privacy` out of the PATCH, which keeps them by GitHub's
  description. The name used to go out as the slug and renamed the team
  unreported, and the schema's `closed` showed secret teams to everybody. A
  parent is reported, not written, where it would show a secret team, since only
  a closed one can have a parent or a child.
- **`--fix` takes one membership away: the one it just gave the token's owner.**
  GitHub makes whoever creates a team its maintainer, and nobody declared that.
  Reported instead, it would drift on every run. It happens only right after the
  POST, before anybody could mean it, and only for an owner of the organization,
  who can still change the team afterwards.
- **A declared login that is in a team only through a child team is not added.**
  An older export, made before drifty told a child team's people apart, lists
  them under the parent, and an unattended `--fix` would give them that team for
  good.
- **An organization owner matches in either list of a team.** GitHub calls them
  maintainer whatever the PUT says, so an owner under `members` never settled.
- **A Pages site is written in up to three PUTs to one endpoint.** GitHub answers
  404 to any `https_enforced`, the value it already has included, while the
  site's address has no certificate, and a github.io address never has one. So
  build, domain and HTTPS go out apart, the domain before HTTPS, and HTTPS only
  where it still differs: a new domain switches it off by itself. A null `cname`
  removes the domain, which only `PagesDomainRequest` sends. A PUT that names a
  source and no `cname` removes it too, so the build PUT carries the domain
  GitHub has, declared or not, even where the next PUT replaces it: refused, that
  one would leave the site without any. That GitHub takes the two in one request has not
  been tried, so a domain that is lost all the same is sent again. The PUT
  answers 204 without a body, so the group reads the site again
  to confirm the domain and HTTPS.
- **An undeclared Pages site is `DriftFix.reported`.** `pages` has no "unset is
  not compared", unlike most optional fields: null means that there should be no
  site. The group never deletes one, since the config holds neither the site nor
  its domain. `managed` is how a config says that a site is not its business.
- **`github-pages` is GitHub's environment, not the config's.** GitHub creates
  it the moment a Pages site is published, so
  `EnvironmentConfigDriftGroup` skips it in the extra-environment scan on a
  repository whose config declares `pages` — otherwise every repository that
  asks for Pages drifts against that same config (issue #157). A site the
  config does not declare is reported by `PagesDriftGroup`, so its environment is
  skipped too. Without either, the environment is what a turned-off site left
  behind, and reported. An environment the config declares is compared like any
  other, `github-pages` included.
- **A protection has no default that is weaker than what somebody may have set.**
  `--fix` would undo it wherever the config never mentions it, be it a switch that
  is off or a right that everybody has. The schema
  leaves such a field unset, and its group returns nothing then. Its read, where
  it has one, goes through `OptInReads`. A field that depends on it has to cope
  with a switch nobody declared: the options of default setup and the bypass
  reviewers are then compared while GitHub has the switch on.
- **Advanced Security includes Code Security.** So `AdvancedSecurityDriftGroup`
  refuses a fix that goes against a declared `codeSecurity`, and
  `CodeSecurityDriftGroup` does not switch off what Advanced Security includes
  while that is wanted, or on and undeclared: what GitHub does to the other
  switch then is not documented. `CodeSecurityDriftGroup` reads GitHub's answer to its PATCH. On a
  public repository GitHub leaves the switch out (seen on 2026-12-25), which
  does not mean off.
- **Code scanning default setup goes out whole.** Retried field by field after a
  refusal, `state` could go through without the runner the config names, and the
  scan would run on GitHub's. A 202 means GitHub applies the change with a run,
  so nothing is read back: GitHub shows the old values until that run has ended,
  a minute or two later. A PATCH keeps the options it does not carry, and
  switching the setup off forgets them.
- **Code Quality goes out whole too, and reads back only a 200.** Beside the
  reason above, a second request would meet the 409 of the run the first one
  started. The runner and the AI findings are compared only while it is on:
  GitHub answers values for both while it is off, and a PATCH of them there
  might switch on something that costs money.
- **An autolink is replaced by deleting it first.** GitHub has no update and
  allows no overlapping prefixes, so `AutolinksDriftGroup` deletes the extra
  ones, then replaces. After a refused create it puts the old autolink back. If
  that fails too it reads the list again: a create whose answer got lost may
  have worked, and is then what kept the old one out. A failed delete in a
  replacement is looked into the same way, and the create follows only if the
  old one is gone. Every failure of a replacement is FAILED, even if GitHub's text
  names the plan, because the old one was deleted. An extra one carries its address in
  `DriftItem.SectionExtra.content`, since the report is the last to name it.
  One whose prefix GitHub would refuse today is reported and neither deleted nor
  replaced (`ActualTypes.unrepeatable`). That is more than the schema refuses, and
  an export leaves out only the latter (`undeclarable`).
- **No write of an Actions policy may open `pull_request_target`.** In a public
  repository GitHub blocks that event until there is a policy with an event rule,
  whatever its enforcement or workflows (tried on 2026-12-26). So
  `ActionsPolicyWrites` puts all writes of either level in one fix and before each
  one asks `PullRequestTargetBlock` what it would open that the config does not
  want, as if every later request failed. If no order is safe, it creates a policy of
  its own first and deletes it last. A policy drifty leaves alone counts too.
  **There is one rule: a write goes out only if it is safe under everything drifty
  does not know.** Do not repair a case beside it; add what is unknown to it:
  - the workflows: `PatternClasses` goes through the sets of paths a file can match
    at once, since two overlapping paths are neither inside nor outside each other;
  - the custom properties of a repository: every combination that can matter;
  - the policies of the other level, which GitHub does not show: none, or one that
    has lifted the block. They are read (`learn`) once no write is safe under both;
  - whether a failed write went through: both.
- **Unarchiving is such a write too**: nothing starts in an archived repository, so
  `ArchivedDriftGroup` asks `ActionsPoliciesDriftGroup.objectionToUnarchiving`, which
  puts "everything blocked" before and what GitHub has after. What the config still has
  to write does not count, because it can only be written once the repository is active.
- What the config asks for comes from the finished config of both levels
  (`isAskedFor`), never from what is on GitHub. `PullRequestTargetFuzzTest` checks all
  this against an answer of its own. Run it over more seeds after a change here.
- **A secret store beside the Actions one is a `SecretStore`, not a class of its
  own.** GitHub gives each the same endpoints under another path, so
  `StoredSecretsDriftGroup`, `GitHubClient`, `DriftyState` and `SecretValues` take
  the store. Each has its own public key, and a value sealed with another's is
  useless there. A null list means not declared, never "none", which would delete
  what drifty pushed.
  An organization's are the same with a visibility: `OrgSecretsDriftGroup` serves
  all of them, Actions included, and `OrgVariablesDriftGroup` the variables.
- **No request changes the address of a private registry.** GitHub's PATCH keeps the
  password it is not given, and would send it to the new server from then on. So kind
  and address are the key of `OrgPrivateRegistriesDriftGroup`, and neither update
  record has a `url`. An update reads the registry again before and after, since a
  name is all that addresses it. GitHub takes the same address twice (tried on
  2026-12-26): doubles are only reported, and so is an address that is merely spelled
  differently, or every run could add one more. The state file goes by GitHub's name,
  as the config's stays when an entry moves to another address. The
  record has a hash of the type and address too: `updated_at` moves with every PATCH,
  even one that changes nothing, so it cannot say that somebody moved a registry with
  drifty's password in it. An update writes the record first, with `unconfirmed` for
  `updated_at`, and puts the old one back only if GitHub refuses the request. After
  `unconfirmed` stands what had come along from another address, or the lost answer would
  end that warning.
- **A deploy key is replaced only for its access, and only while it works.**
  `DeployKeysDriftGroup` follows the autolinks: delete, create, put the old one
  back, read again after an answer that got lost. It differs where a key is a
  grant. An extra one is `DriftFix.reported`. So is a title that differs, which
  is not worth the time without access. So is every difference on a key with
  `enabled` false: the organization has disabled deploy keys, and GitHub would
  delete the key and then refuse it. `read_only` is in every request, because
  GitHub creates a key that can write without it; a new key that can write
  although the config says otherwise is deleted again.
- **A deploy key in the config may be a private one, pasted by mistake.** The
  schema checks the list and not the field, whose constraint would print the
  value. Pkl still quotes the first line of the block, so `PklConfigLoader` takes
  the key out of the message. A key can sit in an import or behind a URL too, so
  a path is shown only if all of it reads like one (`PATH_SEGMENT`).
- **A label the config does not name is not even reported.** Deleting it would
  take it off every issue, and tools add their own, so `LabelsDriftGroup` looks
  only at the declared ones. It matches names without regard to case, as GitHub
  does, and corrects the case with `new_name`: a delete and a create would lose
  the issues. The POST cannot archive, so a new label goes through the same
  `SettingTable` as an existing one, which sends what the POST left undone.
- **A name in another case is the same one only where GitHub treats it so.** Its
  documentation says that of repositories, environments, secrets, variables and
  topics; its API answers a login, a team or app slug and a label in any case, and
  refuses a second issue type.
  Compare them through `Names` or `compareNames`,
  never with `equals`: `Alice` against `alice` read as a newcomer, whose PUT
  skipped the check for a custom role, and a secret respelled from `PAT` to
  `pat` was pushed and then deleted as an extra. The schema refuses two entries
  that differ only in case (`differInMoreThanCase`). Branch names count case.
  For runner groups, code security configurations, custom properties,
  autolink prefixes, status checks and the environments a ruleset requires
  nobody has established it, so they are compared exactly. A runner group is
  still renamed rather than replaced (`Names.matchFolded`), since that ends in
  the same place whatever GitHub does.
  `DriftyState` finds its records in any case too: a secret pushed as `npm_token`
  is `NPM_TOKEN` in GitHub's list.
- **A name GitHub calls taken may be spelled differently.** For a new label or
  ruleset, an organization's included (tried on 2026-12-28), it ignores accents too, so `cafe` is refused beside `Café`,
  while reading `/labels/cafe` answers 404. `Names.folded` is that comparison;
  the write goes to the id or the name GitHub lists. Matching exactly cost a
  repository its ruleset: `main` was refused beside `Main`, which was then
  deleted as an extra.
- **Extra protections go last, and only if nothing failed.** What the config does
  not name may be all that protects the repository when its replacement was
  refused. `DriftGroup.deletingLast` marks them, for rulesets, classic
  protections and runner groups, and `DriftFixer` applies the rule per
  `DriftGroup.fixUnit`. That is the group itself, except that a repository's
  rulesets share the unit of its classic protections: with a unit each, moving a
  branch to a ruleset deleted the protection before GitHub refused the ruleset.
  An organization ruleset can replace a classic protection too, but it is in
  another run of `DriftFixer`, which the repositories follow whatever came of it;
  SPEC.md tells the reader to make that move in two steps. In the shared unit a
  declared protection drifty can only report holds the deletions back like a
  failed write (`DriftFix.holdingDeletions`), and so does a group drifty could not
  read (`UnreadDriftGroup`): moving to a classic protection for
  `release/*` would otherwise leave the branch bare. What is reported about an
  extra one holds nothing back, nor does a declared pattern whose rule exists.
  Organization rulesets follow the same rule: a declared one that covers a
  repository drifty cannot name, or has a rule it does not know, kept its old
  state while the extra one that protected the rest was deleted.
  `ActionsPolicyWrites` is a single fix and has both rules in its own run. Other
  units ignore what is only reported. A deployment branch policy is a
  permission, so a failure elsewhere does not keep it. Within its environment it is
  deleted after the new ones are created. If one of them or the PUT failed or was held
  back, it stays unless another declared policy is in place: with none left nothing
  might deploy, but a `*` that stays lets every branch deploy. GitHub tells policies
  apart by type and case (tried on 2026-12-26), so the old one is in no new one's way.
- **In the unit of rulesets and classic protections the order is create, change,
  delete.** A change can take a rule from one kind that the config has moved to
  the other. So `DriftFix.changingProtection` marks it, and `DriftFixer` holds it
  back while the other group is unread or one of its writes in this run failed.
  New ones are always created, as they only add. Two limits: changes of both kinds
  run in group order, classic first, so a ruleset change that fails later does
  not hold back a classic one; and a declared classic protection drifty can only
  report holds back deletions, not changes.
  A failed ruleset creation can still hold back every ruleset update: it holds a
  pending classic change, and that held change counts as failed. A created ruleset
  with a field GitHub dropped does so for that one run; in the next it is an update.
- **`--fix` deletes only what the config can recreate.** Rulesets (but see
  those with a rule drifty does not know below), branch
  protections (but see those with what REST lacks below), webhooks, autolinks, Actions policies, deployment branch policies, non-default runner
  groups without a runner or a private network, and secrets and private registries drifty pushed (`ExtraSecret`) are deleted when extra;
  other secrets, variables, environments, custom property definitions, code
  security configurations, issue types, budgets, larger runners, issue fields and their options, deploy keys, Pages sites and every kind of
  membership, organization roles included (but see the creator of a team above), are reported
  with a reason and left alone. Undeclared labels are neither. A new keyed group picks
  one and says why in its class comment; SPEC.md's "What `--fix` Deletes" lists
  them all.
- **A fix has to converge, and only one test asks whether it does.** Every
  other fix test stops at the request — a drifted field produced a PUT, and
  sometimes the PUT carried the field. A field the comparison reports but the
  request never writes passes all of them: drifty reports the drift, sends a
  request GitHub accepts, prints the setting FIXED and reports it again on the
  next run, forever, with no error anywhere. `RulesetFixConvergenceTest` reads
  the captured request body back as the response it shares a shape with — a
  ruleset's POST, PUT and GET carry the same document, which is why
  `RulesetRequest` and `RulesetDetailsResponse` are near-mirrors — and asserts
  the comparison is then empty. It takes its cases from
  `RulesetDriftGroupTest`'s own per-field table so the two directions cannot
  fall out of step, a few of them again on the organization endpoint, plus one
  maximal ruleset for the ten fields that table
  does not reach; `everyFieldDiffersFromTheSchemaDefault` is what stops that
  fixture quietly decaying when a schema field is added. What it does not
  model is GitHub rejecting or normalising a value, which is deliberate:
  which rules a target accepts is not checked anywhere.
- **A group whose write replaces rather than patches wants that test twice
  over.** `PUT /repos/{owner}/{repo}/branches/{branch}/protection` replaces
  the whole protection, so a field `BranchProtectionDriftGroup` compares but
  does not put is not merely left drifted — fixing any other field on that
  branch turns it off, and the run reports FIXED. That is a `--fix` that
  removes protection a config asked for.
  `BranchProtectionFixConvergenceTest` runs the maximal config against both an
  unprotected branch and one protected at every default, for that reason.
  Here the request and the response are not the same document, so the test
  carries a translation: `enforce_admins` goes out a boolean and comes back
  `{"enabled": true}`, an actor goes out a login and comes back an object
  carrying one. Keep that translation to the wire shape and nothing else — a
  simulation that started reproducing the group's own semantics would agree
  with a bug rather than find it.
- **An actor restriction naming nobody is not an absent one.** GitHub answers
  "nobody may push" as `restrictions` with three empty lists, so
  `ActualBranchProtection` keeps both restrictions `Optional` and the schema
  has `restrictPushes` and `restrictDismissals` for the empty case. Do not fold
  empty into absent: that hid the restriction and let any other fix lift it.
  Only pushes can be written, where `null` is what disables; the PUT reads an
  empty `dismissal_restrictions` as a request to disable. So the group refuses
  the PUT where GitHub says "nobody may dismiss", declared or not, unless the
  config names somebody instead.
- **A classic protection with what REST lacks is updated, and never deleted.**
  Required deployments and the list of who may bypass the force-push block are in
  neither the GET nor the PUT; `ActualBranchProtection.beyondRest` has them from
  GraphQL. They are the only settings GraphQL's `BranchProtectionRule` has and REST does not
  (its schema of 2026-12-28).
  - The PUT replaces the protection but keeps these two, and so do the POST and DELETE
    for signed commits (tried on 2026-12-28 with one environment and one user).
    A DELETE of the protection loses them. Not tried: several environments, teams or
    apps on the list, a rule for a pattern.
  - Unread counts as "may have them", so it costs the deletion, and neither the
    comparison nor an update.
  - Do not compare `allow_force_pushes` over REST: while the bypass list has an entry,
    the GET says `true` even after a PUT of `false`. GraphQL's `allowsForcePushes`
    says `false`, and is what the check, the fix and the export use.
  - "Require merge queue" is not even in `BranchProtectionRule`.
    `Repository.mergeQueue(branch)` shows a queue without its source, so drifty takes
    one that no `MERGE_QUEUE` in `Ref.rules` explains for the classic protection's.
    `Ref.rules` has the active rules that apply to the branch, whatever their level,
    so drifty need not match a ruleset's conditions itself.
  - The PUT and the POST and DELETE for signed commits keep a queue, and a DELETE of the
    protection loses it (tried on 2026-12-29 on the default branch, the PUT with
    `required_status_checks` empty and `null`). Not tried: a queue from a ruleset, moving
    it there, other branches, a pull request in the queue, queue settings changed by hand,
    a status check together with a queue.
- **An actor GitHub does not name still counts.** `GraphQlShape` turns a null or
  unknown one into a user without a login, and `ActualTypes` into `unnamed`.
  Dropping it made a restriction naming only that actor read as "nobody". The
  group reports it and refuses the PUT, which would remove it.
- **A status check without an app is GitHub's to bind, in a classic protection
  only.** The PUT binds it to the app that last reported it, takes `-1` for any app
  and answers that as null (all seen on 2026-12-26). So an undeclared app is not
  compared, and `requestedChecks` sends the one GitHub has, because the PUT replaces
  the list. Sending `-1` for it would loosen a required check that nobody mentioned.
  So a null from GraphQL is not believed: its schema does not say whether an app the
  token may not see is one too. `RepositoryStateReader.openChecks` asks REST, which
  answers the bare id, and a failed read fails the group.
  A ruleset binds nothing: there unset is any app, and compared.
- **A classic protection without checks is sent `required_status_checks: null`.**
  Any section, even `{"strict": false, "checks": []}`, switches the setting on (seen on
  2026-12-29); `null` also switches it off where it is on. Only `strict` without a check
  still sends one: it is read back from the section, so leaving that out would drift on
  every run. "On with an empty list" can be
  told from "off" in what drifty reads, but do not compare it: drifty left it on many
  clean protections, and with no check there is nothing to pass.
- **A protection rule for a pattern is never compared, written or deleted.**
  GraphQL lists rules by pattern, REST addresses one branch. drifty used to
  read `release/*` as one protection per matching branch, so `--fix` would have
  sent a PUT or DELETE per branch at one shared rule. GitHub answers the PUT by
  splitting off a rule for that branch, a copy of the pattern's in everything
  the body does not name, and the DELETE with a 204 that does nothing.
  `GraphQlQuery` keeps such rules apart from the ones
  for a branch, and the group reports them as `DriftItem.OutOfReach`. The same
  goes for a declared branch that only such a rule protects. A PUT there could
  be made to work, as long as it names every field. Tell the two
  kinds apart by the pattern, not by the matches: a rule for `main` is that
  branch's before `main` exists.
- **A branch that does not exist gets no request either.** GraphQL lists its
  rule, REST answers 404. Nothing says so outright. A rule for one name lists no
  branch, and a declared branch a pattern covers (`BranchPattern.matches`) is on
  no rule's list, or, where that list is cut off, GitHub says so when asked.
  Both go into `RepositoryState.absentBranches`. A declared
  branch that no rule covers looks the same whether it exists or not, so it
  still gets its PUT.
- **Signed commits are the one protection field the PUT does not carry.**
  `POST` and `DELETE .../protection/required_signatures` write them, and only on
  a branch that is already protected, so they follow the PUT that creates the
  protection. Whether a later PUT keeps them is not documented;
  `updateAction` reads its answer and switches them back on when it says they
  are off.
- **An item drifty reports but never writes is `DriftFix.reported`.** The
  `Would fix:` preview names the groups holding at least one fix that can act,
  so a `new DriftFix(item, () -> FixResult.unfixed(...))` built by hand is
  counted as writable and offers a run that would do nothing — check mode
  printed `Would fix: collaborators` beside an extra collaborator `--fix`
  leaves in place (issue #156). `DriftGroup.detect` rebuilds every fix to
  namespace its paths and has to carry the flag through; dropping it there
  silently makes every group actionable again. The preview names a group, not
  its items, so an item left alone beside one that is fixed still reads as
  offered: `WorkflowStateDriftGroup` ends the message of a workflow switched off
  by hand in `(left alone by --fix)`.
- **`DriftFix.reported` says LEFT ALONE, `DriftFix.failed` says FAILED, and neither
  sends anything.** `reported` is for a decision: the config is right, nothing went
  wrong, and the summary of failed fixes leaves it out. `failed` is for what drifty
  would write if nothing were wrong: a read failed, what has to come first was not
  done, or somebody has to correct the config, because it contradicts itself,
  declares what has no effect here, or names what GitHub does not have or has twice.
  A write drifty holds back because it would lose or open what the config leaves
  unset is `reported`, even if the reason says what to declare. Look for the mistake
  in the config first: a group that asked for it only after its reasons to leave an
  entry alone hid it. A warning somebody has to act on, such as a password that went
  to another address, is `failed` too. In doubt take `failed`: a failure shown as
  LEFT ALONE is in no summary. A check-only row of a `SettingTable` is LEFT ALONE,
  and one made with `Setting.mistaken` FAILED. No constructor of `FixResult.Unfixed`
  defaults to it, so a fix that ran and found a reason to send nothing is FAILED,
  since `Would fix:` had offered it. A deletion that waits is LEFT ALONE only if all
  that holds it back is (`DriftFixer.notDeleted`).
- **A fix returns the items it was given, never ones rebuilt from a newer read.**
  `DriftFixer` matches whole items, and a refused allow-list was reported as FIXED
  because the list read in between had changed `got`. An unfixed item that matches
  none now makes everything else the fix covered FAILED.
- **A feature GitHub does not offer the repository is not drift.** A private
  repository of a Free account has no wiki, no secret scanning and no code
  scanning, and comparing them as usual reported the schema's defaults as
  drift that `--fix` could not clear, and failed the whole entry on code
  scanning's 403 (issue #202). The reader records why each one is unavailable
  in `UnavailableFeatures`. The checker then swaps a single-toggle group for
  `UnavailableDriftGroup`, and `RepoSettingsDriftGroup` makes `has_wiki` a
  `SettingTable.Setting.unavailable` row. A config that wants the feature off
  matches; one that wants it on gets a `DriftItem.Unavailable` carrying the
  reason, built with `DriftFix.reported` so the preview does not offer it. Under
  `--fix` it is UNAVAILABLE, not FAILED, and so is a write GitHub refuses with a text
  that names the plan (`FeatureUnavailableException.namesThePlan`), if the request
  carried one item. Of several, any may be the one GitHub means, so
  `Unfixed.together` leaves them FAILED. After a request that went through,
  `FixResult.failed` does the same whatever GitHub's text says: something has changed,
  and the summary leaves UNAVAILABLE out. Where a fix only throws, `DriftFixer`
  goes by the text, so a fix with a second write catches its refusal. Each
  signal comes from where GitHub states it, never from a guess. The
  `security_and_analysis` toggles go by visibility, owner type and the
  section's presence (`ActualTypes`). Code scanning goes by its 403 message,
  since a scope 403, a refused read, has the same status
  (`FeatureUnavailableException`), and
  Code Quality the same way by its 404. The end of immutable releases
  goes by `enforced_by_owner`; there it is a declared `false` that gets the item,
  and the export leaves the setting out. An organization's rulesets go by the
  request to upgrade in their 403 (`OrganizationState.rulesetsUnavailable`). The
  Actions cache goes by its 402, and `ActualActionsCache` carries the reason. The
  prohibition of forks goes by owner type and visibility. The
  wiki, auto-merge, rulesets and classic branch protection go by the owner's plan
  (`AccountPlans`). Where nothing tells the plan they are compared as usual, unless
  GitHub refuses to list the protections with its request to upgrade.
- **What the organization forces on a repository is left out only by the
  organization's own answer.** A repository answers
  `web_commit_signoff_required: true` whether it is its own or the organization's,
  and its `false` may be the default of a config that says nothing. So
  `OrganizationChecker` keeps what `GET /orgs/{org}` and each PATCH of it answered,
  also where a later read ends the organization's check, and
  `RepoSettingsDriftGroup` drops the row for a `false`. A token that is not shown
  the setting learns it from the refusal
  (`FeatureUnavailableException.namesTheOrganization`).
- **What a code security configuration decides about a repository is worked out in the
  organization's group and applied in one place.**
  `OrgCodeSecurityConfigurationsDriftGroup.configurations` gives the configuration of
  each repository: in a check as `--fix` would leave it, after a fix as its writes
  left it, so a refused attachment does not count. `ConfiguredSwitchDriftGroup`
  then replaces the group of a switch, for every pair in `SecuritySwitch`. A new
  switch that both have needs a line there; the groups themselves know nothing of it.
  What an attachment switches off unasked is part of its own item
  (`DriftItem.SwitchingOff`), from the config and the visibility in the listing alone: most of these switches are not
  read while undeclared, and a repository without an entry has no groups at all.
  `Repository.secretScanning` and `secretScanningPushProtection` are nullable for
  this: a `true` by default could not be told from a declared one, and written
  against a configuration that is not enforced it ended the attachment on every
  run.
- **A configuration GitHub is known to refuse is reported before anything is sent.**
  `OrgCodeSecurityConfigurationsDriftGroup.refused` is that rule, for a POST and a
  PATCH. What it holds back counts nowhere: `configurations` leaves its repositories
  with what they have, except where GitHub's could not be read.
- **The account that owns a repository is not one of its collaborators.**
  `affiliation=direct` lists a personal account's owner, as admin, and
  `ActualTypes.collaborators` drops it — the grant is the ownership and no PUT
  or DELETE touches it. Keeping it made every personal repository drift on an
  extra collaborator and wrote the owner into every exported repository.
  `CollaboratorsDriftGroup` reports a config that names the owner instead of
  sending a PUT GitHub answers 422, the way it does for a team on a personal
  repository.
- **A custom repository role is written only after GitHub has listed it, and read
  back.** What a PUT with an unknown name does is not documented, and a silent
  `push` would be access nobody declared. The answer to the PUT says nothing
  about the role, and `role_name` is the highest from every source, so only
  the read afterwards tells a role that applies from one something higher hides.
  The group never replaces a custom role with a standard one: older exports wrote the
  level where a person had a custom role.
- **Enterprise-owned entities never reach a group.** The checker drops
  rulesets whose `source_type` is `Enterprise`, custom properties whose
  `source_type` is `enterprise`, teams whose `type` is `enterprise` and code
  security configurations whose `target_type` is `enterprise` before building
  the state, the way `RepositoryStateReader.rulesets` drops organization
  rulesets. Reporting them as extra produces a fix that always fails.
  Inherited runner groups are dropped too, but their names reach
  `OrgRunnerGroupsDriftGroup`: older exports wrote them, and a declared one read
  as missing would be created a second time. It is reported instead. GitHub's own
  code security configurations (`global`) travel apart from the organization's,
  as `ActualGitHubCodeSecurityConfiguration`, whose settings only say what they make of a repository.
- **`Ruleset` is `open` so `OrgRuleset` can extend it.** The generated
  `Repository.rulesets` is therefore `Map<String, ? extends Ruleset>`; a
  method taking the repository's rulesets declares that wildcard, and
  `RulesetComparison` takes a `Drifty.Ruleset` so both groups share it.
- **A ruleset's empty list says something, and a withheld one says nothing.**
  An empty `bypassActors` is "nobody" and an empty `allowedMergeMethods` is
  "every method", so both are compared, and the request spells both out: the
  empty array, and all three methods. Do not put `NON_EMPTY` back on
  `RulesetRequest.bypassActors`; it dropped the array that clears the list.
  `ActualRuleset.bypassActors` is null when GitHub withholds the list from a
  token that cannot edit the ruleset. REST omits the field then, even for an
  empty list; GraphQL answers one null per actor and an empty array for nobody.
  `RulesetComparison.unwritableBypassActors` reports it as `Unavailable`, and
  the PUT leaves the field out so that fixing another field does not write over
  actors nobody saw. A list with an actor of a kind drifty does not know
  (`ActualRuleset.unknownBypassActors`) is left out the same way, but reported
  as the difference it is: the token is not to blame for that one.
- **A ruleset with a rule drifty does not know is never updated.** The PUT
  replaces every rule, so `RulesetComparison.fixes` turns the whole update into
  `DriftFix.reported` when `ActualRuleset.unknownRules` is not empty. Both
  groups build their fixes there; a new write path has to go through it too.
  An extra one is not deleted either, nor one with an unknown or a withheld
  bypass actor: `RulesetComparison.extraFix` decides for both groups. Both also
  stop at `ActualRuleset.unread`: GraphQL hides some rules of a repository's
  ruleset, and REST did not answer (`docs/request-shape.md`). The
  organization's rulesets come over REST, which shows the rule and the enterprise
  owner its description does not name (seen on 2026-12-28). Should it leave out
  something else, drifty may delete that unawares.
- **`ActualRuleset` has room for one rule of each type.** That is enough: REST refuses
  two of one type (422; tried on 2026-12-29 with `commit_message_pattern`,
  `pull_request` and `required_status_checks`), except that a PUT onto a ruleset that
  already has one of the type answers 200 and keeps only the last one sent. Actions
  policies behave the same (tried on 2026-12-29 with `restrict_action_events`, the
  POST with `require_lockfile` too). Not tried: the website and GraphQL.
- **What the config may leave open, the PUT still has to carry.**
  `doNotEnforceWorkflowsOnCreate` and a workflow's `sha` are compared only when
  declared: GitHub documents no default for the flag, and may name a SHA itself.
  An update replaces the rule, so an undeclared one goes back as `ActualRuleset`
  has it. The SHA belongs to its ref and is dropped when the ref changes.
- **An organization ruleset is written only if drifty can name every repository
  it covers.** The PUT replaces the condition, so a selection by id with one the
  token does not see, or no condition drifty knows, turns the update into
  `DriftFix.reported` (`RepositoryCondition.unknown`). GitHub keeps the id of a
  deleted repository, and answers 422 to a PUT that still has it and changes
  anything; only one that changes nothing gets 200 (tried on 2026-12-28). So do
  not send unknown ids along. Do not leave them out either: GitHub takes that,
  but the repository may only be hidden from the token, and would lose its
  protection. A condition no config can
  declare keeps an extra ruleset from being deleted and out of an export
  (`undeclarable`). Selected repositories were once read as "no restriction" and
  overwritten with a name condition. GitHub takes one kind of condition. drifty
  used to send an empty name condition beside a property, so an empty one that is
  still there is reported. `RepositoryConditions` compares and sends
  them, apart from the group, because organization Actions policies take the same
  three kinds.
- **A repository name in another case matches nothing, and GitHub does not say
  so.** It answers with the name as sent, so the comparison finds no drift.
  `RepositoryCondition.misspelled` finds such names in the listing the run has
  anyway, for rulesets and Actions policies: `RepositoryConditions.mistake` keeps
  the write from going out, and `undeclarable` an extra one from being deleted.
- **A `push` or `repository` ruleset has no ref-name condition.**
  `RulesetComparison.refName` returns null for those targets and the request
  omits the condition (`RulesetRequest.conditions` is `NON_NULL`, since a
  repository push ruleset has no conditions object at all). The schema
  refuses `includePatterns`/`excludePatterns` on them and refuses the
  `repository` target in `Repository.rulesets`, so neither case reaches a
  group. Which rules a target accepts is not checked anywhere: GitHub's 422
  is the report.
- **Code security option sub-objects are nullable, and null means unmanaged.**
  `codeScanningDefaultSetupOptions`, `codeScanningOptions` and
  `secretScanningDelegatedBypassOptions` are compared and sent only when the
  config sets them. Do not give them a default: GitHub picks a runner type
  itself when default setup is enabled, omits `code_scanning_options`
  entirely on a configuration that never set it, and a defaulted object would
  report drift on every configuration created with only a name.
  `dependencyGraphAutosubmitLabeledRunners` is the counter-example and is
  therefore flat, not a fourth object: GitHub returns
  `dependency_graph_autosubmit_action_options` on every configuration, its own
  included, so the field is compared and sent like any of the toggles. Which shape a new sub-option takes is decided by whether GitHub
  returns the object unconditionally, not by it being nested on the wire.
- **`OrgPushProtectionPatternsDriftGroup` sends one request and never a second.**
  The version it carries is outdated once a write went through, so a retry kind by
  kind would run into the 409 meant for somebody else's change. The PATCH keeps a
  provider pattern it leaves out (tried on 2026-12-29); for a custom one that is not
  known. So it carries every kind that is not `not-set`, and the patterns are read
  again: one that changed without being asked to fails the fix.
- **The defaults for new repositories are one `DriftFix`.**
  GitHub keeps one per kind of new repository and moves a kind to whichever
  configuration gets it last. `OrgCodeSecurityConfigurationsDriftGroup.fixDefaults`
  relies on that: gains go out first, each together with what the configuration
  still has, and what is left over is given up last or kept after a refusal. A PUT
  of just the declared value would leave a kind without a default during a swap.
- **A drifted entry with several endpoints gets one `DriftFix` per
  endpoint.** `OrgActionsPermissionsDriftGroup` (policy, allow-list,
  repository selection), `OrgCodeSecurityConfigurationsDriftGroup` (settings,
  attachments), `OrgRunnerGroupsDriftGroup` (settings, selection)
  and `OrgTeamsDriftGroup` (settings, members, maintainers) all do this so a
  rejected write is not reported as having failed the others. A missing entry
  is the exception: its POST returns the id the other writes need, so one fix
  does all of them.
- **A runner group's PATCH names `visibility` only if it changes.** One that says
  `"selected"` empties the list, even if the group is `selected` already, and one
  without `selected_workflows` clears those (tried on 2026-12-26). Writing the
  list again afterwards would leave the group without repositories if that
  request failed. A list sent under another visibility is answered with 204 and
  ignored, so it is not sent after a refused switch.
- **Names are resolved to ids at fix time, never at check time.** Repository
  names resolve through the id map the checker builds from the account's
  listing (`repositoryIds`); a name that is not in it fails the whole fix
  rather than writing a shorter list and reporting success. Logins and team
  slugs the environment group needs resolve with one request each, only when
  a fix runs.

- **No request may replace or remove a secret in `unknownSecrets`.** A group that
  writes secrets asks `SecretValues.isUnknown` before it builds a fix, reports with
  `UnknownSecret.missing` or `.leftAlone`, and returns those GitHub has from
  `unknownSecrets()`. A deletion can take it as well: a listed hook whose
  url was changed looks like one nobody declared. `UnknownSecretsTest` runs all twelve
  kinds of place.
- **A listed webhook is written without its secret, in two requests.** `WebhookRequest`
  carries a whole `config`, and one without the secret removes it. So
  `WebhookReconciler.keepingSecret` sends `WebhookSettingsRequest` (events, active) and
  `WebhookConfigRequest` (content type, TLS) to `/config`. Both keep the secret and every
  field left out, in both scopes (tried on 2026-12-29). Never add a `config` to the one or a
  `secret` to the other: the `unmanaged` entries fail the build then. The answer to
  the first shows a lost secret. Nobody has seen what the answer of `/config` looks
  like without one, so the hook is read again after it.
