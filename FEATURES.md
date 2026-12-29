# Missing Features

Every entry below is done or dropped, and has been since #55. The file is kept
as the record of how each one was implemented, not as a list of work left:
`docs/repository-settings.md` lists the settings left out and the known
faults, `docs/organization-settings.md` the same for an organization,
`FOLLOWUPS.md` holds what is blocked, and SPEC.md's "Future Considerations"
holds what is deliberately out of scope.

## ~~1. Fix All Repository Settings (not just description)~~ DONE

Implemented: `applyFixes()` batches all drifted repo fields (description, homepage, has_issues, has_projects, has_wiki, allow_merge_commit, allow_squash_merge, allow_auto_merge, delete_branch_on_merge, archived) into a single PATCH call. Topics use a separate PUT endpoint via `replaceTopics()`. Topics checking was also added (config, state, diff, fix).

Note: desired values for these settings are currently hardcoded in `OrgChecker` — they need to be moved to `RepositoryArgs` fields (with GitHub defaults) and set via `defaultRepository` in `GitHubCheck.repositories()`.

## ~~2. Fix Security Settings~~ DONE

Implemented: `applyFixes()` now fixes all 4 security settings. Vulnerability alerts and automated security fixes each use dedicated PUT endpoints (`enableVulnerabilityAlerts()`, `enableAutomatedSecurityFixes()`). Secret scanning and push protection use a single PATCH call with a `security_and_analysis` payload via `updateRepository()`.

Note: desired values are currently hardcoded to enabled in `OrgChecker` — they need to be moved to `RepositoryArgs` fields (with GitHub defaults) and set via `defaultRepository` in `GitHubCheck.repositories()`. See Features 20 and 21.

## ~~3. Fix Workflow Settings~~ DONE

Implemented: `applyFixes()` now fixes workflow permissions drift. `GitHubClient.updateWorkflowPermissions()` sends a PUT to `/repos/{owner}/{repo}/actions/permissions/workflow`.

Note: desired values (`default_workflow_permissions: read`, `can_approve_pull_request_reviews: true`) are currently hardcoded in `OrgChecker` — they need to be moved to `RepositoryArgs` fields (GitHub defaults: `write` and `true` respectively) and set via `defaultRepository` in `GitHubCheck.repositories()`.

## ~~4. Fix Branch Protection~~ DONE

Implemented: `applyFixes()` now fixes branch protection drift for public repos. `GitHubClient.updateBranchProtection()` sends a PUT to `/repos/{owner}/{repo}/branches/{branch}/protection`. Both the "missing" and "drifted" cases are handled with a single PUT call.

Note: desired values (`enforce_admins: true`, `required_linear_history: true`, `allow_force_pushes: false`, `required_pull_request_reviews: null`, `restrictions: null`) are currently hardcoded in `OrgChecker` — they need to be moved to a `BranchProtectionArgs` config record and opt-in via a nullable `branchProtectionArgs` field on `RepositoryArgs`. See Features 16 and 17.

## ~~5. Repository Rulesets~~ DONE

Implemented: `RulesetArgs` config defines desired rulesets (name, include patterns, required linear history, no force pushes, required status checks, required review count). `GitHubClient` has full CRUD: `listRulesets()` and `getRuleset()` for reading, `createRuleset()` for creation, `updateRuleset()` for updates. `OrgChecker.checkRulesets()` diffs each desired ruleset against actual state (missing rulesets, include patterns, rule settings, status checks, review count). `applyFixes()` creates missing rulesets via POST and updates drifted ones via PUT, using `buildRulesetRequest()` to construct the payload with target `branch`, enforcement `active`, and all configured rules/conditions.

## ~~6. GitHub Pages Validation and Fixing~~ DONE

Pages endpoint is queried and the github-pages environment is auto-created, but no actual Pages settings are validated (build type, source branch/path, HTTPS enforcement) and no fixes are applied.

## ~~7. Secret Creation via `--fix`~~ DONE

Implemented: `applyFixes()` now fixes missing action secrets and environment secrets. `DRIFTY_GITHUB_SECRETS` env var is parsed as a JSON map in `GitHubCheck.java` and passed to `OrgChecker`. Key format: `<repo>-<secret>` for action secrets, `<repo>-<env>-<secret>` for environment secrets. `GitHubClient` has `getActionSecretPublicKey()`, `createOrUpdateActionSecret()`, `getEnvironmentSecretPublicKey()`, and `createOrUpdateEnvironmentSecret()`. Secrets are encrypted using libsodium sealed-box via `com.goterl:lazysodium-java` before upload. If a secret's value is missing from the map, it stays in the remaining diffs as unfixable. New records `SecretPublicKeyResponse` and `SecretRequest` model the API payloads.

## ~~8. Environment Fixes (reviewers, wait timer, deployment branches)~~ DONE

Implemented: `EnvironmentArgs` extended with `waitTimer`, `deploymentBranchPolicy`, and `reviewers` fields (with builder methods). `EnvironmentDetailsResponse` replaces the former `Environment` record, parsing `protection_rules` (wait_timer, required_reviewers) and `deployment_branch_policy` from the API response, with `getWaitTimer()` and `getReviewerIds()` helpers. `GitHubClient.getEnvironments()` replaces `getEnvironmentNames()` returning full `EnvironmentDetailsResponse` objects; `updateEnvironment()` sends a PUT to `/repos/{owner}/{repo}/environments/{name}`. `RepositoryState` gains an `environmentDetails` map field. `OrgChecker.checkEnvironmentConfig()` diffs wait timer, deployment branch policy, and reviewer sets; `applyFixes()` calls `updateEnvironment()` via `buildEnvironmentUpdateRequest()` for any drifted environments.

## ~~9. Immutable Releases Validation~~ DONE

`RepositoryState` has `boolean immutableReleases` as the 13th field. `RepositoryArgs` has `immutableReleases` boolean field (default `false`) with getter, builder setter, equals/hashCode. `GitHubClient` has `enableImmutableReleases()` (PUT empty body, expects 204) and `disableImmutableReleases()` (DELETE, expects 204). `OrgChecker.fetchState()` calls `getImmutableReleases()` for non-archived repos and passes the boolean to `RepositoryState`. `OrgChecker.computeDiffs()` compares `desired.immutableReleases()` against `actual.immutableReleases()`. `OrgChecker.applyFixes()` calls enable or disable based on the diff. Diff and fix tests cover both enable and disable scenarios.

## ~~10. Owner as CLI Argument~~ DROPPED

Per spec: the owner is the `owner` field on each repository in the config.
`OrgChecker.check()` lists the repositories of each distinct owner it finds and
checks every repository under the owner its own entry declares, so one config
can span several owners. No CLI argument needed.

## ~~11. Configurable Repo Groups with Defaults~~ DONE

Implemented: `RepositoryArgs.Builder` gained a `name(String)` setter (making `toBuilder()` usable as a group-defaults template) and an `addRequiredStatusChecks()` method that appends to the inherited list instead of replacing it. `GitHubCheck.repositories()` was reorganized into four named groups — `pagesSites` (6 repos sharing `.pages()`), `mainCiRepos` (9 repos sharing `main.required-status-check`), `individual` (unique configs), and `archived` — combined into a flat list via `Stream.of(...).flatMap(List::stream).toList()`. A new `RepositoryArgsTest` covers the builder additions.

## ~~12. Human-Readable Fix Previews~~ DONE

Implemented: in check mode (no `--fix`), `OrgChecker.checkOne()` collects the
names of the drift groups that detected drift (the keys of `groupDrifts`, which
only contains groups with non-empty fixes) and passes them as a `fixPreview`
list on `CheckResult.RepoCheckResult.drift(name, diffs, fixPreview)`.
`printReport()` prints a `  Would fix: <group1, group2, ...>` line after the
drift list for each drifted repo. The preview is derived without executing any
fix — it reflects the groups whose `--fix` action would run. In `--fix` mode no
preview is emitted (the fixes are applied instead). Group names (e.g.
`repo_settings`, `advanced_security`, `topics`) are the human-readable tokens;
`CheckResultTest` covers that `drift(...)` carries and defaults the preview.

## ~~13. `--verbose` Flag~~ DROPPED

Per spec update: `--verbose` is dropped. The only CLI flag is `--fix`.

## ~~14. Allow Rebase Merge Check~~ DONE

Implemented: `allowRebaseMerge` field added to `RepositoryArgs` with default `true` (matching GitHub's default). Diff check added in `OrgChecker.checkRepoSettings()` comparing `RepositoryFull.allowRebaseMerge()` against config. Included in the PATCH payload for fixes via `desired.allowRebaseMerge()`.

## ~~15. Visibility Check (No Fix)~~ DONE

Implemented: Changed `RepositoryArgs.visibility()` from `String` to `RepositoryVisibility` enum (matching the API type). Added diff check in `OrgChecker.checkRepoSettings()` comparing `desired.visibility()` against `details.visibility()`. Visibility is check-only — not included in `applyFixes()` so it won't be modified even with `--fix`. Added test `drift_visibility_notMatching()`.

## ~~16. Required Pull Request Reviews in Branch Protection~~ DONE

Implemented: `BranchProtectionArgs` config record with PR review sub-settings: `requiredApprovingReviewCount`, `dismissStaleReviews`, `requireCodeOwnerReviews`, `requireLastPushApproval`. `RepositoryArgs` has `branchProtections` list (nullable = not managed). Added diff checks in `checkBranchProtection()` comparing desired PR review settings against actual. Fix payload includes PR reviews when configured. Tests cover drift detection and fix application.

Note: The branch protection is now fully encapsulated in `BranchProtectionArgs` which includes: `pattern` (the branch's name; a rule for a pattern is only reported, see 60), `enforceAdmins`, `requiredLinearHistory`, `allowForcePushes`, `requireConversationResolution`, `requiredStatusChecks`, plus PR review and restrictions settings. Multiple branch protections can be configured per repo via the list.

## ~~17. Branch Protection Restrictions~~ DONE

Implemented: `BranchProtectionArgs` includes `users`, `teams`, and `apps` lists for push restrictions. Diff checks compare desired restrictions against actual. Fix payload includes restrictions when configured. Tests cover users, teams, and apps restrictions.

## ~~18. Allow Update Branch~~ DONE

The spec lists "Allow update branch" as a managed setting. Not currently checked.

### Plan

- Add `allowUpdateBranch` field to `RepositoryArgs` (default: `false`, matching GitHub's default).
- Add diff check comparing against the API response field.
- Include in the PATCH payload for fixes.

## ~~19. Default Branch Fix~~ DONE

Implemented: `RepositoryArgs` now has a `defaultBranch` field (default: `"main"`, matching GitHub's default). The check was moved from the standalone `computeDiffs()` call (which used hardcoded `"main"`) to `checkRepoSettings()` where it reads `desired.defaultBranch()`. Fix logic was added to `applyFixes()` - the `default_branch` field is now included in the PATCH payload alongside other repo settings. Diff test `drift_defaultBranch_notMain` verifies detection, and fix test `unfixableDiffs_remainInList` was updated to verify the fix is applied. WireMock playback test added for `updateRepository` with `default_branch`.

## ~~20. Security Settings: Make Configurable Per-Repo~~ DONE

Implemented: `RepositoryArgs` now has four configurable boolean security fields: `vulnerabilityAlerts` (default `true`), `automatedSecurityFixes` (default `false`), `secretScanning` (default `true`), `secretScanningPushProtection` (default `true`). `OrgChecker.checkSecuritySettings()` reads desired values from config instead of hardcoding `true`. `applyFixes()` handles both enable and disable paths for all four settings — vulnerability alerts and automated security fixes use dedicated DELETE endpoints (`disableVulnerabilityAlerts()`, `disableAutomatedSecurityFixes()` added to `GitHubClient`); secret scanning settings use a single PATCH call with per-field status, fixing a pre-existing bug where `d.startsWith("secret_scanning")` also matched `secret_scanning_push_protection`. `defaultRepository` in `GitHubCheck.repositories()` sets `automatedSecurityFixes(true)`. WireMock mappings added for GET/DELETE automated-security-fixes and DELETE vulnerability-alerts; playback and recording tests updated.

## ~~21. Additional Security Settings~~ DONE

Implemented: `RepositoryArgs` has four new configurable boolean fields: `secretScanningValidityChecks` (default `false`), `secretScanningNonProviderPatterns` (default `false`), `privateVulnerabilityReporting` (default `false`), `codeScanningDefaultSetup` (default `false`). `SecurityAndAnalysis` record extended with `secretScanningValidityChecks` field. Two new client response records added: `PrivateVulnerabilityReporting` and `CodeScanningDefaultSetup`. `RepositoryState` extended with `privateVulnerabilityReporting` and `codeScanningDefaultSetup` boolean fields (fetched via dedicated GET endpoints). `GitHubClient` has `getPrivateVulnerabilityReporting()`, `enablePrivateVulnerabilityReporting()`, `disablePrivateVulnerabilityReporting()`, `getCodeScanningDefaultSetup()`, `enableCodeScanningDefaultSetup()`, `disableCodeScanningDefaultSetup()`. `OrgChecker.fetchState()` fetches both new settings for non-archived repos. `checkSecuritySettings()` diffs all four new settings. `applyFixes()` fixes: validity checks and non-provider patterns via `security_and_analysis` PATCH; private vulnerability reporting via PUT/DELETE; code scanning default setup via PATCH with `{"state": "configured"|"not-configured"}`. `defaultRepository` in `GitHubCheck.repositories()` enables `secretScanningValidityChecks`, `secretScanningNonProviderPatterns`, and `privateVulnerabilityReporting`. WireMock mappings added for all new GET/PUT/DELETE/PATCH endpoints; playback and diff/fix tests added.

## ~~22. Ruleset: All Rule Types~~ DONE

Implemented: Extended `Rule` sealed interface with new record types confirmed against the GitHub API schema (`schemas/repos/{owner}/{repo}/rules/branches/{branch}/get/schema.json`): `Creation`, `Deletion`, `RequiredSignatures` (no-param rules), `Update` (with `updateAllowsFetchAndMerge` boolean param), `CommitMessagePattern`, `CommitAuthorEmailPattern`, `CommitterEmailPattern`, `BranchNamePattern`, `TagNamePattern` (all using a shared `PatternParameters` record with `name`, `negate`, `operator`, `pattern`; operator is a `RulePatternArgs.PatternOperator` enum with values `STARTS_WITH`, `ENDS_WITH`, `CONTAINS`, `REGEX`), and `RequiredDeployments` (with `requiredDeploymentEnvironments` list). `RulesetArgs` extended with corresponding fields and builder methods. `OrgChecker.checkRulesets()` extended with diff checks for all new types; pattern rules use a `checkPatternRule()` helper. `buildRulesetRequest()` extended to build all new rule types.

## ~~23. Ruleset: Bypass Actors~~ DONE

Implemented: `BypassActorArgs` config record added (reusing `RulesetDetailsResponse.BypassActor.ActorType` and `BypassMode` enums). `RulesetArgs` has a `bypassActors` list (default empty). `RulesetRequest` extended with a `bypassActors` field (`@JsonInclude(NON_NULL)`) using a nested `BypassActorRequest` record that reuses the same enums (serializing correctly as `"Integration"`, `"OrganizationAdmin"`, etc.). `OrgChecker.checkRulesets()` diffs desired vs actual bypass actors as a set of `actorType:actorId:bypassMode` strings. `buildRulesetRequest()` maps `BypassActorArgs` to `BypassActorRequest`.

## ~~24. Ruleset: Delete Extra Rulesets~~ DONE

Implemented: `OrgChecker.checkRulesets()` now identifies actual rulesets not in desired config and adds `ruleset.<name>: extra` diffs. `applyFixes()` iterates extra rulesets and calls `GitHubClient.deleteRuleset()` for each. `GitHubClient.deleteRuleset(owner, repo, rulesetId)` sends `DELETE /repos/{owner}/{repo}/rulesets/{id}` and expects 204.

## ~~25. Missing Repo Detection~~ DONE

Implemented: `OrgChecker.check()` compares the configured repositories against
the set of repo names returned by `listOrgRepos()`; any config repo not found
in the org is added as a `CheckResult.RepoCheckResult.missing(name)` with the
`MISSING` status. `printReport()` prints a `[MISSING] <name>: in config but not
found in org` line and a `Missing:` summary count (`CheckResult.missingCount()`).
`CheckResult.hasDrift()` now returns `true` when `missingCount() > 0`, so a
missing repo causes a non-zero exit code. `CheckResultTest` covers
`missingCount()` and the `hasDrift()` behaviour for missing/unknown repos.

## ~~26. Move Hardcoded Desired Values from OrgChecker to RepositoryArgs~~ DONE

Implemented: Added nine new fields to `RepositoryArgs` with GitHub-matching defaults:
- `hasIssues` (default: `true`)
- `hasProjects` (default: `true`)
- `hasWiki` (default: `true`)
- `allowMergeCommit` (default: `true`)
- `allowSquashMerge` (default: `true`)
- `allowAutoMerge` (default: `false`)
- `deleteBranchOnMerge` (default: `false`)
- `defaultWorkflowPermissions` (default: `WRITE` via `WorkflowPermissions.DefaultWorkflowPermissions` enum)
- `canApprovePullRequestReviews` (default: `true`)

Updated `OrgChecker.checkRepoSettings()` to read desired values from `RepositoryArgs` instead of using hardcoded literals. Updated `OrgChecker.checkWorkflowPermissions()` to accept a `desired` parameter and read `defaultWorkflowPermissions` and `canApprovePullRequestReviews` from config. Updated `OrgChecker.applyFixes()` to use `desired` values when constructing the PATCH payload for repo settings and workflow permissions. Set non-default desired values in `defaultRepository` in `GitHubCheck.repositories()`: `allowMergeCommit(false)`, `allowSquashMerge(false)`, `allowAutoMerge(true)`, `deleteBranchOnMerge(true)`, `defaultWorkflowPermissions(READ)`, `canApprovePullRequestReviews(true)`.

## ~~27. Additional Repository Settings~~ DONE

Implemented: Eight new settings added to `RepositoryArgs` (with GitHub-matching defaults) and wired into `checkRepoSettings()` and the PATCH payload in `applyFixes()`:
- `hasDiscussions` (default: `false`) — discussions tab
- `isTemplate` (default: `false`) — make repo available as a template
- `allowForking` (default: `true`) — allow forking of private repos
- `webCommitSignoffRequired` (default: `false`) — require sign-off on web-UI commits; a `false` is left alone where the organization requires it
- `squashMergeCommitTitle` (default: `"COMMIT_OR_PR_TITLE"`) — default title for squash merges
- `squashMergeCommitMessage` (default: `"COMMIT_MESSAGES"`) — default message for squash merges
- `mergeCommitTitle` (default: `"MERGE_MESSAGE"`) — default title for merge commits
- `mergeCommitMessage` (default: `"PR_TITLE"`) — default message for merge commits

All fields are already present in `RepositoryFull` (fetched from the API), so no new API calls were needed.

## ~~28. GitHub Advanced Security (GHAS)~~ DONE

Implemented: `RepositoryArgs` has an `advancedSecurity` boolean field (default
`false`) wired through the Pkl schema (`config/drifty.pkl`) and `PklConfigLoader`.
`AdvancedSecurityDriftGroup` diffs `desired.advancedSecurity()` against the
actual `securityAndAnalysis.advancedSecurity().status()` (read via the
`OrgChecker.securityFlag()` helper) and fixes via PATCH
`security_and_analysis.advanced_security.status` (`"enabled"`/`"disabled"`).
Enabling GHAS on a private repo that lacks a paid plan makes the PATCH fail;
`applyFixes()` already catches per-group fix exceptions and leaves the diff in
the remaining list, so such failures are reported but not fatal.

## ~~29. Secret Scanning AI Detection~~ DONE

Implemented: `RepositoryArgs` has a `secretScanningAiDetection` boolean field
(default `false`) wired through the Pkl schema and `PklConfigLoader`.
`SecretScanningAiDetectionDriftGroup` diffs against
`securityAndAnalysis.secretScanningAiDetection().status()` and fixes via PATCH
`security_and_analysis.secret_scanning_ai_detection.status`.

## ~~30. Secret Scanning Delegated Alert Dismissal~~ DONE

Implemented: `RepositoryArgs` has a `secretScanningDelegatedAlertDismissal`
boolean field (default `false`) wired through the Pkl schema and
`PklConfigLoader`. `SecretScanningDelegatedAlertDismissalDriftGroup` diffs
against `securityAndAnalysis.secretScanningDelegatedAlertDismissal().status()`
and fixes via PATCH
`security_and_analysis.secret_scanning_delegated_alert_dismissal.status`.

## ~~31. Secret Scanning Delegated Bypass~~ DONE

Implemented: `RepositoryArgs` has a `secretScanningDelegatedBypass` boolean
(default `false`) and a `secretScanningDelegatedBypassReviewers` list of
`SecretScanningBypassReviewerArgs` (reviewer id + `ReviewerType` enum
`TEAM`/`ROLE`), wired through the Pkl schema (`SecretScanningBypassReviewer`
class + `SecretScanningBypassReviewerType` typealias) and `PklConfigLoader`. The
client `SecurityAndAnalysis` record gained a `secretScanningDelegatedBypassOptions`
field (`DelegatedBypassOptions` holding a `List<BypassReviewer>`) so the same
record models both the GET response and the PATCH request.
`SecretScanningDelegatedBypassDriftGroup` diffs the enabled status and — only
when enabled — the reviewer set (compared as `TYPE:id` strings). The fix sends a
single PATCH with `security_and_analysis.secret_scanning_delegated_bypass.status`
and, when enabled, `security_and_analysis.secret_scanning_delegated_bypass_options.reviewers`
(`reviewer_id` + `reviewer_type`). Actual reviewers are read via the
`OrgChecker.bypassReviewers()` helper.

## ~~32. Pkl as the Default Configuration~~ DONE

Implemented: Pkl is now the only configuration mechanism. The hardcoded Java config method `GitHubCheck.repositories()` was removed. `GitHubCheck.main()` resolves a config path — the value of `--config <path>` when supplied, otherwise `./drifty.pkl` in the working directory — and exits with code 1 and `ERROR: config file not found: <path>` if it is missing. `PklConfigLoaderTest` was reworked from a Java/Pkl equivalence check into a smoke test that loads `config/ArloL.pkl`. `SPEC.md` was updated to describe the Pkl configuration model.

## ~~33. Secret Drift Detection via State File~~ DONE

Implemented: drifty keeps a JSON state file (default `drifty-state.json` next to the config file, override with `--state <path>`) recording, per managed secret, the `updated_at` timestamp it last observed and a salted SHA-256 hash of the value it last pushed. New package `io.github.arlol.githubcheck.state` holds `DriftyState` (in-memory model with `hash()`, `recordActionSecret()`/`recordEnvironmentSecret()` and nullable record lookups) and `StateStore` (load/save). `GitHubClient.getActionSecretNames()`/`getEnvironmentSecretNames()` were renamed to `getActionSecrets()`/`getEnvironmentSecrets()` returning `List<Secret>`; `getActionSecret()`/`getEnvironmentSecret()` were added to read a single secret's `updated_at` after a PUT. `RepositoryState` now carries `List<Secret>`. The secret drift groups compare the recorded timestamp and value hash: a missing timestamp baseline is `SecretMissingBaseline` ("exists but has no recorded baseline"), a timestamp mismatch is `SecretChanged` ("changed outside drifty"), a value-hash mismatch is `SecretValueChanged` ("config value changed since last push"). `--fix` only pushes drifted secrets and records the new timestamp and hash. This detects both out-of-band edits and secret rotation.

## ~~34. Partial Management: Per-Repo Managed Drift Groups~~ DONE

Implemented: each repo declares which drift groups drifty manages, via a
`managed` field on the Pkl `Repository` — `mode = "all_except"` (the default,
with an empty list, so existing config needs no migration) or `mode = "only"`,
plus a `groups` listing. Group names became a `GroupName` typealias in
`config/drifty.pkl` listing all 23 groups, so codegen emits the enum and
`DriftGroup.name()` returns `Drifty.GroupName` instead of a `String`; generated
enums carry their source string, so drift paths and the `Would fix:` line print
unchanged. `DriftPathNamespacingTest` asserts the group list and the enum's
constants match in both directions, replacing a hand-maintained mirror list.

`ManagedGroups` (new, in `drift`) turns the declaration into a predicate:
`of(Drifty.Managed)`, `all()`, `manages(GroupName)` and `unmanaged()`.
`OrgChecker.createDriftGroups` derives it from `desired.managed` internally —
keeping its signature, and with it 92 test call sites — and drops unmanaged
groups in a single `onlyManaged` filter over the finished list, so a group added
later is filtered without its author knowing the feature exists. The archived
short-circuit passes through the same filter.

`OrgChecker.fetchState` takes the `ManagedGroups` as a third parameter and
guards each fetch, because filtering the group alone would still send its
requests and a repo in a foreign org is where those 403. `fetchSecurityFlags`
guards its five flags with short-circuiting `&&`. `RepositoryState.workflowPermissions`
is null when that group is unmanaged, since it holds the response type rather
than an `Optional` and nothing reads it once the group is filtered out.
`CheckResult.RepoCheckResult` gained an `unmanaged` component, printed as an
`Unmanaged:` line for OK and DRIFT repos — group names only, since their values
were never fetched.

Also fixed here: `OrgChecker.fetchRulesets` now drops rulesets whose
`sourceType` is `ORGANIZATION`. The listing endpoint's `includes_parents`
defaults to true, and `RulesetSourceType` was parsed but read nowhere, so
`RulesetDriftGroup` reported every org ruleset as `extra (should not exist)` and
`--fix` issued a repo-scoped DELETE that endpoint cannot serve.

## ~~35. Write the State File Only When It Has Something to State~~ DONE

Implemented: `StateStore.save` no longer writes unconditionally. It returns
early when `DriftyState.isEmpty()` — no repository holds a secret record — so a
`--fix` run over a config with no managed secrets, or one that pushes nothing,
creates no `drifty-state.json` at all. Otherwise it serializes to a byte array
and skips the write when the existing file already holds exactly those bytes,
so a repeat `--fix` does not touch the file's mtime.

A salt generated during the run does not count as content: it is only
meaningful next to the hashes it produced, and with no record persisted the
next run is free to generate a different one. `isEmpty()` is `@JsonIgnore`d
because `DriftyState` is serialized with field visibility `ANY`, which leaves
Jackson's default public-getter detection in place — an `isX()` method would
otherwise be written into the file as a field.

## ~~36. Organization Settings~~ DONE

Implemented: `config/drifty.pkl` grew two top-level mappings keyed by login,
`organizations: Mapping<String, Organization>` and `users: Mapping<String,
User>`, and `Repository.owner` went away — a repository's owner is now the key
of the block it sits in, so a config can no longer name an owner nothing else
declares. `User` is a separate class holding only `repositories`, which makes
org settings on a personal account unrepresentable rather than settable and
ignored. `config/ArloL.pkl` was replaced by `config/example.pkl`, which names
no real account and exists so `./mvnw exec:java`, `PklConfigLoaderTest` and
SPEC.md have a complete config to point at.

Four organization drift groups, named in a new `OrgGroupName` typealias:
`org_settings` (thirty-two settings from `GET /orgs/{org}`, twenty-three of which the
PATCH accepts and nine of which it does not), `org_actions_permissions` (the
policy plus the `selected-actions` allow-list, two endpoints and so two
`DriftFix` values), `org_workflow_permissions` and `org_action_secrets`.
`OrgManaged` mirrors `Managed` over `OrgGroupName`, so a repository group named
in an organization's `managed` block fails at config-eval.

`DriftGroup` became `DriftGroup<N extends Enum<N>>` and `ManagedGroups` became
`ManagedGroups<N>` built from a class token, so one `detect()` namespaces both
scopes and neither scope's group names can be used in the other. Existing
groups changed their `extends` clause and nothing else.

`OrgChecker` was renamed `RepositoryChecker` — with organizations in the
picture, a class called `OrgChecker` that checks repositories misdirects every
reader — and the new `OrganizationChecker` sits beside it. `GitHubCheck.main`
lists each account's repositories once and hands the listing to both, which is
also what lets the org secrets group turn configured repository names into the
IDs the secrets endpoint wants. `DriftFixer` and `Report` were extracted from
the old checker; `CheckResult` became `CheckResult(List<Entry> orgs,
List<Entry> repos)` with `RepoCheckResult` renamed `Entry` and shared by both
sections. Organizations never report `UNKNOWN`: enumerating every organization
a token can see is not drift.

`OrgSettingsDriftGroup` follows `RepoSettingsDriftGroup` exactly — a `Setting`
table pairing each comparison with its builder call, a PATCH body built from
the drifted entries alone, and a per-field re-send when a multi-field request
is rejected. `members_can_create_internal_repositories` is the reason: GitHub
422s it on any organization outside Enterprise, even when it already holds the
wanted value, so a body built from the desired config would fail a description
change over a setting that had not drifted. The nine settings the PATCH does not
accept carry a null `write` and report as unfixed, the shape repository
`visibility` already used.

`DriftyState` gained `organizations` beside `repositories`, holding the same
`updated_at` and salted value hash per secret. Values come from
`DRIFTY_GITHUB_SECRETS` under `org-<org>-<secret>`; the prefix is what keeps
the key from colliding with a repository's `<repo>-<secret>` when an
organization and a repository share a name. The key was added without a version
bump, and `isEmpty()` accounts for org records so a run that records only those
still writes the file.

## ~~37. Environment Reviewers, Branch Policies and Extra Environments~~ DONE

Implemented: `Environment` gained `preventSelfReview`, `reviewerUsers`,
`reviewerTeams`, `protectedBranches`, `customBranchPolicies`,
`deploymentBranchPatterns` and `deploymentTagPatterns`. Reviewers are compared
as the set of `User:<login>` and `Team:<slug>` strings; GitHub's PUT wants
numeric ids, so the fix resolves each through `GET /users/{login}` and
`GET /orgs/{org}/teams/{slug}` at fix time only. Deployment branch policies are
compared as `branch:<pattern>` / `tag:<pattern>` strings, read only when
either side has custom policies on (the listing 404s otherwise), and each
policy is its own `DriftFix`: a missing one is created, then an extra one deleted.
Extra environments are reported and left alone.

## ~~38. Branch Protection Completions~~ DONE

Implemented: `strictStatusChecks`, `allowDeletions`, `blockCreations`,
`lockBranch`, `allowForkSyncing`, the dismissal restrictions
(`dismissalUsers` / `dismissalTeams` / `dismissalApps`) and the bypass
allowances (`bypassPullRequestUsers` / `-Teams` / `-Apps`) — the rest of the
PUT body. `strictStatusChecks` replaces the `false` the comparison and the
request had hardcoded.

## ~~39. Ruleset Completions and `RulesetComparison`~~ DONE

Implemented: `Ruleset` gained `target`, `enforcement`, `excludePatterns`,
`strictRequiredStatusChecks`, the full `pullRequest` parameters (replacing
`requiredReviewCount`; the rule's presence is what says pull requests are
required), `mergeQueue`, `workflows`, `filePathRestrictions`,
`maxFilePathLength`, `fileExtensionRestrictions` and `maxFileSize`. The
comparison and request building moved out of `RulesetDriftGroup` into
`RulesetComparison`, because the organization group needs the same code with
a different endpoint.

## ~~40. Actions Variables~~ DONE

Implemented: `action_variables`, `environment_variables` and
`org_action_variables`. Plaintext, so the value is compared directly and no
state file is involved; a missing variable is POSTed and a drifted one
PATCHed. `OrgVariable` is `OrgSecret` with a value, and its selected
repositories are resolved and compared the way the org secrets group's are.
Extras are reported and never deleted, since deleting one discards a value the
config never held.

## ~~41. Webhooks~~ DONE

Implemented: `webhooks` and `org_webhooks` over one `Webhook` class, keyed by
a name of the operator's choosing because GitHub has no name for a hook; the
url is the identity. The secret is the one field GitHub never returns, so it
is handled the way secrets are: `DriftyState` gained `webhook_secrets` on both
the repository and the organization record, the `--fix` preflight counts a
hook with `secret = true` under `<repo>-webhook-<name>` and
`org-<org>-webhook-<name>`, and `WebhookReconciler` — the logic the two groups
share — fixes every drift with one request carrying the whole config and
records the new `updated_at`. Extra hooks are deleted, and the report says what
they were.

## ~~42. Custom Properties~~ DONE

Implemented: `org_custom_properties` manages the definitions and
`custom_properties` the values. Two value mappings on the repository
(`customProperties` and `customMultiSelectProperties`) because Pkl's codegen
turns `String | Listing<String>` into `Object`; `ActualTypes` splits a
`default_value` or `value` by its JSON shape the same way. Only the properties
the config names are compared on a repository, since the organization's schema
decides which exist. Enterprise-owned definitions are dropped before comparing
and extra definitions are reported, never deleted.

## ~~43. Organization Rulesets~~ DONE

Implemented: `OrgRuleset extends Ruleset` in the schema — `Ruleset` became
`open` for it, which turns `Repository.rulesets` into
`Map<String, ? extends Ruleset>` on the Java side — with the repository name
and property conditions only an organization ruleset has.
Repositories picked one by one followed later (`repositories`).
`OrgRulesetDriftGroup` is `RulesetDriftGroup` on the organization endpoints
plus those conditions; everything else is `RulesetComparison`'s.
`RulesetSourceType` gained `Enterprise`, and both sides drop enterprise
rulesets before comparing. On the Free plan GitHub refuses the listing with a
request to upgrade; only a declared ruleset is then reported, as unavailable.

## ~~44. Code Security Configurations~~ DONE

Implemented: `org_code_security_configurations`. The nineteen
`enabled`/`disabled`/`not_set` toggles sit in one map on
`ActualCodeSecurityConfiguration`, keyed by wire name, and the group compares
them from a table. Three writes per configuration, each its own `DriftFix`:
settings (PATCH, or POST for a missing one), `defaultForNewRepos`
(`PUT .../defaults`, read from the defaults listing) and attachments
(`POST .../attach` with the ids resolved from the account's listing). Extra configurations and repositories attached
outside the config are reported and left alone. The schema refuses secret
scanning without Advanced Security, as GitHub does. Secret scanning, its
push protection, the two delegated alert dismissals and
`secretScanningExtendedMetadata` are compared only when declared. A new configuration
is sent `"not_set"` for the first two. Without Advanced Security GitHub takes them only
as `"disabled"`, so one that does not say so is reported and not written.

`githubCodeSecurityConfigurations` says what the organization uses GitHub's own
configurations for: as the default for new repositories, or attached to some. Each
is compared only when declared.

A repository's switches are left to the configuration it is attached to unless its
entry declares them. One that contradicts an enforced configuration, or the one the
config attaches it to, is reported and not written, and nothing the entry declares on
is switched off by attaching. What else attaching may switch off, the check names per
configuration, and `--fix` again. A repository moved to another configuration no longer
counts as extra in the old one. An export leaves the configuration's switches out.

## ~~45. Teams, Organization Members and Collaborators~~ DONE

Implemented: `org_teams`, `org_members` and `collaborators`. Teams are matched
by slug, their direct members read with their roles over GraphQL, without those
of child teams, and fixed with one membership PUT per missing login, and a `parent` slug is written as the id resolved from the
listing already read. Members come from two role listings and are fixed with
the membership PUT that also invites. Collaborators are the direct ones only;
the permission is read from GitHub's permission booleans, which spell
`triage` and `maintain` where `role_name` does not agree with the config's
vocabulary, and team access is written through the organization's team
endpoint — a repository under a personal account reports a `teamPermissions`
entry as a config error. Every kind of membership GitHub has that the config
does not list is reported and left in place, except the token owner's in a team
`--fix` has just created. A team's `name` and `privacy` are compared and written
only when declared, and an owner of the organization matches as a member or a
maintainer.

## ~~46. Runner Groups and Actions Repository Selection~~ DONE

Implemented: `org_runner_groups`, matched by name, with settings on a PATCH
and the repository selection on its own PUT; the default group is never extra
and never deleted, every other undeclared group is. `ActionsPermissions`
gained `selectedRepositories`, read whenever GitHub answers
`enabled_repositories = "selected"`, compared when either side is `selected`
and written through `PUT /orgs/{org}/actions/permissions/repositories` — the
item the spec had deferred. `OrgActionsPermissionsDriftGroup` now receives the
repository id map the secrets group already did.

## ~~47. Push and Repository-Target Rulesets~~ DONE

Implemented: `RulesetTarget` gained `push` and `repository`. A push ruleset
is the same group on the same endpoints with no conditions: the schema
refuses ref patterns on one, `RulesetComparison.refName` returns null for
the two ref-less targets, and `RulesetRequest.conditions` is omitted when
null rather than sent as `{}`. The `repository` target is an organization
ruleset's — `Repository.rulesets` is a `Mapping<String, Ruleset(target !=
"repository")>` — and carries the repository conditions without a ref-name
one. The file rules a push ruleset takes were already in `Ruleset`; drifty
does not check which rules a target accepts, so a rejected one is a failed
fix with GitHub's message.

## ~~48. Code Security Configuration Sub-Options~~ DONE

Implemented: `codeScanningDefaultSetupOptions` (runner type and label) and
`secretScanningDelegatedBypassOptions` (reviewers with id, type and mode) on
`CodeSecurityConfiguration`, both nullable: a config that leaves one out
says nothing about it, the group neither compares it nor sends it, and
GitHub keeps what it has. `ActualCodeSecurityConfiguration` carries them
flattened — a null runner object reads as `not_set`, a reviewer without a
`mode` as `ALWAYS` — and the settings PATCH carries them beside the toggles.

## ~~49. The Remaining Code Security Sub-Options~~ DONE

Implemented: `CodeSecurityConfiguration` gains `codeScanningOptions`
(`allowAdvanced`) and `dependencyGraphAutosubmitLabeledRunners`.

The two are not the same shape, because GitHub does not return them the same
way. `code_scanning_options` is omitted on a configuration that never set it,
and answers `allow_advanced` as null within the object when it has one, so it
is a nullable object like `codeScanningDefaultSetupOptions`: compared and sent
only when the config sets it. `dependency_graph_autosubmit_action_options`
comes back on every configuration — GitHub's own provided ones included, which
never set it — so its single field is flat, defaulted to GitHub's `false`, and
compared and sent like any of the toggles.

`code_security` and `secret_protection` are
left out for good: POST and PATCH accept them, GET returns neither, and
`advancedSecurity` already carries the same split.

## ~~50. Export~~ DONE

Implemented: `drifty --export <login>...` reads every group `RepositoryChecker`
and `OrganizationChecker` know how to fetch, with everything managed, and
writes a Pkl file amending `config/drifty.pkl` that carries only the settings
that differ from the schema's defaults — `SchemaDefaults` evaluates the
schema for those, the same way `testsupport.Desired` does for tests.
`PklNode`/`PklWriter` are a small node tree and renderer shared by every
section exporter, so a section is a list of field comparisons rather than a
string builder. A group whose own read fails (`FetchFailures.collecting()`)
is named in that entry's `managed` block and gets a `//` note where its
section would sit, instead of aborting the account, and a repository whose own
details cannot be read becomes a note in the listing instead of losing every
other repository's export. A check-only
setting (`visibility`, nine organization settings) is exported as a field with
a note beside it — the field keeps the file round-tripping, the note says
`--fix` will never act on it. `ExportRoundTripTest` loads the exported file
back through the real checker against the same fixture the export was taken
from and asserts zero drift; `SchemaCoverageTest` fails the build when a
schema field has no corresponding exporter line, which is what keeps that
round trip meaningful rather than two omissions agreeing with each other.
Secret values are never returned by GitHub: the file lists their keys in
`unknownSecrets`, and a note beside each section says so.

## ~~51. Reject unknown arguments and print a usage~~ DONE

Implemented: `GitHubCheck.unknownArguments` walks the argument list against
`BOOLEAN_FLAGS`, `VALUE_OPTIONS` and `EXPORT` and returns everything drifty
would otherwise have discarded; `main` refuses the invocation with exit 1 when
that list is not empty, before any request is sent. `usage()` is the text
`--help` (and `-h`) prints, ahead of the token check so it works with no
environment at all, and `usage_namesEveryArgumentDriftyAccepts` reads the
accept-lists rather than a hand-kept copy, so an argument cannot be accepted
without being documented. `handledVersion` moved from "the single argument is
`--version`" to "the arguments contain `--version`", since an argument beside
it is now refused rather than silently turning the run into a check.

Issue #140: an unrecognised argument fell through to a plain check run, so
`--fixx` checked and exited 1 on drift (reading as a fix with nothing to do),
`--confg other.pkl` read the very file the flag was meant to replace, and
`--exports ArloL` checked instead of exporting and dropped the login too. An
option still swallows whatever follows it — `--config --fix` names a config
file called `--fix` — because `optionValue` reads it that way and the rest of
the run uses that value.

## ~~52. Leave an unreadable group unmanaged in the exported file~~ DONE

Implemented: `AccountExporter.addUnmanagedGroups` turns the failures
`FetchFailures.collecting()` gathered into the entry's own `managed` block —
`managed { groups { "custom_properties" } }`, with `mode` omitted because its
schema default of `all_except` already reads a named group as excluded. It
runs first for an organization and right after `name` for a repository, which
is where the schema orders the field, and before the archived branch:
`RepositoryChecker.fetchState` reads a group for an archived repository too.
The per-group notes stay where they were — they say *why* a group is
unmanaged, beside the section it would have filled; `managed` says *that* it
is, in the one place a later run reads.

Issue #136: the note was the only record, and a `//` comment is the one form a
later run cannot act on, so the file the README points people at as their
starting config was one drifty could not check — `drifty --export ArloL`
noted `custom_properties` on all 102 entries and the next `drifty` run died on
the first of those requests. `ExportRoundTripTest`'s
`aGroupTheExportCouldNotReadIsLeftUnmanagedSoTheFileStillChecks` 403s one
organization group and one repository group, keeps both 403s stubbed for the
check that follows, and asserts the round trip is clean — so it passes because
the requests are no longer sent, not because the endpoints recovered. The
stderr summary says "left unmanaged in the file" rather than "noted in the
file instead" for the same reason.

## ~~53. Export a file `pkl format` leaves alone~~ DONE

Implemented: `PklWriter` writes an empty body as `{}` on the line that opens
it, and moves a scalar assignment's value onto its own line once the
assignment would pass `LINE_WIDTH` — 100 columns, the width `pkl format`
0.32.1 breaks at, measured against the real formatter rather than assumed.
`NOTE_WIDTH` stays at 80 and is only where comments wrap, which is drifty's
own readability choice: the formatter never rewraps a comment. Those two
shapes are the whole difference; a block header, a listing element and a
comment are left where they are however long they get.

Issue #138: the README points `--export` at people adopting drifty for an
account that already exists, and drifty-arlol's `ci.yaml` runs `pkl format
--diff-name-only drifty.pkl`, so the exported file failed a formatting check
on its first CI run — 85 diff lines on a 4165-line export of a
102-repository account, all of them one of those two shapes.
`ExportRoundTripTest`'s repository fixture now carries a description long
enough to wrap, so the round trip also proves a wrapped assignment is still
the same string Pkl reads back.

## ~~54. Count the export's unreadable groups the way it lists them~~ DONE

Implemented: `ExportRunner.reportUnreadableGroups` counts the distinct group
names it prints, and names the number of cases behind them — `2 group(s)
could not be exported in full and are left unmanaged in the file (3 cases):
action_secrets, rulesets` — whenever that number is larger. Both
numbers survive, each saying what it counts; a single failure prints the line
it always did, since there is nothing to tell apart.

Issue #147: the count was `unreadableGroups.size()` against a `.distinct()`
list, so the two disagreed for every account whose repositories share a
permission gap — the common shape. A four-repository organization 403ing on
three groups per repository and two of its own reported `14 group(s) ...` above
five names, which reads left to right as nine names missing from the line. The
reads still say what the names cannot: one repository lacking a scope and the
whole token lacking it produce the same names.

## ~~55. The repository's owner is not one of its collaborators~~ DONE

Implemented: `ActualTypes.collaborators` takes the owner login and drops that
entry from the listing, and `CollaboratorsDriftGroup` reports a config that
names the owner the way it reports a team on a personal repository — an item
with a reason, never a PUT. `DriftFix` grew an `actionable` flag, false for the
items drifty only reports, and `DriftFixer.fixPreview` builds the `Would fix:`
line from the groups that hold at least one actionable drifted fix.

Issue #156: `GET /repos/{owner}/{repo}/collaborators?affiliation=direct` lists
the owner of a personal account's repository, as admin, so every one of them
reported its own owner as an extra collaborator. 43 of the 101 repositories in
the run that found this drifted, all 43 on that, 36 of them on nothing else.
The grant is the ownership itself: it cannot be added, changed or removed, and
keeping it also wrote the owner into every repository `--export` produced.

The `Would fix: collaborators` line under it was the second half. Every
reported item carries a reason `--fix` prints instead of writing, but the
preview was built from the drifted groups' names alone, so check mode offered
to remove the owner from their own repositories. It now skips a group with no
fix that can act.

## ~~56. Features a repository cannot have~~ DONE

Implemented: `RepositoryStateReader` records in `UnavailableFeatures` why a
repository cannot have a feature. It reads each reason from where GitHub
states it:

| Feature | Where the reason comes from |
|---------|-----------------------------|
| The eight `security_and_analysis` toggles | The repository's visibility, its owner type and whether the section is present (`ActualTypes`) |
| Code scanning default setup | The 403 message from its endpoint (`FeatureUnavailableException`); a scope 403 is reported with its own reason |
| Wiki, auto-merge, rulesets | The owner's plan (`AccountPlans`): `GET /orgs/{org}`, or the refusal to list a private repository's rulesets, read once per account and only for a private repository whose wiki is off |

`RepositoryChecker` replaces a single-toggle group with
`UnavailableDriftGroup`, and `RepoSettingsDriftGroup` turns `has_wiki` into a
`SettingTable.Setting.unavailable` row. A config that wants the feature off
matches. One that wants it on gets a `DriftItem.Unavailable` with the reason,
and `--fix` does not offer it.

Issue #202: a private repository on a Free personal account, configured with
nothing but `visibility = "private"`, failed its whole check on code scanning's
403. With `code_scanning_default_setup` left unmanaged, it drifted on
`has_wiki` and both secret scanning toggles. Those come from the schema's
defaults, and no write can turn them on.

## ~~57. Environments on plans without required reviewers~~ DONE

Issue #288: the environment PUT always sent `wait_timer`,
`prevent_self_review` and `reviewers`, and a private repository of a Free
organization answers 422 to them even at their defaults. They are now sent
only when the config or GitHub holds a non-default value.

## ~~58. Delete the secrets drifty pushed~~ DONE

Issue #289: an undeclared Actions, environment or organization secret is
deleted by `--fix`, and its state record dropped, when the record's
`updated_at` matches GitHub's. A secret with no record, or one changed since
the push, is still reported and left alone (`ExtraSecret`).

## ~~59. Branch protection: signatures, nobody, private repositories~~ DONE

Implemented: `BranchProtection.requiredSignatures` is written through its own
endpoint, after the PUT that creates the protection. `restrictPushes` and
`restrictDismissals` say "nobody may", which three empty lists could not; the
second is reported only, because GitHub's API cannot set it. Protections on
private repositories are compared like public ones, and are unavailable
(`UnavailableFeatures.branchProtection`) on a Free plan.

## ~~60. Repository Actions policy~~ DONE

Implemented: `actions_permissions` (Actions on or off, the allowed actions,
SHA pinning, the allow-list), `fork_pull_request_approval` and
`artifact_and_log_retention`. The fields are unset by default. An unset one is
not compared and costs no request (`OptInReads`), because GitHub's defaults are
looser than what a repository may have been hardened to by hand. An export
leaves out what GitHub gives an untouched repository, and in an organization what
equals the organization's value, which a stale copy would otherwise undo. The
endpoints for private repositories are number 68.

## ~~61. Workflows that are switched off~~ DONE

Implemented: `WorkflowStateDriftGroup` (`workflow_state`) compares the states
in `GET /repos/{owner}/{repo}/actions/workflows` with `disabledWorkflows`.
GitHub switches scheduled workflows off by itself after 60 days without
activity in a public repository, and nobody noticed. SPEC.md's table says which
state is drift and which of them `--fix` changes. A workflow whose file is gone
from the default branch is ignored: GitHub goes on listing it as switched off.

## ~~62. Dependabot secrets~~ DONE

`Repository.dependabotSecrets` is managed the way `actionsSecrets` is, as its
own group `dependabot_secrets`. `SecretReconciler` holds the comparison for
both. Values come from `DRIFTY_GITHUB_SECRETS` under
`dependabot/<repo>-<secret>`, and the state file has a `dependabot_secrets`
section per repository. The state file also keeps sections it does not know
from now on, so the next such addition survives an older drifty.

## ~~63. Repositories of the same name in several accounts~~ DONE

Secret keys and state records carried a repository's name without its owner, so
`.github` in two organizations shared both. Keys now have a form that names the
account, `@<owner>/<repo>/<secret>`, required where the name is shared
(`SecretValues`), and state records are kept under `<owner>/<repo>`. An older
record goes to the one account it can belong to (`DriftyState.assignOwners`).

## ~~64. Classic protection rules no branch request reaches~~ DONE

Implemented: a rule for a pattern such as `release/*` is reported by its
pattern and never written or deleted, and so is a declared branch that only
such a rule protects. The same goes for a branch that does not exist: GitHub
lists its rule, but answers every request for it with a 404
(`RepositoryState.absentBranches`). An export of a repository with a pattern
rule leaves `branch_protection` unmanaged.

## ~~65. Lists the GraphQL query cuts off~~ DONE

Implemented: GitHub ends every list in the query at 100 entries, and what lay
beyond read as absent. Each list now says whether it was cut. The rest is read
in one more request per list, or the group fails with the reason
(`docs/request-shape.md`). A list or an entry GitHub answers with null fails the
group too.

## ~~66. Classic protection rules the token may not see~~ DONE

Implemented: GitHub lists no classic rules, and no error, for a token without
admin access. The query now also asks the branches for `refUpdateRule`, which
every reader gets. A branch with a rule beside an empty list fails the group:
a check reports it, `--fix` writes nothing, an export leaves
`branch_protection` unmanaged with a note (`docs/request-shape.md`).

## ~~67. Own domain and HTTPS of a Pages site~~ DONE

Implemented: `Pages.cname` names the site's own domain, compared only when
declared, and `""` removes it. `Pages.httpsEnforced` (default `true`) replaces
the fixed demand for HTTPS, which drifted forever on a site that cannot have
it. `PagesDriftGroup` writes build, domain and HTTPS one after the other, so
GitHub's refusal of HTTPS without a certificate does not cost the rest.

## ~~68. Actions of private repositories~~ DONE

Implemented: `actionsAccessLevel` says which other private repositories may use
this one's actions and reusable workflows, and `privateForkPullRequestWorkflows`
what pull requests from forks may do. Both are compared only when declared, like
the rest of the Actions policy (number 60), and reported as unavailable on a
public repository (`UnavailableFeatures.privateActions`), except a write token
or secrets the config wants off. A fix that gives forks more is refused while
GitHub has a right on that the config leaves unset, and is not taken apart when
GitHub refuses it.

## ~~69. Autolinks~~ DONE

Implemented: `autolinks`, keyed by prefix, turns text such as `JIRA-123` into a
link. It is compared only when declared, and is then the whole list:
`AutolinksDriftGroup` creates, replaces and deletes. GitHub has no update, so a
replacement is a delete and a create, and the old autolink comes back if GitHub
refuses the new one. An export reads them with one request per active repository
and writes the field only where there is at least one.

## ~~70. Labels~~ DONE

Implemented: `labels`, keyed by name, gives every repository that declares them
the same labels, with colour, description and archived state. Only the labels and
fields the config names are compared (`LabelsDriftGroup`); others are neither
reported nor deleted. A name in another case is corrected by renaming the label.
An export reads them with one request per active repository and leaves out the
labels nobody chose: GitHub's default sets, Dependabot's, and those created
without a colour (`UntouchedLabels`). The schema refuses an empty or padded name.

## ~~71. How code scanning default setup runs~~ DONE

Implemented: `codeScanningDefaultSetupOptions` sets the query suite, the threat
model, and the runner's type and label. Each is compared only when declared, and
only while default setup is on. The answer drifty already reads carries them, so
they cost no request. An export leaves out what GitHub gives a repository where
scanning was only switched on (`UntouchedCodeScanning`).

## ~~72. Code Security apart from Advanced Security~~ DONE

Implemented: `codeSecurity` switches GitHub Code Security, compared only when
declared (`CodeSecurityDriftGroup`). GitHub's answer confirms the write.
Advanced Security includes it, so a fix of `advancedSecurity` that would switch
it against the declaration is reported and not sent. An export writes it wherever
GitHub answers the switch.

## ~~73. Mode of a secret scanning bypass reviewer~~ DONE

Implemented: `SecretScanningBypassReviewer.mode` is `"ALWAYS"`, GitHub's default,
or `"EXEMPT"`, and is compared and sent as part of the reviewer, as on a code
security configuration (number 48).

## ~~74. Collaborator role `moderate`~~ DONE

Implemented: `CollaboratorPermission` has `"moderate"`, for people and for teams.
It used to be read, and exported, as `"pull"`, and so was any level GraphQL might
add. A role the config cannot name is now reported by its name, never replaced,
and leaves `collaborators` unmanaged in an export (`ActualTypes.unreadRoles`).

## ~~75. OIDC subject claim~~ DONE

Implemented: `oidcSubjectClaim` says what the `sub` claim of a workflow's OIDC
token contains: GitHub's default, chosen claim keys, and whether the immutable
form applies. Compared only when declared, field by field
(`OidcSubjectClaimDriftGroup`). A fix sends undeclared fields back as GitHub has
them and fails if one changed all the same. An export writes a customized claim
only, because the default form depends on the repository's age.

## ~~76. Actions cache~~ DONE

Implemented: `actionsCache` says after how many days GitHub deletes a cache and
how much all of them may take. Each is compared, with a request of its own, only
when declared (`ActionsCacheDriftGroup`). GitHub answers 402 to an owner with
neither a payment method nor a Pro, Team or Enterprise Cloud plan, and drifty then
reports a declared field as unavailable.

## ~~77. Limit on open pull requests~~ DONE

Implemented: `pullRequestLimit` says how many pull requests somebody without
write access may have open, whether drafts count, and who may have more.
Compared only when declared (`PullRequestLimitDriftGroup`), and reported as
unavailable on a repository that is not public. A fix adds missing exemptions
and only reports the others. GitHub shows both to a token with write access to
Administration only, and the error names it.

## ~~78. Deploy keys~~ DONE

Implemented: `deployKeys` lists the SSH keys that give a machine access to the
repository. Compared only when declared, and then the whole list
(`DeployKeysDriftGroup`). An extra key is reported with its access, who added it
and its last use, and never deleted. A fix creates a missing key and replaces one
with other access; the old one comes back if GitHub refuses the new one. The
schema refuses anything but a public key, without printing it.

## ~~79. Codespaces secrets~~ DONE

Implemented: `codespacesSecrets` works like `dependabotSecrets`, with values
under `codespaces/<repo>-<secret>` and a `codespaces_secrets` section in the state
file. Compared only when declared, since listing the names takes write access to
them. `SecretStore` names what the two differ in, and `StoredSecretsDriftGroup`
is the group for both.

## ~~80. Secrets and variables of Copilot's cloud agent~~ DONE

Implemented: `agentsSecrets` is a third `SecretStore`, with values under
`agents/<repo>-<secret>` and an `agents_secrets` section in the state file.
`agentsVariables` works like `actionsVariables` (`AgentsVariablesDriftGroup`).
Each is compared only when declared. GitHub lists both as empty where there is no
Copilot seat, so drifty cannot report them as unavailable.

## ~~81. Dependabot's runner~~ DONE

Implemented: `dependabotRunner` says whether Dependabot uses GitHub's standard
runner or one with a label, and in which group. Compared only when declared, and
then whole (`DependabotRunnerDriftGroup`). A labeled runner is reported as
unavailable on a public repository. GitHub accepts one that does not take
effect, so a fix reads the answer and fails with the reason.

## ~~82. Copilot code review~~ DONE

Implemented: `copilotCodeReview` sets the effort of Copilot's reviews, which
severities they leave out, and whether they follow custom instructions, use MCP
servers and search public repositories. Compared only when declared, field by
field (`CopilotCodeReviewDriftGroup`). An effort GitHub does not offer the
repository is reported as unavailable. Switching the reviews on is a ruleset's.

## ~~83. GitHub Code Quality~~ DONE

Implemented: `codeQuality` switches GitHub Code Quality on or off and sets its
runner and its AI findings. Compared only when declared (`CodeQualityDriftGroup`),
the runner and the findings only while it is on. It costs money, so nothing but a
declared `enabled = true` switches it on. A personal account's repository cannot
have it and reports it as unavailable. Reading takes write access to
Administration.

## ~~84. Who may open issues~~ DONE

Implemented: `issueCreationPolicy` opens issues to everyone or to collaborators
only. Compared only when declared (`IssueCreationPolicyDriftGroup`), at no extra
request where the GraphQL query for rulesets and collaborators is sent anyway.
The first setting written through GraphQL: a 200 with `errors`, or with another
value than the declared one, fails the fix.

## ~~85. Sponsor button~~ DONE

Implemented: `hasSponsorships` shows or hides a repository's Sponsor button.
Compared only when declared (`SponsorshipsDriftGroup`), and read and written
through GraphQL like the setting above.

## ~~86. Custom repository roles~~ DONE

Implemented: `collaboratorCustomRoles` and `teamCustomRoles` give people and
teams a role the organization has defined, by its name. A fix reads the
organization's roles before it writes one, and the role somebody has afterwards
(`CollaboratorsDriftGroup`). GitHub names only the highest role, so one that
something higher hides is reported and never called fixed. An export writes
custom roles instead of the level below them.

## ~~87. GitHub's defaults for the workflow token~~ DONE

Implemented: `defaultWorkflowPermissions` and `canApprovePullRequestReviews`
default to `"read"` and `false`, for repositories and organizations. They were
`"write"` and `true` (number 26), so an entry with only a name made `--fix` widen
the rights of a new account. A refusal now carries GitHub's reason.

## ~~88. Dependabot alerts only when declared~~ DONE

Implemented: `vulnerabilityAlerts` is unset by default, and then neither compared
nor changed. It was `true`, which GitHub does not document as a default. An
export writes it where alerts are on. A refused `automatedSecurityFixes` names the
field to declare.

## ~~89. A Pages site the config does not declare~~ DONE

Implemented: such a site is reported with its address, and `--fix` leaves it
alone, because the config cannot bring back the site or its domain. It used to go
unreported, while SPEC.md said that `--fix` disables it. The unused
`GitHubClient.deletePages` is gone.

## ~~90. Security settings only when declared~~ DONE

Implemented: ten more switches are unset by default, and then neither compared nor
changed, so `--fix` no longer switches off what a team switched on by hand:
security updates, private vulnerability reporting, code scanning default setup,
immutable releases, Advanced Security, and of secret scanning the validity checks,
non-provider patterns, AI detection, delegated dismissal and delegated bypass. A
check sends up to four requests fewer per repository. An export writes each where
it is on.

## ~~91. An organization's Actions policy only when declared~~ DONE

Implemented: every field of an organization's `actionsPermissions` and its
allow-list is unset by default, and then neither compared nor changed. A config
that said nothing used to loosen a restricted policy to `"all"` and drop the SHA
pinning. A fix sends the undeclared fields as GitHub has them, and reads the policy
again to see what was applied.

## ~~92. Rights somebody took away only when declared~~ DONE

Implemented: of an organization `defaultRepositoryPermission`, three
`membersCanCreate...Repositories` and three `membersCanCreate...Pages`, of a
repository `allowForking` and `pullRequestCreationPolicy`, are unset by default,
and then neither compared nor changed. GitHub's defaults gave back every right a
config did not mention, such as read access to all private repositories. Creating
repositories or Pages as a whole takes the public and private kinds with it on
GitHub, so a fix reports those too (`MemberRight`). A kind of Pages alone needs the
whole right on.

## ~~93. Actions policies of a repository~~ DONE

Implemented: `actionsPolicies` declares which events may start which workflows, and
whether these need a lockfile. Unset by default, and then neither read nor changed;
once declared, others are deleted. The schema refuses a set that would let
`pull_request_target` start workflows in a public repository unnoticed, and `--fix`
orders its writes so that none does. An organization's policies are number 105.

## ~~94. Administrators' bypass of an environment's rules~~ DONE

Implemented: `Environment.adminsCanBypass` says whether administrators may deploy
past the protection rules. Unset by default, and then neither compared nor sent. An
export writes it where it is off. GitHub's REST description does not have the field.

## ~~95. One rule for all repositories of an organization~~ DONE

Implemented: `forkPullRequestApproval`, `artifactAndLogRetentionDays`,
`privateForkPullRequestWorkflows`, `selfHostedRunners` and `aiScan` for an
organization. Unset by default, and then neither read nor changed. One that GitHub
refuses to read is reported by itself and does not end the organization's check.

## ~~96. Releases, cloud logins and caches of an organization~~ DONE

Implemented: `immutableReleases` enforces immutable releases for all, selected or no
repositories of an organization, `oidcSubjectClaim` is the template for their `sub`
claim, `oidcCustomProperties` names the properties in the token, and
`actionsCacheLimits` is the most cache a repository may allow itself. Unset by
default, and then neither read nor changed. A repository where the organization
enforces immutable releases is exported without `immutableReleases`, and a declared
`false` there is reported and left alone.

## ~~97. Gaps in an organization's settings~~ DONE

Implemented: six settings drifty can only report, such as requiring two-factor
login, are unset by default and then not compared. A change to selected
repositories for Actions writes the list in the same run, also an empty one: GitHub
remembers the old list. `CustomProperty.requireExplicitValues` is compared only when
declared, and kept when another field is fixed; the schema refuses it without
`required`, and `required` without a default value. An export writes an empty list
of delegated bypass reviewers. An empty webhook secret is no longer sent, because
GitHub would remove the one it has.

## ~~98. Fixes that settle~~ DONE

Implemented, after a run against GitHub: `--fix` no longer says FIXED for what the
next check reports again, nor FAILED for what is fine or not on offer.

- The app of a classic status check is compared only when declared, and `-1` is any
  app. An app that GraphQL leaves out is read over REST.
- A Free account is told by GitHub's refusal to list a private repository's
  rulesets. Rulesets and auto-merge are unavailable there as well.
- What GitHub does not offer is UNAVAILABLE under `--fix`. An environment is written
  without the rules that the plan lacks. What GitHub refuses after a first request
  went through is FAILED.
- Security switches and `archived` are compared with GitHub's answer to the PATCH.
- A public repository has Advanced Security, declared or not.
- A deployment branch policy that a fix took away with the custom policies counts as
  deleted.
- The title and message of a merge method that is off are not compared at their
  defaults.
- `allowForking = false` is unavailable where GitHub lets nobody forbid forks.

## ~~99. What an organization shares beside the secrets of Actions~~ DONE

Implemented: `dependabotSecrets`, `codespacesSecrets`, `agentsSecrets` and
`agentsVariables` of an organization, each entry with its visibility and list of
repositories. Unset by default, and then neither read nor changed. Extra secrets are
deleted if drifty pushed them, else reported; extra variables are reported.

## ~~100. Private repositories Dependabot may read~~ DONE

Implemented: `dependabotRepositoryAccess` of an organization, a list of names. Unset by
default, and then neither read nor changed. Extras are taken off the
list, those of another account reported. The choice
between public and internal repositories is left out: Enterprise Cloud only.

## ~~101. Roles, outsiders and issues of an organization~~ DONE

Implemented: `organizationRoles` says which teams and people have an organization role,
such as security manager. Unset by default, and then neither read nor changed. `--fix`
gives a missing one and takes none away. A team waits for its role while
drifty reports undeclared members in it or in a team below it. `pullRequestLimit` limits the open pull
requests of outsiders in all public repositories. GitHub shows that limit as each
repository's own, so an export leaves it out of a repository where the two are equal.
`issueTypes` are the types an issue can have, with colour, description and whether
they are on. One the config does not name is reported and never deleted.
`issueFields` are what people can fill in on an issue, such as a priority, with type,
description, options and who sees them. Neither a field nor an option is ever deleted, and
an update carries every option GitHub has, with its id. Writing them was tried on a
real organization on 2026-12-27. Which types show a field is left out: GitHub's API cannot change it.

## ~~102. Copilot in an organization~~ DONE

Implemented: `copilotCodeReview` for an organization decides whether Copilot may
review pull requests and how thoroughly, `copilotCloudAgent` where its cloud agent may
work, `copilotContentExclusion` which files Copilot must ignore. Unset by default, and
then neither read nor changed. What the enterprise decides about the reviews is
reported and never written. `--fix` adds to the content exclusion only with
`allowOverwrite`, because GitHub then deletes comments, repeated entries and perhaps
rules with conditions that it does not show, and removes no rule it does show. The runner of the reviews and the plugins of a team are left out, with
the reasons in SPEC.md.

## ~~103. Which kinds of secret push protection blocks~~ DONE

Implemented: `pushProtectionPatterns` of an organization
(`org_push_protection_patterns`), each kind compared only when declared. A fix
carries the version drifty read, an opaque text, so GitHub refuses it with 409 once
somebody else has changed something. It also fails if another kind changed along with
it. Unavailable without GitHub Secret Protection. GitHub's own patterns were read and
written in an Enterprise Cloud trial on 2026-12-29; custom ones were not tried, nor
whether a push is then blocked.

## ~~104. Private package registries of an organization~~ DONE

Implemented: `privateRegistries` of an organization, for Dependabot and code scanning,
with a password, a token or a cloud login. Unset by default, and then neither read nor
changed. `--fix` never changes an address, which would send the stored password to
another server. Extras are deleted if drifty wrote their password or token, else
reported.

## ~~105. Actions policies of an organization~~ DONE

Implemented: `actionsPolicies` of an organization declares which events may start which
workflows of which repositories, who may start them, and whether they need a lockfile.
Unset by default, and then neither read nor changed; once declared, others are deleted,
except one that limits who may start workflows while the config does not say who.
The schema refuses a set that would let `pull_request_target` start workflows in public
repositories unnoticed, and `--fix` orders its writes so that none does. A repository's
check does not see the organization's policies; a fix reads them before it deletes the
repository's last one with `allowedEvents`.

## ~~106. The link push protection shows~~ DONE

Implemented: `secretScanningPushProtectionCustomLink` of an organization, the address
shown to whoever push protection stops. Unset by default, and then not compared; `""`
clears it. A token GitHub does not show the link to gets it reported as unavailable,
and `--fix` does not write it.

## ~~107. An answer drifty cannot read~~ DONE

Implemented: one costs only the groups that need it, in a check, a fix and an export. Each
is an error with the request and the reason. `--fix` writes the others and leaves alone
what rests on the unread one. A missing field that drifty needs counts as unreadable, and
a fault of drifty's own ends only its organization or repository.

## ~~108. Budgets of an organization~~ DONE

Implemented: `budgets` of an organization, with the amount, whether usage stops there
and who is told. Unset by default, and then neither read nor changed. Extras are
reported and never deleted, except that the $0 budgets GitHub creates with an
organization are not even reported.

## ~~109. Larger GitHub-hosted runners of an organization~~ DONE

Implemented: `largerRunners` of an organization, with image, size, runner group,
maximum and static addresses. Unset by default, and then neither read nor changed.
Extras are reported and never deleted, and static addresses never given up. `--fix`
no longer deletes a runner group with a larger runner in it. No larger runner was
tried: GitHub offers them neither on the Free plan nor in an Enterprise Cloud trial.

## ~~110. The billing e-mail of an organization~~ DONE

Implemented: `billingEmail` of an organization, where GitHub sends receipts. Unset by
default, and then not compared. GitHub shows it only to an owner: with another token a
declared one is reported as unavailable, and `--fix` does not write it. GitHub refuses
an address nobody has verified.

## ~~111. AI Scan of a repository~~ DONE

Implemented: `aiScan` of a repository, for its pull requests, the whole repository and
the weekly repetition. Unset by default, and then neither read nor changed. What the
organization has off is reported as unavailable and not tried. An export leaves out what
equals the organization's.

## ~~112. Who may start workflows, in a repository's Actions policy~~ DONE

Implemented: `allowedActors` of a repository's `actionsPolicies`, as an organization's
have. A policy with such a rule is still reported and left alone unless the config
declares its `allowedActors`, and the report names who is on the list. `--fix` does not
widen the list while that would let others use `pull_request_target` against the config.
Both hold for an organization's policies too.

## ~~113. What `--fix` leaves alone on purpose~~ DONE

Implemented: what drifty decides not to write is LEFT ALONE with the reason under
`--fix`, for repositories and organizations, and not in the summary of failed fixes.
What was refused, had no effect, waits for a failure or takes a correction of the config
stays FAILED. The exit code is 1 as before.

## ~~114. Classic protections with settings GitHub's REST API lacks~~ DONE

Implemented: an undeclared classic protection with required deployments, or with a list
of who may bypass the force-push block, is left alone, because no config could bring
either back. A declared one is updated, and GitHub keeps both (tried on 2026-12-28).
The same goes for the default branch's undeclared protection if it has a merge queue
that comes from no ruleset. An update keeps the queue, and a deletion loses it (tried on
2026-12-29).

## ~~115. What `--fix` lost without a word~~ DONE

- An undeclared runner group with a self-hosted runner in it, or with a private network,
  is left alone, and a check says so. GitHub refuses to delete one with a runner in it
  (tried on 2026-12-29). Not tried: a private network, nor whether an update of a group
  keeps it.
- An undeclared webhook is still deleted. Check and fix now name its events, its content
  type, that it was switched off or skipped the TLS check, and that it has a secret,
  which nobody can read back.

## ~~116. An export that always loads~~ DONE

- Webhooks whose urls have the same host and path, and differ in the query for example,
  got one key, and Pkl refused the file. Each now has its id on GitHub in the key.
- Of webhooks with exactly the same url, the export writes the first, which is the one a
  check compares, and a note names the others. A config can declare only one of them.

## ~~117. Secrets nobody has the value of~~ DONE

- `unknownSecrets` at the top of a config lists keys of `DRIFTY_GITHUB_SECRETS`. A listed
  secret GitHub has is no drift, a check and `--fix` name it with the date of its last
  change, and the preflight asks for no value.
- `--fix` sends nothing that could replace or remove a listed secret. It writes the other
  fields of a listed webhook without the secret, which GitHub keeps (tried on 2026-12-29),
  and reports FAILED if the webhook has none afterwards. A private registry or an
  organization's secret that differs in another field is LEFT ALONE, since nobody has
  tried what GitHub does there.
- drifty stops over an entry with a value, or that is the key of no declared secret or of
  several, and names the next step. `UnknownSecretsTest` follows each of these messages to
  the end: none may push another secret's value. A full key does not count the value under the short one, which can be meant for
  another config.
- An export lists every secret, so its file checks clean and `--fix` runs without a state
  file or a value.
