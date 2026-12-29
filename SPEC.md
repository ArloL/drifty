# drifty Specification

## Overview

**drifty** is a Java CLI tool that manages GitHub configuration: the settings of the organizations named in its config and of the repositories those organizations and personal accounts own. It compares actual state against desired configuration defined in a Pkl file, reports drift, and can automatically fix discrepancies via `--fix`.

drifty is infrastructure as code for DevOps teams. Settings that belong to a person's account rather than to the repository or organization, such as watching a repository, have no place in it.

## Core Concepts

### Configuration Model

Desired state is defined in a **Pkl** configuration file. The schema lives in `config/drifty.pkl`; a concrete config `amends` it and lists the managed accounts and repositories (see `config/example.pkl` for a complete example).

drifty loads `./drifty.pkl` from the current working directory by default. A different file can be passed with `--config <path>`.

#### Owner Nesting

Two top-level mappings, both keyed by login, hold everything: `organizations` and `users`. A repository sits in the `repositories` listing of the account that owns it and carries no `owner` field, so a repository cannot name an owner that no other part of the config declares.

```pkl
organizations {
  ["example-org"] {
    description = "An example organization"
    repositories { (defaultRepo) { name = "example-service" } }
  }
}

users {
  ["example-user"] {
    repositories { (defaultRepo) { name = "personal-site" } }
  }
}
```

`Organization` and `User` are separate types rather than one type with a kind flag: a personal account has no org-level settings, and separate types make "org settings on a personal account" unrepresentable rather than settable and ignored.

#### Names in Another Case

GitHub finds logins, team and app slugs, repositories, environments, secrets, variables, topics and labels whatever the case of their name, so `["Alice"]` in the config is `alice` on GitHub. drifty reports such an entry in the config's spelling (a repository the config wants archived in GitHub's), and corrects the spelling of labels, rulesets and Actions policies only. One of these whose name differs only in accents is the same one too, because GitHub takes no second one beside it. The schema refuses two accounts, repositories, members, teams, collaborators, exempt users, environments, secrets, variables, labels, Actions policies or repository rulesets that differ only in case. An organization ruleset or runner group in another case is renamed instead of replaced; two rulesets of an organization that differ only in case or accents GitHub refuses. All other names must match exactly, and so must the environments a ruleset names in `requiredDeployments`.

#### Field Defaults

The `Repository` and `Organization` types in `config/drifty.pkl` declare defaults that match **GitHub's defaults** for a newly created repository or organization. A minimal repo entry (just a `name`) therefore represents a repo with GitHub's out-of-the-box settings and reports no drift against a freshly created repo, unless its organization starts repositories [with wider rights for workflows](#workflow-settings) or it is [private on GitHub Free](#repository-settings); an organization nobody has touched reports no drift against an empty `organizations` entry.

Non-default desired values (e.g. disabling merge commits, enabling auto-merge) are set in shared templates in the config file, not in the schema.

**Protections whose default at GitHub is the weaker value are unset in the schema, and an unset field is not compared.** A default would have `--fix` undo what a team protected by hand, in every config that does not mention it. That covers most [security settings](#security-settings), who may open pull requests and fork a [repository](#repository-settings), what every member of an [organization](#organization-settings) may do, and whether a [team](#teams) is secret. The Actions policy of a [repository](#actions-policy) and of an [organization](#organization-actions-permissions) is unset for the same reason.

**The other fields have a default, and a config that is silent on one asks for it.** That can loosen something: `webCommitSignoffRequired` is `false`, so `--fix` takes away a sign-off somebody requires of a repository by hand, unless [its organization requires it](#a-commit-sign-off-the-organization-requires). So can the fields of an entry the config declares, such as a ruleset, a branch protection or a [code security configuration](#code-security-configurations): what the entry leaves out is written with the schema's default.

#### Grouping Model

Repos are organized into groups that share defaults. Each group defines a `local` template `Repository`, and individual repos amend the template and override any field.

```pkl
// config — grouping model
local defaultRepo: Repository = new {
  allowMergeCommit = false
  allowAutoMerge = true
  deleteBranchOnMerge = true
  // ... org-wide policy overrides
}

organizations {
  ["example-org"] {
    repositories {
      (defaultRepo) { name = "repo-a"; description = "..." }
      (defaultRepo) { name = "repo-b"; description = "..."; topics { "library"; "java" } }
      // Per-repo overrides
      (defaultRepo) { name = "special-repo"; allowSquashMerge = true }
    }
  }
}
```

A template is an ordinary Pkl `local` binding and belongs to no account, so the same one can be amended by repositories under several owners.

### Org/Account Targeting

The accounts drifty works on are the keys of the `organizations` and `users` mappings. There is no CLI argument for them.

A single config may name any number of accounts. drifty lists each account's repositories once and hands that listing to both the organization check and the repository checks, so repository names only have to be unique within an account.

### Archived Repos

Repos marked `archived=true` in config are only checked for being archived. All other settings are skipped, and so are the requests they would be read from: such a repo costs one request, `GET /repos/{owner}/{repo}`, whatever else the config declares. The answers were being fetched and dropped — 49 archived repos of one 101-repo account spent 343 of its 1152 requests on endpoints GitHub rejects every write to.

If a repo is configured as `archived=true` but is currently active, `--fix` will archive it. A repo that *is* archived while the config wants it active is the other way round: everything is read, because unarchiving is about to make all of it apply again.

**A public repository stays archived if `pull_request_target` would then start what the config does not ask for.** A policy of the repository, or one of the organization, may have [lifted GitHub's block of that event](#actions-policies). So `--fix` reads both before it unarchives the repository, since every other fix comes afterwards. If it would open, or the policies cannot be read, `archived` is reported as FAILED with the reason and the ways on: a policy of the organization that blocks the event, `allowUnguardedPullRequestTarget = true`, or unarchiving it on GitHub by hand. After that the event is open until the next `--fix` only where the repository's finished config blocks it beside the policies the organization has on GitHub. Even `actionsPolicies {}` is enough for that if the repository's own policies alone lifted the block. Otherwise it stays open, and no later run reports it, until those policies are deleted or the config declares `actionsPolicies` that block it. The report says which of the two it is. It says that the event may stay open where drifty cannot tell, or where only a policy of the organization would block it that this `--fix` did not write: the next one may not write it either. An active policy of its own that is already on GitHub and blocks the event is enough. One the config merely declares is not, as it can only be written afterwards. A check reads none of this and lists `archived` under `Would fix:` all the same.

### Partial Management

A repo declares which drift groups drifty manages, through the `managed` field on the Pkl `Repository`. Two modes:

```pkl
// strict, minus the groups someone else owns
(foreignOrgRepo) { managed { mode = "all_except"; groups { "action_secrets"; "rulesets" } } }

// partial: manage only these
(foreignOrgRepo) { managed { mode = "only"; groups { "repo_settings"; "topics" } } }
```

The default is `all_except` with an empty list, so a repo that declares nothing is checked exactly as it would be without the field.

Group names come from the `GroupName` typealias in `config/drifty.pkl`, which lists every group drifty can check on a repository. A name outside that union — including one of the organization groups — fails at config-eval time. A typo that silently left a group unmanaged is the dangerous failure here, so the union is what prevents it rather than a runtime check.

An unmanaged group is not fetched, not compared, and not fixed. Skipping only the comparison would still send the request, and a repo in an org someone else administers — the case this exists for — is where those requests return 403.

The same goes for the `--fix` preflight that aborts over secrets missing from `DRIFTY_GITHUB_SECRETS`: it only counts secrets in a managed group. An unmanaged `action_secrets`, `dependabot_secrets`, `codespaces_secrets`, `agents_secrets`, `environment_secrets` or `webhooks` declaration needs no value, because nothing will ever push it. Neither does a secret in [`unknownSecrets`](#secrets-nobody-has-the-value-of).

The report names unmanaged groups but not their values:

```
[OK]      repo-a
  Unmanaged: action_secrets, rulesets
```

Printing values would require fetching them, which is what the skipped requests avoid. `--fix` output omits the line: it reports what was applied, and groups nobody touched say nothing about that.

An archived repo whose `archived` group is unmanaged is checked for nothing at all — the archived short-circuit passes through the same filter, which is what declaring that group unmanaged asks for.

Narrowing what a repo reads is not the same as declaring a group unmanaged: the `Unmanaged:` line names what the *config* leaves alone, so an `archived=true` repo does not suddenly list every other group there.

### Missing Repos

If a repo is listed in config but does not exist on GitHub, it is reported as `MISSING` and causes a non-zero exit code. drifty does not create repos — it only manages settings of existing repos.

### What `--fix` Deletes

Every keyed section but labels reports an entry GitHub has and the config does not declare as `extra`. Whether `--fix` removes it depends on what the removal would discard:

- **Deleted** when the config can recreate everything the deletion discards: rulesets (except one with a rule or a bypass actor drifty [does not know](#extra-rulesets), one whose bypass list GitHub withholds, and an organization's whose [repositories no config can declare](#organization-rulesets)), branch protections (except a rule for a [pattern, or for a branch that does not exist](#branch-protection-legacy), and one with a setting [GitHub's REST API lacks](#settings-only-graphql-shows)), [webhooks](#webhooks), though the value of a secret is lost, [autolinks](#autolinks) where the config declares them (except one with a prefix GitHub no longer takes), [Actions policies](#actions-policies) of a repository or [an organization](#actions-policies-of-an-organization) where the config declares them (except one with a rule or repositories no config can declare, and one that limits [who may start workflows](#actions-policies) while the config does not say who), deployment branch policies, and runner groups other than the default (except one with a [larger runner](#larger-runners) or a [self-hosted one](#runner-groups) in it, or with a private network).
  Rulesets, branch protections, Actions policies and runner groups are deleted last, and stay, reported as FAILED, if anything else in the same group could not be written. For rulesets and Actions policies that includes a declared one drifty can only report; if that is all that holds them back, they are [LEFT ALONE](#left-alone-or-failed) as it is. Rulesets and branch protections count as one group here, because one can replace the other: `--fix` creates and updates both before it deletes either, so a branch that moves from one to the other keeps its old protection until the new one is in. [Moving a branch to a ruleset](#moving-a-branch-between-classic-protection-and-rulesets) says what that covers. A deployment branch policy permits deployments and protects nothing, so it goes whatever failed elsewhere, but [stays](#environments) if a failure in its own environment would leave that without any declared policy.
- **Deleted** too when the state file shows drifty pushed it and GitHub's `updated_at` still matches that push: Actions, Dependabot, [Codespaces](#codespaces-secrets), [Agents](#agents-secrets-and-variables), environment and organization secrets, and [private registries](#private-registries) with a password or token. The value came from `DRIFTY_GITHUB_SECRETS`, so the config can recreate it, and the state record goes with the secret. A private registry is deleted last, and stays if another one could not be written: it may be the old address of that one.
- **Reported and left alone** when the deletion discards something the config never held: secrets drifty never pushed or that changed since it did, variables (their values), environments (their secrets and history), custom property definitions (their values on every repository), code security configurations (their attachments), [issue types](#issue-types) (every issue's use of them), [budgets](#budgets) (a limit on spending), [larger runners](#larger-runners) (their static addresses), [issue fields](#issue-fields) and their options (their values on the issues), [deploy keys](#deploy-keys) (the access of whatever uses them), [private registries](#private-registries) without a password or token (nothing says that drifty created them), a [Pages site](#github-pages) (its domain), and every kind of membership — organization members, team members (except the token's owner in a [team](#teams) `--fix` has just created), [holders of an organization role](#organization-roles), collaborators, users exempt from the [pull request limit](#pull-request-limit), and repositories attached to a configuration. So are the files [Copilot must ignore](#copilot-in-an-organization), which it would see again. Each is reported with the reason, and by `--fix` as [LEFT ALONE](#left-alone-or-failed).
- **Taken off the list** where the config declares it: the [private repositories Dependabot may read](#private-repositories-dependabot-may-read), as far as they are the organization's own. The other lists of names, such as the exempt users and the attached repositories above, stay, because taking a name off changes what that user may do or how that repository is protected. Here it only stops Dependabot from reading a repository, and an undeclared one shows its content to others.
- **Neither reported nor deleted**: [labels](#labels), because deleting one takes it off every issue.

A workflow is never deleted, only [switched on or off](#workflows-that-are-switched-off).

**A setting that is switched off, or put back to its default, can lose the options that go with it, and the report names only the switch**: code scanning's default setup loses its query suite, threat model and runner, an organization's `allowedActions` its allow-list on the way from `"selected"` to `"all"`, and the Dependabot runner its label and group on the way back to `"standard"` (all tried). The delegated secret scanning bypass probably loses its reviewers (not tried).

#### Moving a Branch between Classic Protection and Rulesets

What keeps an extra ruleset or classic protection of a repository, besides a failed write, is a declared one that is missing or differs and that drifty can only report, such as a classic one for a pattern, or a ruleset with a rule or a bypass actor drifty does not know. The extra one's line names what keeps it. An organization's extra rulesets wait for its declared ones in the same way.

This does not cover everything:

- **Updates wait only for the other kind.** An update of a ruleset waits while the repository's classic protections cannot be [read](#an-answer-drifty-cannot-read) or one of their writes failed, and the other way round, since it may take away what the config has moved there. It does not wait for another ruleset, nor for a declared classic protection drifty can only report; only a failed ruleset creation can hold back a pending classic change, and that held change then holds back the updates of all rulesets. A creation fails if GitHub refuses it, or [drops a field of it](#repository-rulesets); after the latter the ruleset is there, so the next run holds no update back for it. Classic protections are updated first, so a ruleset update that fails afterwards does not hold them back.
- **Only managed groups count.** A ruleset declared while `rulesets` is [unmanaged](#partial-management) keeps no classic protection, nor the other way round.
- **A ruleset that is not enforced counts as in place.** While trying one out with `enforcement` set to `"disabled"` or `"evaluate"`, keep the classic protection in the config.
- **An organization's rulesets do not count.** drifty handles the organization first and then its repositories, whatever came of the organization. When moving between an organization ruleset and a repository's own protection, take the old one out of the config only once the new one is in place.

## CLI Interface

### Commands

```
drifty                 # Report drift; loads ./drifty.pkl by default
drifty --fix           # Apply all fixable changes
drifty --config <path> # Use a config file at an explicit path
drifty --state <path>  # Use a state file at an explicit path
drifty --export <login>...  # Write a config from what those accounts have
drifty --out <path>    # Where --export writes; default ./export.pkl
drifty --schema <uri>  # The schema --export amends and omits defaults from
drifty --max-concurrent-requests <n>  # 1 to 100; default 100
drifty --self-test     # Run the token- and network-free smoke test
drifty --version       # Print the version
drifty --help          # Print the usage; -h is the same flag
```

The config file defaults to `./drifty.pkl` in the working directory. If the resolved file does not exist, drifty prints `ERROR: config file not found: <path>` and exits with code 1.

The state file defaults to `drifty-state.json` next to the resolved config file. See [State File](#state-file).

`--help` and `--version` are answered before anything else, so neither needs `DRIFTY_GITHUB_TOKEN` and neither is affected by the other arguments given alongside it. `--help` writes the usage to stdout and exits 0; it is the only place the flags are listed for a user, and `usage_namesEveryArgumentDriftyAccepts` checks that list against the one drifty accepts.

**An argument drifty does not recognise refuses the whole invocation.** It prints `ERROR: unrecognised argument: <arg>` (`arguments:` for more than one, space-separated) and a line pointing at `--help`, and exits 1 without contacting GitHub. Ignoring them instead let a typo silently change what ran: `drifty --fixx` checked and exited 1 on drift, which reads as a fix that found nothing to do, and `drifty --confg other.pkl` checked `./drifty.pkl` — the file the flag was meant to replace. Every argument that would have been discarded is named, the value after an unrecognised flag included.

An option still takes whatever argument follows it, flag-shaped or not: `--config --fix` asks for a config file called `--fix` and fails on the file it cannot find, rather than being refused here. Reporting it as unrecognised would reject an invocation whose config path the rest of the run goes on to use.

### Environment Variables

| Variable | Required | Description |
|----------|----------|-------------|
| `DRIFTY_GITHUB_TOKEN` | Yes, except for `--help`, `--version` and `--self-test` | GitHub personal access token with repo, admin:org, workflow scopes |
| `DRIFTY_GITHUB_SECRETS` | No | JSON map of secret values (required for secret creation via `--fix`) |

### Exit Codes

| Code | Meaning |
|------|---------|
| 0 | No drift detected; or `--help`, `--version`, `--self-test` or `--export` succeeded |
| 1 | Drift detected, errors occurred during the check or fix, or the arguments or the config were refused |

### Output

**Default (no `--fix`):** Compact field-level diffs per repo, plus human-readable previews of what `--fix` would do. All repos are listed, including those with no drift.

```
[OK]      repo-a
[DRIFT]   repo-b:
            repo_settings.description: want=new value got=old value
            repo_settings.allow_auto_merge: want=true got=false
  Would fix: repo_settings
[UNKNOWN] repo-c: not in desired config
[MISSING] repo-d: in config but not found in org
[ERROR]   repo-e: 403 Forbidden
```

A name that several of the config's accounts have is printed as `owner/name`, here and in the summary of failed fixes, whether or not each of them declares it. Every other repository is printed by its name alone.

A diff path is the drift group's name followed by the setting's name within that group, which is what makes it unique across the run. Most groups use the setting's wire name; a few shorten it (`workflow_permissions.default` for `default_workflow_permissions`). Organizations are printed the same way, under their own heading — see [Report](#report) under Organizations.

`Would fix:` names only the groups `--fix` would write to. A group whose drift is all reported and left alone — an extra collaborator, an environment drifty does not delete — is left out of the line even though its drift is listed above it, because naming it read as an offer to remove something `--fix` never touches. So is an extra ruleset or branch protection that [has to wait](#moving-a-branch-between-classic-protection-and-rulesets) for something drifty can only report, and so are [Actions policies](#actions-policies) if every write would open `pull_request_target` against the config.

**With `--fix`:** Same output, but diffs are replaced with per-setting fix results (FIXED, or FAILED, UNAVAILABLE or [LEFT ALONE](#left-alone-or-failed) with reason; a deleted [autolink](#autolinks) with its address, a deleted [Actions policy](#actions-policies) with its rules and, for an organization, its repositories, a deleted [webhook](#webhooks) with [what it was](#webhooks), one that is still there with the events GitHub no longer sends). Failed fixes are also collected in a summary at the end. UNAVAILABLE is what [GitHub does not offer the repository](#features-a-repository-cannot-have), and a [setting that is read only when declared](#a-setting-github-refuses-to-show), where GitHub refuses the read over the plan or the token's rights, or an organization's [ruleset on the Free plan](#organization-rulesets), or what GitHub does not show the token: a repository's [merge settings](#repository-settings), the [link an organization's push protection shows and its billing e-mail](#organization-settings), the [bypass list of a ruleset](#repository-rulesets) and the [sign-off its organization requires](#a-commit-sign-off-the-organization-requires). It is not in that summary, but the run still exits with 1, because the config asks for it.

#### Left alone or failed

What `--fix` decides not to write although the config is right is LEFT ALONE. Whatever somebody has to correct in the config is FAILED. What is left alone is not in the summary of failed fixes, but it is still drift, and the run exits with 1:

```
[DRIFT]   repo-b:
            vulnerability_alerts.enabled: FAILED (HTTP 500 ...)
            environment_config.old: LEFT ALONE (drifty does not delete environments)

=== Failed fixes (1) ===
  repo-b: vulnerability_alerts.enabled: FAILED (HTTP 500 ...)
```

| Under `--fix` | When |
|---|---|
| LEFT ALONE | drifty sends nothing, and nothing went wrong: an extra entry it [does not delete](#what---fix-deletes), a setting it only compares, such as `visibility`, a write that would lose or open something the config does not mention. One held back because it would open `pull_request_target` is FAILED |
| UNAVAILABLE | GitHub does not offer the setting, or does not show it to the token |
| FAILED | GitHub refused the write or took it without effect |
| FAILED | It waits for something that failed, is unavailable or [could not be read](#an-answer-drifty-cannot-read). If all it waits for is LEFT ALONE, so is it |
| FAILED | `Would fix:` offered it, and `--fix` then found a reason to send nothing |
| FAILED | The config names something GitHub does not have, such as a branch, a workflow, a repository or an organization role, or has more than once, such as two budgets for the same thing. That counts before any reason to leave the entry alone |
| FAILED | The config asks for what cannot be. It contradicts itself, as with two webhooks of one url, or `advancedSecurity = false` beside `codeSecurity = true`. Or what it declares has no effect here, such as a team on a personal account's repository, or `selectedRepositories` while `"selected"` is neither declared nor on |
| FAILED | A warning somebody has to act on: a [private registry](#private-registries) that took its password or token to another address, or whose deletion takes it from repositories drifty cannot see |

#### An answer drifty cannot read

GitHub may answer a request with success and yet with something drifty cannot read: a value it does not know, a missing list or a missing field that drifty needs, a `null`, no JSON at all. **That costs only the groups that need the answer.** Each is reported as an error with the request and the reason, and the others are compared as usual:

```
[ERROR]   my-org:
            org_action_variables: ERROR (drifty cannot read GitHub's answer to GET /orgs/my-org/actions/variables: variables: it is no list)
            org_settings.description: want="..." got=""
  Would fix: org_settings
```

The entry counts as errored and the run exits with 1. **`--fix` writes the other groups and nothing in the unread one**: it creates, changes and deletes nothing there. Where another group's decision rests on the unread one, `--fix` waits:

| Unread | What `--fix` does not write, but reports |
|---|---|
| Rulesets or classic branch protections of a repository | Deleting or changing one of the other kind, which may be all that [protects the branch](#moving-a-branch-between-classic-protection-and-rulesets). New ones are created |
| Members or teams of an organization | Giving a team an [organization role](#organization-roles): undeclared members may be in it |
| Members of an organization | Moving a team below another parent, for the same reason |
| The list of a repository's environments | Everything in its environments: settings, secrets and variables |
| Pages of a repository | Nothing, but an undeclared `github-pages` environment is not reported as extra |

The owners of an organization are needed for its teams and its members, so both are unread without them.

**Some answers still end the whole entry**, but never another one or the run: the organization itself, the list of its repositories, and a repository's own details. A refused read (such as a 403), a server error and a lost connection end the entry as well, and so does an answer in which GitHub's GraphQL API names an error, because the rest of it may be cut short. The exception is a [setting read only when declared](#a-setting-github-refuses-to-show), whose refusal is `unavailable`.

Where drifty itself has a fault, the entry ends with `this is a fault in drifty, please report it` and the place in the code. In a check, the other organizations and repositories go on. An export goes less far: it notes a fault in a read like a failed one, and any other unexpected error can end the whole export.

An export notes such a group like any other it could not read.

All of this is tested only against damaged copies of GitHub's answers. No real organization has sent one that drifty cannot read.

#### A setting GitHub refuses to show

**A refusal costs a setting that is read only when declared itself, and nothing else.** That holds for a repository and an organization alike. The plan, an enterprise or the token's rights may forbid the read. If GitHub answers it with 402, 403, 404, 405, 409 or 422, or its GraphQL API with an error that names the setting's field, over the token's rights or because it does not know the field, the setting is reported with GitHub's reason, and everything else is checked and fixed:

```
[DRIFT]   repo-b:
            repo_settings.description: want=new value got=old value
            autolinks: want=[JIRA-] unavailable: HTTP 404 for autolinks on example-org/repo-b: Not Found
  Would fix: repo_settings
```

- **`--fix` sends nothing for it**, reports it as UNAVAILABLE, and the run exits with 1. The recorded baselines of its secrets stay as they are.
- **It is a whole group.** Where a group takes several requests, such as the policy and the allow-list of `actionsPermissions`, one refused read makes all that is declared of it unavailable. Of autolinks, labels, deploy keys, secrets, variables and Actions policies the report gives the names only. A [custom role](#custom-repository-roles) is the exception: the other collaborators and teams are compared.
- **A 404 means "off" for four settings** of a repository: `immutableReleases`, `privateVulnerabilityReporting`, `automatedSecurityFixes` and `codeScanningDefaultSetup`. They are compared and fixed as switched off, even if the 404 only hides them from the token.
- **Only unreadable Actions policies hold back unarchiving**, because of [`pull_request_target`](#archived-repos) in a public repository. Any other declared setting that cannot be read, such as `actionsPermissions`, does not: `--fix` unarchives the repository and reports that setting as UNAVAILABLE.
- A rate limit is no refusal, nor is a server error or a lost connection: those end the entry. So does a GraphQL error over the token's scopes that names no field, since it may stand for the whole query.

The one setting of an organization that still ends its check is the default of a [code security configuration](#code-security-configurations). An export [notes a refused read](#partial-management) and leaves the group unmanaged where a check of the file would read it.

On a private repository of a Free organization, GitHub refused to show `actionsCache` and `codeScanningDefaultSetup`, and the rest was checked and fixed (tried on 2026-12-27). A declared setting of a repository that the token may not read has only been tested with stubbed refusals.

### Export

```
drifty --export <login> [<login> ...]  # Write current state as a starting config
drifty --export <login> --out <path>   # Write it somewhere other than ./export.pkl
drifty --export <login> --schema <uri> # Diff against, and amend, a schema other than main
```

`--export` reads every account named instead of checking one, and takes no `--config` and no `--fix` — combining either with `--export`, or naming none at all, is an error. It still needs `DRIFTY_GITHUB_TOKEN`; a personal account can only be exported by its own token, since `/user/repos` serves the authenticated user alone. The output defaults to `./export.pkl`; `--out` writes elsewhere, creating any directory in the path that does not exist yet. The exit code is 0 unless a named login could not be read at all, in which case it is 1 — a group within an account failing to read does not count, since the entry leaves that group unmanaged and notes why (below), and a scripted `drifty --export acme && drifty --fix` never reads the file to see it: a stderr line naming the groups is printed once, after every login in the run, without changing the exit code. Its count is of the group names it lists, and since one group can fail on every repository in the account, the number of cases behind them is named separately whenever it is larger. The file is written only when at least one login exported something; if every login failed, whatever `--out` already held is left alone rather than overwritten with an empty `organizations {}`.

The file amends the schema at `SchemaDefaults.MAIN_SCHEMA_URI` — `https://raw.githubusercontent.com/ArloL/drifty/refs/heads/main/config/drifty.pkl` — unless `--schema` names a different one. Whichever URI is used is both written into the file's `amends` line and evaluated locally to get the defaults the export diffs against: exporting against one schema and amending another would put fields in the file that the schema it actually amends already implies, or leave out ones it does not.

**Only settings that differ from the schema's defaults are written.** A field at its default is omitted entirely rather than written with the default value — an organization or repository with nothing configured beyond GitHub's own defaults exports an empty entry. The Actions policy of a [repository](#actions-policy) or an [organization](#organization-actions-permissions) is unset in the schema, so the export holds it against GitHub's own values instead, and a repository's against [its organization's](#actions-policy). So does [how code scanning default setup runs](#how-code-scanning-default-setup-runs). The [security settings](#security-settings) that are unset are written only where they are on, except `codeSecurity`. An [OIDC subject claim](#oidc-subject-claim) is written only where it is customized. [Autolinks](#autolinks), [deploy keys](#deploy-keys), [Codespaces secrets](#codespaces-secrets), and [Agents secrets and variables](#agents-secrets-and-variables) are unset too, and written only where a repository has at least one. [Dependabot's runner](#dependabot-runner) is written only where it is a labeled one. Of the [labels](#labels), those [nobody chose](#labels) are left out. This is what lets the round-trip acceptance test (`ExportRoundTripTest`) tell a real gap in the exporter apart from a field that simply had nothing to say: a fixture built entirely at GitHub's defaults would pass whether or not the exporter worked at all, so its state is deliberately not at any defaults.

The file carries six kinds of `//` comment, each marking something a bare field could not say on its own:

| Note | Where it appears | What it means |
|---|---|---|
| Check-only setting | Beside a field GitHub returns but drifty never writes — `visibility` on a repository, and nine organization settings such as `twoFactorRequirementEnabled` | The field is exported so the file matches GitHub and reports no drift; the note says `--fix` will never act on it |
| Unreadable group | Where that group's section would otherwise sit | The token lacked the scope (or permission) for that group's own request, so the section is empty rather than absent — which is not the same as an empty section on GitHub. For rulesets the reason can also be a bypass list GitHub withheld; the section is then there without that list. Or it is a ruleset rule or a bypass actor drifty does not know, which the section leaves out. For branch protections it can be a classic rule GitHub [hides from the token](#branch-protection-legacy). Or drifty [cannot read GitHub's answer](#an-answer-drifty-cannot-read). The group is also named in the entry's `managed` block, below, unless a check reads it only when declared |
| Secret value | Beside a section with a secret — action/Dependabot/Codespaces/Agents/environment secrets, private registries, webhooks with one configured | GitHub never returns a secret's value. Until you supply it through `DRIFTY_GITHUB_SECRETS`, it is in `unknownSecrets` at the top of the file |
| Informational | An archived repository | An archived repository still exports its own settings, which the repository details response carries whether or not it is archived and which become live again the day it is unarchived, and replaces its security block and collections — none of which `RepositoryChecker` fetches for an archived repository — with one note rather than exporting stale or absent values |
| Webhooks of one url | In the first one's entry | GitHub has [others with the same url](#webhooks), which no config can declare beside it |
| Left to the organization | First in an organization's `repositories` | [Actions settings](#actions-policy) or an [AI Scan](#ai-scan) with the organization's value, the [sign-off it requires](#a-commit-sign-off-the-organization-requires), or the switches of its [code security configuration](#a-code-security-configuration-decides), are missing from at least one repository, so that a later change at the organization is not undone there |

The check-only note is paired with its field, never instead of it: leaving the field out would mean the file carries the schema's default forever while GitHub carries the real value, reporting drift no `--fix` could ever clear. The unreadable-group note is paired with the `managed` block that leaves the group alone, except for a setting compared only when declared — see below. The other kinds stand alone, in place of the field or section they describe — except the archived one, which follows the settings it says are exported and stands in only for the sections below them.

**A group that could not be exported in full is left unmanaged.** Every group whose read failed, or which holds something no config can declare, is named in the entry's own `managed` block (one exception follows), which `Managed`'s default mode of `all_except` reads as "drifty does not touch this one". Without it the note would be the only record, and a `//` comment is the one form a later run cannot act on: the next `drifty` run against the exported file would send exactly the request the export had already failed on, and the file the README points people at as their starting config would be one drifty cannot check. Dropping a group name from `managed` once its reason no longer applies is what puts it back under drifty's care.

**A setting compared only when declared gets the note alone.** The file does not declare what the export could not read or drifty does not know, so a check does not compare it. Named in `managed`, the group would stay unchecked after somebody declares the setting, which only a check's `Unmanaged: <group>` line would say and `--fix` output would not. There are two exceptions where a check would compare it, so the group is left unmanaged: a schema passed with `--schema` that declares the setting itself, and [deploy keys](#deploy-keys) that are disabled, which the file does declare.

**The file is `pkl format` output.** An adopter commits the export as their starting config, and a repository that checks formatting in CI — drifty-arlol runs `pkl format --diff-name-only drifty.pkl` — would otherwise fail on the first run. Two shapes are what the formatter cares about and what `PklWriter` therefore writes: an empty body is `{}` on the line that opens it, and an assignment that would pass a hundred columns puts its value on its own line, indented one level past the name. Nothing else is width-sensitive — a block header, a listing element and a long `//` note are left where they are, and a string too long to fit even on its own line stays too long, since `pkl format` does not split a literal either.

**Every secret is listed as unknown.** GitHub never returns a secret's value, so the export writes the key of each one into [`unknownSecrets`](#secrets-nobody-has-the-value-of) at the top of the file, those included that drifty pushed itself. Where [two secrets have one short key](#secret-value-mapping), each has its full key there. The exported file therefore checks clean without a state file, and `--fix` runs without any value. Where you have a value, set it in `DRIFTY_GITHUB_SECRETS`, then delete the line. With a `--schema` from before the list, the file has none: each secret is then reported as `exists but has no recorded baseline`, and `--fix` asks for its value.

**What does not round-trip.** An export names only the workflows switched off by hand: one GitHub switched off for inactivity is nobody's wish, so the first check reports it. Every other exported field is expected to report zero drift against the account it came from, which is what `ExportRoundTripTest` checks.

## Managed Settings

All settings below are fields on the `Repository` type in `config/drifty.pkl`. Where a field has a default, it is GitHub's for a newly created repo; the others are unset, and compared only when declared. The "GitHub default" column says what GitHub starts with in both cases. Non-default desired values are set in shared templates in the config file.

[`docs/repository-settings.md`](docs/repository-settings.md) lists every repository setting GitHub offers, including those left out and the known faults.

### Repository Settings

| Setting | GitHub default | Check | Fix |
|---------|---------------|-------|-----|
| Description | `""` | Yes | Yes |
| Homepage URL | `""` | Yes | Yes |
| Topics/tags | `[]` | Yes | Yes |
| Visibility (public/private) | `"public"` | Yes | No (too risky — public→private breaks forks, private→public exposes code) |
| Default branch | `"main"` | Yes | Yes |
| Issues enabled | `true` | Yes | Yes |
| Projects enabled | `true` | Yes | Yes |
| Wiki enabled | `true` | Yes | Yes |
| Allow merge commits | `true` | Yes | Yes |
| Allow squash merge | `true` | Yes | Yes |
| Allow rebase merge | `true` | Yes | Yes |
| Allow auto-merge | `false` | Yes | Yes |
| Allow update branch | `false` | Yes | Yes |
| Delete branch on merge | `false` | Yes | Yes |
| Archived | `false` | Yes | Yes (can archive active repos) |
| Discussions enabled | `false` | Yes | Yes |
| [Sponsor button](#sponsor-button) | `false` | When declared | Yes |
| Pull requests enabled | `true` | Yes | Yes |
| Who may open pull requests | `"all"` | When declared | Yes |
| [Who may open issues](#issue-creation) | `"all"` | When declared | Yes |
| Is template | `false` | Yes | Yes |
| Allow forking (private repos) | `true` | When declared | Yes |
| [Web commit signoff required](#a-commit-sign-off-the-organization-requires) | `false` | Yes | Yes |
| Squash merge commit title | `"COMMIT_OR_PR_TITLE"` | Yes | Yes |
| Squash merge commit message | `"COMMIT_MESSAGES"` | Yes | Yes |
| Merge commit title | `"MERGE_MESSAGE"` | Yes | Yes |
| Merge commit message | `"PR_TITLE"` | Yes | Yes |

A mirror that takes no pull requests, and a repository that takes them from collaborators only:

```pkl
repositories {
  new {
    name = "mirror"
    hasPullRequests = false
  }
  new {
    name = "library"
    pullRequestCreationPolicy = "collaborators_only"
  }
}
```

`pullRequestCreationPolicy` and `allowForking` are unset by default, and then neither compared nor changed: GitHub's default would have `--fix` open up what somebody has closed. An export writes them where they are closed.

**While an organization forbids forks of its private repositories, `allowForking = true` in one of them is FAILED**, with GitHub's `This organization does not allow private repository forking`. Declare `membersCanForkPrivateRepositories = true` at the organization in the same config: one `--fix` writes that first and then settles the repository (tried on 2026-12-27). GitHub then opened a repository to forks by itself, so declare `allowForking = false` in each one that is to stay closed.

`hasPullRequests` and the policy are compared separately, so a declared policy is checked and written while pull requests are off. Turning pull requests off hides the existing ones until they are turned on again. A setting GitHub's answer leaves out is not compared and not exported.

**GitHub shows the merge settings only to a token that may write the repository's contents**: the five `allow…` switches for merging, `deleteBranchOnMerge`, and the titles and messages of the commits. For a weaker token the check reports them in one line, `repo_settings.merge_settings: want=[…] unavailable: …`, and compares the rest; `--fix` does not write them and reports them as UNAVAILABLE. The line names every one that is compared, also at its default, since GitHub does not say what it has. The way out is a token with that right. An export leaves `repo_settings` unmanaged with a note, since the schema's defaults may not be what GitHub has. Reading without a token was tried on 2026-12-26, a fine-grained token without the permission was not.

**The title and message of a merge method that is off cannot be changed.** GitHub refuses them with 422, so with `allowMergeCommit = false` or `allowSquashMerge = false` drifty does not compare that method's two against their defaults. Any other declared value that GitHub does not have is reported as [unavailable](#features-a-repository-cannot-have). To set one, allow the method, run `--fix`, and switch it off again.

**A private repository has a wiki, auto-merge, rulesets and classic branch protection only on a paid plan.** On GitHub Free drifty reports `hasWiki = true`, `allowAutoMerge = true` and every declared ruleset and protection as [unavailable](#features-a-repository-cannot-have). GitHub names an organization's plan to its owners in `GET /orgs/{org}`. A user's it names only to a token with a scope drifty does not ask for, so there, and where an organization's plan is withheld, drifty asks for the repository's rulesets, which GitHub refuses on Free with "Upgrade to GitHub Pro or make this repository public". That is one request per account and run, sent only for a private repository whose wiki is off, or that has or declares a classic protection. If it fails too, all four are compared as usual. The refusal was tried on a personal account, not on an organization.

**A private repository on GitHub Free declared with only `name` and `visibility` makes every run exit with 1**, because the schema has its wiki, secret scanning and push protection on (tried on 2026-12-27, on a personal account and in an organization). Declare them off, as an export does:

```pkl
new Repository {
  name = "service"
  visibility = "private"
  hasWiki = false
  secretScanning = false
  secretScanningPushProtection = false
}
```

#### Issue Creation

Who may open issues, which `pullRequestCreationPolicy` says of pull requests:

```pkl
new Repository {
  name = "widget"
  issueCreationPolicy = "collaborators_only"
}
```

| Setting | GitHub default | Check | Fix |
|---------|---------------|-------|-----|
| `issueCreationPolicy`: `"all"`, `"collaborators_only"` | `"all"` | When declared | Yes |

The group is `issue_creation_policy`. For GitHub a collaborator is, in an organization, whoever has at least the triage role, and on a personal account whoever was invited.

GitHub still answers the policy while issues are off, so drifty compares and writes it then too. A policy drifty does not know is reported by GitHub's name for it, and `--fix` replaces it with the declared one. An export only notes it.

**The setting exists in GraphQL only.** drifty reads it with a query it sends for most repositories anyway, and writes it with the mutation `updateRepository`, which carries nothing but the repository and this one field. GitHub answers a refused mutation with HTTP 200 as well, so drifty reports `FIXED` only if the answer has no error and carries the declared value. Otherwise it reports `FAILED` with GitHub's reason, and does not repeat the mutation.

#### Sponsor Button

Whether the repository shows a Sponsor button:

```pkl
new Repository {
  name = "widget"
  hasSponsorships = true
}
```

| Setting | GitHub default | Check | Fix |
|---------|---------------|-------|-----|
| `hasSponsorships` | `false` | When declared | Yes |

The group is `sponsorships`. The button takes its links from a `FUNDING.yml`, in the repository or among the owner's default community health files; drifty does not check that there is one.

Only GraphQL has this setting too, so [the same](#issue-creation) goes for reading and writing it. Where both have drifted, each gets a mutation of its own, and one refused does not keep the other from being fixed.

#### Pull Request Limit

How many pull requests somebody without write access may have open at a time, and who may have more:

```pkl
new Repository {
  name = "widget"
  pullRequestLimit {
    enabled = true
    maxOpenPullRequests = 5
    includeDrafts = true
    bypassUsers { "octocat" }
  }
}
```

| Setting | GitHub default | Check | Fix |
|---------|---------------|-------|-----|
| `pullRequestLimit.enabled` | `false` | When declared | Yes |
| `pullRequestLimit.maxOpenPullRequests`: 1 to 1000 | `1`, without effect while the limit is off | When declared, unless `enabled = false` is too | Yes |
| `pullRequestLimit.includeDrafts` | `false` | When declared, unless `enabled = false` is too | Yes |
| `pullRequestLimit.bypassUsers` | none | When declared | Missing ones are added; [others stay](#what---fix-deletes) |

The group is `pull_request_limit`. The limit and the list have a request each, sent only where a field of theirs is declared.

**Even reading takes a token that may administer the repository**: the Administration permission of a fine-grained token with write access, where other settings do with read. With a weaker token the check of a repository that declares the limit ends in an error that says so. Other repositories are not affected. An export reads the limit of every active public repository, and where the token does not suffice, leaves a note there and the group [managed](#partial-management), so that a limit declared later is checked.

**The limit exists on public repositories only.** Elsewhere a declared one is [unavailable](#features-a-repository-cannot-have), and `enabled = false` matches.

**`enabled = true` needs `maxOpenPullRequests`**, or the schema refuses it: GitHub would apply the number it has, which is 1 on an untouched repository. It keeps the number and `includeDrafts` while the limit is off. For the same reason a refused request is not retried field by field.

**`--fix` takes nobody off the list.** Somebody on it whom the config does not name is reported as `extra`. A login GitHub refuses does not keep the others off the list. Logins are compared regardless of case, and the list holds at most 100.

**GitHub shows [an organization's limit](#pull-request-limit-of-an-organization) as the repository's own**, and nothing in the answer says which it is. A limit set on the repository takes precedence. So:

- A declared limit that equals the organization's matches, though the repository has none itself. Once the organization changes its limit, the repository drifts, and `--fix` gives it one of its own.
- `enabled = false` drifts while the organization's limit applies, and `--fix` exempts the repository, whose limit GitHub then shows as off (tried on 2026-12-27).
- A fix that writes one field sends the others as GitHub shows them, so the organization's values become the repository's own.
- An export leaves out a limit that equals the organization's, also where the repository has set the same one itself. Another one is written, and so is `enabled = false` under an organization with a limit. Where the export could not read the organization's, a note says that the limit may come from there.

GitHub's API does not carry the exemptions by age of the account or by merged pull requests.

#### Copilot Code Review

How Copilot reviews the repository's pull requests:

```pkl
new Repository {
  name = "widget"
  copilotCodeReview {
    reviewEffort = "lite"
    severityFilter = "low"
    mcp = false
  }
}
```

| Setting | GitHub default | Check | Fix |
|---------|---------------|-------|-----|
| `copilotCodeReview.reviewEffort`: `"lite"`, `"balanced"`, `"max"`, `"adaptive"` or `"inherit"` | `"inherit"`: the organization's, else `"balanced"` | When declared | Yes |
| `copilotCodeReview.severityFilter`: `"no_filter"`, `"low"` or `"low_and_medium"` | `"no_filter"` | When declared | Yes |
| `copilotCodeReview.customInstructions` | `true` | When declared | Yes |
| `copilotCodeReview.mcp`: whether reviews may use MCP servers | `true` | When declared | Yes |
| `copilotCodeReview.publicRepositorySearch` | `true` | When declared | Yes |

The group is `copilot_code_review`. All fields share one request, sent only where one of them is declared.

**None of this switches the reviews on.** A [ruleset](#repository-rulesets) with `copilotCodeReview` does, and somebody can request one by hand. The effort decides what a review costs: by GitHub's documentation, `"balanced"` and `"max"` use more AI credits than `"lite"`.

**GitHub says which efforts it offers the repository**, and an organization can cap them. Another one is reported as [unavailable](#features-a-repository-cannot-have) with GitHub's list. A stored effort GitHub no longer offers reads as `"inherit"`. GitHub takes no request to unset one, so `"inherit"` fails on every run where an effort is set.

GitHub takes `severityFilter` and `publicRepositorySearch` only where they are available for the repository; otherwise `--fix` reports them as FAILED with GitHub's reason.

**The settings exist without a Copilot plan too**: GitHub answered them on 2026-12-26 for an organization with no Copilot seat. It does not document an answer that means they are missing, so a refused read is reported as [unavailable](#a-setting-github-refuses-to-show) with GitHub's reason. GitHub answers 404 to a token that may not administer the repository.

An export leaves out GitHub's defaults. A severity filter drifty does not know is left out with a note.

### Security Settings

All configurable per-repo via the `Repository` class in `drifty.pkl`. Every switch is unset by default. For secret scanning and its push protection that means on, as on GitHub, unless [a code security configuration decides](#a-code-security-configuration-decides).

| Setting | GitHub default (public repos) | Check | Fix |
|---------|-------------------------------|-------|-----|
| `vulnerabilityAlerts`: Dependabot alerts | disabled, or as the owner chose for new ones | When declared | Yes |
| `automatedSecurityFixes`: Dependabot security updates | disabled | When declared | Yes |
| `secretScanning` | enabled | Yes; undeclared, unless [a configuration decides](#a-code-security-configuration-decides) | Yes |
| `secretScanningPushProtection` | enabled | Yes; undeclared, unless [a configuration decides](#a-code-security-configuration-decides) | Yes |
| Secret scanning validity checks | disabled | When declared | Yes |
| Secret scanning non-provider patterns | disabled | When declared | Yes |
| Secret scanning AI detection | disabled | When declared | Yes |
| Secret scanning delegated alert dismissal | disabled | When declared | Yes |
| Secret scanning delegated bypass | disabled | When declared | Yes |
| `secretScanningDelegatedBypassReviewers`, each with id, type (`"TEAM"` or `"ROLE"`) and `mode` (`"ALWAYS"` or `"EXEMPT"`) | none; mode `"ALWAYS"` | While delegated bypass is on, see [below](#who-decides-on-a-secret-scanning-bypass) | Yes |
| Private vulnerability reporting | disabled | When declared | Yes |
| Code scanning default setup | disabled | When declared | Yes |
| `codeScanningDefaultSetupOptions.querySuite`: `"default"` or `"extended"` | `"default"` | When declared | Yes |
| `codeScanningDefaultSetupOptions.threatModel`: `"remote"` or `"remote_and_local"` | `"remote"` | When declared | Yes |
| `codeScanningDefaultSetupOptions.runnerType`: `"standard"` or `"labeled"` | `"standard"` | When declared | Yes |
| `codeScanningDefaultSetupOptions.runnerLabel` | none | When declared | Yes |
| GitHub Advanced Security (GHAS) | disabled | When declared | Yes |
| `codeSecurity`: GitHub Code Security | not documented | When declared | Yes |

**A switch marked "When declared" is unset by default, and then neither compared nor changed.** `false` is a declared value, and `--fix` switches off what it finds on. An export writes the switch where it is on. It leaves it out where it is off, so `--fix` never switches off what somebody switches on later; `codeSecurity` [is the exception](#code-security). Dependabot alerts are off on a new repository unless its owner chose to [enable them for new repositories](https://docs.github.com/en/code-security/dependabot/dependabot-alerts/configuring-dependabot-alerts).

**`automatedSecurityFixes = true` needs the alerts.** `--fix` does not switch them on unless `vulnerabilityAlerts = true` is declared as well, and does that first. Without it, a refusal by GitHub is reported with the field to declare.

#### Who decides on a secret scanning bypass

```pkl
new {
  name = "service"
  secretScanningDelegatedBypass = true
  secretScanningDelegatedBypassReviewers {
    new { reviewerId = 7; reviewerType = "TEAM" }
    new { reviewerId = 9; reviewerType = "ROLE"; mode = "EXEMPT" }
  }
}
```

The reviewers are one list, which `--fix` replaces whole. `mode` is `"ALWAYS"`, GitHub's own default, unless the config says otherwise, so a reviewer GitHub has as `"EXEMPT"` drifts until the config says so too. An export writes the mode of every reviewer.

Reviewers without `secretScanningDelegatedBypass` are compared only while GitHub has the bypass on, and an empty list then says nothing. With `secretScanningDelegatedBypass = true`, an empty list means that there should be none.

#### How code scanning default setup runs

```pkl
new {
  name = "service"
  codeScanningDefaultSetup = true
  codeScanningDefaultSetupOptions {
    querySuite = "extended"
    threatModel = "remote_and_local"
    runnerType = "labeled"
    runnerLabel = "codeql"
  }
}
```

A field left unset is neither compared nor changed. The options do not switch default setup on: without `codeScanningDefaultSetup` they are compared only while GitHub has it on, and with `false` not at all. `runnerLabel` needs `runnerType = "labeled"`. Which languages are scanned is left to GitHub. Switching default setup off makes GitHub forget these fields.

`--fix` sends the drifted fields in one request, the runner's type and label always together, and switches scanning on with everything the config declares. If GitHub refuses the request, drifty does not retry it field by field: the scan could then start on a runner the config does not want. GitHub may accept the change and apply it with a run of its own (202). The group then counts as fixed. Where default setup was on before, GitHub shows the new values only once that run has ended, a minute or two later, and a check until then reports the same drift.

#### Code Security

GitHub sells Code Security, which includes code scanning, apart from Advanced Security. It costs money on a private repository, so it is unset by default, and then neither compared nor changed:

```pkl
new {
  name = "service"
  visibility = "private"
  codeSecurity = true
}
```

Public repositories have it for free, and GitHub answers no switch for them, so a declaration matches there either way. Where GitHub answers none for a private repository, it counts as off. `--fix` tries to switch it on and reports it as fixed only if GitHub's answer then says so. If GitHub offers code scanning default setup only with it, that follows in the next run.

**A public repository always has Advanced Security.** GitHub answers no switch for it there and refuses to turn it on, so `advancedSecurity` matches either way.

**Advanced Security includes Code Security**, so `--fix` changes neither where that could undo the other. With `advancedSecurity = false` and `codeSecurity = true` it leaves Advanced Security on and reports it. With `codeSecurity = false` it leaves Code Security on and reports it, if the config wants Advanced Security, or does not mention it and GitHub has it on.

An export writes the switch wherever GitHub answers one, on or off. An exported `codeSecurity = false` therefore makes a later `--fix` switch Code Security off again if somebody has switched it on since.

#### A code security configuration decides

An organization's [code security configuration](#code-security-configurations) switches the security settings of the repositories attached to it. **What a repository does not declare is left to its configuration**: the one the config attaches it to, or else the one it has on GitHub.

| The configuration has the switch | The repository does not declare it | The repository declares the opposite |
|---|---|---|
| `"enabled"` or `"disabled"`, and is enforced | Left to the configuration | Reported as unavailable, naming the configuration, and not written: GitHub refuses it with a 422 |
| The same, not enforced, and the config attaches the repository | Left to the configuration | The same: a change here ends the attachment, and the next `--fix` would attach the repository again |
| The same, not enforced, and attached outside the config | Left to the configuration | Written, which ends the attachment. The defaults then hold for what is undeclared. Where the config declares that configuration, the same `--fix` still reports the attachment as LEFT ALONE, because it handles the organization first; the next run doesn't |
| `"not_set"`, as a new one with Advanced Security has secret scanning and its push protection unless told otherwise | The default holds | Written |

- **A repository that declares a switch on is not attached to a configuration that has it off.** `--fix` would switch off a protection the config asks for. It is reported under the configuration, with the switches in question, and keeps what it has. Change one of the two. A repository that is attached already loses the switch when the configuration changes, and is then reported.
- **Attaching switches off whatever the configuration has `"disabled"`**, which is most of what a `CodeSecurityConfiguration` does not mention. A check says so in the organization's line for the configuration, with the repositories about to be attached and the switches their entries do not declare: `goes off where it is on, in widget: vulnerabilityAlerts, …`. That goes by the config and the visibility on GitHub alone, so it also covers repositories without an entry and groups that are unmanaged, and drifty has not asked whether a switch is on. `--fix` repeats the list as `now off in …`. Repositories that lose the same share one list, and more than ten are counted if that is all of them. Settled attachments are not mentioned.
- **Secret scanning that is on is also reported for the repository**, before an attachment or a change of the configuration switches it off (`secret_scanning.enabled: on, but …`). A configuration that says nothing about it leaves it to the repositories.
- **A switch that is off though the configuration has it on is still reported**, for instance for want of a license.
- **Push protection goes with the scanning**: where the configuration has scanning off, GitHub has no push protection either.
- **On a private or internal repository the `secretScanning…` switches go with Advanced Security.** Where the configuration has that `"disabled"`, or `"code_security"`, which holds no secret scanning, they count as off. What GitHub's listing says of the visibility counts, not the entry, so this also covers a repository without one, and one whose entry leaves out `visibility`. Not tried on a real organization: that GitHub switches them off there.

This holds for `advancedSecurity` (not on a public repository, nor for the values `"code_security"` and `"secret_protection"`), `vulnerabilityAlerts`, `automatedSecurityFixes`, `codeScanningDefaultSetup`, `privateVulnerabilityReporting`, `secretScanning` and the `secretScanning…` switches, except `secretScanningAiDetection`. That one and `codeSecurity` are compared and written as if there were no configuration, since GitHub does not say which of its settings are theirs. For the same reason the list does not name them, nor what only a configuration has, such as the generic secrets.

drifty does not see a configuration if `managed` leaves `org_code_security_configurations` out, if it is an enterprise's, or if it is one of GitHub's own whose `repositories` the config does not declare. The defaults then hold, and a refusal over an enforced one is reported as UNAVAILABLE with GitHub's reason. If the configurations cannot be read, `--fix` neither changes nor attaches one. Secret scanning and its push protection of a repository that a configuration lists are then reported as unavailable, unless the repository declares them or the config has them on in the configuration as well.

An export leaves out what a repository has like its configuration, and writes what differs. If it cannot write all configurations, it writes the switches of every repository.

Tried on 2026-12-26 with secret scanning and its push protection: the refusal, the end of an attachment that is not enforced, and that attaching switches both off. On 2026-12-27: that a repository can switch both on where its enforced configuration has them as `"not_set"`. Not tried on a real organization: the other switches, and a repository on which GitHub is still applying a configuration.

#### A commit sign-off the organization requires

While an organization has [`webCommitSignoffRequired = true`](#organization-settings), each of its repositories answers `true`, and GitHub refuses to switch it off there: `Commit signoff is enforced by the organization and cannot be disabled` (seen on 2026-12-26). **A repository's `false` is therefore neither reported nor written there.** It is also what a config that says nothing asks for. The repository's other settings are compared and written as usual, and `true` matches.

What counts is what GitHub answers for the organization, even if `managed` leaves `org_settings` out. A managed `webCommitSignoffRequired = true` counts as well before `--fix` has written it. **Whether a repository requires the sign-off itself shows only once its organization no longer does.** So a `--fix` that switches the organization's off may then switch off a repository's own, which the check before did not announce. That GitHub keeps a repository's own setting meanwhile has not been tried.

GitHub may not show the organization's setting to a token that is not an owner's. Unless the config declares it, the check then reports the repository's `false` as drift, and `--fix` reports it as UNAVAILABLE with GitHub's refusal. Declare `webCommitSignoffRequired = true` for the repository to end that. An export writes `true` for such a repository. Where GitHub shows that the organization requires the sign-off, an export leaves a repository's `true` out, since it would outlast the organization's: whether the repository requires it itself, nobody can see then.

#### Features a repository cannot have

Some features GitHub does not offer a repository at all, whatever the token can do. A config that wants such a feature off already matches. A config that wants it on is reported as `<path>: want=true unavailable: <reason>`, is left out of `Would fix:`, and `--fix` reports it as UNAVAILABLE with that reason without sending a request. The fix is a config change or a plan change.

For some features only the write tells: on a private repository of a Free account GitHub refuses Pages and an environment's wait timer with a text that names the plan. The check reports these as ordinary drift, and `--fix` as UNAVAILABLE with GitHub's text. If the refused request carried several settings and the text does not say which one it means, all of them are FAILED with that text. So is a fix whose first request went through and whose second one was refused, such as a deploy key that is deleted and cannot be created again, or a new environment without its wait timer: something has changed, and the summary of failed fixes has to say so.

**drifty does not recognize two such cases.** The check offers these under `Would fix:`, and `--fix` reports them as FAILED on every run until the config stops asking for them:

- `privateVulnerabilityReporting = true` on a private repository. GitHub's answer is only `404 Not Found` (tried on 2026-12-27). In a template that public and private repositories share, declare `privateVulnerabilityReporting = if (visibility == "public") true else null`.
- `secretScanningValidityChecks = true` and the other secret scanning extras on a personal account's public repository on GitHub Free. GitHub answers 200 and leaves them off (tried on 2026-12-26).

| Feature | Unavailable when |
|---------|------------------|
| The nine `security_and_analysis` toggles: secret scanning, push protection, validity checks, non-provider patterns, AI detection, delegated alert dismissal, delegated bypass, GHAS, Code Security | A private or internal repository owned by a personal account, or one whose `GET /repos/{owner}/{repo}` carries no `security_and_analysis` section |
| Code scanning default setup | `GET .../code-scanning/default-setup` answers 403 saying code scanning is not enabled for the repository, or that it must be enabled to use code scanning. `false` then matches. After any other 403 it is reported as [unavailable](#a-setting-github-refuses-to-show) too. |
| Wiki, auto-merge, rulesets | A private repository on an account that is on GitHub Free ([how drifty tells](#repository-settings)). A ruleset GitHub still holds there is ignored. |
| `allowForking = false` | A repository that a personal account owns, or a public one. GitHub's refusal says "can only be changed on org-owned private repositories" (tried on a personal account's private one). `allowForking = true` is ignored on a personal account's and compared on an organization's. |
| Title and message of merge or squash commits | The config has `allowMergeCommit = false` or `allowSquashMerge = false`. Only a value other than the default is reported. |
| Branch protection (legacy) | A private or internal repository on an account that is on GitHub Free, or one GitHub answers with `Upgrade to GitHub …`. Each declared branch is reported (`branch_protection.<branch>: want=true unavailable: …`); one GitHub still holds from a paid plan or a public past is ignored, since GitHub no longer offers it there and refuses writes to it. The plan is read only when the config declares a protection, GitHub has one, or GitHub refuses to list them. |
| Approval for pull requests from forks | A repository that is not public. Every declared value is reported, since none of them means off. |
| Sharing a repository's actions, and workflows for pull requests from forks of a private repository | A public repository. `sendWriteTokens = false` and `sendSecretsAndVariables = false` match; every other declared value is reported, since GitHub has neither setting there. |
| `actionsAccessLevel` | `"user"` on an organization's repository, `"organization"` on a personal account's |
| Actions cache | GitHub answers 402, which it does to an owner with neither a payment method on file nor a [plan that includes it](#actions-cache). Every declared value is reported, GitHub's default included, since GitHub does not say what applies. |
| Limit on pull requests | A repository that is not public. `enabled = false` matches; every other declared value is reported. |
| `copilotCodeReview.reviewEffort` | An effort that is not in the list GitHub answers for the repository |
| [Code Quality](#code-quality) | `GET .../code-quality/setup` answers 404 saying Code Quality is not available for the repository, as it does for a personal account's. After any other 404 it is reported as [unavailable](#a-setting-github-refuses-to-show) too. |
| [Deploy keys](#deploy-keys) | GitHub answers a key with `enabled: false`: the organization or its enterprise has disabled deploy keys. Every declared key that is there is reported, and none is replaced. |
| [Labeled runner for Dependabot](#dependabot-runner) | A public repository. `runnerType = "standard"` matches. |
| [Immutable releases](#immutable-releases) switched off | The organization enforces them. `true` matches; `false` is reported as `want=false unavailable: …`. |
| [AI Scan](#ai-scan) switched on | The organization has it off. `false` matches. |
| Artifact and log retention | More days than the `maximum_allowed_days` GitHub answers for the repository |

#### Code Quality

GitHub Code Quality scans the code for maintainability and reliability, on pull requests and on a schedule:

```pkl
new Repository {
  name = "service"
  codeQuality {
    enabled = true
    runnerType = "labeled"
    runnerLabel = "codeql"
    aiFindings = "disabled"
  }
}
```

| Setting | GitHub default | Check | Fix |
|---------|---------------|-------|-----|
| `codeQuality.enabled` | `false` | When declared | Yes |
| `codeQuality.runnerType`: `"standard"` or `"labeled"` | `"standard"` | When declared, while Code Quality is on | Yes |
| `codeQuality.runnerLabel` | none | When declared, while Code Quality is on | Yes |
| `codeQuality.aiFindings`: `"disabled"` or `"on_push"` | `"disabled"` | When declared, while Code Quality is on | Yes |

The group is `code_quality`. All fields share one request, sent only where one of them is declared. `runnerLabel` needs `runnerType = "labeled"`. Which languages are scanned is left to GitHub.

**Code Quality costs money.** By GitHub's documentation an organization pays a license for everybody who committed in the last 90 days, the Actions minutes of the scans, and AI credits for the AI findings. A public repository can switch it on without a paid plan. `--fix` therefore switches it on only where the config says `enabled = true`; without `enabled`, the other fields are ignored on a repository where it is off. Whoever wants no AI credits spent declares `aiFindings = "disabled"`, because GitHub picks the value when it is left out.

**Only an organization's repositories can have it**, and private and internal ones only on GitHub Team or Enterprise. Where GitHub answers that Code Quality is not available for the repository, `enabled = true` is [unavailable](#features-a-repository-cannot-have) and `enabled = false` matches.

**Even reading takes the Administration permission of a fine-grained token with write access.** With a weaker token the check of a repository that declares `codeQuality` ends in an error with GitHub's reason, and an export leaves a note.

`--fix` sends the drifted fields in one request, the runner's type and label always together, and switches scanning on with everything the config declares. A refused request is not retried field by field: the scan could then start on a runner the config does not want. GitHub may accept the change and apply it with a run of its own (202). The group then counts as fixed, although a check during that run may still report drift, and GitHub refuses another change until it is done. After any other success drifty reads the setup again.

A state drifty does not know is reported and never changed. An export writes nothing where Code Quality is off, and leaves out a value drifty does not know, with a note.

#### AI Scan

AI Scan looks for vulnerabilities in pull requests, in the whole repository, and there again every week:

```pkl
new Repository {
  name = "service"
  aiScan {
    pullRequests = true
    repository = true
    scheduled = false
  }
}
```

| Setting | GitHub default | Check | Fix |
|---------|---------------|-------|-----|
| `aiScan.pullRequests` | `false` | When declared | Yes |
| `aiScan.repository` | `false` | When declared | Yes |
| `aiScan.scheduled` | `false` | When declared | Yes |

The group is `ai_scan`. **Scans use AI credits**, the weekly one again each time. `--fix` switches on only what the config declares `true`. `scheduled = true` needs `repository` to be on, and the schema refuses it beside `repository = false`. Where `repository` is off on GitHub and undeclared, `scheduled = true` is reported as unavailable, since drifty does not switch on a scan the config does not name.

A field that GitHub's answer leaves out is reported as unavailable and not written. Only `scheduled` counts as off then, if `repository` is off.

**What the [organization](#one-rule-for-all-repositories) has off, no repository can switch on.** A `true` there is reported as unavailable with the organization's field, and `--fix` does not try it. The organization is asked only if a repository declares a `true`; if GitHub refuses that read, `--fix` tries, and GitHub's answer decides. A config that switches a field off for the organization and on for one of its repositories does not load. Where the organization has a field on, a repository can switch it off.

An export leaves out a field with the organization's value and writes `false` where the repository opted out. Where nobody could read the organization's, it writes what is on.

All of this follows GitHub's description. Not tried: any write, what a repository answers while it follows its organization, and what GitHub answers to a switch the organization forbids.

### Workflow Settings

| Setting | GitHub default | Check | Fix |
|---------|---------------|-------|-----|
| `defaultWorkflowPermissions`: `"read"` or `"write"` | `"read"` | Yes | Yes |
| `canApprovePullRequestReviews`: whether workflows may create and approve pull requests | `false` | Yes | Yes |
| Disabled workflows | `[]` | Yes | Partly, see below |

The first two defaults are those of a new personal repository. **A repository an organization owns starts with the organization's values.** drifty does not compare the two: where the organization allows more, an entry that declares neither drifts even if nobody touched the repository, and `--fix` narrows it. Declare the wider value to keep it. Where the organization allows less, GitHub refuses the wider value with 409, and `--fix` reports both fields as failed with GitHub's reason, because one request carries both.

#### Workflows that are switched off

`disabledWorkflows` names the workflows that should be off, by the name of their file in `.github/workflows`. Every other workflow is expected to run:

```pkl
new {
  name = "example-service"
  disabledWorkflows { "nightly.yaml" }
}
```

This is the group `workflow_state`, which needs a token that can read Actions and repository contents, the second for the list of workflow files, and write Actions for `--fix`. Leave it out through `managed` and the workflows are not read.

| On GitHub | Not in `disabledWorkflows` | In `disabledWorkflows` |
|---|---|---|
| Running | No drift | Drift; `--fix` disables it |
| Switched off by GitHub for inactivity (`disabled_inactivity`) | Drift; `--fix` enables it | No drift |
| Switched off by hand (`disabled_manually`) | Drift; `--fix` leaves it alone, since somebody may have stopped a harmful workflow | No drift |
| Switched off because the repository is a fork (`disabled_fork`) | No drift: nobody ever switched it on | No drift |
| No file on the default branch | Ignored | Drift, reported as missing; `--fix` cannot create it |

GitHub switches off scheduled workflows in a public repository after 60 days without activity. It does so again if the repository stays quiet after `--fix`.

GitHub goes on listing a workflow whose file was removed, in the state it had last, so drifty compares the listing with the files in `.github/workflows` on the default branch. It reads those only if a workflow is switched off or the config names one. If it cannot, the check of the repository fails with the reason, because a list nobody read is not an empty one. GitHub's own workflows never have a file there (Dependabot, CodeQL default setup, Pages); they are ignored whatever their state.

`Would fix: workflow_state` covers the whole group, so the line of a workflow switched off by hand ends in `(left alone by --fix)`.

#### Actions Policy

| Setting | GitHub default | Group | Check | Fix |
|---------|---------------|-------|-------|-----|
| `actionsPermissions.enabled` | `true` | `actions_permissions` | When declared | Yes |
| `actionsPermissions.allowedActions`: `"all"`, `"local_only"` or `"selected"` | `"all"` | `actions_permissions` | When declared | Yes |
| `actionsPermissions.shaPinningRequired` | `false` | `actions_permissions` | When declared | Yes |
| `actionsPermissions.selectedActions.githubOwnedAllowed` | no list | `actions_permissions` | When declared | Yes |
| `actionsPermissions.selectedActions.verifiedAllowed` | no list | `actions_permissions` | When declared | Yes |
| `actionsPermissions.selectedActions.patternsAllowed` | no list | `actions_permissions` | When declared | Yes |
| `forkPullRequestApproval`: `"first_time_contributors_new_to_github"`, `"first_time_contributors"` or `"all_external_contributors"` | `"first_time_contributors"` | `fork_pull_request_approval` | When declared | Yes |
| `artifactAndLogRetentionDays` | `90` | `artifact_and_log_retention` | When declared | Yes |
| `actionsAccessLevel`: `"none"`, `"user"`, `"organization"` or `"enterprise"` | `"none"` | `actions_access_level` | When declared | Yes |
| `privateForkPullRequestWorkflows.runWorkflows` | `false` | `private_fork_pull_request_workflows` | When declared | Yes |
| `privateForkPullRequestWorkflows.sendWriteTokens` | `false` | `private_fork_pull_request_workflows` | When declared | Yes |
| `privateForkPullRequestWorkflows.sendSecretsAndVariables` | `false` | `private_fork_pull_request_workflows` | When declared | Yes |
| `privateForkPullRequestWorkflows.requireApproval` | `false` | `private_fork_pull_request_workflows` | When declared | Yes |

A policy for a team that runs only the actions it has chosen:

```pkl
new Repository {
  name = "widget"
  actionsPermissions {
    allowedActions = "selected"
    shaPinningRequired = true
    selectedActions {
      githubOwnedAllowed = true
      verifiedAllowed = false
      patternsAllowed { "example-org/*"; "docker/login-action@*" }
    }
  }
  forkPullRequestApproval = "all_external_contributors"
}
```

**These fields are unset by default, and an unset field is not compared.** It costs no request in a check or a fix, and `--fix` never changes it. GitHub's defaults here are loose, so comparing an undeclared field against them would make `--fix` undo what somebody tightened by hand.

**An export leaves out what GitHub gives an untouched repository**: Actions on, all actions allowed, no SHA pinning, approval for first-time contributors, 90 days, and on a private repository no sharing and all four fork settings off. A repository at those values adds no lines, and so no requests to later checks. An export reads the whole policy and writes each field that differs. An allow-list is written whole, because an untouched repository has none to compare it with.

**An export also leaves out what equals the organization's value on GitHub**: `allowedActions` with its list, `shaPinningRequired`, `forkPullRequestApproval`, `artifactAndLogRetentionDays` and `privateForkPullRequestWorkflows`. GitHub shows a repository the first four as its own (seen on 2026-12-26). Once declared there, a later change at the organization would be undone in every repository. A note above the repositories names what was left out of any of them.

- **GitHub does not say whether a repository inherits a value or has set the same one.** A repository pinned on purpose to the organization's value loses the pin in an export: declare it by hand.
- **The fork settings of a private repository may not follow the organization's.** One where `--fix` had written them as off before stayed off when its organization switched them on (seen on 2026-12-27). An export leaves them out all the same once both have the same values: declare them by hand where a repository has to have them. Not tried: a repository where nobody has ever set them.
- A value that differs from the organization's is written, also where it is GitHub's default.
- The allow-list counts as equal only as a whole, whatever the order of its patterns. Otherwise it is written with its `allowedActions`. The four fork settings go together too; one that is off is written as `false`, since the organization may have it on. Without `runWorkflows` the other three mean nothing, and only `runWorkflows = false` is written.
- The retention is compared with what the repository can have at most: 90 days in a public one equal an organization's 400.
- `enabled = false` is always written, also where the organization has Actions off or limits it to selected repositories. Once the organization opens up, `--fix` with that file would keep Actions off in each of them. That is inferred, not tried.
- Where the export could not read the organization's value, and in a personal account, only GitHub's defaults are left out.
- The [workflow permissions](#workflow-settings) are always compared, so an export writes them wherever they differ from the schema's defaults.

**Each field of `selectedActions` is declared on its own.** With only `patternsAllowed` declared, GitHub-owned and verified actions stay as GitHub has them. An empty `patternsAllowed {}` is declared too, and removes every pattern. The schema accepts `selectedActions` only beside `allowedActions = "selected"`, and refuses one that allows nothing, as GitHub does: that is `"local_only"`.

**`allowedActions = "selected"` without `selectedActions` applies a list the config does not show.** It is the list GitHub has for the repository. drifty neither reads nor reports it, and it may block workflows. Declare all three fields to have the config say what may run.

**While Actions is off, only `enabled` is compared.** GitHub does not report the other fields then: it leaves `allowedActions` out and answers `false` for `shaPinningRequired` whatever it holds. It applies what it holds once Actions is on again. A fix that turns Actions on therefore sends every declared field.

**A fix never turns Actions on without the rest of the declared policy.** If GitHub refuses the policy while Actions is off, every field is reported as FAILED and Actions stays off. The allow-list is the exception GitHub forces: it can only be written once Actions is on with `"selected"`, so it follows in a second request, and until then GitHub's own list applies.

**A fix keeps what the config leaves unset.** GitHub keeps a field a repository's request does not carry, `PUT .../selected-actions` included (tried on 2026-12-26). A change away from `"selected"` loses GitHub's allow-list, also when `"selected"` comes back.

**A fix is read back.** GitHub answers these writes without a body, so drifty reads each one again. A value an organization forbids is reported as FAILED, with GitHub's error if the write was refused and with the value still in place if it was accepted and not applied.

The retention also covers workflow runs, checks and commit statuses, those of other apps included.

#### Actions Policies

A policy says which events may start which workflows, and whether these need a lockfile for their actions. Releases by hand only, everything else on the everyday events:

```pkl
new Repository {
  name = "widget"
  actionsPolicies {
    ["everyday events"] {
      allowedEvents { "push"; "pull_request"; "schedule" }
      excludeWorkflows { ".github/workflows/release.yaml" }
    }
    ["releases by hand"] {
      allowedEvents { "workflow_dispatch" }
      includeWorkflows { ".github/workflows/release.yaml" }
    }
  }
}
```

| Setting | Default | Check | Fix |
|---------|---------|-------|-----|
| key: the name | — | When declared | Case and accents |
| `enforcement`: `"active"`, `"evaluate"` or `"disabled"` | `"active"` | When declared | Yes |
| `includeWorkflows` | every workflow | When declared | Yes |
| `excludeWorkflows` | none | When declared | Yes |
| `allowedEvents` | any event | When declared | Yes |
| `requireLockfile` | `false` | When declared | Yes |
| `allowedActors`: `actorId` and `actorType` | anybody | When declared | Yes |

**A policy can stop your releases.** A run whose event is not listed fails at its start, so list what the workflows need, such as `push`, `release`, `schedule`, `workflow_dispatch`, `repository_dispatch` or `workflow_call`. With `requireLockfile`, every workflow missing from the lockfile is blocked, so commit the lockfile first: `.github/workflows/actions.lock`, which [`gh actions-lock` writes](https://docs.github.com/en/actions/concepts/security/workflow-dependency-lockfiles) and which records the commit each action resolves to. `enforcement = "evaluate"` tries a policy out, but see below for a public repository.

**`actionsPolicies` is unset by default, and then neither read nor changed.** Once declared, even as `actionsPolicies {}`, it is the whole list: `--fix` creates and updates first, then deletes every policy the config does not name, and prints what it was. One that limits who may start workflows stays, as said below.

**A policy with `allowedEvents` lifts GitHub's block of `pull_request_target`.** That event runs a workflow with the repository's secrets for a pull request from anybody. In a public repository without such a policy GitHub blocks it by default. As soon as there is one, even a disabled one or one for another workflow, only an active policy that covers a workflow blocks the event there. So the schema refuses policies that would open it unnoticed:

| In a public repository | |
|---|---|
| only `requireLockfile` or `allowedActors` | accepted, since the block stays |
| an active policy with `allowedEvents` for every workflow | accepted; every path in its `excludeWorkflows` needs an active policy that includes the same path and excludes nothing |
| any other set with `allowedEvents` | refused, unless `allowUnguardedPullRequestTarget = true` |

**Every active policy that covers a workflow must allow an event, whichever is the more specific.** A second, more generous policy therefore permits nothing, and two for every workflow that share no event stop all of them. An exception needs `excludeWorkflows` in the general policy. This allows `pull_request_target` for one workflow:

```pkl
actionsPolicies {
  ["everything else"] {
    allowedEvents { "push"; "pull_request" }
    excludeWorkflows { ".github/workflows/label.yaml" }
  }
  ["labels"] {
    allowedEvents { "pull_request_target" }
    includeWorkflows { ".github/workflows/label.yaml" }
  }
}
```

**No request of `--fix` opens the event against the config either.** The policy that blocks it goes first and is deleted last. Where no order is safe, as when the releases example at the top is first written to a repository without policies, `--fix` first creates an active policy named `drifty: blocks pull_request_target during --fix`, which allows every other event, and deletes it at the end. If a write fails, that policy stays, the report says so, and the next successful `--fix` deletes it. A write that would open the event is not sent and reported as FAILED, for instance where GitHub has the repository public and the config does not. A write that failed counts as if it may have gone through. `allowUnguardedPullRequestTarget` accepts what no active policy of the config covers, and no more: a workflow whose policy is still to come stays blocked.

**The schema refuses what GitHub takes without effect**: a policy without a rule, an empty `allowedEvents`, a path outside `.github/workflows/`, and one with braces. A path may contain `*`, `?` and sets such as `[ab]`, and its case matters. GitHub also applies `**/a.yaml` and `**/*`, which drifty does not support.

**`allowedActors` stops the workflows of everybody it does not name**, apps such as Dependabot included. A repository role stands for that role and every higher one:

```pkl
actionsPolicies {
  ["maintainers"] {
    allowedActors { new { actorId = 5; actorType = "RepositoryRole" } }
  }
}
```

**A limit on GitHub that the config does not declare is reported, and `--fix` leaves the whole policy alone**, so that a config without `allowedActors` never lets more people start workflows. The check says so as `allowed_actors: want=any got=[User:7]`. Declare the list, and `--fix` writes the rest of the policy too. An undeclared policy with such a rule is not deleted either. To remove a limit, use the settings on GitHub. An [organization's policies](#actions-policies-of-an-organization) are treated the same.

In a public repository a policy for certain actors also keeps everybody else from starting something with `pull_request_target`. So `--fix` does not widen the list of an active policy while the event is open for a workflow it covers, unless the config asks for the event there. Like a write that opens the event, it waits for the policy that blocks it. A list with a higher role instead of a lower one is no wider: Write (4) has the most people, then Maintain (2), then Admin (5). drifty does not know how other role ids compare.

GitHub took such a rule on a repository's policy on 2026-12-26 and answered it as sent. Not tried on a repository: whom it stops, and that a policy with this rule alone leaves GitHub's block of `pull_request_target` in place. An organization's does.

**A policy with a rule drifty does not know is reported and left alone**, because a config cannot declare that rule and a write would drop it.

**GitHub does not say which [policies of the organization](#actions-policies-of-an-organization) apply to a repository**, neither when its own are listed nor anywhere else, so the schema does not count them here. Policies only ever add up to less, so one of the organization's cannot open what an active policy of the repository blocks. But it can have lifted GitHub's own block, and then the event would be open once the repository's last policy with `allowedEvents` goes, or loses that rule.

So before a write that depends on it, `--fix` reads the organization's policies, once per organization and run and after its own have been written. The write is reported as FAILED and not sent if one of them that is active or evaluated may match the repository and no active one surely blocks the event. Which custom properties a repository has drifty does not know, so a policy that goes by one may match. The same happens if the policies cannot be read: that takes a token with `admin:org`, or Administration: write of the organization. Two things help: an active policy with `allowedEvents` for every workflow, of the repository or the organization, or `allowUnguardedPullRequestTarget = true` for the repository. Declaring the organization's policies is no guarantee by itself, because their write may fail and `managed` may leave them out. A check reads none of this, so it lists the group under `Would fix:` all the same.

An export writes the policies where a repository has any. One it cannot express gives a note and leaves the group unmanaged; without the permission to read them there is only a note.

#### Actions of a Private Repository

A private repository that shares its actions with the organization's other private repositories, and runs workflows for pull requests from forks once somebody has approved them:

```pkl
new Repository {
  name = "shared-actions"
  visibility = "private"
  actionsAccessLevel = "organization"
  privateForkPullRequestWorkflows {
    runWorkflows = true
    sendWriteTokens = false
    sendSecretsAndVariables = false
    requireApproval = true
  }
}
```

Both settings exist on private and internal repositories only. On a public one, `sendWriteTokens = false` and `sendSecretsAndVariables = false` match, since GitHub gives pull requests from forks neither there. Every other declared value is reported as [unavailable](#features-a-repository-cannot-have). A template that public and private repositories share declares those by visibility:

```pkl
local shared: Repository = new {
  name = "template"
  visibility = "private"
  actionsAccessLevel = if (visibility == "public") null else "none"
  privateForkPullRequestWorkflows {
    runWorkflows = if (visibility == "public") null else true
    sendWriteTokens = false
    sendSecretsAndVariables = false
    requireApproval = if (visibility == "public") null else true
  }
}

organizations {
  ["example-org"] {
    repositories {
      (shared) { name = "billing" }
      (shared) {
        name = "website"
        visibility = "public"
      }
    }
  }
}
```

The template has to set `visibility` itself, or Pkl does not find it inside `privateForkPullRequestWorkflows`. Each repository's own value is the one that counts.

**`actionsAccessLevel` depends on the owner.** `"user"` shares with the owner's other private repositories and is for a personal account; `"organization"` is for a repository an organization owns. drifty reports the wrong one of the two as unavailable. `"enterprise"` needs an organization in an enterprise; drifty sends it and reports GitHub's answer.

**A fix never hands forks a right the config does not declare.** Switching `runWorkflows` off clears the other three on GitHub, so switching it on again starts workflows without approval, also where one had been required before. drifty therefore turns it on only where `requireApproval` is declared, either way. Likewise it does not turn off `requireApproval` while GitHub has `sendWriteTokens` or `sendSecretsAndVariables` on and the config leaves it unset. drifty then sends none of the changes that give forks more. The check shows them with the reason, `Would fix:` does not count them, and `--fix` reports them as [LEFT ALONE](#left-alone-or-failed):

```
private_fork_pull_request_workflows.run_workflows: want=true got=false (left alone by --fix: the workflows would run without approval: declare requireApproval)
```

Changes that take something away from forks are applied regardless.

**While the organization forbids these workflows, `runWorkflows = true` is FAILED** with GitHub's `Policy is forbidden by entity owner`. Declare the organization's own [`privateForkPullRequestWorkflows`](#one-rule-for-all-repositories) with `runWorkflows = true` and `requireApproval` in the same config, and leave the repository's in place: one `--fix` writes the organization first and settles both (tried on 2026-12-27). Whether a pull request from a fork then really waits for the approval was not tried.

**`sendWriteTokens` and `sendSecretsAndVariables` trust whoever opens the pull request.** The workflow runs code from the fork before anybody has merged it. With the first, that code holds a token that can write to the repository; with the second, it can read every secret and send it elsewhere. `requireApproval` holds back only the pull requests of people without write access.

**A fix never gives forks more without the rest of what is declared.** If a fix turns on `runWorkflows`, `sendWriteTokens` or `sendSecretsAndVariables`, or turns off `requireApproval`, and GitHub refuses the request, none of those changes is applied. drifty then sends the others, which take something away from forks, without them, and the report says which were FIXED and which FAILED. If GitHub refuses these too, each is retried on its own.

That holds for a request GitHub refuses. Where GitHub accepts it and ignores a field, the rest is applied: reading the settings back, drifty reports the ignored field as FAILED, and does not undo the others. So `runWorkflows` can be on while the `requireApproval` beside it is not; look at the repository when a fix reports that.

**Beside `runWorkflows = false` the other three have no effect and are not compared.** GitHub stores `false` for all four, whatever the request says. So a repository can switch off what its template declares. While `runWorkflows` is unset and GitHub has it off, the other three are not compared either.

#### OIDC Subject Claim

A workflow that logs in to a cloud provider with OIDC presents a token, and the provider decides by its `sub` claim. `oidcSubjectClaim` says what `sub` contains:

```pkl
new Repository {
  name = "widget"
  oidcSubjectClaim {
    useDefault = false
    includeClaimKeys { "repo"; "context"; "job_workflow_ref" }
    useImmutableSubject = true
  }
}
```

| Setting | GitHub default | Check | Fix |
|---------|---------------|-------|-----|
| `oidcSubjectClaim.useDefault` | `true` | When declared | Yes |
| `oidcSubjectClaim.includeClaimKeys` | none | When declared, order included | Yes |
| `oidcSubjectClaim.useImmutableSubject` | `true` for a repository created, renamed or transferred after 2026-07-15, `false` for others | When declared | Yes |

The group is `oidc_subject_claim`. An unset field is neither read nor compared.

**A fix changes what the providers see.** Their trust policies compare `sub` as text, so update them along with the config, or the logins fail. `useImmutableSubject` alone changes the claim too: `repo:acme/widget` becomes `repo:acme@1/widget@2`. The report of `--fix` names the old value (`FIXED (was true, now false)`), also where the fix failed after GitHub took the request, so that it can be put back.

**`useImmutableSubject = false` may not stick.** For a repository that was created with it on, GitHub answers 201 and leaves it on. `--fix` reads the claim back and reports the field as FAILED, on every run until it is unset or `true`.

**`useDefault = false` without `includeClaimKeys` follows the organization's template.** The schema accepts `includeClaimKeys` only beside `useDefault = false`, since GitHub ignores the keys otherwise.

**A fix writes what is declared and keeps the rest.** GitHub drops the stored keys if a request leaves them out, so drifty sends an undeclared field back with the value GitHub has. The exception is keys GitHub holds while the claim has its default form: GitHub ignores them there, so drifty leaves them out instead of putting them into effect. It reads the claim again afterwards. If an undeclared field has changed all the same, the setting is FAILED, and the reason names the field with both values. A request GitHub refuses is not retried field by field.

**An export writes only a claim somebody customized**, with all its fields. Whether the default form is the immutable one depends on the repository's age, so its value there does not show that anybody chose it.

Reading takes the Actions permission of a fine-grained token, writing the same with write access.

#### Actions Cache

How long and how much of the caches workflows save is kept:

```pkl
new Repository {
  name = "widget"
  actionsCache {
    retentionDays = 30
    maxSizeGb = 20
  }
}
```

| Setting | GitHub default | Check | Fix |
|---------|---------------|-------|-----|
| `actionsCache.retentionDays`: 1 to 365, in a public repository 1 to 90 | `7` | When declared | Yes |
| `actionsCache.maxSizeGb`: 1 to 10000 | `10` | When declared | Yes |

The group is `actions_cache`. Each field has a request of its own, sent only where the field is declared. The schema refuses what is beyond GitHub's maximum; an organization can set a lower one, and then GitHub refuses the fix.

**More than 10 GB may cost money**, for what is stored beyond that, in every repository that declares it. A lower limit deletes the oldest caches.

**GitHub offers both only with a payment method on file, or with a [GitHub Pro, Team or Enterprise Cloud plan](https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/enabling-features-for-your-repository/managing-github-actions-settings-for-a-repository).** Without either it answers 402 even to reading, and drifty reports a declared field as [unavailable](#features-a-repository-cannot-have).

A fine-grained token needs the Administration permission to read the days and to write either, and the Actions permission to read the size.

An export leaves out GitHub's defaults, and both fields where GitHub does not offer them.

#### Dependabot Runner

Dependabot runs on GitHub's standard runner unless the config names the label of another, such as a self-hosted one that reaches a private registry:

```pkl
new Repository {
  name = "billing"
  visibility = "private"
  dependabotRunner {
    runnerType = "labeled"
    runnerLabel = "dependabot"
    runnerGroup = "Builders"
  }
}
```

| Setting | GitHub default | Check | Fix |
|---------|---------------|-------|-----|
| `dependabotRunner.runnerType`: `"standard"` or `"labeled"` | `"standard"` | When declared | Yes |
| `dependabotRunner.runnerLabel` | none | With `"labeled"`, which needs it | Yes |
| `dependabotRunner.runnerGroup` | none | With `"labeled"` | Yes |

The group is `dependabot_runner`. `dependabotRunner` is unset by default, and then neither read nor changed. Once declared, it is compared and written whole: `"labeled"` without a `runnerGroup` means no group, and `--fix` takes out one that GitHub has. The schema refuses a label or a group beside `"standard"`, as GitHub does. The case of the label does not matter, that of the group does.

**A labeled runner takes a private or internal repository with Actions enabled.** On a public one drifty reports it as [unavailable](#features-a-repository-cannot-have) and sends no request. While Actions is off, GitHub refuses a labeled one, which is reported as FAILED with its reason, and answers `"standard"` for one that was set before; that one is back once Actions is on. If the config also [turns Actions on](#actions-policy), that comes first.

Neither GitHub nor drifty checks that a runner with the label exists, or that the repository may use the group. Without one, Dependabot's jobs find no runner.

A runner type drifty does not know, or more than one label, is reported as a difference that `--fix` replaces. An export writes a labeled runner only, and leaves a note for one the config cannot express.

### Branch Protection (Legacy)

Managed via the `branchProtections` mapping (keyed by branch name) on the Pkl `Repository`, for public, private and internal repositories alike. Protection on GitHub that has no entry is reported as `extra` and deleted by `--fix`, unless it has a setting [GitHub's REST API lacks](#settings-only-graphql-shows), also when the mapping is empty and whether or not rulesets are configured. The one exception is a private or internal repository on GitHub Free, which can have no protection: a declared one is reported as [unavailable](#features-a-repository-cannot-have), and an undeclared one is ignored. To leave legacy protection alone, exclude the `branch_protection` group through [`managed`](#partial-management). A repo can have both legacy protection and rulesets.

A rule for a pattern, such as `release/*`, is reported by its pattern, whether or not it matches a branch today, and never written or deleted. GitHub's REST API addresses single branches: a write for a branch that only such a rule protects leaves the rule alone and gives the branch a copy of it, with everything the request does not name, and a delete there answers 204 and does nothing. drifty therefore sends neither for a declared branch that only a pattern protects, nor for a declared pattern. A [ruleset](#repository-rulesets) can do patterns; otherwise change the rule on GitHub, or leave the group unmanaged. A rule whose pattern is exactly a branch's name is that branch's, also before the branch exists, and takes precedence over a pattern that matches the branch.

The group needs a token that can administer the repository and read its contents, the second for the list of branches: the Administration and Contents permissions of a fine-grained token.

GitHub shows classic rules only to a token with admin access to the repository, and otherwise lists none without an error. It does tell every reader which branches have one. Where a branch has a rule and none is listed, a check ends in an error for the repository and writes nothing, and an export leaves the group [unmanaged](#export) with a note. In a repository with more than 100 branches this covers the default branch, the declared ones and the first 100; a hidden rule on another branch goes unnoticed.

GitHub's REST API answers "Branch not found" for a branch that does not exist, whether or not a rule names it. drifty therefore reports these with the reason and sends nothing:

- a rule for such a branch that the config does not declare, which only GitHub's settings page can delete;
- a declared branch with a rule of its own that differs from the config;
- a declared branch that only a rule for a pattern would cover once it exists; the reason names the pattern.

A declared branch that no rule covers is reported as missing whether it exists or not, because drifty asks only where a pattern rule has more matches than GitHub lists. If it does not exist, `--fix` fails with GitHub's answer.

| Setting | Check | Fix |
|---------|-------|-----|
| Enforce admins | Yes | Yes |
| Required linear history | Yes | Yes |
| Required signatures (signed commits) | Yes | Yes |
| Allow force pushes | Yes | Yes |
| Allow deletions | Yes | Yes |
| Block branch creation | Yes | Yes |
| Lock branch | Yes | Yes |
| Allow fork syncing | Yes | Yes |
| Require conversation resolution | Yes | Yes |
| Required status checks, and whether branches must be up to date | Yes | Yes |
| Required pull request reviews | Yes | Yes |
| Restrictions (users, teams, apps) | Yes | Yes |
| Required deployments | [No](#settings-only-graphql-shows) | No |
| Who may bypass the force-push block | [No](#settings-only-graphql-shows) | No |
| Merge queue | [No](#a-merge-queue-from-a-classic-protection) | No |

#### Settings Only GraphQL Shows

GitHub's REST API, which writes classic protections, has neither the required deployments nor the list of who may bypass the force-push block. A config cannot declare them, and they are never drift. drifty looks for both, and while a protection has either:

- **Undeclared, it is not deleted**, also when the branch has moved to a ruleset. No config could bring the setting back.
- **Declared, it is updated like any other.** GitHub keeps the two.

What is not deleted is [LEFT ALONE](#left-alone-or-failed), and the reason names the setting:

```
branch_protection.main: extra (should not exist), left alone by --fix (no config could recreate it: GitHub's REST API lacks its required deployments (production); delete it in the branch's settings on GitHub if you do not want it)
```

If GitHub does not show the two to the token or answers without them, no undeclared protection is deleted either; everything else goes on as usual. An export writes the protection without them and without a note.

That GitHub keeps them was tried on 2026-12-28, with one environment and one user on the list: when a protection is updated, and when signed commits are switched on or off. Not tried: several environments, teams or apps on the list, and rules for a pattern, which drifty never writes. While there is such a list, REST answers `allow_force_pushes` as on although it is off. drifty compares and exports what GraphQL says, so that is no drift.

#### A Merge Queue from a Classic Protection

"Require merge queue" is in no API's answer about a classic protection. GraphQL only says that a branch has a merge queue. drifty asks that about the default branch, together with the ruleset rules that apply there, those of the organization included. If none of them is a `merge_queue` rule, the queue comes from the classic protection: GitHub allows no merge queue in a rule with a `*` in its pattern.

- **Undeclared, that protection is not deleted** but [LEFT ALONE](#left-alone-or-failed), because the config cannot bring the queue back.
- **On any other branch drifty does not notice the queue**, and `--fix` deletes the undeclared protection with it. Declare it, or leave the group out through [`managed`](#partial-management).
- **With a merge queue from a ruleset**, an undeclared protection is deleted as usual, even if it requires a merge queue as well.
- **If GitHub does not say**, only the default branch's undeclared protection is left alone.

Where the queue is all that REST lacks of the protection, the reason also says how to move it:

```
branch_protection.main: extra (should not exist), left alone by --fix (no config could recreate it: GitHub's REST API lacks its merge queue; delete it in the branch's settings on GitHub if you do not want it, or declare a ruleset with mergeQueue for the branch and the --fix after the one that creates it deletes it)
```

An export writes the protection without the queue and without a note.

To move the queue to a ruleset of the repository, declare one with `mergeQueue`. The run that creates it still leaves the classic protection alone, and the next one deletes it, once GitHub lists the rule for the branch.

Tried on 2026-12-29 with a queue from a classic protection of the default branch that had nothing else switched on:

- drifty finds the queue and leaves the undeclared protection alone.
- An update of the declared protection keeps the queue, and so does switching signed commits on or off. Its settings read the same afterwards; whether settings changed by hand survive was not tried.
- Deleting the protection deletes the queue.

Not tried: a queue from a ruleset, alone or beside the classic one, and moving it there; other branches; a pull request in the queue; a status check together with the queue, or dropping it there.

#### Required Pull Request Reviews

Full configuration of pull request review requirements:

| Sub-setting | Check | Fix |
|-------------|-------|-----|
| Required approving review count | Yes | Yes |
| Dismiss stale reviews | Yes | Yes |
| Require code owner reviews | Yes | Yes |
| Restrict dismissals (users/teams/apps) | Yes | Yes |
| Nobody may dismiss (`restrictDismissals`) | Yes | No |
| Require last push approval | Yes | Yes |
| Who may push without a review (users/teams/apps) | Yes | Yes |

#### Restrictions

Full configuration of push restrictions:

| Sub-setting | Check | Fix |
|-------------|-------|-----|
| Users | Yes | Yes |
| Teams | Yes | Yes |
| Apps | Yes | Yes |
| Nobody may push (`restrictPushes`) | Yes | Yes |

#### Restricting to Nobody

Naming a user, team or app restricts pushes or dismissals to those named. Naming none leaves both unrestricted, unless `restrictPushes` or `restrictDismissals` is set: then nobody may. A flag beside a non-empty list changes nothing.

```pkl
branchProtections {
  ["main"] {
    requiredSignatures = true
    restrictPushes = true
  }
  ["release"] {
    restrictPushes = true
    teams { "release-managers" }
  }
}
```

Here nobody may push to `main`, and only the release managers may push to `release`. GitHub offers user, team and app restrictions only on repositories an organization owns.

GitHub's API can report that nobody may dismiss reviews but not set it, because an empty restriction in a request means none. So `--fix` never switches that on or off for its own sake:

- A difference between `restrictDismissals` and GitHub is reported and left out of `Would fix:`.
- While nobody may dismiss reviews on GitHub, other drift on that branch is reported as [LEFT ALONE](#left-alone-or-failed) instead of written, whether or not the config mentions the restriction. The write replaces the whole protection and could lift it. The same holds where the config sets `restrictDismissals`, names nobody, and GitHub names somebody. Naming who may dismiss in the config replaces the restriction and is written. Signed commits have their own endpoint and are still fixed.

GitHub can list somebody it does not name in a push restriction, a dismissal restriction or a bypass list. That is reported as `extra: [an actor GitHub does not name]`, never read as nobody. Until the actor is removed on GitHub, other drift on that branch is LEFT ALONE too, because the write would drop the actor. Signed commits are still fixed.

### Repository Rulesets

Repo-level rulesets managed via the `rulesets` mapping (keyed by ruleset name) on the Pkl `Repository`. drifty supports all GitHub ruleset rule types:

| Setting | Check | Fix |
|---------|-------|-----|
| Ruleset name and enforcement | Yes | Yes |
| Target (`branch`, `tag`, `push`) | Yes | Yes |
| Target branch/tag patterns | Yes | Yes |
| Bypass actors (organization admins, roles, teams, apps, users, deploy keys) | Yes, also when the config names none | Yes, the whole list is written |
| Creation | Yes | Yes |
| Update, and whether it allows fetch and merge | Yes | Yes |
| Deletion | Yes | Yes |
| Required signatures | Yes | Yes |
| Required linear history | Yes | Yes |
| Non-fast-forward (force push) | Yes | Yes |
| Required status checks, whether branches must be up to date, and whether they block branch creation | Yes | Yes |
| Merge queue | Yes | Yes |
| Pull request requirements, allowed merge methods, review dismissal actors and required reviewing teams | Yes | Yes |
| Commit message pattern (text, operator, negation and name; the four patterns below likewise) | Yes | Yes |
| Commit author email pattern | Yes | Yes |
| Committer email pattern | Yes | Yes |
| Branch name pattern | Yes | Yes |
| Tag name pattern | Yes | Yes |
| Required deployments | Yes | Yes |
| Required workflows (path, repository, ref) | Yes | Yes |
| SHA a required workflow is pinned to | when declared | Yes; undeclared, GitHub's value is sent back unless `ref` changes, which drops it |
| Whether required workflows block branch creation (`doNotEnforceWorkflowsOnCreate`) | when declared | Yes; undeclared, GitHub's value is sent back |
| Required code scanning tools, each with its two alert thresholds | Yes | Yes |
| File path restrictions, and the paths exempt from them | Yes | Yes |
| Max file path length | Yes | Yes |
| File extension restrictions | Yes | Yes |
| Max file size, and the paths exempt from it | Yes | Yes |
| Code quality severity | Yes | Yes |
| Code coverage (maximum drop, minimum coverage) | Yes | Yes |
| Copilot code review (on push, on drafts) | Yes | Yes |
| License compliance scanning | Yes | Yes |

An empty listing in the config is a statement, not a gap: no `bypassActors` means nobody may bypass the ruleset, and no `allowedMergeMethods` means every merge method is allowed. Anything else on GitHub is drift, and `--fix` writes the empty bypass list or all three methods:

```pkl
rulesets {
  ["main"] = new Ruleset {
    includePatterns { "~DEFAULT_BRANCH" }
    requiredCodeScanning {
      // Both thresholds are compared; these are the defaults.
      new { tool = "CodeQL"; alertsThreshold = "errors"; securityAlertsThreshold = "high_or_higher" }
    }
    commitAuthorEmailPattern {
      name = "Company address"
      operator = "ends_with"
      pattern = "@example.com"
      // negate = true would refuse the addresses that match.
    }
    // allowedMergeMethods left out: merge, squash and rebase are all allowed.
    pullRequest { requiredApprovingReviewCount = 1 }
    // Team 5 may bypass the ruleset, and nobody else.
    bypassActors { new { actorId = 5; actorType = "Team"; bypassMode = "always" } }
  }
}
```

**Extra approval for unattributed Copilot pull requests** (`requireExtraApprovalForUnattributedChanges`) is on unless a `pullRequest` rule says otherwise, as [on GitHub](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-rulesets/available-rules-for-rulesets#additional-approval-for-unattributed-copilot-pull-requests). It has no effect while the rule requires no approvals.

**A bypass list the token may not see** is reported as `bypass_actors: want=[] unavailable: GitHub withholds the bypass list ...`. GitHub shows the list only to a token that can edit the ruleset. For a repository ruleset it still says when the list is empty, so only one that names somebody is reported, or one that is extra or differs, since GraphQL may leave somebody out; for an organization ruleset it does not say, so every one is. `--fix` leaves such a list alone, a fix of another field in the same ruleset does not send one, and an extra ruleset with one [stays](#extra-rulesets). An export with such a token leaves the rulesets group unmanaged.

**A bypass actor of a kind drifty does not know** is reported by its kind, as in `bypass_actors extra: [EnterpriseOwner:null:always]`. Enterprise owners, enterprise roles and enterprise teams are such kinds: the description of GitHub's REST API, which writes rulesets, lists none of them. REST takes and shows an enterprise owner all the same, and GraphQL shows it too (tried on 2026-12-29 in a repository ruleset; one in an [organization ruleset](#organization-rulesets) was made on the website). A role or a team was not tried. Writing the list would remove the actor, so `--fix` leaves the whole list alone and reports it as [LEFT ALONE](#left-alone-or-failed), while the other fields of the ruleset are still fixed: an update without the list keeps the owner (tried on 2026-12-29 in a repository ruleset). An export notes the actor and leaves the rulesets group unmanaged.

**A rule drifty does not know** is reported by its type, as in `rulesets.main.rules extra: [require_secret_scanning_alert_resolution]`. That is "Require secret scanning alerts are resolved" on the website: REST shows it, but GitHub's REST description does not name it (seen on 2026-12-28). An update replaces every rule, so `--fix` never updates such a ruleset. It reports everything that drifted in it as LEFT ALONE with the reason, and still creates and updates the others. Undeclared rulesets and classic protections of the repository [stay](#what---fix-deletes) meanwhile, and so do an organization's undeclared rulesets. An undeclared ruleset with such a rule [is never deleted](#extra-rulesets). An export notes the rule and leaves the rulesets group unmanaged.

**Some rules GitHub's GraphQL API leaves out without a word**, and drifty reads a repository's rulesets there. Before it calls one extra or different, it therefore asks REST about that ruleset, in a check as with `--fix`. Rules and bypass actors only REST shows count like any other. If REST does not answer, or answers without the list of rules, nothing of that ruleset is written, and it is LEFT ALONE with the reason. For a ruleset without rules GitHub sent an empty list each time (tried on 2026-12-28 with a disabled one for branches), and `--fix` deletes such a one when it is extra. A declared ruleset that matches the config over GraphQL is not asked about: drifty calls it OK and writes nothing, even if it has such a rule. An export does not ask either, so it writes such a ruleset without the rule and without a note; a later `--fix` with that file does not remove the rule.

**What GitHub takes and drops fails.** GitHub answers a create or an update with the whole ruleset, and drifty compares that with the config. If a field differs, its line is FAILED with `GitHub accepted the change but did not apply it: ...`, which names the field; for a missing ruleset or rule that is the line of the ruleset or rule. The rest of the ruleset is written. Until the config leaves the field out, every run fails and undeclared rulesets and classic protections [stay](#what---fix-deletes). Two fields are known to be dropped (tried on 2026-12-28):

- `restrictReviewDismissals`, with `reviewDismissalActors`, in an [organization ruleset](#organization-rulesets). In a repository ruleset it holds.
- `updateAllowsFetchAndMerge = true` in both kinds. It was tried on repositories that are no forks; not tried on a fork.

**Push rulesets** are the same group with `target = "push"`. A push ruleset applies to every push to the repository, forks included, so it has no ref conditions: the schema refuses `includePatterns` and `excludePatterns` on one, and the request body carries no `conditions` at all. The rules GitHub accepts on a push ruleset are the file rules — `filePathRestrictions`, `maxFilePathLength`, `fileExtensionRestrictions`, `maxFileSize` — and they are compared and written exactly as on a branch ruleset. drifty does not check which rules a target accepts; a rule GitHub rejects for the target comes back as a failed fix with GitHub's message. GitHub refuses a push ruleset in a public repository (tried on 2026-12-28).

**What GitHub refuses costs only that ruleset**, which is FAILED with GitHub's message. Tried on 2026-12-28:

- The GitHub Actions app cannot be a bypass actor, here or in an [organization ruleset](#organization-rulesets). Another app was not tried.
- A team in `reviewDismissalActors` needs write access to the repository.
- `requiredDeployments` was refused for an environment the repository does not have. One it has was not tried.
- `workflows` was refused in a private repository with a workflow from a public one, with and without `ref`, as `Workflow error at index 0`. The cause is unknown, so whether the rule works in a repository ruleset is open. An organization's accepts it with `ref`.

**Org-level rulesets are excluded.** The listing endpoint's `includes_parents` defaults to true, so rulesets inherited from the org arrive alongside the repo's own. They are not the repo's to reconcile — the repo endpoint cannot delete one — so drifty drops them before comparing.

#### Extra rulesets

Rulesets that exist on the repo but are not in config are reported as drift. `--fix` deletes them, except those no config could recreate, because they hold a rule or a bypass actor drifty does not know. A check already says so, and `--fix` reports the same reason as [LEFT ALONE](#left-alone-or-failed):

```
rulesets.old: extra (should not exist), left alone by --fix (no config could recreate it: drifty does not know its rule require_secret_scanning_alert_resolution; delete it in its settings on GitHub)
```

Where GitHub withholds the bypass list from the token, nobody can tell who is on it, so the ruleset stays as well. A token that can edit the ruleset sees the list, and `--fix` with it deletes the ruleset if drifty knows everything in it. A check with a weaker token than `--fix` therefore calls rulesets left alone that `--fix` may delete.

GitHub can also show the list and not name somebody on it. Nobody can tell then either whether a config could declare that actor, so the ruleset stays until the actor is removed or the ruleset is deleted on GitHub.

A ruleset that stays for one of these reasons keeps no other from being deleted. The same goes for an [organization's](#organization-rulesets).

### Required Status Checks

Status checks are defined on rulesets and branch protections. Shared `StatusCheck` values can be declared once as `local` bindings and reused; amending a ruleset appends additional checks to the inherited list:

```pkl
local baseRuleset: Ruleset = new {
  requiredStatusChecks { checkActions; codeqlAnalysis }
}

// Amends baseRuleset, appending one more required status check.
local mainCiRuleset: Ruleset = (baseRuleset) {
  requiredStatusChecks { mainCiCheck }
}
```

`appId` names the GitHub App that has to report a check:

| `appId` | In a ruleset | In a branch protection |
|---------|--------------|------------------------|
| An app's ID | Only that app | Only that app |
| `-1` | Any app | Any app |
| Unset | Any app | Left to GitHub, and neither compared nor changed |

**Unset differs in a branch protection because GitHub does not take it for "any app".** It binds a new check to the app that last reported it, and leaves one open that no app has reported (seen on 2026-12-26). Comparing that would drift forever, and sending `-1` instead would let any app satisfy a check that only one can today. drifty sends an existing check back with the app GitHub has. GraphQL may leave out an app the token cannot see, so where it names none drifty asks REST, one request per branch, and a refusal is an error. That GitHub hides an app there has not been tried. To open a bound check to every app, declare `appId = -1`. An export writes the app, or `-1`. It leaves `appId` out if GraphQL names no app and the branch does not exist, because REST cannot be asked about such a branch.

**Without a declared check, `--fix` leaves "Require status checks" off in a branch protection.** It sends `null`, which also switches off a setting that is on, as where the config drops the last check (tried on 2026-12-29). Two cases stay as they are:

- **Switched on without a check is no drift.** No check has to pass then, and drifty has left many protections like that. The next `--fix` that writes the protection for another reason switches the setting off.
- **`strictStatusChecks = true` without a check** still switches the setting on, because GitHub keeps the one inside the other. For the same option in a ruleset, GitHub says it takes effect only with at least one check.

Not tried: `strictStatusChecks = true` without a check, and whether an empty list has any effect on a merge.

### GitHub Pages

| Setting | Check | Fix |
|---------|-------|-----|
| Site exists | Yes | Yes (create) |
| Build type (workflow/legacy) | Yes | Yes |
| Source branch and path | Yes | Yes |
| Own domain (`cname`) | When declared | Yes |
| HTTPS enforced (`httpsEnforced`, default `true`) | Yes | Yes |

**A site the config does not declare is reported with its address, and `--fix` leaves it alone.** The config could bring back neither the site nor its domain. That holds for `pages = null` and for a template that does not mention `pages`. Declare the site, or [exclude](#partial-management) the group `pages` where drifty should ignore it:

```pkl
(defaultRepo) { name = "someone-elses-site"; managed { groups { "pages" } } }
```

GitHub's [`github-pages` environment](#environments) goes unreported beside the site. Where the group is excluded, drifty does not know of the site and reports the environment, unless the config declares it or excludes `environment_config` as well.

A site on its own domain, and one whose domain cannot have HTTPS:

```pkl
repositories {
  new {
    name = "handbook"
    pages = new Pages { cname = "handbook.example.com" }
  }
  new {
    name = "legacy-docs"
    pages = new Pages {
      cname = "docs.example.com"
      httpsEnforced = false
    }
  }
}
```

**An unset `cname` leaves the site's domain alone**: it is neither compared nor changed. GitHub drops it when a request changes the source without naming it, so `--fix` sends along the domain GitHub has, declared or not, and changes it afterwards where the config wants another. `cname = ""` declares that the site has no domain, and `--fix` removes the one it has. Case and a trailing dot make no difference. The value is the domain alone: the schema refuses a scheme, a port, a path and white space, since GitHub drops a scheme and the setting would drift on every run. An internationalized one is written in Punycode (`xn--...`); DNS and the domain's verification stay outside drifty.

**On a branch-built site, setting the domain makes GitHub commit a `CNAME` file to the source branch.** A job that force-pushes that branch removes the file, and the domain with it, so a declared domain drifts again. The file stays when the domain is removed from a site built by a workflow, and a site created later from that branch starts with the domain; `cname = ""` removes it.

**`--fix` writes the build, the domain and HTTPS separately, in that order**, and reads the site again after the last two. GitHub switches HTTPS off for a new domain, and answers 404 "The certificate does not exist yet" to any request about HTTPS until the domain has one, so a run that sets a domain can set it and still report HTTPS as FAILED with that reason; a run after GitHub has issued the certificate turns it on. drifty sends the request only where HTTPS differs once the domain is written. If HTTPS had been on and the new domain cost the site that, the failure is reported under `pages.cname`. A domain or HTTPS lost to a build change is reported under the build setting that drifted. A new site gets its domain and HTTPS in the run that creates it, and a refusal of either is reported under `pages`. A new site without a domain gets no HTTPS request: GitHub enforces it by default, and the next run compares it.

**`httpsEnforced = false` is only for a site on its own domain.** Without one GitHub refuses it on every run, so drifty reports it as [unavailable](#features-a-repository-cannot-have) and sends nothing: GitHub [serves `github.io` sites created after June 15, 2016 over HTTPS automatically](https://docs.github.com/en/pages/getting-started-with-github-pages/securing-your-github-pages-site-with-https).

If GitHub's answer does not say whether HTTPS is enforced, it is neither compared nor exported.

### Action Secrets

Config declares expected secret names per repo:

```pkl
(defaultRepo) {
  name = "my-repo"
  actionsSecrets { "PAT"; "DOCKER_HUB_ACCESS_TOKEN" }
}
```

**Check:** Verifies that each declared secret exists on the repo and is still
the value drifty last pushed. GitHub never returns a secret's value, so drifty
relies on the [state file](#state-file): it compares the recorded `updated_at`
timestamp and value hash against the current GitHub timestamp and the desired
value. A secret with no recorded baseline is reported as drift (`exists but
has no recorded baseline`).

**Fix:** `--fix` only pushes secrets that are drifted — missing, changed
out-of-band, rotated (config value changed), or lacking a recorded baseline.
Verified secrets are left untouched. After a push, drifty records the new `updated_at` and value
hash in the state file. If a value is not provided in `DRIFTY_GITHUB_SECRETS`,
the drift is reported as unfixable. An undeclared secret is deleted when its
state record matches GitHub's `updated_at`, and reported otherwise (see [What
`--fix` Deletes](#what---fix-deletes)).

#### Secret Value Mapping

The `DRIFTY_GITHUB_SECRETS` env var contains a JSON map. Keys are formed by concatenating repo name, optional environment name, and secret name with hyphens:

```json
{
  "my-repo-PAT": "ghp_xxxx",
  "my-repo-production-TF_GITHUB_TOKEN": "ghp_yyyy"
}
```

- Repo action secret: `<repo>-<secret_name>`
- Repo Dependabot secret: `dependabot/<repo>-<secret_name>`
- Repo Codespaces secret: `codespaces/<repo>-<secret_name>`
- Repo Agents secret: `agents/<repo>-<secret_name>`
- Environment secret: `<repo>-<environment>-<secret_name>`
- Org action secret: `org-<org>-<secret_name>`
- Org Dependabot secret: `dependabot/org-<org>-<secret_name>`
- Org Codespaces secret: `codespaces/org-<org>-<secret_name>`
- Org Agents secret: `agents/org-<org>-<secret_name>`
- Org private registry: `registries/<org>/<name>`, where `<name>` is the key in `privateRegistries`. A slash ends the login, which has none, so `east-npm` of `acme` is not `npm` of `acme-east`
- Repo webhook secret: `<repo>-webhook-<name>`, where `<name>` is the key in `webhooks`
- Org webhook secret: `org-<org>-webhook-<name>`

A key with a slash starts with its prefix, not with the repo, because `<repo>-dependabot-<secret_name>` is already the key of a secret in an environment called `dependabot`. Every other key above starts with a repo's name or `org-`, and neither can hold a slash, so none of them can be mistaken for one. The last hyphen in the key ends the repo's name, since a secret's name has none.

##### Repositories of the same name in several accounts

When two accounts in the config each have a `.github`, `.github-PAT` does not say which one it is for. drifty then uses it for neither, and each repo needs a key that names its account:

```json
{
  "@my-org/.github/PAT": "ghp_xxxx",
  "@other-org/.github/PAT": "ghp_yyyy"
}
```

| Secret | Key with the account |
|---|---|
| Repo action secret | `@<owner>/<repo>/<secret_name>` |
| Repo Dependabot secret | `dependabot/@<owner>/<repo>/<secret_name>` |
| Repo Codespaces secret | `codespaces/@<owner>/<repo>/<secret_name>` |
| Repo Agents secret | `agents/@<owner>/<repo>/<secret_name>` |
| Environment secret | `@<owner>/<repo>/<environment>-<secret_name>` |
| Repo webhook secret | `webhook/@<owner>/<repo>/<name>` |

Every declared repo counts, whether or not it is archived, manages its secrets or declares any. The `--fix` preflight names each key it is missing, but for those in [`unknownSecrets`](#secrets-nobody-has-the-value-of). A check pushes nothing and says nothing about keys, but it cannot see a rotated value it finds no key for.

These keys work for any repo and win over the short ones. They also separate what two short keys cannot: `foo-bar-PAT` belongs to the repo `foo-bar` and to the environment `bar` of the repo `foo`, `foo-webhook-CI` to a webhook and to an environment called `webhook`, and `org-acme-PAT` to the organization `acme` and to a repo called `org-acme`, also behind `dependabot/`, `codespaces/` or `agents/`. No short key can be mistaken for one of these, because no login and no repo name holds an `@`.

drifty sees only the accounts of the config it runs with. If several config files share `DRIFTY_GITHUB_SECRETS`, use the keys that name the account, and give each config its own [state file](#state-file) with `--state`: files in one folder share the default one.

#### Secrets Nobody Has the Value of

Somebody set a secret long ago, and nobody has its value. List its key at the top of the config, and drifty manages everything else while you look for the value:

```pkl
unknownSecrets {
  "widget-OLD_TOKEN"
  "widget-webhook-ci"
  "registries/acme/npm"
}
```

The entries are the keys of `DRIFTY_GITHUB_SECRETS`, short or with the account, for every kind of secret: of a repository, an environment, an organization, a webhook or a private registry. The secret itself stays declared as usual. A check and `--fix` name each one GitHub has, and it is no drift for as long as it is listed:

```
[OK]      widget
  Unknown secret values: widget-OLD_TOKEN (last changed 2024-01-02), widget-webhook-ci (last changed 2024-01-01)
...
Unknown secret values: 2
```

The date is GitHub's `updated_at`, a hint at who set the secret. For a webhook or a registry it is the date on which any field last changed, one `--fix` wrote included.

Once you have a value, set it under the same key, then delete the line. The next `--fix` pushes it. In between, drifty stops and names the deletion as the next step. The other way round, a value another config has under the short key would be pushed.

**`--fix` sends nothing that could replace or remove a listed secret:**

| On GitHub | Check | `--fix` |
|---|---|---|
| The secret is there | no drift | nothing |
| No such secret, webhook or registry | `missing, and its value is unknown` | FAILED, and the rest of the run goes on |
| The webhook is there without a secret | the same, for `<name>.secret` | FAILED |
| Another field of the webhook differs | drift | [written without the secret](#a-listed-webhook), which stays |
| Another field differs: any of a registry, or who may use an organization's secret | drift | LEFT ALONE, since drifty writes it only along with the value |
| The registry has another `authType` | drift | LEFT ALONE. Do not delete the registry, as drifty could not create it again |
| The webhook is missing or has no secret, and there is an undeclared one with a secret | both | that one is LEFT ALONE too: it may be the listed one with another url |
| The registry is missing or differs in any field or in `authType`, and there is an undeclared one | both | that one is not deleted |

An existing record in the [state file](#state-file) is neither used nor changed.

##### A Listed Webhook

`--fix` corrects `events`, `active`, `contentType` and `insecureSsl` of a listed webhook in up to two requests, each with only the fields that differ:

| Fields | Request |
|---|---|
| `events`, `active` | `PATCH .../hooks/{id}` without `config` |
| `contentType`, `insecureSsl` | `PATCH .../hooks/{id}/config` without `secret` |

GitHub keeps the same secret in both, and every field left out, for repositories and organizations (tried on 2026-12-29 by comparing the signatures of deliveries). A `config` without the secret in the first request would remove it.

If GitHub refuses a request, drifty sends each of its fields alone, and the other request all the same. After each write it looks at whether the webhook still has a secret, which takes one more request after the second. If the secret is gone, the field is FAILED, the reason says that the secret is lost and what to do, and drifty sends nothing more for that webhook. It cannot see whether GitHub replaced the secret with another one.

Two cases get no request, and what differs is LEFT ALONE: a webhook without a secret on GitHub, and one whose url two entries of the config have.

drifty stops before it compares or writes anything, in a check too, and says what to change, for:

- An entry that has a value. If it is this secret's, delete the line. A short key can have another secret's value: then list the full key instead. An organization's key has no longer form, so move the other value to its own full key and keep the line.
- An entry with an empty value, which would replace the secret.
- An entry that is no key of a declared secret, such as a typo or the line of a webhook you renamed. A webhook without `secret = true` and a registry whose `authType` has no secret declare none.
- A short key that [several declared secrets have](#repositories-of-the-same-name-in-several-accounts), such as `foo-bar-PAT`. Otherwise its value would one day reach all of them. The error names their full keys. The `--fix` preflight, too, asks for the values of such secrets under the full keys.

If configs share `DRIFTY_GITHUB_SECRETS`, the value under a short key can be meant for another one. List the full key then: drifty does not use the value under the short key for that secret.

A secret in an unmanaged group or an archived repository counts as declared.

### Dependabot Secrets

A pull request that Dependabot opens cannot see Actions secrets, and neither can the update job that fetches from a private registry. Both read the repo's Dependabot secrets:

```pkl
(defaultRepo) {
  name = "my-repo"
  actionsSecrets { "NPM_TOKEN" }     // value under "my-repo-NPM_TOKEN"
  dependabotSecrets { "NPM_TOKEN" }  // value under "dependabot/my-repo-NPM_TOKEN"
}
```

Group `dependabot_secrets`. They are checked, fixed and deleted the way [Actions secrets](#action-secrets) are, with their own value key and their own `dependabot_secrets` section in the state file. The two stores are independent: a name in one says nothing about the other. The names cost one request per active repo and check, `GET /repos/{owner}/{repo}/dependabot/secrets`, which a fine-grained token needs the "Dependabot secrets" repository permission for.

### Codespaces Secrets

A codespace reads none of the secrets above, but the repo's Codespaces secrets:

```pkl
(defaultRepo) {
  name = "my-repo"
  codespacesSecrets { "NPM_TOKEN" }  // value under "codespaces/my-repo-NPM_TOKEN"
}
```

Group `codespaces_secrets`. They are checked, fixed and deleted the way [Actions secrets](#action-secrets) are, with their own value key and their own `codespaces_secrets` section in the state file.

**`codespacesSecrets` is unset by default, and then neither read nor changed**, because a fine-grained token needs *write* access to "Codespaces secrets" only to list their names. Once declared, even as `codespacesSecrets {}`, it is the whole list. To have `--fix` delete the last secret drifty pushed, declare the empty list; taking the declaration out leaves the secret on GitHub.

A token that may not list them ends the repo's check with an error. In an export it leaves a note.

### Agents Secrets and Variables

Copilot's cloud agent sees none of the secrets and variables above, only the ones GitHub lists under "Agents":

```pkl
(defaultRepo) {
  name = "my-repo"
  agentsSecrets { "COPILOT_MCP_API_KEY" }  // value under "agents/my-repo-COPILOT_MCP_API_KEY"
  agentsVariables { ["REGISTRY"] = "npm.example.com" }
}
```

| Setting | Group | Works like | Extra ones |
|---|---|---|---|
| `agentsSecrets` | `agents_secrets` | [Actions secrets](#action-secrets), with a value key and an `agents_secrets` section in the state file of its own | deleted if drifty pushed them, else reported |
| `agentsVariables` | `agents_variables` | [Action variables](#action-variables) | reported |

Both are unset by default, and then neither read nor changed. Once declared, even as `{}`, each is the whole list. They can be declared apart, and a fine-grained token needs a permission for each. A token that may not read a declared one ends the repo's check with an error. In an export it leaves a note.

**The agent can read the value of a secret**, unless its name starts with `COPILOT_MCP_`: GitHub hands those to its MCP servers only.

In a cloud sandbox the agent gets the secrets, but not the variables, by GitHub's documentation.

**drifty cannot tell whether the account has a Copilot plan.** Without one GitHub lists, stores and deletes both all the same, on a personal account too (tried on 2026-12-26), so a check says OK although no agent may ever read them.

GitHub has moved the secrets and variables of an environment called `copilot` here, so a config that still declares them under `environments` should move them too.

### Action Variables

Actions variables are plaintext, so the value is compared directly and no state file is involved:

```pkl
(defaultRepo) {
  name = "my-repo"
  actionsVariables { ["REGION"] = "eu" }
  environments {
    ["production"] = new Environment { variables { ["TIER"] = "prod" } }
  }
}
```

A missing variable is created, a drifted one updated. Variables on GitHub that the config does not name are reported as extra and never deleted. Environment variables live on `Environment.variables` under the `environment_variables` group and are fetched one listing per environment, the way environment secrets are.

### Webhooks

GitHub has no name for a hook — every repository hook is called `web` — so the key in `webhooks` is drifty's, and the `url` is what matches a config entry to a hook on GitHub. Two config entries with the same url are a config error reported at check time; two GitHub hooks with the same url match the first.

```pkl
(defaultRepo) {
  name = "my-repo"
  webhooks {
    ["ci"] = new Webhook {
      url = "https://ci.example.com/hook"
      contentType = "json"
      events { "push"; "pull_request" }
      secret = true   // value under "my-repo-webhook-ci" in DRIFTY_GITHUB_SECRETS
    }
  }
}
```

| Setting | GitHub default | Check | Fix |
|---|---|---|---|
| `url` | — | identity | — |
| `contentType` | `"form"` | Yes | Yes |
| `insecureSsl` | `false` | Yes | Yes |
| `active` | `true` | Yes | Yes |
| `events` | `["push"]` | Yes | Yes |
| `secret` | `false` | Yes | Yes |

**A hook gets exactly the events in `events`**, and `push` alone when the config leaves it out. An empty list is a config error, because what GitHub does with one has not been tried. The export leaves the group [unmanaged](#export) where a hook on GitHub has no event. A template's events are added to: `events = new { "release" }` replaces them.

**While the schema gave `events` a default, drifty added `push`** to `events { ... }` and to `events = new { ... }`; only `events = new Listing { ... }` was exact. A config that wrote `events { "pull_request" }` or `events = new { "pull_request" }` subscribed both. Such a hook now differs: a check reports `webhooks.ci.events extra: [push]`, and `--fix` ends the subscription with `webhooks.ci.events: FIXED (no longer sent: [push])`. To keep `push`, list it. On a webhook that leaves `events` out, `...base.events`, `for (e in base.events)` and `events { [0] = "x" }` are now Pkl errors, because there is no list to read or change. A config that amends the schema of an older version keeps that version's meaning.

The secret is the one field GitHub never returns, so drift on it is detected the way secrets are: the [state file](#state-file) records the hook's `updated_at` and the salted hash of the value drifty last pushed, under `webhook_secrets` beside `action_secrets`. Unless its secret is [listed as unknown](#a-listed-webhook), every drift on a hook is fixed with one request carrying the whole desired config, secret included when declared, and the new `updated_at` is recorded. A request without the secret removes it on GitHub, and so does an empty one. So where `secret = true` and `DRIFTY_GITHUB_SECRETS` has no value or an empty one, `--fix` sends nothing for that hook, whatever drifted. If nobody has the value, [list its key](#secrets-nobody-has-the-value-of).

Hooks on GitHub that the config does not declare are deleted by `--fix`. A config can bring one back, but for the value of its secret, which GitHub shows to nobody: a new one has to be given to the receiver too. So a check, the `FIXED` line and a failed deletion say what the hook was:

```
webhooks.https://ci.example.com/hook: extra (should not exist): a webhook for push, release; content type json; with a secret, which GitHub does not show
```

One that was switched off (`active = false`) or skipped the TLS check (`insecureSsl = true`) has `; switched off`, `; without checking the TLS certificate` or both after the content type.

**An export takes a hook's host and path as its key**, such as `ci.example.com/hook`. Where Java reads no host, as with an underscore or an umlaut in it, the key takes what stands there without the user part. Where drifty cannot take the url apart, as with a `|`, `{` or space in it, the key is `webhook`. Where several hooks of the repository or organization share both, each has its id on GitHub after it: `ci.example.com/hook (id 123)`. The key never says what tells their urls apart, because a query can hold a token, and reports and `DRIFTY_GITHUB_SECRETS` name the key. Rename it as you like, along with its line in [`unknownSecrets`](#secrets-nobody-has-the-value-of), before you push a secret under it.

**Of several hooks with the same url, an export writes the first**, which is the one a check compares, and a note names the ids of the others. GitHub allows them where their events do not overlap, according to its documentation. drifty neither checks nor changes the others, and does not report them.

### Autolinks

An autolink turns text such as `JIRA-123` into a link, in issues, pull requests, commit messages and releases. The key in `autolinks` is the prefix. Declared in a shared template, it applies to every repository of a team:

```pkl
local teamRepo: Repository = new {
  autolinks {
    ["JIRA-"] { urlTemplate = "https://jira.example.com/browse/JIRA-<num>" }
  }
}

(teamRepo) { name = "service" }
(teamRepo) {
  name = "website"
  autolinks {   // in addition to JIRA-
    ["BUG-"] { urlTemplate = "https://bugs.example.com/<num>"; alphanumeric = false }
  }
}
```

| Setting | GitHub default | Check | Fix |
|---|---|---|---|
| key: the prefix | — | identity | — |
| `urlTemplate` | — | When declared | Yes |
| `alphanumeric` | `true` | When declared | Yes |

**`autolinks` is unset by default, and then neither read nor changed.** Once declared, even as `autolinks {}`, it is the whole list: `--fix` creates what is missing and deletes every autolink the config does not name. The check and `--fix` both print the address of such an autolink, because one made by hand may be written down nowhere else:

```
autolinks.BUG-: extra (should not exist): https://bugs.example.com/<num>, numeric
autolinks.BUG-: FIXED (deleted https://bugs.example.com/<num>, numeric)
```

**A repository that amends a template** starts from the template's autolinks:

| In the repository | Effect |
|---|---|
| `autolinks {}` | keeps the template's |
| `autolinks = new {}` | empties the list: `--fix` deletes every autolink |
| `autolinks = null` | stops managing it: nothing is read or changed |

**The schema refuses what GitHub does**: a `urlTemplate` without `<num>`, a prefix that ends in a digit, and one that is the start of another, whatever the case and also for digits only. A prefix otherwise begins with a letter and holds letters, digits and `.-_+=:/#`; what else GitHub refuses is reported as FAILED with its reason. drifty compares prefixes with their case. Autolinks on GitHub that end in a digit or overlap another are noted in an export and left out.

**An autolink GitHub would not take again stays.** GitHub may still have one from before these rules: its prefix ends in a digit, overlaps another autolink's there, does not begin with a letter, or has a character GitHub refuses now. The check reports it where it is extra or differs, and `--fix` gives that reason and neither deletes nor replaces it. Delete it on GitHub.

**A fix deletes before it creates.** GitHub cannot change an autolink and allows no overlapping prefixes, so a differing autolink is deleted and created anew, and extra ones go first. If GitHub refuses the new one, drifty puts the old one back. Either way the setting is reported as FAILED, never as UNAVAILABLE, with GitHub's reason and what the repository has now. That holds for the same prefix only: an extra autolink stays deleted, also when it made room for an overlapping new prefix that GitHub then refuses.

If the delete itself fails, drifty reads the list again, because only the answer may have got lost. It creates the new autolink if the old one is gone, and otherwise reports what GitHub has now.

Only an administrator of the repository can read autolinks. GitHub answers anybody else with 404, and the group is reported as [unavailable](#a-setting-github-refuses-to-show).

### Labels

Labels sort issues, pull requests and discussions. The key in `labels` is the name. Declared in a shared template, they are the same in every repository of a team:

```pkl
local teamRepo: Repository = new {
  labels {
    ["bug"] { color = "d73a4a"; description = "Something isn't working" }
    ["needs triage"] {}   // has to exist, whatever it looks like
  }
}

(teamRepo) { name = "service" }
(teamRepo) {
  name = "website"
  labels {   // in addition to the team's
    ["area/design"] { color = "#C5DEF5" }
  }
}
```

| Setting | On a new label, if unset | Check | Fix |
|---|---|---|---|
| key: the name | — | identity, and its case | Yes, by renaming |
| `color` | `ededed` | When declared | Yes |
| `description` | none | When declared | Yes |
| `archived` | `false` | When declared | Yes |

**`labels` is unset by default, and then neither read nor changed.** Once declared, only the labels it names are compared, created and changed, and of each only the fields it sets. **Others are neither reported nor deleted.** Deleting a label takes it off every issue, Dependabot and other tools add their own, and GitHub's default set has changed over time.

**A name in another case or with other accents is the same label**, because GitHub takes no `cafe` beside `Café`. If the config spells it differently, drifty renames the label, which keeps it on its issues. Any other new name is a new label, and the old one stays. The schema refuses two names that differ only in case, an empty name, and one with a space at either end.

**`color` takes six hexadecimal digits**, with or without `#`, in either case. A `description` has at most 100 characters, and `""` removes it. A new label without a declared colour gets GitHub's `ededed`.

**`archived = true`** keeps a label where it is and stops it from being added to anything else. GitHub cannot create a label archived, so a new one takes a second request.

**An export leaves out the labels nobody chose**: GitHub's default set, today's and the one from before 2018; Dependabot's `dependencies` and its labels per ecosystem; and any label in `ededed` without a description, which is what GitHub creates when a tool adds a label the repository lacks. One whose name, colour or description was changed, or that is archived, is exported.

Labels work the same when issues are switched off, since pull requests have them too. Changing them takes write access to the repository.

### Custom Property Values

```pkl
(defaultRepo) {
  name = "my-repo"
  customProperties { ["tier"] = "gold"; ["internal"] = "true" }
  customMultiSelectProperties { ["tags"] { "java"; "cli" } }
}
```

Two mappings because a `multi_select` property holds a list. `true_false` properties take the strings `"true"` and `"false"`, which is how GitHub stores them. Only the properties the config names are compared: a property with a value on GitHub that the config does not mention is not drift, since the organization's schema — not the repository — decides which properties exist. The fix is one PATCH listing the drifted properties.

### Collaborators

```pkl
(defaultRepo) {
  name = "my-repo"
  collaborators { ["octocat"] = "push"; ["hubot"] = "moderate" }
  teamPermissions { ["core"] = "maintain" }
}
```

Direct collaborators only: a member who reaches the repository through an org role or a team is not a collaborator to reconcile. Permissions are the config's vocabulary: `pull`, `triage`, `moderate`, `push`, `maintain`, `admin`. `moderate` lets somebody moderate issues and manage pull requests without write access. A user who has been invited but has not accepted appears in no listing, so the entry is reported missing until they accept; the PUT that fixes it is idempotent and does not resend the invitation. Team access is written through `PUT /orgs/{org}/teams/{slug}/repos/{owner}/{repo}`, so `teamPermissions` on a repository under a personal account is a config error reported at check time. Collaborators and teams on GitHub that the config does not list are reported and left in place. The account that owns the repository is not one of them: GitHub lists a personal account's owner among the direct collaborators, as admin, but that grant is the ownership and can be neither written nor removed — it is left out of the comparison and out of the export, and a config naming the owner is the same kind of config error as a team on a personal repository.

#### Custom Repository Roles

An organization on Enterprise Cloud can define repository roles of its own. A config gives one by its name, in a list apart from the standard ones, so that a typing error such as `"wirte"` in `collaborators` still fails to evaluate:

```pkl
(defaultRepo) {
  name = "my-repo"
  collaborators { ["octocat"] = "push" }
  collaboratorCustomRoles { ["hubot"] = "Security Reviewer" }
  teamCustomRoles { ["on-call"] = "Incident Response" }
}
```

A login or slug is in one of the two lists, not in both. The name has to be spelled as in the organization, also in its case. drifty does not manage what a role allows.

**`--fix` gives a custom role only if the organization has it.** What GitHub does with an unknown name is not documented, so drifty reads the organization's roles first, and sends nothing if the name is not among them or GitHub does not show them. After the write it reads the role again and reports FIXED only if GitHub names the declared one. Somebody who gets an invitation has no role before accepting it, so nothing is read then.

**GitHub names only somebody's highest role, from every source.** Where a team, the organization's base permission, an organization role or being an organization owner gives them more, the declared role does not show, and drifty cannot tell that from a role that is not there. The check reports it as drift, and every `--fix` sends the role again, reports it as FAILED and says what may hide it:

```
collaborators.hubot: want=role "Security Reviewer" got=push (the highest role from any source)
```

It errs the other way too: a declared role that somebody has through a team only counts as theirs.

**`--fix` does not replace a custom role with a standard one**, since the config may only hold the level that an earlier export saw in its place. Change it on GitHub, or declare it. Taking the last custom role out of a repository's config in favour of its base level makes the check say OK while the person still has the custom role, so change it on GitHub first. Before `--fix` changes a standard role of somebody in an organization's repository, it therefore asks GitHub for their role, and leaves a custom one or a failed answer alone. That also refuses where the custom role comes from a team or the organization, and replaces a custom role that a higher standard one hides. A check does not ask: GraphQL gives a custom role as the standard level below it. Only where the config declares a custom role for somebody does it read the collaborators over REST, which names everybody's, and it asks for each team in `teamCustomRoles`. So a check without either sends no request more, and `Would fix:` can name a role that `--fix` then leaves.

An export writes custom roles, with one request more for a repository of an organization that has collaborators. A team's is written if GitHub's list of teams names it, which is not documented; otherwise the level is. A role no config can declare, such as one GitHub adds for a personal repository, is left out and named in a note, and `collaborators` is left unmanaged.

### Deploy Keys

A deploy key is an SSH key that gives a machine access to one repository. It does not expire, and keeps working after the person who added it has left. Declaring the list shows a forgotten one, above all one that can write:

```pkl
(defaultRepo) {
  name = "service"
  deployKeys {
    new {
      title = "production server"
      key = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIAEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEB"
    }
    new {
      title = "release job"
      key = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIAICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgIC"
      readOnly = false
    }
  }
}
```

| Setting | Default | Check | Fix |
|---|---|---|---|
| `key`: the public key, its comment ignored | — | identity | — |
| `title` | — | When declared | Reported only |
| `readOnly` | `true` | When declared | Yes, by replacing the key |

**`readOnly = false` lets whoever holds the private key push to the repository**, with the rights GitHub gives an organization member with admin access.

**`deployKeys` is unset by default, and then neither read nor changed.** Once declared, even as `deployKeys {}`, it is the whole list. `--fix` creates a missing key and never deletes one the config does not name, because whatever uses it would lose access. Such a key is reported with what helps to find its owner:

```
deploy_keys.old ci: extra (should not exist): can write, added 2021-10-15T06:29:16Z, by octocat, last used 2026-12-10T13:49:54Z, id 58043425, SHA256:RXm/ruZ0eTzRXKwi1AQEDynB0VgHQ2ac9KPSFdf/YnA
```

Where two keys share a title, the path has the fingerprint too.

**A key with other access is deleted and created anew**, because GitHub cannot change one and refuses the same key twice. For a moment it gives no access, and GitHub starts its history afresh. If GitHub refuses the new key, drifty puts the old one back with the access it had, and reports the setting as FAILED with GitHub's reason. If a request fails and its answer may have got lost, drifty reads the list again before it goes on. A new key that GitHub creates with write access against the config is deleted again.

**A title that differs is reported and left alone.** The schema refuses an empty one, because GitHub then makes up its own from the key, and one over 255 characters. Correcting it would take the same delete, which a label is not worth. Declare GitHub's title, or replace the key by hand.

**An organization or its enterprise can disable deploy keys**, and a new organization starts that way. GitHub then refuses a new key with 422 "Deploy keys are disabled for this repository", which is reported as FAILED. Keys that are there stay in the list without giving access, and a declared one is reported as [unavailable](#features-a-repository-cannot-have). `deployKeysEnabledForRepositories` is the [organization's setting](#organization-settings).

**A key drifty creates may depend on drifty's token.** The GitHub CLI warns that GitHub removes the deploy keys a token has added once that token is revoked. GitHub's description of the API does not say so, and drifty has not tried it. If you replace the token, check the keys afterwards.

**The schema refuses anything but a public key**, and names the entry without showing the value. It also refuses a `title` that has a line break or looks like a private key, and gives the entry's number instead. That matters most for a private key pasted by mistake: whichever property it ended up in, drifty takes a key's header and any 40 Base64 characters in a row out of the lines Pkl quotes with an error, together with the rest of the line. A path stays, such as that of an import nobody can find, if its folders are named in words or capitals or by a Git hash. Pkl's own command line may still print them. The schema also refuses one key under two titles. GitHub decides on the types of keys it accepts.

**A key belongs to one repository only**: declared in two, the config never settles, because GitHub refuses the key for the second, and a `--fix` that replaces it in the first can lose it to the second.

Only an administrator of the repository can read its deploy keys. GitHub answers anybody else with 404, and the group is reported as [unavailable](#a-setting-github-refuses-to-show). An export writes the title, the key and its access, not who added it or when it was used. Where deploy keys are disabled, it writes them and [excludes the group](#partial-management), since every check would report them.

### Environments

Create and update environments. Extra environments (on GitHub but not in config) are reported as drift but not deleted by `--fix`. The PUT carries the wait timer, self-review and reviewers only when the config or GitHub sets one: a plan without required reviewers rejects them even at their defaults.

**On a private repository these three need GitHub Enterprise.** Without it GitHub refuses the whole request and names the rule, so `--fix` sends the rest again without it and reports that rule alone as UNAVAILABLE. A new environment is created that way too, and is FAILED, because it is there without the protection the config declares. The rest is not written, and is FAILED, if it switches `protectedBranches` or `customBranchPolicies` off, even in favour of the other, or lets administrators bypass the rules: the refused rule may be meant to replace what that takes away. No branch or tag pattern is added then either.

**An extra branch or tag pattern is deleted after the new ones are created.** GitHub takes a new one beside an old one that differs only in case, or in being for tags instead of branches (tried on 2026-12-26). If GitHub refuses a new one, or the environment's own request failed or was held back, and no declared pattern is in place, the extra one stays and is FAILED with that reason: an environment with custom policies on and no pattern might let nothing deploy (not tried). Beside a declared pattern it is deleted all the same, since a `*` that stays would let every branch deploy. A new pattern is added even if it is wider than the old one and the plan refuses the reviewers, as long as the request was not held back, because the config asks for it.

The API takes the administrators' bypass and deployment branch policies on a private repository of a Free plan too. By GitHub's documentation the policies need Pro or Team there and the bypass Enterprise, so they may have no effect.

`github-pages` is the exception: GitHub creates it itself when a site is published, so it is not reported as extra where the config declares `pages` or GitHub has a site, which is then reported itself. Otherwise it is reported like any other extra environment, which is what catches the one a site that was turned off left behind. A config that declares `github-pages` under `environments` owns it and has it compared like any other environment.

| Setting | Check | Fix |
|---------|-------|-----|
| Environment exists | Yes | Yes (create) |
| Environment secrets | Yes | Yes (via `GITHUB_SECRETS`) |
| Required reviewers, and preventing self-review | Yes | Yes |
| Wait timer | Yes | Yes |
| Whether administrators may bypass these rules (`adminsCanBypass`, GitHub's default is `true`) | When declared | Yes |
| Deployment branch policies | Yes | Yes |

An unset `adminsCanBypass` is never sent, and GitHub then keeps the value it has. An export writes it only where somebody has taken the bypass away.

The approval rules of GitHub Apps on an environment (custom deployment protection rules) are not read, so neither a check nor an export shows them, and whether they survive an update of the environment by `--fix` was not tried.

### Immutable Releases

Per-repo setting:

| Setting | Check | Fix |
|---------|-------|-----|
| `immutableReleases` | When declared | Yes |

[An organization can enforce it](#immutable-releases-of-an-organization). GitHub then answers `enabled: true` and `enforced_by_owner: true` for the repository. `immutableReleases = true` matches there, and `false` is [reported with the reason](#features-a-repository-cannot-have) and left alone. An export leaves the setting out, because the value is the organization's.

## Organizations

[`docs/organization-settings.md`](docs/organization-settings.md) lists the organization settings drifty manages, and those it leaves out, each with the reason.

Every key of the `organizations` mapping is checked as well as its repositories. Thirty-eight drift groups cover it, named in the `OrgGroupName` typealias in `config/drifty.pkl`:

| Group | Endpoint | Extras |
|---|---|---|
| `org_settings` | `GET`/`PATCH /orgs/{org}` | — |
| `org_actions_permissions` | `/orgs/{org}/actions/permissions`, `.../selected-actions` and `.../repositories` | — |
| `org_workflow_permissions` | `/orgs/{org}/actions/permissions/workflow` | — |
| `org_action_secrets` | `/orgs/{org}/actions/secrets` | deleted if drifty pushed it, else reported |
| `org_action_variables` | `/orgs/{org}/actions/variables` | reported |
| `org_webhooks` | `/orgs/{org}/hooks` | deleted |
| `org_custom_properties` | `/orgs/{org}/properties/schema` | reported |
| `org_rulesets` | `/orgs/{org}/rulesets` | deleted |
| `org_code_security_configurations` | `/orgs/{org}/code-security/configurations` | reported |
| `org_push_protection_patterns` | `/orgs/{org}/secret-scanning/pattern-configurations` | — |
| `org_teams` | `/orgs/{org}/teams` | reported |
| `org_members` | `/orgs/{org}/members`, `/orgs/{org}/memberships/{username}` | reported |
| `org_runner_groups` | `/orgs/{org}/actions/runner-groups` | deleted |
| `org_fork_pull_request_approval` | `/orgs/{org}/actions/permissions/fork-pr-contributor-approval` | — |
| `org_actions_policies` | `/orgs/{org}/actions/policies` | deleted |
| `org_artifact_and_log_retention` | `/orgs/{org}/actions/permissions/artifact-and-log-retention` | — |
| `org_private_fork_pull_request_workflows` | `/orgs/{org}/actions/permissions/fork-pr-workflows-private-repos` | — |
| `org_self_hosted_runners` | `/orgs/{org}/actions/permissions/self-hosted-runners` and `.../repositories` | removed from the list |
| `org_ai_scan` | `/orgs/{org}/code-scanning/ai-scan` | — |
| `org_immutable_releases` | `/orgs/{org}/settings/immutable-releases` and `.../repositories` | removed from the list |
| `org_oidc_subject_claim` | `/orgs/{org}/actions/oidc/customization/sub` | — |
| `org_oidc_custom_properties` | `/orgs/{org}/actions/oidc/customization/properties/repo` | reported |
| `org_actions_cache_limits` | `/organizations/{org}/actions/cache/retention-limit` and `.../storage-limit` | — |
| `org_dependabot_secrets` | `/orgs/{org}/dependabot/secrets` | deleted if drifty pushed it, else reported |
| `org_codespaces_secrets` | `/orgs/{org}/codespaces/secrets` | deleted if drifty pushed it, else reported |
| `org_agents_secrets` | `/orgs/{org}/agents/secrets` | deleted if drifty pushed it, else reported |
| `org_agents_variables` | `/orgs/{org}/agents/variables` | reported |
| `org_dependabot_repository_access` | `/orgs/{org}/dependabot/repository-access` | removed from the list, another account's reported |
| `org_roles` | `/orgs/{org}/organization-roles`, `.../{role_id}/teams` and `.../{role_id}/users` | reported |
| `org_pull_request_limit` | `/orgs/{org}/interaction-limits/pulls/creation-cap` | — |
| `org_issue_types` | `/orgs/{org}/issue-types` | reported |
| `org_issue_fields` | `/orgs/{org}/issue-fields` | reported |
| `org_copilot_code_review` | `/orgs/{org}/copilot/policies/code-review` and `/orgs/{org}/copilot/code-review/settings` | — |
| `org_copilot_cloud_agent` | `/orgs/{org}/copilot/coding-agent/permissions` and `.../repositories` | removed from the list |
| `org_copilot_content_exclusion` | `/orgs/{org}/copilot/content_exclusion` | reported |
| `org_private_registries` | `/orgs/{org}/private-registries` | deleted if drifty wrote its password or token, else reported |
| `org_budgets` | `/organizations/{org}/settings/billing/budgets` | reported |
| `org_larger_runners` | `/orgs/{org}/actions/hosted-runners` | reported |

`GET /orgs/{org}` is sent even when `org_settings` is unmanaged: it is how drifty learns the organization exists, and any member can read it. Every other request is guarded by its group, so a config whose token may not read runner groups excludes `org_runner_groups` through `managed`, and the request GitHub would refuse is never sent.

Partial management works as it does per repository, through a `managed` block on the organization. Its `groups` listing is typed `OrgGroupName`, so naming a repository group there fails at config-eval rather than silently managing nothing.

An organization is never reported `UNKNOWN`: enumerating every organization the token can see is not drift. `MISSING` means the config names a login that 404s. Organization drift and organization errors count toward exit code 1 exactly as repository drift does.

### Organization Settings

The settings `PATCH /orgs/{org}` accepts. Defaults are GitHub's, so an organization nobody has touched reports no drift.

**What GitHub lets every member do is unset by default**, and then neither compared nor changed: `defaultRepositoryPermission`, `membersCanCreateRepositories` and its variants for public and private ones, the three `membersCanCreate...Pages`, and `membersCanCreateTeams`. GitHub's default would have `--fix` give back a right that somebody has taken away, such as read access to every private repository. An export writes a right that is taken away, and a `defaultRepositoryPermission` other than `"read"`. `membersCanCreateInternalRepositories`, `membersCanForkPrivateRepositories` and `deployKeysEnabledForRepositories` keep their default of `false`, which takes a right away.

**Switching a whole right switches its kinds.** `membersCanCreateRepositories` takes the public and private ones with it, `membersCanCreatePages` the public and private sites, off as well as on (tried on 2026-12-26; `membersCanCreatePages` alone brought back only the kind that was on last):

- Off: every kind GitHub still has on is reported and fixed along with it, declared or not. If the config gives members one of the kinds, `--fix` leaves the right on and says so.
- On: `--fix` does nothing unless members are to have at least one kind, because of the config or because GitHub has it on. Declare the kinds. The ones that are to stay off go into the same request as `false`. GitHub leaves those off (tried on 2026-12-26 for repositories and Pages). The answer is checked all the same, and a kind GitHub switched on makes the fix fail.
- A kind of Pages site declared `true` without `membersCanCreatePages` is never fixed while that is off: GitHub accepts the kind and ignores it (tried on 2026-12-26). The fix says so and sends nothing. Declare `membersCanCreatePages = true` with it. Public repositories need no such line: GitHub switches `membersCanCreateRepositories` on with them.
- `membersCanCreatePublicRepositories = false` alone is refused by GitHub while private ones are allowed (`Private-only repository creation policy is not allowed for this organization.`, tried on the Free plan). Declare `membersCanCreatePrivateRepositories = false` with it.

**GitHub shows what members may do only to an owner of the organization.** With another token an export writes the profile and the two project settings, says in a note that the rest is missing, and leaves `org_settings` unmanaged: a check would compare the missing settings and report drift.

| Setting | Wire name | GitHub default |
|---|---|---|
| `displayName` | `name` | `""` |
| `description` | `description` | `""` |
| `websiteUrl` | `blog` | `""` |
| `company` | `company` | `""` |
| `email` | `email` | `""` |
| `location` | `location` | `""` |
| `twitterUsername` | `twitter_username` | `""` |
| `hasOrganizationProjects` | `has_organization_projects` | `true` |
| `hasRepositoryProjects` | `has_repository_projects` | `true` |
| `defaultRepositoryPermission` | `default_repository_permission` | `"read"` |
| `membersCanCreateRepositories` | `members_can_create_repositories` | `true` |
| `membersCanCreatePublicRepositories` | `members_can_create_public_repositories` | `true` |
| `membersCanCreatePrivateRepositories` | `members_can_create_private_repositories` | `true` |
| `membersCanCreateInternalRepositories` | `members_can_create_internal_repositories` | `false` |
| `membersCanCreatePages` | `members_can_create_pages` | `true` |
| `membersCanCreatePublicPages` | `members_can_create_public_pages` | `true` |
| `membersCanCreatePrivatePages` | `members_can_create_private_pages` | `true` |
| `membersCanForkPrivateRepositories` | `members_can_fork_private_repositories` | `false` |
| `webCommitSignoffRequired` | `web_commit_signoff_required` | `false` |
| `deployKeysEnabledForRepositories` | `deploy_keys_enabled_for_repositories` | `false` |
| `membersCanCreateTeams` | `members_can_create_teams` | `true` |
| `secretScanningPushProtectionCustomLink` | `secret_scanning_push_protection_custom_link` | none |
| `billingEmail` | `billing_email` | the address given at sign-up |

**`secretScanningPushProtectionCustomLink` is the address GitHub shows to whoever push protection stops**, for a page of your own on leaked secrets. It is unset by default, and then neither compared nor changed. `""` means no link and clears one. GitHub refuses a value that is not a URL. Setting, changing and clearing it were tried on the Free plan on 2026-12-26; whether GitHub shows the link there was not.

**A link GitHub does not show is unknown, not missing.** It belongs to what only an owner sees. With another token a declared one, `""` included, is reported as unavailable and `--fix` does not write it:

```
org_settings.secret_scanning_push_protection_custom_link: want=https://example.com/leaked-secrets unavailable: GitHub shows it only to an owner of the organization, whose classic token needs the scope admin:org
```

**`billingEmail` is where GitHub sends receipts.** It is unset by default, and then neither compared nor changed. GitHub does not make it public and shows it only to an owner, so with another token a declared one is reported as unavailable, as the link above is, and not written. It is never compared as empty: every organization has one, and the schema refuses `""`, or anything else that is not one address.

- A report shows it like `email`: the wanted and GitHub's address, where it is declared and differs.
- An owner's export writes it. Whoever may read that file then knows the address, so take the line out before publishing the file.
- A wrong address sends the receipts to somebody else. `--fix` writes only a declared one, and reports it as FAILED if GitHub's answer still has the old one.

**GitHub refuses an address nobody has verified**, with 422 `Verify an email and set it as primary from the contacts list.` (tried on 2026-12-27). Verify a new one and make it the primary one on GitHub before you declare it. The refusal costs no other setting: `--fix` then writes each of them alone. Whether GitHub takes a verified address from `--fix` has not been tried.

GitHub's description of the `PATCH` doesn't list `members_can_create_teams`, but GitHub takes it and answers with the new value (tried on 2026-12-26).

`GET /orgs/{org}` returns nine more settings that the `PATCH` accepts none of. drifty compares and reports them and never sends them; under `--fix` each is LEFT ALONE with the reason, the same null-`write` shape repository `visibility` uses.

**Six of them are unset by default**, and then not compared: `twoFactorRequirementEnabled`, `membersCanDeleteRepositories`, `membersCanChangeRepoVisibility`, `membersCanInviteOutsideCollaborators`, `membersCanViewDependencyInsights` and `readersCanCreateDiscussions`. GitHub's default is the weaker value, so comparing with it reported every organization that somebody had protected. An export writes each where it differs from GitHub's default. The other three keep their default, and an organization that differs is reported.

| Setting | Wire name | GitHub default |
|---|---|---|
| `defaultRepositoryBranch` | `default_repository_branch` | `"main"` |
| `twoFactorRequirementEnabled` | `two_factor_requirement_enabled` | `false` |
| `membersCanDeleteRepositories` | `members_can_delete_repositories` | `true` |
| `membersCanChangeRepoVisibility` | `members_can_change_repo_visibility` | `true` |
| `membersCanInviteOutsideCollaborators` | `members_can_invite_outside_collaborators` | `true` |
| `membersCanDeleteIssues` | `members_can_delete_issues` | `false` |
| `membersCanViewDependencyInsights` | `members_can_view_dependency_insights` | `true` |
| `readersCanCreateDiscussions` | `readers_can_create_discussions` | `true` |
| `displayCommenterFullNameSettingEnabled` | `display_commenter_full_name_setting_enabled` | `false` |

Two groups of `PATCH` fields are deliberately absent from both tables. `members_allowed_repository_creation_type` is a legacy overlap of the three `members_can_create_*_repositories` booleans. Every `*_enabled_for_new_repositories` security field carries an endpoint closing-down notice in GitHub's OpenAPI spec, superseded by code security configurations.

### Organization Actions Permissions

| Setting | On an untouched organization | Check | Fix |
|---|---|---|---|
| `enabledRepositories` | `"all"` | When declared | Yes |
| `allowedActions` | `"all"` | When declared | Yes |
| `shaPinningRequired` | `false` | When declared | Yes |
| `selectedActions` (GitHub-owned, verified, patterns) | no list | When declared, each field | Yes |
| `selectedRepositories` | no list | When declared | Yes |

**An unset field is neither compared nor changed.** Defaults would loosen what an organization was hardened to by hand: a config that says nothing would let every repository run every action and drop the SHA pinning. If one field is declared, `--fix` sends the others as GitHub shows them, although GitHub keeps what a request leaves out (tried on 2026-12-26).

The allow-list lives on a second endpoint and only exists under `allowedActions = "selected"`, the repository selection on a third under `enabledRepositories = "selected"`. Each is compared while the config wants `"selected"`, or while GitHub has it and the config does not say. **A list declared without its switch is reported where GitHub has another value than `"selected"`**, with the field to declare, and by `--fix` as FAILED, because it takes a change to the config:

```
org_actions_permissions.selected_actions: applies only under "selected", and GitHub has "all": declare allowedActions = "selected"
```

drifty reads the policy only if a field of it is declared, and each list only if that list is. The selection is written as ids resolved from the listing drifty already has for the account.

**`"selected"` without its list applies one the config does not show**: the list GitHub has. drifty neither reads nor reports it, and it may block workflows.

**While Actions is off for the organization (`"none"`), only `enabledRepositories` is compared.** GitHub then leaves `allowed_actions` out and answers `sha_pinning_required: false` whatever is stored (tried on 2026-12-26). If the config declares another field but not `enabledRepositories`, the field is reported as not compared, and by `--fix` as FAILED. With `enabledRepositories = "none"` nothing more is reported.

**`--fix` turns Actions on only if `allowedActions` and `shaPinningRequired` are declared as well**, unless GitHub shows them. GitHub applies again what it has stored, which nobody has seen, so `--fix` otherwise sends nothing, reports the change as [LEFT ALONE](#left-alone-or-failed) and names the fields to declare. The same goes for `selectedRepositories` under `enabledRepositories = "selected"`: the list from last time would apply. Turning Actions off sends the policy along as it is. GitHub refuses `allowed_actions` then, so `"none"` is sent by itself.

If GitHub refuses a fix that turns Actions on, drifty does not retry it field by field, because Actions would then run what the refused fields forbid. For the same reason, `--fix` does not go from `"selected"` to `"all"` if GitHub refuses the rest of the policy or a change to the allow-list. An allow-list that changes is therefore sent before the switch to `"all"`, after a change to `allowedActions` or to `shaPinningRequired = true`; `false` waits like the switch. This order has not been tried on a real organization.

An export writes only what differs from an untouched organization, and both lists whole wherever GitHub has them.

GitHub fills in a list of its own when `"selected"` is turned on. A fix that turns it on therefore reads that list in the same run and writes the declared fields into it. A check reports them with `got=null` then, because GitHub has no list yet.

**A change to `enabledRepositories = "selected"` writes the declared `selectedRepositories` in the same run**, also an empty list; a check reports it with `got=null`. GitHub remembers the list from last time, even over `"none"`, and refuses to show or change it before the switch (tried on 2026-12-26). **So between the two requests, the repositories on the old list may run Actions**, and longer if the second request fails, which the report says. Coming from `"all"`, they can do no more in between than they could before, because `--fix` changes the rest of the policy after the list.

**If the change to selected repositories fails, `--fix` sends nothing more of the policy**, the allow-list included, and reports it as not fixed with the reason. Otherwise it could loosen Actions for repositories that are to lose it. The same goes for a list that loses a repository while `"selected"` already applies. **A repository new on such a list is added last**, after the policy and the allow-list, and not at all if GitHub refuses one of them, because it would run Actions under the old policy. A list that loses one and gains another therefore goes out twice. If a declared repository does not exist, nothing is sent at all; only where `"selected"` already applies and the list loses none, the policy and the allow-list are sent and the list is not. One exception: when Actions was off, the policy goes out with the switch, and the allow-list follows even if GitHub refuses the list, because the stored one might allow more.

### Organization Workflow Permissions

| Setting | GitHub default | Check | Fix |
|---|---|---|---|
| `defaultWorkflowPermissions` | `"read"` | Yes | Yes |
| `canApprovePullRequestReviews`: whether workflows may create and approve pull requests | `false` | Yes | Yes |

**What the repositories are to have is declared on the repositories, not here.** `canApprovePullRequestReviews = true` for the organization reaches its repositories on GitHub at once (seen on 2026-12-26; `defaultWorkflowPermissions = "write"` probably does too). The same `--fix` then sets each repository whose entry does not declare the wider value [back to the schema's default](#workflow-settings), which the check before did not announce.

An organization from before February 2023 [may still have `"write"`](https://github.blog/changelog/2023-02-02-github-actions-updating-the-default-github_token-permissions-to-read-only/). An entry that does not declare it then drifts, and `--fix` narrows it for the organization, which limits every repository in it.

### One Rule for All Repositories

```pkl
organizations {
  ["example-org"] {
    forkPullRequestApproval = "all_external_contributors"
    artifactAndLogRetentionDays = 30
    privateForkPullRequestWorkflows {
      sendWriteTokens = false
      sendSecretsAndVariables = false
    }
    selfHostedRunners {
      enabledRepositories = "selected"
      selectedRepositories { "example-service" }
    }
    aiScan {
      pullRequests = false
      repositories = false
    }
  }
}
```

| Setting | On an untouched organization | Group | Check | Fix |
|---|---|---|---|---|
| `forkPullRequestApproval`: as for [a repository](#actions-policy) | `"first_time_contributors"` | `org_fork_pull_request_approval` | When declared | Yes |
| `artifactAndLogRetentionDays` | `90` | `org_artifact_and_log_retention` | When declared | Yes |
| `privateForkPullRequestWorkflows`, the four fields of [a repository](#actions-of-a-private-repository) | all `false` | `org_private_fork_pull_request_workflows` | When declared, each field | Yes |
| `selfHostedRunners.enabledRepositories`: `"all"`, `"selected"` or `"none"` | `"all"` | `org_self_hosted_runners` | When declared | Yes |
| `selfHostedRunners.selectedRepositories` | no list | `org_self_hosted_runners` | When declared | Yes |
| `aiScan.pullRequests`, `aiScan.repositories` | `false` | `org_ai_scan` | When declared, each field | Yes |

**An unset setting is neither read nor changed.** Each declared one costs a request, the list of `selfHostedRunners` another, and a fix one more to see what GitHub applied. An export reads them all.

**A setting GitHub refuses does not end the organization's check.** It is reported with [GitHub's answer](#a-setting-github-refuses-to-show), `--fix` sends nothing for it, and everything else goes on:

```
org_fork_pull_request_approval: want=all_external_contributors unavailable: HTTP 403 GET /actions/permissions/fork-pr-contributor-approval on example-org: Resource not accessible by personal access token
```

An export notes it instead. A refused write is reported as FAILED with GitHub's reason.

The defaults, reading all of them on a Free plan and the switch of `selfHostedRunners` to its list were tried on a new organization on 2026-12-26. So was `--fix` with all of them but `aiScan`, whose writes follow GitHub's REST description.

`forkPullRequestApproval` concerns public repositories, `privateForkPullRequestWorkflows` the private and internal ones. An export leaves out what an untouched organization has.

**A repository's own `forkPullRequestApproval` [overrides the organization's](https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/enabling-features-for-your-repository/managing-github-actions-settings-for-a-repository#controlling-changes-from-forks-to-workflows-in-public-repositories).** drifty does not look for repositories that have one: declare the setting on a repository as well where it must hold.

**`privateForkPullRequestWorkflows` follows the repository's rules.** While `runWorkflows` is off, the other three are not compared. A fix gives forks nothing the config does not declare: it starts workflows only where `requireApproval` is declared, and lifts no approval over a right GitHub has on and the config leaves unset. It sends all four fields, so nothing depends on what GitHub does to one left out. [What the organization switches off, a repository cannot switch on](https://docs.github.com/en/repositories/managing-your-repositorys-settings-and-features/enabling-features-for-your-repository/managing-github-actions-settings-for-a-repository).

**`selfHostedRunners` is about runners a repository has of its own.** Workflows still reach those of the organization and the enterprise. A repository that loses the right keeps its runners listed as "Disabled", and [they get no new jobs](https://docs.github.com/en/organizations/managing-organization-settings/disabling-or-limiting-github-actions-for-your-organization#limiting-the-use-of-self-hosted-runners).

**After a switch to `"selected"` the old list applies for a moment.** GitHub remembers the list from the last time, but shows and takes it only while `"selected"` is on, and answers 409 otherwise. So `--fix` makes the switch and always writes the declared list with the next request, an empty one too. In between, repositories on the old list may have runners. It makes the switch only with `selectedRepositories` declared. If the list then fails, drifty goes back to `"none"` if it came from there; coming from `"all"`, it stays at `"selected"`, which allows less than before. A switch that ends without a clear answer, such as a 502, is treated the same way, because GitHub may have made it.

`selectedRepositories` without `enabledRepositories` is reported and not written where GitHub has another value than `"selected"`; `--fix` says FAILED, because it takes a change to the config. An export writes the list whole.

**`aiScan` is worth declaring to keep AI Scan off.** `false` keeps every repository from switching it on. `true` switches it on in all of them, which may use AI credits, and [a repository can opt out](#ai-scan). An enterprise may forbid `true`. A field that GitHub's answer leaves out is reported as unavailable and not written.

GitHub states the longest retention it accepts, 400 days on a new organization, which an enterprise may lower. **A repository can have at most what its organization has** (seen on 2026-12-27), **and a public one at most 90 days.** A longer one is reported as unavailable, for either. A changed retention [applies to new artifacts and logs only](https://docs.github.com/en/organizations/managing-organization-settings/configuring-the-retention-period-for-github-actions-artifacts-and-logs-in-your-organization).

### Actions Policies of an Organization

One policy for every repository, or for some of them: which events may start which workflows, who may start them, and whether they need a lockfile.

```pkl
organizations {
  ["example-org"] {
    actionsPolicies {
      ["everyday events"] {
        allowedEvents { "push"; "pull_request"; "schedule"; "release"; "workflow_dispatch"; "workflow_call" }
        repositoryNameInclude { "~ALL" }
      }
      ["services"] {
        requireLockfile = true
        allowedActors { new { actorId = 5; actorType = "RepositoryRole" } }
        repositoryNameInclude { "service-*" }
      }
    }
  }
}
```

It has the fields of [a repository's policy](#actions-policies), with the same meaning and the same refusals, and these:

| Setting | Default | Check | Fix |
|---------|---------|-------|-----|
| `repositories`: exactly these, by name | none | When declared | Yes |
| `repositoryNameInclude`, `repositoryNameExclude`, `repositoryNameProtected` | none, none, `false` | When declared | Yes |
| `repositoryPropertyInclude`, `repositoryPropertyExclude` | none | When declared | Yes |
| `allowedActors`: `actorId` and `actorType` | anybody | When declared | Yes |

**One wrong policy stops the workflows of every repository it covers.** `requireLockfile` blocks each workflow that is not in its repository's lockfile, and `allowedActors` everybody it does not name, apps included. A repository role stands for that role and every higher one. Try a policy on one repository first.

**A limit on GitHub that the config does not declare is reported and left alone**, and a longer list waits while `pull_request_target` is open in a public repository the policy covers, both [as for a repository](#actions-policies). If no organization policy blocks the event, `--fix` first reads the own policies of each public, unarchived repository the policy covers, which takes their Administration: write; one refused read holds the list back (FAILED, not written).

**The repositories are chosen in one of the three ways [an organization ruleset](#organization-rulesets) has**, and the schema refuses none or two. It also refuses what GitHub takes and then matches nothing with: a name with the organization in front, and one whose case differs from a repository the config declares. A name whose case differs from one only GitHub has is reported, and the policy is not written. So is one for a repository GitHub does not list.

**`actionsPolicies` is unset by default, and then neither read nor changed.** Once declared, even as `actionsPolicies {}`, it is the whole list. `--fix` deletes every other policy last, if nothing failed and every declared one could be written, and prints what it was, since the config can recreate it. One with a rule or repositories no config can declare is reported and left alone, and an enterprise's are ignored.

**An active or evaluated policy with `allowedEvents` lifts GitHub's block of `pull_request_target`** in every public repository it covers, for every workflow, even if the policy is for another one. Only an active policy that covers the workflow blocks the event then. A disabled one lifts nothing, unlike a repository's own. As one such policy concerns all repositories at once, the schema refuses it as it does for a repository:

| | |
|---|---|
| only `requireLockfile` or `allowedActors`, or `enforcement = "disabled"` | accepted, since the block stays |
| for repositories the config declares private or internal, or by the property `visibility` for others than `public` | accepted, since GitHub blocks nothing there |
| for each of its repositories, active policies with `allowedEvents` that cover every workflow | accepted; a policy counts if it is for every repository or has the same choice of repositories |
| any other | refused, unless the organization has `allowUnguardedPullRequestTarget = true`. `--fix` then accepts what the finished config leaves open, and keeps the block everywhere else |

**No request of `--fix` opens the event against the config.** It orders the writes [as for a repository](#actions-policies), each judged as if every later one failed. The config asks for the event where one of its active policies, the organization's or the repository's, allows it and none blocks it. A repository's policy that nobody declared does not ask for anything. The temporary policy covers public repositories only. Which repositories have a custom property drifty does not know, so there it assumes the worse case. This is about writes of policies alone: changing a repository's custom property can take it out of a policy made by hand that selects by that property, and drifty does not check what the event may start then.

**The two levels can contradict each other.** That happens if the organization's policies leave a workflow open that the repository's block, and the other way round. Neither exception has any effect then, and no order is safe, so each `--fix` reports both levels as FAILED and names the policies it waits for. The repair is to take one of the exceptions out of the config. To keep both, declare an active policy for every workflow of the repository that allows every event you use except `pull_request_target`, run `--fix` until it reports nothing, and take that policy out again. The report says that they may contradict each other where that depends on the custom properties of the repository, which drifty does not know; the way that keeps both ends the wait then too. Where drifty may not read the policies of the other level, that would never come, so the report does not suggest it.

**A policy that goes may be all that blocks the event in a repository** whose own policies have lifted GitHub's block. So before a write that takes such a block away, `--fix` reads the policies of the public repositories concerned. An archived one counts if the config wants it active, since the same `--fix` unarchives it later. Where the event would open against the config, the write is reported as FAILED and not sent, and the report names the repository's policy. Then declare `actionsPolicies` for that repository, so that `--fix` replaces its own, or set `allowUnguardedPullRequestTarget = true` there; the organization's own flag does not cover it. If the config does not have the repository yet, add [`managed`](#partial-management) with only `actions_policies`, or `--fix` also sets its other settings to the schema's defaults. If a repository's policies cannot be read, drifty assumes that they have lifted the block.

What policies match and block was tried on a real organization on 2026-12-26. Not tried: a pull request from a fork, a policy without conditions, which drifty reports and leaves alone, and whether an update takes `repositoryNameProtected` back. An enterprise's policies may lift the block too, and drifty does not see them.

An export writes the policies, with `allowUnguardedPullRequestTarget` where the schema needs it. One it cannot express is noted.

### Immutable Releases of an Organization

Once an [immutable release](https://docs.github.com/en/code-security/concepts/supply-chain-security/immutable-releases) is published, nobody can change its files or move its tag:

```pkl
organizations {
  ["example-org"] {
    immutableReleases {
      enforcedRepositories = "selected"
      selectedRepositories { "example-service" }
    }
  }
}
```

| Setting | On an untouched organization | Check | Fix |
|---|---|---|---|
| `immutableReleases.enforcedRepositories`: `"all"`, `"selected"` or `"none"` | `"none"` | When declared | Yes |
| `immutableReleases.selectedRepositories` | no list | When declared | Yes |

The group is `org_immutable_releases`. An unset field is neither read nor changed, and [a refused read](#one-rule-for-all-repositories) does not end the check.

**A published immutable release can't be made mutable again.** So `--fix` enforces nothing the config does not declare. It switches to `"selected"` only with `selectedRepositories` declared, because GitHub remembers the list from the last time, and sends the list with the switch in one request. `selectedRepositories` without `enforcedRepositories` is reported and not written where GitHub has another value than `"selected"`; `--fix` says FAILED, because it takes a change to the config. After the switch drifty reads the list, and replaces it if GitHub kept another. A switch that ends without a clear answer, such as a 502, counts as made if GitHub then has the value and the list.

**A switch from `"none"` whose list fails is taken back.** drifty sets `"none"` again, so that GitHub does not go on enforcing a list nobody declared; a release published in between stays immutable. If that fails too, or the switch came from `"all"`, the reason names the list in force.

**An empty `selectedRepositories` does not switch `"none"` to `"selected"`.** GitHub ignores an empty list sent with the switch and enforces the one it remembers, so drifty sends nothing and `--fix` says FAILED, because it takes a change to the config: `"none"` has the same effect. Coming from `"all"`, where everything was enforced, it makes the switch and empties the list with the next request.

**`"none"` only stops the enforcement.** Releases already published stay immutable, and a repository can have [its own setting](#immutable-releases) on. Where the organization enforces it, GitHub reports the repository's own setting as on, and a repository that declares `immutableReleases = false` there is reported and left alone.

The switches between the three values and the lists sent with them were tried on a new organization on the Free plan on 2026-12-26. Two cases were not: the first switch from `"none"` to `"selected"` in an organization with no remembered list, and switching a repository off while its organization enforces it. drifty never sends the second.

An export leaves out `"none"` and writes the list whole.

### Cloud Logins of an Organization

An organization can hold a template for [what the `sub` claim of an OIDC token contains](#oidc-subject-claim), which its repositories can follow:

```pkl
organizations {
  ["example-org"] {
    oidcSubjectClaim {
      includeClaimKeys { "repo"; "context"; "job_workflow_ref" }
      useImmutableSubject = true
    }
  }
}
```

| Setting | On an untouched organization | Check | Fix |
|---|---|---|---|
| `oidcSubjectClaim.includeClaimKeys` | no template | When declared, order included | Yes |
| `oidcSubjectClaim.useImmutableSubject` | no template | When declared | Yes |

The group is `org_oidc_subject_claim`. An unset field is neither read nor changed, and [a refused read](#one-rule-for-all-repositories) does not end the check. Where nobody has set a template, both values are `null` in the report.

**A wrong template locks workflows out of the cloud.** The provider compares `sub` as text and refuses a login with one it does not expect. Change its trust policies first. A check shows both values, and `--fix` names the old one as well, so that it can be put back:

```
org_oidc_subject_claim.include_claim_keys: want=[repo, context, job_workflow_ref] got=[repo, context]
org_oidc_subject_claim.include_claim_keys: FIXED (was [repo, context], now [repo, context, job_workflow_ref])
```

**Which repositories `includeClaimKeys` reaches** follows from their own [`oidcSubjectClaim`](#oidc-subject-claim), as [GitHub describes it](https://docs.github.com/en/actions/reference/security/oidc#customizing-the-subject-claims-for-an-organization-or-repository):

| The repository has | Its `sub` |
|---|---|
| `useDefault = true`, as every repository starts | GitHub's own form. The organization's keys do not apply |
| `useDefault = false` without `includeClaimKeys` | The organization's keys, and it changes with them from the next job on |
| `useDefault = false` with `includeClaimKeys` | Its own keys. The organization's do not apply |

**`useImmutableSubject` reaches further: probably every repository without a value of its own, also with `useDefault = true`.** [GitHub says](https://docs.github.com/en/rest/actions/oidc#get-the-customization-template-for-an-oidc-subject-claim-for-a-repository) of a repository's value: "If not set at the repository level, falls back to the organization-level setting." The rest is inferred from that sentence and not tried:

- `true` changes `sub` in every such repository from before 2026-07-15, from `repo:acme/widget` to `repo:acme@1/widget@2`, and their cloud logins fail until the trust policies know the new form.
- `false` may take the ids out of `sub` again where a newer repository has them by default. A first template with `includeClaimKeys` alone may do the same, because GitHub then states `useImmutableSubject` as `false`. The FIXED line says so.

Before changing it, declare `useImmutableSubject` in the repositories whose logins must stay as they are. drifty does not look for the repositories a template reaches, so their number is not in the report.

**A fix sends both fields in one request**, the undeclared one as GitHub has it, and never tries them one by one. It reads the template again: if the undeclared field has changed, the fix is FAILED and the reason names the old and the new value. After a request that ends without a clear answer the reason has the old template too, because GitHub may have changed it.

**There is no way back to no template.** GitHub answers 404 to a request that deletes it; `includeClaimKeys { "repo"; "context" }` is the form without it.

An export writes the template only where somebody has set one, and `useImmutableSubject` only where it is `true`.

Reading an organization without a template and writing its first one, with `includeClaimKeys` alone, were tried on 2026-12-26; GitHub then has `useImmutableSubject` as `false`. Not tried: writing `useImmutableSubject = true`, which repositories it reaches, and what a template does to a workflow's token.

#### Custom Properties in the Token

```pkl
organizations {
  ["example-org"] {
    customProperties {
      ["tier"] = new CustomProperty { valueType = "single_select"; allowedValues { "production"; "test" } }
    }
    oidcCustomProperties { "tier" }
  }
}
```

[Every repository with a value for the property](https://docs.github.com/en/actions/reference/security/oidc#including-repository-custom-properties-in-oidc-tokens) then has the claim `repo_property_tier` in its tokens, and a trust policy can ask for it. Whoever may change the value decides over the login: see `valuesEditableBy`.

`oidcCustomProperties` is compared when declared, as the group `org_oidc_custom_properties`, and `--fix` adds what is missing. An untouched organization has none.

- **One GitHub has and the config does not name is reported, never removed.** A cloud login that asks for it would fail. An empty list reports all of them.
- **A property needs a definition.** GitHub refuses one without it, and the refusal is reported as FAILED. `--fix` writes [`customProperties`](#custom-property-definitions) first, so both can be new in one run.
- **What the enterprise includes counts as there.** It is not reported as extra, and an export leaves it out.

Adding one, adding it twice, and one without a definition were tried on 2026-12-26; what an enterprise includes was not.

### Cache Limits of an Organization

The most days and gigabytes of [Actions cache](#actions-cache) a repository may allow itself:

```pkl
organizations {
  ["example-org"] {
    actionsCacheLimits {
      maxRetentionDays = 30
      maxSizeGb = 10
    }
  }
}
```

| Setting | GitHub default | Check | Fix |
|---|---|---|---|
| `actionsCacheLimits.maxRetentionDays`: 1 to 365 | `7` | When declared | Yes |
| `actionsCacheLimits.maxSizeGb`: 1 to 10000, for each repository | `10` | When declared | Yes |

The group is `org_actions_cache_limits`. Each field has a request of its own, sent only where the field is declared. An enterprise can set a lower maximum, and then GitHub refuses the fix.

**A higher limit lets repositories spend money**, on what each stores beyond 10 GB. A lower one deletes caches.

**GitHub offers both [only with a payment method on file](https://docs.github.com/en/organizations/managing-organization-settings/disabling-or-limiting-github-actions-for-your-organization#configuring-github-actions-cache-settings-for-your-organization).** An organization on the Free plan answered 404 to reading either on 2026-12-26; whether the plan or the token was the reason, GitHub did not say. drifty reports a declared field there as unavailable with that answer, and [the check goes on](#one-rule-for-all-repositories):

```
org_actions_cache_limits.max_size_gb: want=10 unavailable: HTTP 404 GET /actions/cache/storage-limit on example-org: Not Found
```

An export leaves out GitHub's defaults, and notes a limit it could not read.

Reading and writing a limit was not tried on a real organization; both follow GitHub's REST description. What a lower limit does to a repository that has set a higher one is not documented.

### Copilot in an Organization

```pkl
organizations {
  ["example-org"] {
    copilotCodeReview {
      enabled = true
      defaultReviewEffort = "lite"
    }
    copilotCloudAgent {
      enabledRepositories = "selected"
      selectedRepositories { "example-service" }
    }
    copilotContentExclusion {
      rules {
        ["example-service"] { "/secrets/**" }
        ["*"] { "**/.env" }
      }
    }
  }
}
```

| Setting | On an untouched organization | Group | Check | Fix |
|---|---|---|---|---|
| `copilotCodeReview.enabled`: whether Copilot may review pull requests | not known | `org_copilot_code_review` | When declared | Yes |
| `copilotCodeReview.defaultReviewEffort`: `"lite"`, `"balanced"`, `"max"`, `"adaptive"` or `"inherit"` | `"inherit"`: the enterprise's, else GitHub's | `org_copilot_code_review` | When declared | Yes |
| `copilotCloudAgent.enabledRepositories`: `"all"`, `"selected"` or `"none"` | not known | `org_copilot_cloud_agent` | When declared | Yes |
| `copilotCloudAgent.selectedRepositories` | not known | `org_copilot_cloud_agent` | When declared | Yes |
| `copilotContentExclusion.rules`: the files Copilot must ignore, by repository, or `"*"` for all | presumably none | `org_copilot_content_exclusion` | When declared | Adds, with `allowOverwrite` |
| `copilotContentExclusion.allowOverwrite` | drifty's own, `false` | `org_copilot_content_exclusion` | — | — |

An unset field is neither read nor changed, and each has a request of its own. Where the organization has no Copilot plan, or the token may not read a setting, GitHub's 403 or 404 is reported on that setting and [does not end the check](#one-rule-for-all-repositories). The same goes for a value drifty does not know.

**None of this has been tried on a real organization**, because that takes a Copilot plan. It follows GitHub's REST description.

**`enabled = true` may use AI credits.** It only allows the reviews: a [ruleset](#organization-rulesets) starts them, or somebody requests one.

**A value nobody has set is drift even where GitHub's default agrees**, and `--fix` writes the declared one down, because the default may change:

```
org_copilot_code_review.enabled: want=true got=not set, so true
```

**Once written, `enabled` cannot return to "not set".** GitHub's request takes only `enabled` or `disabled`, and there is none that deletes the value. Removing `enabled` from the config leaves the last value in place.

**`defaultReviewEffort` reaches the repositories without [a `reviewEffort` of their own](#copilot-code-review).** `"balanced"` and `"max"` use more AI credits than `"lite"`. One that GitHub does not offer the organization is reported as unavailable, with GitHub's list. A stored effort GitHub no longer offers reads as `"inherit"`. `"inherit"` takes the organization's own away.

**What the enterprise decides is compared and never written.** GitHub says of each setting whether the organization can change it. If not, one that differs is reported as unavailable, and an export leaves the setting out.

**`copilotCloudAgent` says where Copilot's cloud agent may work**, and `"all"` opens every repository to it. drifty expects the switch and the list to behave as [those of `selfHostedRunners`](#one-rule-for-all-repositories) do: after a switch to `"selected"` the list from the last time applies until the next request. So `--fix` makes the switch only with `selectedRepositories` declared, writes the list right after, and goes back to `"none"` if it came from there and the list fails. GitHub calls this API a preview that may change.

An export leaves out `"all"`, so that a later `--fix` with the file does not open repositories somebody has closed since, and writes the list whole.

**`--fix` writes `copilotContentExclusion` only with `allowOverwrite = true`.** GitHub's request replaces all rules, and deletes what its answer does not show, so drifty cannot say what is lost. Look at the rules on the website first:

- **Comments**, all of them, by GitHub's description.
- **Repeated entries**: where a repository has several, all but the last.
- **Rules with conditions** (`ifAnyMatch`, `ifNoneMatch`), if the answer leaves them out. GitHub takes them, but describes its answer as plain paths only. Whether it shows them is not known.

Copilot then sees the files of the deleted rules. Without `allowOverwrite` a missing rule is reported and left alone:

```
org_copilot_content_exclusion.example-service: missing [/secrets/**] (left alone by --fix: GitHub would delete comments and repeated entries, and rules with conditions if its answer leaves them out, which would show their files to Copilot: look at the rules on the website, then declare allowOverwrite = true)
```

**A rule the config does not name stays.** Dropping it would show its files to Copilot, so it is reported, and `--fix` writes it back with the others. A repository's name and its address are two entries.

**Case does not count in a repository's name**, and `--fix` adds to the entry as GitHub spells it. [An address](https://docs.github.com/en/copilot/how-tos/configure-content-exclusion/exclude-content-from-copilot) may be on a host where case matters, so one that differs from GitHub's only in case is reported and nothing is written. The same goes where GitHub itself has two entries that differ only in case, since it might keep only the last. A config with two such entries does not load.

**What drifty cannot read it does not write over.** No config can declare a rule with conditions; if GitHub's answer has one, drifty reports it and writes nothing. An answer that is no list of rules at all is [an error of the group](#an-answer-drifty-cannot-read). This API is a preview too.

**drifty leaves out two more settings of Copilot that GitHub's API has:**

| Setting | Why not |
|---|---|
| The runner of the code reviews, and whether repositories may choose their own (`/orgs/{org}/copilot/code-review/runner`) | Until somebody saves one, the reviews follow the cloud agent's runner, and GitHub has no request that returns to that. The API does not say whether a runner with the label exists, and none of this could be tried. |
| The plugins a team gets (`/orgs/{org}/teams/{team_slug}/copilot/customizations`) | Its maintainers may edit them too, and the request replaces the whole document without noticing an edit in between, so `--fix` would take away what they assigned. Plugins also bring code from other places. |

### Organization Action Secrets

Drift is detected against the [state file](#state-file) exactly as repository secrets are, with `visibility` and — under `visibility = "selected"` — `selectedRepositories` compared alongside. Config names repositories; the wire carries repository IDs, which drifty resolves from the listing it already performed for that account. A visibility-only change still re-pushes the value: the `PUT` requires `encrypted_value`, so there is no way to move a secret between visibilities without re-sending it.

Values come from `DRIFTY_GITHUB_SECRETS` under `org-<org>-<secret_name>`. The `org-` prefix is what keeps the key from colliding with a repository's `<repo>-<secret_name>` when an organization and a repository share a name — the map is flat and nothing else separates the two.

```json
{
  "org-example-org-NPM_TOKEN": "npm_xxxx"
}
```

Secrets on GitHub that the config does not declare are deleted when drifty pushed them and nothing has changed them since, and reported otherwise, as for repository secrets.

### Organization Action Variables

`OrgVariable` is the org twin of `OrgSecret` with a value: `value`, `visibility` and — under `visibility = "selected"` — `selectedRepositories` are compared, and one request writes all three. No state file is involved. Extra variables are reported and never deleted.

### Organization Secrets and Variables Beside Actions

Neither Dependabot nor a codespace nor Copilot's cloud agent sees the secrets and variables above. What each gets in the organization's repositories is a list of its own:

```pkl
organizations {
  ["example-org"] {
    actionsSecrets { ["NPM_TOKEN"] = new OrgSecret { visibility = "all" } }     // value under "org-example-org-NPM_TOKEN"
    dependabotSecrets { ["NPM_TOKEN"] = new OrgSecret { visibility = "all" } }  // value under "dependabot/org-example-org-NPM_TOKEN"
  }
}
```

| Setting | Who gets it | Group | Works like | Extra ones |
|---|---|---|---|---|
| `dependabotSecrets` | Dependabot's updates and the workflows its pull requests start | `org_dependabot_secrets` | [`actionsSecrets`](#organization-action-secrets) | deleted if drifty pushed them, else reported |
| `codespacesSecrets` | the codespaces of the repositories | `org_codespaces_secrets` | [`actionsSecrets`](#organization-action-secrets) | deleted if drifty pushed them, else reported |
| `agentsSecrets` | Copilot's cloud agent, which [can read most values](#agents-secrets-and-variables) | `org_agents_secrets` | [`actionsSecrets`](#organization-action-secrets) | deleted if drifty pushed them, else reported |
| `agentsVariables` | the same agent, though not in a cloud sandbox | `org_agents_variables` | [`actionsVariables`](#organization-action-variables) | reported |

**Unset is neither read nor changed.** Once declared, even as `{}`, a list is the whole list. To have `--fix` delete the last secret drifty pushed, declare the empty list; taking the declaration out leaves the secret on GitHub.

**Each list stands alone.** A name in one says nothing about another, and each has its own value key and its own section in the [state file](#state-file).

**A list GitHub does not let drifty read is reported, and [the check goes on](#one-rule-for-all-repositories):**

```
org_dependabot_secrets: want=[NPM_TOKEN] unavailable: HTTP 403 GET /dependabot/secrets on example-org: Resource not accessible by personal access token
```

An export writes the names, visibilities and repositories, and a variable's value, of a list that has any, and notes one it could not read.

A list costs one request, and one more for each entry with `visibility = "selected"`.

**On the Free plan private repositories get none of an organization's Actions secrets and variables**, by GitHub's documentation. GitHub still accepts one for a private repository, and `--fix` reports it as FIXED (tried on 2026-12-27 with a secret and a variable of Actions). Whether a workflow there gets them was not tried. Whether the same goes for these lists is open, and drifty cannot tell.

On the Free plan of a new organization, `--fix` created, updated and deleted Dependabot secrets (tried on 2026-12-27). Codespaces secrets answered 404 there, to reading and to writing; whether the plan or the token was the reason, GitHub did not say. The agent's answered 403 "Resource not accessible by personal access token", which says nothing about the plan. drifty follows GitHub's REST description for both, which is the same as for Dependabot's secrets and the variables of Actions.

### Private Repositories Dependabot May Read

Dependabot updates one repository at a time and cannot read another private one, so a dependency that lives there stays as it is. This list opens such repositories to it, in the whole organization:

```pkl
organizations {
  ["example-org"] {
    dependabotRepositoryAccess { "shared-library" }
  }
}
```

**A repository on the list can show its content to people without access to it**: in the pull requests Dependabot opens in the others, for example as release notes and commit titles. `--fix` therefore adds only what the config names.

**An extra one is taken off the list if it is one of the organization's own repositories.** An entry is a name and nothing else, so [the config can bring it back](#what---fix-deletes). Until then Dependabot no longer updates the dependencies that live there.

Unset is neither read nor changed. Once declared, even as `{}`, it is the whole list. All differences go out in one request, and drifty reads the list again afterwards, because GitHub answers without one. A name the organization has no repository for is reported and nothing is written. A repository of another account appears as `owner/name`. drifty has no id to put it on the list with, so an extra one is reported and stays; one already on the list can be declared.

GitHub's description allows entries without a name. drifty reports how many there are, and an export then notes that and leaves the list out.

The group is `org_dependabot_repository_access`, and [a refused read](#one-rule-for-all-repositories) does not end the check. The website's choice between public and internal repositories as the basis is not managed: only Enterprise Cloud has internal ones.

**Reading and writing it were tried in an Enterprise Cloud trial**, on 2026-12-28 and 2026-12-29: an export loaded and checked clean, and `--fix` put a private repository of the organization on the list and took it off again. Not tried: whether Dependabot then reads the repository, a public one, one of another account, and entries without a name. On the Free plan GitHub answered 404 to both on 2026-12-26, and later that day 200 to the reading; it did not say why.

### Private Registries

Logins to private package registries, for Dependabot's updates and code scanning in the organization's repositories. Without them, packages from there are neither updated nor looked into.

```pkl
organizations {
  ["example-org"] {
    privateRegistries {
      ["npm"] = new PrivateRegistry {    // value under "registries/example-org/npm"
        type = "npm_registry"
        url = "https://npm.example.com"
        username = "ci"
      }
      ["maven"] = new PrivateRegistry {  // no value: GitHub logs in with OIDC
        type = "maven_repository"
        url = "https://pkgs.dev.azure.com/example/maven"
        authType = "oidc_azure"
        tenantId = "00000000-0000-0000-0000-000000000000"
        clientId = "11111111-1111-1111-1111-111111111111"
        visibility = "selected"
        selectedRepositories { "backend" }
      }
    }
  }
}
```

`replacesBase = true` makes Dependabot ask this registry alone, without falling back to the public one.

**`type` and `url` together match an entry to a registry on GitHub.** The key in `privateRegistries` is yours: GitHub makes up a name such as `NPM_REGISTRY_SECRET`. It also takes the same type and address twice. drifty reports such doubles, and neither writes nor deletes any of them, since it cannot tell which one is meant. In the config, two entries must differ.

**`--fix` never changes the address of a registry.** GitHub would keep the stored password or token and send it to the new server from then on. Another `url` or `type` in the config is therefore another registry: `--fix` creates it with the value from `DRIFTY_GITHUB_SECRETS`, and then deletes the old one if drifty wrote its password or token, else reports it. Before you change a `url`, make sure that the value may go to the new server.

- **When somebody changes an address on GitHub, the value drifty wrote goes along to that server.** The declared registry is then missing and `--fix` creates it again. The state file has a hash of the type and address drifty wrote for. If a registry has another one now, a check and `--fix` say on every run that its value may have gone there, until you replace the value at its source and delete the registry. If the config declares the new address too, the last run to say so is the `--fix` that writes that entry's own value there. A run without `DRIFTY_GITHUB_SECRETS` also says so where the config has followed the move.
- **An address somebody changes and then changes back goes unnoticed**: drifty only sees that the registry has been changed since.
- `--fix` writes the same value at the declared address in that run, and does not wait for a new one: that server has it anyway, and without it Dependabot could not log in.
- Right before an update or a deletion drifty reads the registry again, and neither writes nor deletes if its address, type or login has changed. If the address changes in between, the failure names the value to replace: it may have gone to the other server.
- **Another `type` at the same `url` sends the value nowhere new**, so drifty says what changed and does not ask you to replace the value. It does not delete the registry either.
- **An answer that gets lost leaves open whether the value arrived.** Before an update drifty therefore records the address it writes for, so that a later move is reported. The next `--fix` writes the value again. A new registry has no name yet that could be recorded, so the failure says that it may be there with the value.
- An address that differs only in the case of the host, the default port or a slash at the end is reported, and nothing is created. Write it as GitHub has it.
- GitHub refuses an address without a scheme, also for a Docker registry, and one with a letter outside ASCII, `{` or `|`. So does the schema, and it refuses `}` too. Write `https://registry.example.com`.
- The schema refuses a `url` with a login in it, like `https://user:password@...`, without showing it, and drifty writes `***` for the login in an address on GitHub, in reports, exports and the [state file](#state-file). A login may hold a `/` or `#`, so an `@` further back counts too, unless it starts a part of the path (`https://host/@scope`) or the host has a dot (`https://pkgs.dev.azure.com/org/_packaging/feed@Local`). `https://jane.doe:1/x@...` therefore passes for an address. **A token in the query part, like `?token=...`, is not recognized**, so it is shown and kept.

#### Logins

| `authType` | Required | Optional |
|---|---|---|
| `token` (default), `username_password` | a value in `DRIFTY_GITHUB_SECRETS` | `username` |
| `oidc_azure` | `tenantId`, `clientId` | `username` |
| `oidc_aws` | `awsRegion`, `accountId`, `roleName`, `domain`, `domainOwner` | `username`, `audience` |
| `oidc_jfrog` | `jfrogOidcProviderName` | `username`, `audience`, `identityMappingName` |
| `oidc_cloudsmith` | `namespace`, `serviceSlug`, `audience` | `username`, `apiHost` |
| `oidc_gcp` | `workloadIdentityProvider` | `username`, `audience`, `serviceAccount` |
| `anonymous` | — | — |

This is what GitHub's description says, and the schema refuses anything else. The description does not say which logins a `type` can have, nor that `username_password` needs a `username`, so drifty leaves that to GitHub. `apiHost = "api.cloudsmith.io"` is the same as leaving it out.

GitHub cannot change the `authType` of a registry, so a different one is reported: delete the registry there, and `--fix` creates it as declared. The same goes for an optional field to be unset on a login without a password or token. A `username` beside a password or token can be removed.

#### Passwords and Tokens

They work like [organization secrets](#organization-action-secrets). GitHub never shows one, so the [state file](#state-file) has `updated_at`, a hash of the value and one of the type and address, under `private_registries`. A registry without that record, one changed outside drifty and a new value in `DRIFTY_GITHUB_SECRETS` are drift. `updated_at` moves with any change to the registry, so every update of `--fix` carries the value. A missing value stops `--fix` before its first request, unless its key is [listed as unknown](#secrets-nobody-has-the-value-of), and none is ever printed.

#### What Else to Know

- **Unset is neither read nor changed.** Once declared, even as `{}`, it is the whole list. An extra registry is deleted only if drifty wrote its password or token and nobody has changed it since. One with any other login is reported, since nothing says who created it.
- **GitHub takes repository ids that do not exist** without a word. drifty looks up every name first, and writes nothing if one is missing. An id on GitHub's list that belongs to no repository the token can see is reported and stays there. If another `url` replaces the registry, the new one does not have that id: drifty names it when it deletes the old one, unless the new one has `visibility = "all"`.
- **GitHub does not check whether a login works.** A registry that drifty reports as FIXED may still refuse it.
- The group is `org_private_registries`, and [a refused read](#one-rule-for-all-repositories) does not end the check. It costs one request, and one more for each registry with `visibility = "selected"`, as the listing leaves out the repositories.
- An export writes GitHub's names as keys. Where a config cannot say what GitHub has, such as doubles, an address with a login in it or without a scheme, a field that does not go with the login or a repository the token cannot see, it notes that and leaves the group unmanaged.

On 2026-12-26 GitHub's side of this was tried on a new organization on the Free plan, with made-up values: creating, reading, changing and deleting a Maven repository with a token, creating one with `oidc_azure`, and removing a `username`. GitHub keeps an address exactly as it was sent, whatever its case, port, slashes or escapes. `--fix` created an npm registry with a token and a Maven one with `oidc_azure`, and on 2026-12-27 changed the second. **Not tried on a real organization**: a `--fix` that changes or deletes a registry with a password or token, the other types and logins, and whether any login works.

### Organization Webhooks

The same `Webhook` class as [repository webhooks](#webhooks), keyed the same way, with the secret under `org-<org>-webhook-<name>` and the state under the organization's `webhook_secrets`. Extra hooks are deleted by `--fix`, and reported with what they were.

### Custom Property Definitions

```pkl
customProperties {
  ["tier"] = new CustomProperty {
    valueType = "single_select"
    required = true
    defaultValue = "silver"
    allowedValues { "gold"; "silver" }
  }
  ["tags"] = new CustomProperty { valueType = "multi_select"; allowedValues { "java"; "cli" } }
}
```

| Setting | GitHub default | Check | Fix |
|---|---|---|---|
| `valueType` | — | Yes | Yes |
| `required` | `false` | Yes | Yes |
| `defaultValue` / `defaultValues` (multi_select) | unset | Yes | Yes |
| `description` | unset | Yes | Yes |
| `allowedValues` | `[]` | Yes | Yes |
| `valuesEditableBy` | `"org_actors"` | Yes | Yes |
| `regex` (string properties only) | unset | Yes | Yes |
| `requireExplicitValues` | `false` | When declared | Yes |

`requireExplicitValues` makes everybody who sets values, creates a repository or transfers one give a value. A repository without one still inherits the default. GitHub takes it only on a `required` property, and `required` only with a default value, so the schema refuses either without the other. To make a property optional that has it on GitHub, declare `requireExplicitValues = false` too. GitHub refuses the change otherwise, so drifty then sends nothing for the property and reports what to declare. An export writes it where it is on.

One PUT per drifted property, with the whole definition. The PUT resets a field it does not carry (tried on 2026-12-26), so an undeclared `requireExplicitValues` goes back as GitHub has it. Definitions whose `source_type` is `enterprise` are not the organization's to change and are dropped before comparing. Extra definitions are reported and never deleted: deleting one discards its value on every repository in the organization.

Where the config no longer has an allowed value that GitHub has, the report names the value but not the repositories that use it, and what GitHub then does with theirs was not tried.

### Organization Rulesets

`OrgRuleset` extends `Ruleset`: every rule and condition the [repository group](#repository-rulesets) handles, plus the repository conditions only an organization ruleset has.

| Condition | Check | Fix |
|---|---|---|
| `repositories` | Yes | Yes |
| `repositoryNameInclude` / `repositoryNameExclude` | Yes | Yes |
| `repositoryNameProtected` (keeps the covered repositories from being renamed) | Yes | Yes |
| `repositoryPropertyInclude` / `repositoryPropertyExclude` | Yes | Yes |

**Not everything a repository ruleset takes works in an organization's** (tried on 2026-12-28):

| In the config | What GitHub does |
|---|---|
| `mergeQueue`, `codeCoverage`, `licenseComplianceScanning` | Refuses the ruleset |
| `codeQualitySeverity`, `copilotCodeReview` | Accepts them, although its description does not list the first |
| A bypass actor of type `User` | Refuses the ruleset |
| `workflows` without `ref` | Refuses the ruleset, even if the file is on the default branch. `ref = "refs/heads/main"` was accepted |
| `pullRequest.restrictReviewDismissals` | [Drops it without a word](#repository-rulesets) |
| `target = "push"` for `~ALL` | Accepts it and leaves out the public repositories without a word |

A refusal is FAILED with GitHub's message, and nothing of that ruleset is written.

Organization rulesets are read over REST alone. GitHub shows there also rules that no config can declare, such as `repository_delete`, and drifty leaves such a ruleset alone (tried on 2026-12-28). It also shows two things its description does not name, both made on the website on 2026-12-28: the rule "Require secret scanning alerts are resolved" and an enterprise owner on the bypass list. drifty never updates a ruleset with that rule, never writes a bypass list with that owner, and deletes neither ruleset as an extra one. An enterprise team or role was not tried. If GitHub leaves one out of its answer, drifty cannot report it, an update may remove it, and `--fix` deletes an extra ruleset together with it.

**The config has to say which repositories a ruleset covers.** For every one, write `repositoryNameInclude { "~ALL" }`. One that says nothing is refused when the config is read, and so is one that mixes the ways to pick them: GitHub takes names, or selected repositories, or properties. With a property, leave `~ALL` out. With `repositoryPropertyExclude` alone, every repository without the property is covered. drifty used to send an empty list of names and called it "every repository", but GitHub covers none with it, nor with empty lists of properties; an empty list of selected repositories it refuses (tried on 2026-12-28). drifty does not add `~ALL` by itself, because that could switch the rules on for every repository at once.

`repositories` is what GitHub's page calls "Only selected repositories":

```pkl
rulesets {
  ["releases"] = new OrgRuleset {
    includePatterns { "~DEFAULT_BRANCH" }
    repositories { "api"; "web" }
    noForcePushes = true
  }
}
```

GitHub stores the ids of these repositories, and drifty translates them. A declared name GitHub does not list fails the whole create or update, since the ruleset would cover fewer repositories than the config asks for.

**In `repositoryNameInclude` and `repositoryNameExclude` case matters**, unlike in `repositories`. GitHub takes `Api` for a repository called `api`, without a word, and then covers or excludes nothing with it (tried on 2026-12-28). So a name or pattern that matches a repository only in another case is reported, as in `org_rulesets.releases.repository_name: case matters here, and in this one GitHub matches no repository: Api`, and `--fix` writes nothing of that ruleset (FAILED). One that matches no repository in any case is written, since it may be for repositories still to come. An undeclared ruleset with such a name is left alone, and an export leaves it out with a note.

**A ruleset whose repositories drifty cannot name** is reported, as in `org_rulesets.releases.repository_condition: nothing of this ruleset is written, because it covers repositories that are deleted or not visible to drifty's token, by id [99]`, followed by what to do. `--fix` never updates such a ruleset and never deletes it as an extra one. The line stays [LEFT ALONE](#left-alone-or-failed), and the exit code 1, until somebody acts:

- **A deleted repository**: take it out of the ruleset on GitHub, whose settings page does not show it. Saving without a change leaves the id in. Open the list of selected repositories, select the remaining ones anew, and save: that takes it out. GitHub keeps its id, and until it is gone refuses every update that changes anything, with 422 `repository selected does not exist or is not in this organization`. The API accepts the list without the id, or names instead of ids, and a removed id cannot be put back (all tried on 2026-12-28).
- **A repository hidden from the token**: first add it to this ruleset's `repositories` in the config, then give the token access. In between, the ruleset is FAILED with `no repository ...` and nothing is sent. The other way round, the next `--fix` takes the repository out of the ruleset. If the config picks this ruleset's repositories by name or property, make sure first that these cover it.

drifty cannot tell the two apart, and what GitHub answers to an update with the id of a hidden one was not tried. So it never takes an id out by itself: a hidden repository would lose its protection.

While a declared ruleset is only reported, the undeclared ones stay, since one of them may be all that protects these repositories. An export leaves it out with a note, and `org_rulesets` unmanaged. The same goes for a ruleset GitHub answers without any condition drifty knows. An empty list of selected repositories, names or properties, or two kinds of condition at once, cannot be declared: an extra ruleset with one is left alone and an export leaves it out, while a declared one is updated.

On 2026-12-28 `--fix` was tried on a real organization: creating, updating and deleting rulesets with each way to pick repositories, changing from one way to another, which leaves nothing of the old one, and renaming a selected repository, which stays covered. Not tried: a push against such a ruleset, a token that may not see the bypass list, and more than 100 rulesets.

**On the Free plan an organization has no rulesets.** GitHub refuses even to list them, with `Upgrade to GitHub Team to enable this feature.` (tried on 2026-12-26). A config that declares none then matches, and an export says so in a note. A declared one is reported as `unavailable` with GitHub's reason, and `--fix` sends nothing. Any other refusal, such as one over the token's rights or a rate limit, is an error as before.

Rulesets whose `source_type` is `Enterprise` are dropped before comparing, on the organization side as on the repository side. Other extra rulesets are deleted by `--fix`, with the [same exceptions](#extra-rulesets) as a repository's and those whose repositories drifty cannot name or no config can declare.

An organization ruleset takes every target a repository ruleset does plus `repository`. Neither a `push` nor a `repository` ruleset has refs to condition on, so the ref-name condition is left out of the request for both and the schema refuses ref patterns on them; the repository conditions above still say which repositories they cover. The `repository` target is the schema's to refuse on a repository ruleset, since only an organization has one.

### Code Security Configurations

```pkl
codeSecurityConfigurations {
  ["baseline"] = new CodeSecurityConfiguration {
    advancedSecurity = "enabled"
    secretScanning = "enabled"
    secretScanningPushProtection = "enabled"
    defaultForNewRepos = "all"
    repositories { "example-service" }
  }
}
```

Defaults are GitHub's POST defaults, except for secret scanning (below), so a configuration created on GitHub with only a name reports no drift. Every one of the thirteen `enabled`/`disabled`/`not_set` toggles with a default, the description and the enforcement are compared; only configurations whose `target_type` is `organization` are, since the settings of the [ones GitHub provides](#githubs-own-configurations) are not the organization's to change. `dependabotReachability` is compared and sent only when the config sets it: GitHub returns and accepts it only for an organization with access to reachability analysis, and answers null everywhere else. Three writes, each its own fix so a rejected one is not reported as having failed the others: the settings go to a PATCH (a POST for a missing configuration), `defaultForNewRepos` to `PUT .../{id}/defaults` ([in an order](#githubs-own-configurations) that leaves no new repository without a default), and missing attachments to `POST .../{id}/attach` with `scope = selected`. Repositories attached outside the config are reported and left attached, unless the config lists them in another configuration: attaching them there takes them out of this one. A repository that [declares a switch on](#a-code-security-configuration-decides) that the configuration has off is not attached. Extra configurations are reported and never deleted.

**`secretScanning` and `secretScanningPushProtection` are unset by default**, and then neither compared nor changed. Their default used to be GitHub's `"disabled"`, so attaching a repository to a configuration that did not mention them switched them off. A new configuration with `advancedSecurity = "enabled"` is now sent `"not_set"`, which leaves them to each repository, where [the default is on](#security-settings); without Advanced Security they have to be declared (below). An update sends an undeclared one back as GitHub has it. An export writes each where it isn't `"not_set"`. Tried on 2026-12-27 with a public repository, enforced and not: GitHub takes `"not_set"` beside Advanced Security, attaching leaves the repository's switches alone, and switching them on in the repository afterwards works and does not end the attachment.

**`codeScanningDelegatedAlertDismissal` and `secretScanningDelegatedAlertDismissal` are unset by default**, and then neither compared nor changed. They say whether somebody else has to approve the dismissal of an alert. Their default used to be `"not_set"`, while GitHub picks `"disabled"` for a new configuration (tried on 2026-12-26), so one created on GitHub drifted, and `--fix` lifted the protection where somebody had enabled it. An update sends an undeclared one back as GitHub has it. An export writes each where it isn't `"disabled"`.

**`secretScanningExtendedMetadata` is unset by default too**, with the same consequences. GitHub then shows details about a leaked secret, such as whose it is. A new configuration has it `"disabled"`, and GitHub refuses it without `secretScanningValidityChecks` (tried on 2026-12-26), as the schema does.

**The `secretScanning...` switches need `advancedSecurity`.** GitHub refuses a configuration that enables one of them while `advancedSecurity` is `"disabled"`: `GitHub advanced security must be enabled when any GHAS feature is set to enabled`. This was tried on 2026-12-26 with `secret_scanning` and `secret_scanning_extended_metadata`; for the other six it follows from the message. The schema refuses such a config, naming the switches, instead of choosing `"enabled"` by itself, because Advanced Security costs money on private repositories. Nobody has tried whether `"secret_protection"` is enough where the plan offers it, or whether code scanning needs Advanced Security too, so the schema lets both through. A configuration GitHub has in the refused state is left out of an export with a note, and so is one with `secretScanningExtendedMetadata` but without validity checks. The group then stays unmanaged.

**Without `advancedSecurity` the scanning has to be declared `"disabled"`.** GitHub then accepts `secret_scanning` and `secret_scanning_push_protection` only as `"disabled"`: `"not_set"` is refused like `"enabled"`, for a new configuration and for a change, with a 422 and the message above (tried on 2026-12-27). A configuration that says nothing about them, or `"not_set"`, can therefore be written only if GitHub has both as `"disabled"` already. Otherwise drifty sends nothing for it, attaches nothing to it and does not make it a default. A check and `--fix` say the same:

```
org_code_security_configurations.baseline: not created, since GitHub accepts secret scanning only as "disabled" without Advanced Security. Declare secretScanning = "disabled" and secretScanningPushProtection = "disabled", which switches it off in the attached repositories, or advancedSecurity = "enabled", which costs money on private ones
```

drifty does not choose `"disabled"` by itself, since that switches off a protection nobody mentioned. The same goes for the other `secretScanning…` switches the config leaves out while GitHub has them `"enabled"`. `advancedSecurity = "code_security"` is treated like `"disabled"`: GitHub refused it with the same message beside scanning that was `"enabled"` or `"not_set"`, but on the Free plan, where it is not available. `"secret_protection"` is not available there either, and drifty sends it.

Three option sub-objects are managed only when the config sets them, so a configuration that leaves them out reports no drift for them and the PATCH omits them:

```pkl
codeScanningDefaultSetupOptions { runnerType = "labeled"; runnerLabel = "gpu" }
codeScanningOptions { allowAdvanced = true }
secretScanningDelegatedBypassOptions {
  reviewers { new { reviewerId = 5; reviewerType = "TEAM"; mode = "ALWAYS" } }
}
```

| Option | Check | Fix |
|---|---|---|
| `codeScanningDefaultSetupOptions.runnerType` (`standard`, `labeled`, `not_set`) | Yes | Yes |
| `codeScanningDefaultSetupOptions.runnerLabel` | Yes | Yes |
| `codeScanningOptions.allowAdvanced` | Yes | Yes |
| `secretScanningDelegatedBypassOptions.reviewers` (id, `TEAM`/`ROLE`, `ALWAYS`/`EXEMPT`) | Yes | Yes |

A runner label is required exactly when the runner type is `labeled`, and the schema says so. GitHub answers a configuration with no runner chosen as a null options object or as `not_set` with a null label; both read as `not_set`. `codeScanningOptions.allowAdvanced` decides whether repositories running their own code scanning workflow may stay attached to a configuration that enables default setup; GitHub omits the object, or answers the field within it as null, on a configuration that never set it. A reviewer GitHub returns without a `mode` predates the field and reads as `ALWAYS`, the schema's default. An empty `reviewers` listing wants none and clears them. An export writes one where GitHub answers with an empty list, so that a reviewer added later is reported, and leaves the option out where GitHub answers with no options object. Whether GitHub answers with an empty list once the last reviewer is gone has not been tried.

`dependency_graph_autosubmit_action_options` is not one of the three. GitHub returns it on every configuration — including the ones it provides itself, which never set it — so its one field is a plain setting rather than a nullable object:

| Setting | GitHub default | Check | Fix |
|---|---|---|---|
| `dependencyGraphAutosubmitLabeledRunners` | `false` | Yes | Yes |

It is compared on every configuration and always sent, the way the toggles are. `code_security` and `secret_protection` are not managed, since the POST and PATCH accept them but `GET` returns neither, which would make them write-only and unverifiable. `advancedSecurity` covers most of the split with its values `code_security` and `secret_protection`, but not all: the separate fields also take `not_set`, and GitHub's description calls the two values deprecated in their favor.

#### GitHub's Own Configurations

GitHub gives every organization a configuration it maintains itself, currently one named "GitHub recommended". Nothing can be changed about it, but it can be the default for new repositories, and repositories can be attached to it:

```pkl
githubCodeSecurityConfigurations {
  ["GitHub recommended"] = new GitHubCodeSecurityConfiguration {
    defaultForNewRepos = "public"
    repositories { "example-service" }
  }
}
```

| Setting | Check | Fix |
|---|---|---|
| `defaultForNewRepos` (`none`, `public`, `private_and_internal`, `all`) | When declared | Yes (`PUT .../{id}/defaults`) |
| `repositories` | When declared | Missing ones are attached (`POST .../{id}/attach`), others are reported and stay attached |

**It may cost money.** "GitHub recommended" switches Advanced Security on, which a private repository needs licenses for. By GitHub's description, without enough of them only the free features are switched on, which drifty does not notice.

**Attaching replaces.** The repository gets GitHub's settings and leaves the configuration it was in, so the schema refuses one that is listed both here and in `codeSecurityConfigurations`. What its entry in `repositories` does not declare is then [the configuration's to decide](#a-code-security-configuration-decides).

**A name GitHub does not provide is reported**, with the names it does. The configuration may have been renamed or withdrawn, and drifty can neither create nor delete one. A configuration nobody declared is not reported. An export writes those the organization uses, for either purpose. If GitHub refuses to list their repositories, it leaves out `githubCodeSecurityConfigurations` with a note and keeps the organization's own. A repository GitHub lists under both kinds of configuration is left out of both with a note, and the group stays unmanaged. An enterprise's configurations are left out altogether.

**Each kind of new repository has one default**, GitHub's configurations and the organization's own taken together. The schema refuses a config in which two `defaultForNewRepos` cover the same kind, such as `"all"` and `"public"`, since GitHub would keep only the one set last.

**No kind of new repository is without a default while `--fix` changes them.** GitHub keeps one default per kind (public, private and internal) and takes the kind from the configuration that had it when another one gets it (tried on 2026-12-26). `--fix` therefore first sets the configurations that gain a kind, here as in `codeSecurityConfigurations`. One that also loses a kind keeps it in that request: to swap `"public"` and `"private_and_internal"`, the first becomes `"all"`, and GitHub narrows it when the second gets its kind. What no other configuration is to have is taken away last. If a new default is refused, the old one stays for that kind and is reported as unfixed. The same happens if GitHub refuses the new default's settings: it does not become the default, since new repositories would get the settings it had before. For the same reason no repository is attached to a configuration whose settings GitHub refuses; the missing ones are reported as unfixed.

Setting defaults, one after the other and in every combination of GitHub's configuration and the organization's own, was tried on 2026-12-26. So was listing the repositories attached to GitHub's configuration, which the Free plan allows (there were none). Not tried on a real organization: attaching repositories to it.

### Push Protection Patterns

Push protection refuses a push that contains a secret. Which kinds of secret it blocks can be decided per kind:

```pkl
pushProtectionPatterns {
  provider { ["GITHUB_PERSONAL_ACCESS_TOKEN"] = "enabled" }
  custom { ["cp_2"] = "enabled" }
}
```

| Setting | Values | Check | Fix |
|---|---|---|---|
| `provider`: GitHub's patterns, keyed by `token_type` | `"not-set"`, `"disabled"`, `"enabled"` | When declared | Yes |
| `custom`: the organization's own, keyed by `token_type` | `"disabled"`, `"enabled"` | When declared | Yes, with a version |

**GitHub's patterns were tried in an Enterprise Cloud trial**, on 2026-12-28 and 2026-12-29: an export loaded and checked clean, and `--fix` switched two of them on, one off and both back to `"not-set"`. Not tried: custom patterns, for which drifty follows GitHub's description, an enterprise's setting, and whether a push is then really blocked. On the Free plan GitHub answers `Feature not available in this organization.` (tried on 2026-12-26).

**A kind the config does not list is neither compared nor changed.** `"disabled"` loosens the protection: such a secret can then be pushed. `"not-set"` leaves the decision to the enterprise or, without one, to GitHub's default for the kind. A custom pattern that was switched can't go back to `"not-set"`.

**What somebody else changes in the meantime is not overwritten.** GitHub gives this setting a new version with every change, an opaque text, and drifty sends the one it read. GitHub answers an outdated one with 409 and changes nothing (tried on 2026-12-29), `--fix` reports that, and the next run starts from the new state. An organization that has never switched a pattern has an empty version. Once there is one it cannot be emptied again, even with every pattern back at `"not-set"`.

**All kinds go out in one request, along with the ones the organization has decided on.** GitHub keeps a pattern of its own that a request leaves out (tried on 2026-12-29), but does not say so, and for a custom one it was not tried. drifty reads the patterns again, and the fix fails if another kind has changed.

**Without the plan a declared kind is reported as `unavailable`** and `--fix` sends nothing. So is any other 404, which can also mean that the token may not see the setting. [Any other refused read](#one-rule-for-all-repositories), such as a 403 over the token's rights, is reported on the declared kinds in the same way, and the check goes on. A kind GitHub does not list is reported and not sent, and so is a custom pattern without a version: it may not be published. drifty does not create custom patterns, because the API cannot publish them.

An export writes the kinds that are switched and differ from GitHub's default for them. Where it cannot read them it says so in a note and leaves the group managed, since nothing is declared.

### Teams

```pkl
teams {
  ["core"] = new Team {
    description = "Owns the services"
    maintainers { "octocat" }
    members { "hubot" }
  }
}
```

Teams are matched by slug, and `name`, `description`, `privacy`, `notificationSetting` and `parent` are compared and written. `parent` names a slug and is written as the id GitHub wants, resolved from the listing drifty already read. Teams the config does not declare are reported and left in place. Team repository access is managed from the repository side by `teamPermissions`.

**An unset `name` is neither compared nor changed**, so `["platform-team"]` may stand for a team called "Platform Team". A team `--fix` creates then gets the key as its name. An export always writes the name, so that a later change is reported. GitHub derives the slug from the name, so a `name` with another slug than the key makes a team that the next run reports missing under its key. GitHub keeps a name its PATCH leaves out (tried on 2026-12-27).

**An unset `privacy` is neither compared nor changed**, so `--fix` shows a secret team to nobody new. An export writes `"secret"` only. For a team `--fix` creates, GitHub then chooses `secret`, or `closed` under a parent. drifty asks for `closed` where another declared team names the new one as its parent, because GitHub refuses a secret parent with a 422 (tried on 2026-12-26). The schema refuses `"secret"` for a team that has a parent or is one.

GitHub shows a team with a parent or a child to every member of the organization. Where setting a `parent` would do that to a secret team, the parent is reported and not written until the config declares `privacy = "closed"` for that team. Whether GitHub would refuse to attach a child to a secret team by itself has not been tried.

`--fix` creates a parent before its children, whatever their order in the config.

**A new `parent` gives the team's people everything the parent has**, its repositories and its [organization roles](#organization-roles), undeclared members included. drifty sets it all the same, and the FIXED line of `parent` names those the run reports as undeclared, in the team or in one below it: whom the entry of their team does not name, and, with or without an entry, whoever is missing from [`members`](#organization-members).

**`members` and `maintainers` are the team's direct members.** On GitHub a parent team also lists everybody in its child teams, and in theirs. drifty leaves them out of the check, of an export and of `--fix`, so that somebody who leaves the child team loses the parent team too.

A declared login that is only in a child team is reported and not written, because an older export, made before drifty told a child team's people apart, lists such people under the parent team, and `--fix` would give them that team for good. There are two ways out:

- take them out of the parent team's entry, or
- if they are meant to belong to it, add them to the parent team on GitHub once. After that the entry matches.

Don't leave the entry as it is: once somebody leaves the child team, drifty takes them for an ordinary missing member, and `--fix` adds them to the parent team directly.

GraphQL answers with the direct members and their roles (`membership: IMMEDIATE`) and with those of the child teams (`CHILD_TEAM`), in one request per team, and one more for every further hundred in the longer list. That the two are kept apart was tried on 2026-12-26. The REST listing has a field for it, `inherited`, but GitHub promises it only "when the feature is enabled for the organization". Where GitHub does not say who is a direct member, the read fails, and nothing of the organization is written.

**GitHub makes every owner of the organization a maintainer** of the teams they are in, whatever role `--fix` sends. An owner therefore matches in either list. For anybody else the role counts: a declared member who is a maintainer is reported as `want=member got=maintainer`, and `--fix` changes the role. The owners come from the listing `org_members` reads too, so a check that manages teams alone sends one request more. The schema refuses a login in both lists. GitHub answers 200 to an owner set to `member` and keeps `maintainer` (tried on 2026-12-26).

**Whoever creates a team becomes its maintainer on GitHub.** With `--fix` that is the owner of the token. If the config does not list them, drifty takes them out again right after creating the team: nobody else gave them that access, and left there they would be reported on every later run. If they are no owner of the organization, they stay, because without the role they could no longer change the team. The run then reports the team as FAILED, though it exists, with who to declare. The same goes if GitHub refuses the removal. Creating a team therefore costs `GET /user` and `DELETE .../memberships/{username}` too. GitHub adds the creator to a child team too, and accepts the removal (tried on 2026-12-26). For an app's installation token, which has no user, drifty expects no maintainer; that has not been tried.

A missing login gets one `PUT .../memberships/{username}`. For somebody outside the organization this is an invitation. Until they accept it no list names them, so every check reports them as missing and every `--fix` sends the PUT again. Members on GitHub that the config does not list are reported and left in place.

### Organization Members

```pkl
members { ["octocat"] = "admin"; ["hubot"] = "member" }
```

Two listings, `?role=admin` and `?role=member`, give every member's role without a request per user. A login missing from both is reported missing and fixed with `PUT /orgs/{org}/memberships/{login}`, which invites the user; a pending invitation is in neither listing, so the entry stays missing until they accept. Extras are reported and never removed. Until they are declared, their teams get no [organization role](#organization-roles).

### Organization Roles

Who has a role in the organization, such as security manager. After an owner's, these are the widest rights there are:

```pkl
organizations {
  ["example-org"] {
    organizationRoles {
      ["security_manager"] { teams { "security" } }
      ["all_repo_read"] { teams { "support" }; users { "octocat" } }
    }
  }
}
```

The key is the role's name as GitHub's API spells it. On 2026-12-26 an organization on the Free plan had `all_repo_read`, `all_repo_triage`, `all_repo_write`, `all_repo_moderate`, `all_repo_maintain`, `all_repo_admin`, `app_manager`, `ci_cd_admin`, `open_source_license_manager` and `security_manager`. Roles an Enterprise Cloud organization has defined count too; what a role allows is not drifty's business.

The group is `org_roles`. Unset, nothing is read or changed. Once `organizationRoles` is declared, even as `new {}`:

- **Whoever has a role the config does not give them is reported**, in every role GitHub has and not only in those named. `--fix` takes no role away.
- **A missing one is given by `--fix`.** Nothing is given while the config names a role GitHub does not have, or a missing team the organization does not have: a role under a wrong name may go to the wrong people. The same holds for a name two roles have; then the holders of both are reported, declared or not, with the role's id beside its name. Whether GitHub allows two of one name was not tried. A login GitHub refuses, for example because it is no member yet, does not cost the others theirs.
- **A team waits for its role while it has undeclared people.** The members of its child teams, and of theirs, get the role too, so `--fix` looks at the team and every team below it, as far as they have an entry under [`teams`](#teams). A direct member of such a team is declared if its entry, that of a team below it, or one from there up to the team with the role names them as member or maintainer: whoever the entry of the team with the role names is to have it anyway. An entry below that team counts only if its `parent` is the team it is under on GitHub, and so on up to the team with the role. Otherwise the move may fail or be only reported, and people declared for another place would have the role. While anybody else is there, `--fix` reports the role with their name and team: it would hand the widest rights after an owner's to people the config does not name. The next run gives it once they have left or are declared.
  - What counts is who is in the team after the same run has fixed the teams. An undeclared creator does not keep a new team waiting: drifty [takes them out again](#teams). Where they stay, because they are no owner of the organization or GitHub refuses the removal, the team waits.
  - Somebody the same run reports as an undeclared [member of the organization](#organization-members) holds the role back in any of these teams, with or without an entry, and even if a team's entry names them. Where `members` is left out or empty, that is every member of the organization. The reason says that they are missing from `members`; declare them there, or leave `org_members` out through `managed`, and they no longer hold it back for that. If `managed` leaves out `org_teams`, a check cannot see them and lists the role as missing; `--fix` looks at the teams before it gives the role.
  - Anybody else in a team without an entry does not hold the role back, and gets it with everybody else. drifty may report the team, but not who is in it, so the role would wait for people no run names. To have them checked, give the team an entry or manage `org_members`.
- **Only a role held directly counts.** The members of a team with a role have it too, and GitHub marks them as `indirect`; drifty leaves them to the team. A child team inherits its parent's role in the same way and is not reported either. So a `parent` that `--fix` sets under [`teams`](#teams) passes on the roles the parent already has, to undeclared members of the child team as well: nothing holds that back, but the FIXED line of `parent` names them. One declared under `users` as well is given the role directly, and GitHub's description calls that `mixed`.

Reading costs a request for the roles and two for each, 21 on the Free plan. An export writes the roles somebody has. Where two share a name, it writes neither, and a note says so.

Reading the roles, giving one to a team and what its members look like then were tried on 2026-12-26. Giving one to a person was not, nor was `mixed`; both follow GitHub's REST description.

### Pull Request Limit of an Organization

How many pull requests somebody without write access may have open in the organization's public repositories:

```pkl
organizations {
  ["example-org"] {
    pullRequestLimit {
      enabled = true
      maxOpenPullRequests = 5
      includeDrafts = true
    }
  }
}
```

| Setting | GitHub default | Check | Fix |
|---|---|---|---|
| `pullRequestLimit.enabled` | `false` | When declared | Yes |
| `pullRequestLimit.maxOpenPullRequests`: 1 to 1000 | `1`, without effect while the limit is off | When declared, unless `enabled = false` is too | Yes |
| `pullRequestLimit.includeDrafts` | `false` | When declared, unless `enabled = false` is too | Yes |

The group is `org_pull_request_limit`. The fields work as [a repository's](#pull-request-limit), and `enabled = true` needs `maxOpenPullRequests` here too. A repository's own limit takes precedence, and only a repository has a list of people who may have more. drifty handles the organization first, so somebody whom the same run adds to such a list meets a new limit for a moment.

**Whether the number is for each repository or for all together is unclear.** GitHub's REST description counts across all public repositories of the organization, its help page in each. The first is stricter: 5 are few for a helper in many repositories.

Reading and writing the limit, and that a repository then shows it, was tried on a new organization on the Free plan on 2026-12-26. Whether it stops anybody was not.

### Issue Types

What an issue in the organization's repositories can be:

```pkl
organizations {
  ["example-org"] {
    issueTypes {
      ["Task"] {}
      ["Bug"] { description = "Something is broken" }
      ["Feature"] { enabled = false }
      ["Incident"] { color = "orange" }
    }
  }
}
```

| Setting | On a new type | Check | Fix |
|---|---|---|---|
| `color`: gray, blue, green, yellow, orange, red, pink or purple | `"gray"` | When declared | Yes |
| `description` | none | When declared; `""` removes it | Yes |
| `enabled` | `true` | When declared | Yes |

The group is `org_issue_types`. Unset, nothing is read or changed. The key is the name. GitHub refuses a second type whose name differs only in case, so drifty matches names in any case and corrects the spelling, which keeps the type on its issues.

**A type the config does not name is reported and never deleted**, because its issues would lose it. A new organization has `Task`, `Bug` and `Feature`, so a config that declares only its own type reports those three. `["Task"] {}` accepts one as it is, and `enabled = false` switches it off.

**A type cannot be renamed in the config, except for its case.** Under a new key, `--fix` creates a new type, and the old one stays on its issues and is reported as extra. Rename it on GitHub first, then in the config.

GitHub's update resets what it does not carry, so a fix sends an undeclared field as GitHub has it, and a refused request is not retried field by field. An organization can have at most 25 types.

An export leaves out the three of a new organization while all are unchanged, and otherwise writes every type.

Reading, creating and updating a type, its reset fields and the refused second name were tried on 2026-12-26. Renaming one, and that it stays on its issues then, was not.

### Issue Fields

What people can fill in on an issue besides its text, such as a priority or a date:

```pkl
organizations {
  ["example-org"] {
    issueFields {
      ["Priority"] { dataType = "single_select" }
      ["Severity"] {
        dataType = "single_select"
        description = "How much is broken"
        options {
          new { name = "Outage"; color = "red" }
          new { name = "Annoyance"; color = "yellow" }
        }
      }
      ["Due"] { dataType = "date"; visibility = "restricted" }
    }
  }
}
```

| Setting | On a new field | Check | Fix |
|---|---|---|---|
| `dataType`: text, number, date, single_select or multi_select | required | Yes | **No**, GitHub cannot change it |
| `description` | none | When declared; `""` removes it | Yes |
| `visibility`: restricted or all | restricted | When declared | Yes |
| `options`, in their order | required for the two selects | When declared | Adds, changes and reorders, never deletes |
| `options[].color`: the colors of an [issue type](#issue-types) | `"gray"` | When declared | Yes |
| `options[].description` | none | When declared; `""` removes it | Yes |

The group is `org_issue_fields`. Unset, nothing is read or changed. The key is the name.

**`visibility = "all"` shows the field and its values to everybody who can see the issue**, in a public repository to the public. drifty sets it only where the config says so.

**`--fix` never deletes a field or an option**, because the values on the issues would go with it:

| What GitHub has | What drifty does |
|---|---|
| A field the config does not name | Reports it. `["Effort"] { dataType = "single_select" }` accepts one as it is. |
| An option the config does not list | Reports it and keeps it, in its place. Every update sends it along. |
| A field of another type than declared | Reports the type and changes nothing else about the field. |

**A field or an option cannot be renamed in the config, except for its case.** Under a new name, `--fix` creates a new one. The old one stays on its issues and is reported as extra. Rename it on GitHub first, then in the config.

GitHub's update replaces all options of a field at once. One left out is deleted, and its value disappears from the issues; one sent without its id is refused. So `--fix`:

- reads the field again right before the update, which then carries every option GitHub has, with its id, color and description, where the config does not say otherwise. Only an option somebody adds in the instant between the two requests could be lost;
- leaves the options out of the request if none of them has to change;
- reports the update as FAILED if GitHub's answer lacks an option, has one under another id, or has the options in another order than declared.

A new organization has `Priority`, `Effort`, `Start date` and `Target date`, so a config that declares only its own field reports those four. An export leaves them out while all are unchanged, and otherwise writes every field. An organization can have 25 fields and a field 100 options; more do not load. Fields the config does not name count too, and beyond 25 GitHub refuses each new one, which `--fix` reports as FAILED.

**GitHub refuses what drifty does not check before**: a field name over 25 characters, an option name over 50, a description of either over 100, and two names that differ only in case, for fields and for the options of one field. `--fix` then says FAILED with GitHub's reason.

**Which issue types show a field is not managed.** GitHub calls this pinning, and its API shows it but cannot change it. A new field may therefore have to be pinned on the website before it appears beside an issue.

Reading, creating and updating fields was tried on a real organization on the Free plan on 2026-12-27: the ids of the options and the values set on an issue survive drifty's updates. Not tried: changing the options of GitHub's own four fields (only the description of `Start date` was changed), a field with more than 100 options, and an option somebody adds between drifty's reading and its write.

### Budgets

What the organization may spend in a month:

```pkl
organizations {
  ["example-org"] {
    budgets {
      new { product = "actions"; amount = 50; stopsUsage = true }
      new {
        sku = "actions_linux"
        scope = "repository"
        repository = "example-service"
        amount = 20
        stopsUsage = false
        alerts = true
        alertRecipients { "octocat" }
      }
    }
  }
}
```

| Setting | Check | Fix |
|---|---|---|
| `product`, such as `actions` or `ai_credits`, or `sku`, such as `actions_linux` | identifies the budget | on a new one |
| `scope`: `organization`, `repository` with a `repository`, `user` with a `user`, or `multi_user_customer`, a limit for every user | identifies the budget | on a new one |
| `amount`, in dollars or licenses | Yes | Yes |
| `stopsUsage` | Yes | Yes |
| `alerts`, `alertRecipients` | When declared | Yes |

The group is `org_budgets`. Unset, nothing is read or changed.

- **A wrong budget costs money or stops work.** Where `stopsUsage` is on, workflows stop once `amount` is used up; raising it or switching `stopsUsage` off allows more spending. `--fix` writes only what the config declares, and all of a budget in one request: refused, nothing is sent alone. **One login in `alertRecipients` that does not exist therefore also keeps a new `amount` from being written** (tried on 2026-12-27).
- **A budget has no name.** What it is for tells it from another, and GitHub cannot change that later. The config refuses two entries for the same thing. Of two on GitHub drifty reports that there are two and changes neither.
- **A budget the config does not name is reported and never deleted**, since that could lift a limit on spending.
- **GitHub creates four with an organization**, of $0 with `stopsUsage`, for `actions`, `codespaces`, `git_lfs` and `packages` (seen on the Free plan on 2026-12-26). An undeclared budget like that, for a whole product, is not reported, and an export leaves it out.
- **Budgets apply side by side**: usage counts toward each one that covers it, and the first with `stopsUsage` to run out stops it, by GitHub's documentation. A declared `actions_linux` of $50 therefore allows nothing beyond the plan's included minutes while GitHub's $0 for `actions` is there, and drifty does not report that one. Declare `actions` too.
- **Nothing is created while GitHub lists a budget drifty cannot tell apart**, because that may be the missing one. An export then leaves out all budgets, with a note.
- The enterprise's budgets are neither compared nor exported.
- **The date on which one user's budget ends is not managed**, because the budget would drift from then on. `--fix` does not send it. Whether GitHub then keeps the date is not tried, and its description can be read either way: the budget may lose its end. Once GitHub has dropped a declared budget, `--fix` creates it again, without a date.
- **`alertRecipients` needs `alerts` beside it.** Otherwise a budget whose alerts are off would check clean while nobody is told. An export leaves out the recipients where GitHub does not say whether alerts are on.
- GitHub takes `user` and `multi_user_customer` only for `ai_credits` and `premium_requests`, and no alerts for one user.

Reading the budgets and their paging was tried on 2026-12-26, and on 2026-12-27 `--fix` created and changed budgets for a `sku`, of the organization and of a repository. Not tried: creating or changing one for a `product`, which includes the $0 ones GitHub creates, switching `stopsUsage` off, and the scopes `user` and `multi_user_customer`.

### Larger Runners

GitHub-hosted runners with more power than the standard ones:

```pkl
organizations {
  ["example-org"] {
    largerRunners {
      ["ubuntu-8-core"] {
        image = "ubuntu-24.04" // not tried, see below
        size = "8-core"
        group = "Default"
        maximumRunners = 4
      }
    }
  }
}
```

| Setting | Check | Fix |
|---|---|---|
| `image`, `imageSource` (`github`, `partner` or `custom`), `imageVersion` for a custom image | Yes | Yes |
| `size` | Yes | Yes |
| `group` | Yes | Yes |
| `maximumRunners` | Yes | Yes |
| `staticIp` | When declared | Only on |

The group is `org_larger_runners`. Unset, nothing is read or changed. The key is the name workflows use. GitHub decides which images and sizes there are: `gh api orgs/ORG/actions/hosted-runners/images/github-owned` and `.../machine-sizes` list them.

`image` is the `id` from that list, and it may be a number, such as `"2306"`: GitHub's description shows names, the documentation of the Terraform provider numbers. If GitHub took a name but listed the number, `--fix` would send the image again on every run and report that it was not applied. An export writes the id GitHub lists.

- **They cost money.** They need a paid plan, and each minute of a job is billed, in public repositories too. An idle runner costs nothing, by GitHub's documentation. A fix sends all differences of a runner in one request and never takes a refused one apart: a higher maximum could otherwise go to the larger size.
- **A runner the config does not name is reported and never deleted**: the workflows that name it would stop, and its static addresses would be lost.
- **`--fix` gives static addresses and never takes them away**, because GitHub cannot restore them. `staticIp = false` is reported where a runner has some. GitHub removes the addresses of a runner nobody has used for 90 days; `--fix` then asks for new ones.
- **A runner goes only to the declared group.** `--fix` writes the [runner groups](#runner-groups) first, so a runner may go to one the same run creates. If the group is missing, or still differs from the config, nothing about the runner is sent.
- **An extra runner group stays while a larger runner is in it**, declared or not, or while drifty cannot see whether one is. So does one the config puts a larger runner into without naming it in `runnerGroups`, whatever GitHub lists; it is reported on every run until the config names it. GitHub's documentation wants the runners moved first. A declared runner moves before the group is deleted. This costs one request for each group about to be deleted.
- **GitHub sets a runner up after it has answered.** One in any state but `Deleting` counts as there, so it is not created twice. One being deleted is reported if the config declares it, until it is gone.
- **An answer of 202 counts as fixed.** GitHub took the request and is still at work, so only the next check shows the result. GitHub's description names 201 and 200 alone.
- By GitHub's description an update can change every setting above, so drifty never recreates a runner. What GitHub refuses is reported.
- drifty does not manage custom images, nor whether a runner builds them.

No larger runner was tried: GitHub answers the requests about them with a 404, on the Free plan (seen on 2026-12-26) and in an Enterprise Cloud trial (seen on 2026-12-28), there as `GitHub hosted runners are not supported for this organization`. A config that declares some gets that reported as unavailable.

### Runner Groups

```pkl
runnerGroups {
  ["gpu"] = new RunnerGroup {
    visibility = "selected"
    selectedRepositories { "example-service" }
    restrictedToWorkflows = true
    selectedWorkflows { "example-org/example-service/.github/workflows/train.yml@refs/heads/main" }
  }
}
```

| Setting | GitHub default | Check | Fix |
|---|---|---|---|
| `visibility` | `"all"` | Yes | Yes |
| `selectedRepositories` | `[]` | under `selected` | Yes |
| `allowsPublicRepositories` | `false` | Yes | Yes |
| `restrictedToWorkflows` | `false` | Yes | Yes |
| `selectedWorkflows` | `[]` | Yes | Yes |

The group GitHub marks `default` is never extra and never deleted; naming it in the config manages its settings. A group the organization inherits from its enterprise is neither compared nor exported, and never renamed or deleted. Declared in the config, it is reported on every run with the advice to remove it there, and `--fix` sends nothing. Selected repositories are read only for groups whose visibility is `selected` and written with `PUT .../repositories` as ids resolved from the account's listing. A group that changes to `selected` starts with an empty list (tried on 2026-12-26). Every other undeclared group is deleted by `--fix`, unless a [larger runner](#larger-runners) is in it or one of the following keeps it. An update names `visibility` only if it changes, because GitHub empties the group's list whenever a request says `"selected"`, and it always carries `selectedWorkflows`, which GitHub clears if they are missing (tried on 2026-12-26). Runner groups work on the Free plan too (created, changed and deleted there on 2026-12-26).

**An extra group stays while a self-hosted runner is in it**, or while drifty cannot see whether one is. GitHub refuses to delete such a group (422, `This group cannot be deleted because it contains runners`): group and runners stay as they are, and none moves to the default group (tried on 2026-12-29). So a check already says that the group stays, and names the first five runners, and `--fix` reports it as LEFT ALONE instead of trying and failing. That takes one request in either mode for each group about to be deleted. drifty looks at the start of the run: a group whose autoscaled runners are all away at that moment is deleted, and one that a runner joins later is FAILED with GitHub's reason.

**An extra group with a private network stays too.** drifty does not manage which network a group's larger runners use, so no config could bring it back. An update of a declared group does not send the network, and whether GitHub then keeps it was not tried.

### Report

Organizations print above the repositories, under their own heading; a run over personal accounts alone prints neither heading.

```
=== Organizations ===
[DRIFT]   my-org:
            org_settings.description: want="..." got=""
            org_workflow_permissions.default_workflow_permissions: want=READ got=WRITE
  Would fix: org_settings, org_workflow_permissions

=== Repositories ===
[OK]      repo-a
```

`Orgs checked`, `Orgs OK`, `Orgs drifted`, `Orgs errored` and `Orgs missing`
join the summary under the same condition — one counter per status the section
above can print, so the summary never disagrees with the detail.

## State File

GitHub never returns a secret's value, so drifty cannot tell from the API
alone whether an existing secret is still correct. It keeps a small JSON state
file (default `drifty-state.json` next to the config file, or next to the
exported file under `--export`; override with `--state <path>`) recording, per
managed secret, the `updated_at` timestamp it last observed and a salted
SHA-256 hash of the value it last pushed.

```json
{
  "version": 1,
  "salt": "9f3c…",
  "repositories": {
    "my-org/my-repo": {
      "action_secrets": {
        "PAT": {
          "updated_at": "2026-01-02T03:04:05Z",
          "value_hash": "ab12…"
        }
      },
      "environment_secrets": {
        "production": {
          "TF_GITHUB_TOKEN": {
            "updated_at": "2026-01-02T03:04:05Z",
            "value_hash": "cd34…"
          }
        }
      }
    }
  },
  "organizations": {
    "my-org": {
      "action_secrets": {
        "NPM_TOKEN": {
          "updated_at": "2026-01-02T03:04:05Z",
          "value_hash": "ef56…"
        }
      },
      "webhook_secrets": {
        "audit": {
          "updated_at": "2026-01-02T03:04:05Z",
          "value_hash": "0123…"
        }
      }
    }
  }
}
```

`organizations` and `webhook_secrets` were added without a version bump: a file written before they existed simply has neither, and the reader ignores properties it does not know, so `version` stays 1 and older state files load unchanged. `dependabot_secrets`, `codespaces_secrets` and `agents_secrets`, beside the `action_secrets` of a repository and of an organization, were added the same way, and so was an organization's `private_registries`, keyed by GitHub's name for the registry and with an `address_hash`. A repository record carries `webhook_secrets` beside its `action_secrets` and `environment_secrets`, keyed by the config's name for the hook.

A section drifty does not know is written back as it was read, so an older drifty does not discard what a newer one recorded. Releases before `dependabot_secrets` do discard it when they save the file: the next `--fix` then pushes those secrets again, and an undeclared one is reported instead of deleted.

A record is found whatever the case of its account, repository, environment and secret, since drifty writes the config's spelling and GitHub lists secrets in upper case. If an older file has one secret in two spellings, the later push counts, and the next one replaces both. A webhook's name is the config's own and must match.

A repository's record is kept under `<owner>/<repo>`. Older files have only the repo's name. The first run assigns such a record to the account that declares the repo, without a new push. If several accounts do, nothing says whose it is: drifty drops it, and those secrets have no recorded baseline until the next `--fix`. A record for a repo the config does not declare stays as it was. If several config files share the state file, the first to declare the name takes the record, even if it was another's; a state file each (`--state`) prevents that. An older drifty does not find the records under the new names and pushes the secrets again.

On each run drifty compares the recorded values against GitHub and the desired
config:

| GitHub state | State-file entry | Result |
|---|---|---|
| missing | — | drift (`missing`), `--fix` creates + records |
| exists | none recorded | drift (`no recorded baseline`), `--fix` pushes + records |
| exists | recorded, `updated_at` mismatch | drift (`changed outside drifty`), `--fix` re-pushes + records |
| exists | recorded, `updated_at` match, hash mismatch | drift (`config value changed`), `--fix` re-pushes + records |
| exists | recorded, both match | no drift (verified) |
| exists | any, and the key is in [`unknownSecrets`](#secrets-nobody-has-the-value-of) | no drift, the record stays as it is |

The file also caches the `ETag` and body of each `GET`, so that GitHub can
answer `304`, which costs none of the rate limit. A check and `--export`
therefore save it too, not only `--fix`, and drifty creates it readable by its
owner alone ([SECURITY.md](SECURITY.md#the-state-file) says what it holds). An
entry GitHub has not confirmed for 180 days is dropped.

A state with neither a secret record nor a cached response creates no file, and
a file that would not change is left untouched. The salt defeats rainbow tables
and hides equal values across secrets — it does not make a low-entropy secret
uncrackable offline.

## Unmanaged Repos

Repos that GitHub lists under an account the config names, but that the account's own `repositories` listing does not, are reported as `UNKNOWN`. They do not count toward exit code 1, with or without `--fix`, and `--fix` leaves them alone. This holds for organizations and personal accounts.

## Error Handling

### Fix Failures

When `--fix` encounters an error (API failure, insufficient permissions, missing secret value):

1. Log the failure for that specific setting/repo
2. Continue fixing everything else
3. Report all failures at the end
4. Exit with code 1

The tool never fails fast — it always attempts all fixes and provides a complete report. What could not be read is not fixed: see [An answer drifty cannot read](#an-answer-drifty-cannot-read).

A request GitHub accepts is not proof the setting changed: GitHub answers `200` to some fields it ignores. The secret scanning extras are [an example](#features-a-repository-cannot-have). Repository and organization settings, `security_and_analysis` included, are checked against the entity the `PATCH` answers with, and [rulesets](#repository-rulesets) against the answer to their `POST` or `PUT`. A setting that still differs is reported FAILED, with the reason `GitHub accepted the change but did not apply it: it still reports <value>`.

## Technical Architecture

### Language & Build

- **Language:** Java 25
- **Build:** Maven with Spring Boot parent POM (for dependency management, not Spring framework features)
- **Distribution:** Native binaries attached to each release; `./mvnw exec:java` runs it from source
- **Parallelism:** Virtual threads for concurrent repo checks/fixes, bounded by
  the client's in-flight request cap (see Rate Limiting). Parallel across
  repositories *and* within one: everything a repository's state needs is
  requested at once, and only the reads that name something a listing has not
  returned yet — a branch's protection, a ruleset's rules, an environment's
  secrets and variables, and the two endpoints that exist only under an
  organization — wait, and they wait exactly one round trip. An organization's
  own state is read the same way, one level deeper because `GET /orgs/{org}`
  gates it. The organization is still read before its repositories: `--fix`
  writes teams and custom property definitions the repositories then reference

### API Strategy

REST API v3 for nearly every write and read. What only GraphQL can write, so far [who may open issues](#issue-creation) and the [Sponsor button](#sponsor-button), goes through its mutation `updateRepository`. One GraphQL query per repository answers its rulesets and their rules, its branch protections, its collaborators and its vulnerability-alerts flag, where REST needed six requests and a second level of waiting. The answer is rewritten into the REST shape those records already parse, so both routes produce the same comparison and one translator covers them. The same query names the files in `.github/workflows`, which would otherwise be a request of its own.

GitHub cuts each list in that answer at 100 entries. Where a repository has more, drifty reads the rest in one further request per list: a ruleset's rules and bypass actors, the collaborators, and whether a declared branch falls under a pattern rule with more than 100 matches. More than 100 rulesets, classic protection rules, or actors in one of a protection's lists end in an error that names the group; the config can leave it out through [`managed`](#partial-management). An answer that lacks a list or an entry is [an error of the group](#an-answer-drifty-cannot-read), never an empty list.

GraphQL also has the [labels](#labels), which drifty reads over REST and only where the config names one (`docs/request-shape.md`). It covers nothing else drifty reads: no scanning flag, no immutable releases, no private vulnerability reporting, and no replacement for `/hooks`, `/actions/secrets`, `/dependabot/secrets`, `/actions/variables`, `/actions/permissions/workflow`, `/actions/workflows` or `/pages`. The eight REST requests that remain per active repository, ten for an organization's, are not a backlog waiting on a wider query — `docs/performance/where-a-checks-time-goes.md` has the field-by-field check and what it cost.

A listing longer than one page is read from the `Link` header's `rel="last"`, so every page after the first goes out together. Walking `rel="next"` paid a round trip per page before anything else could start.

### Rate Limiting

Two kinds of limit, counted differently. The primary budget is 5000 requests an hour and every response reports what is left of it. The secondary limits are reported nowhere: GitHub documents no more than 900 points a minute for the REST API — a read costs one point, anything that writes costs five — no more than 100 concurrent requests, and no more than 90 seconds of server CPU per 60 seconds of real time. Exceeding one is answered 403 or 429, with `Retry-After` or with nothing but a text that names a secondary rate limit.

Drifty stays inside the secondary limits by construction rather than by being refused and retrying:

| Secondary limit | What drifty does |
|---|---|
| 900 points a minute | `RequestPacer` books a request's points before it is sent and schedules it so that no 60-second window holds more than 900. A check that fits in the window is not slowed at all; one that does not is spread out rather than refused |
| 100 concurrent requests | The in-flight cap below, set to this same hundred, which the single HTTP/2 connection needs anyway |
| 90 seconds of CPU per 60 | Nothing — no response reports server CPU, and response time is a poor proxy for it. A refusal is what drifty learns from here |

The response cache buys nothing against these: a 304 is still a request and still costs its point. What the pacing costs is wall clock on an account past the limit — a 2000-point check takes over two minutes whatever the network does — and one line on stderr saying that is what is happening.

Four things can then say to wait, and all four are honoured:

| Signal | What it means | What drifty does |
|---|---|---|
| `X-RateLimit-Remaining: 0` on a response that answered | The budget ran out as this request was served | Returns the response — it holds the data — then waits until `X-RateLimit-Reset` so the next request is not the one refused |
| 403 or 429 with `X-RateLimit-Remaining: 0` | The primary limit refused the request | Waits until the reset and re-sends, up to three attempts |
| 403 or 429 with `Retry-After` | A secondary limit refused it, saying for how long | Waits that long and re-sends, up to three attempts |
| 403 or 429 with neither, whose text says `secondary rate limit` | A secondary limit refused it, without saying for how long | Waits a minute and re-sends, up to three attempts |

A 403 with none of these is not a rate limit — a token without a scope — and reaches the caller as the failure it is. One line per pause is printed to stderr, once per window rather than once per waiting thread.

A pause holds back every thread, not only the one that was refused. The limit belongs to the token, and a run has up to a hundred requests in flight: the ninety-nine that were not refused would otherwise spend the pause collecting refusals of their own, and the three attempts would go to requests that never had a chance.

One check of a 101-repository account cost 519 requests of the 5000/hour REST budget when it was traced on 2026-09-19, so roughly nine runs an hour.

`GitHubClient` also caps its own in-flight requests at 100. GitHub answers over
one HTTP/2 connection whose `SETTINGS_MAX_CONCURRENT_STREAMS` is 100, and the
JDK client does not queue past it — an account with more than ~100 configured
repositories would otherwise die on `too many concurrent streams` before
checking anything.

The cap is GitHub's documented ceiling rather than a margin under it, because a
token given to drifty is normally drifty's alone: interleaved three times
against each other on a 101-repository account, ninety permits averaged 2.23s
and a hundred 1.97s with nothing refused. `--max-concurrent-requests` is how a
shared token asks for the margin back; a value above the ceiling is refused
rather than sent.

### Authentication

Bearer token via `DRIFTY_GITHUB_TOKEN` environment variable. The token needs sufficient scopes for all managed settings (repo, admin:org, workflow).

A fine-grained token needs these repository permissions for the settings below:

| Setting | Check | Fix |
|---------|-------|-----|
| [Merge settings](#repository-settings) | Contents: **write** | Contents: write, Administration: write |
| [`dependabotSecrets`](#dependabot-secrets) | Dependabot secrets: read | Dependabot secrets: write |
| [`disabledWorkflows`](#workflows-that-are-switched-off) | Actions: read, Contents: read | Actions: write |
| [`actionsPermissions`, `forkPullRequestApproval`, `artifactAndLogRetentionDays`](#actions-policy) | Administration: read | Administration: write |
| [`actionsAccessLevel`, `privateForkPullRequestWorkflows`](#actions-of-a-private-repository) | Administration: read | Administration: write |
| [`actionsPolicies`](#actions-policies) | Administration: **write** | Administration: write |
| [`autolinks`](#autolinks) | Administration: read | Administration: write |
| [`labels`](#labels) | Issues or Pull requests: read | Issues or Pull requests: write |
| [`oidcSubjectClaim`](#oidc-subject-claim) | Actions: read | Actions: write |
| [`actionsCache.retentionDays`](#actions-cache) | Administration: read | Administration: write |
| [`actionsCache.maxSizeGb`](#actions-cache) | Actions: read | Administration: write |
| [`pullRequestLimit`](#pull-request-limit) | Administration: **write** | Administration: write |
| [`deployKeys`](#deploy-keys) | Administration: read | Administration: write |
| [`codespacesSecrets`](#codespaces-secrets) | Codespaces secrets: **write** | Codespaces secrets: write |
| [`agentsSecrets`](#agents-secrets-and-variables) | Agent secrets: read | Agent secrets: write |
| [`agentsVariables`](#agents-secrets-and-variables) | Agent variables: read | Agent variables: write |
| [`dependabotRunner`](#dependabot-runner) | Administration: read | Administration: write |
| [`copilotCodeReview`](#copilot-code-review) | Administration: read | Administration: write |
| [`codeQuality`](#code-quality) | Administration: **write** | Administration: write |
| [`aiScan`](#ai-scan) | Code scanning alerts: read | not named by GitHub's description; a classic token needs `repo` |
| [`issueCreationPolicy`](#issue-creation), [`hasSponsorships`](#sponsor-button) | read access to the repository | probably Administration: write |
| [`collaboratorCustomRoles`](#custom-repository-roles) | Metadata: read | Administration: write; for the organization, Custom repository roles: read |
| [`teamCustomRoles`](#custom-repository-roles) | Metadata: read; for the organization, Members: read | the same as for `collaboratorCustomRoles`, and Members: read for the organization |

For [an organization's rules](#one-rule-for-all-repositories) GitHub's description names the organization permission "Actions policies" for reading; a classic token needs `admin:org`. It names none for `aiScan`, which takes an owner or a security manager with a classic token. [Actions policies](#actions-policies-of-an-organization) take `admin:org` or Administration: write of the organization; before a write that takes a block of `pull_request_target` away, or an organization's longer or swapped `allowedActors` list, `--fix` also reads the policies of the other level: the organization's writes those of the repositories, which takes their Administration: write, and a repository's writes those of the organization. A token without that right gets the write reported as FAILED. [Immutable releases](#immutable-releases-of-an-organization) take `admin:org` or `repo`, the [OIDC settings](#cloud-logins-of-an-organization) `read:org` to read and `admin:org` to write, the [private registries](#private-registries) and the [secrets and variables beside Actions](#organization-secrets-and-variables-beside-actions) `admin:org`, the [list for Dependabot](#private-repositories-dependabot-may-read) `write:org`, and the [cache limits](#cache-limits-of-an-organization) a scope the description calls `admin:organization`, probably meaning `admin:org`. [Organization roles](#organization-roles) take the organization permissions "Custom organization roles" (read) and Members (read, write to give one), or `admin:org`. The [limit on pull requests](#pull-request-limit-of-an-organization) takes the organization permission Administration with write access, even to read. [Issue types](#issue-types) take the organization permission of that name, or `read:org` to read and `admin:org` to write, and [issue fields](#issue-fields) the permission "Issue Fields" or the same scopes. [Budgets](#budgets) take the organization permission Administration, or `repo` or `admin:org` of an owner or billing manager. [Larger runners](#larger-runners) take the same organization permission, or `manage_runners:org`, and what reading the runner groups takes. [Copilot's settings](#copilot-in-an-organization) for reviews take a classic token with `manage_billing:copilot`, or `read:org` to read and `admin:org` to write; GitHub's description excludes fine-grained tokens for the reviews. The [content exclusion](#copilot-in-an-organization) takes `copilot` to write, and the cloud agent `read:org` and `admin:org`. For the private registries a fine-grained token needs the organization permission "Private registries", by the header GitHub answers with.
GitHub documents no permission for a setting that only GraphQL has. On 2026-12-26 reading both worked for a user who may only read the repository, and writing both with a classic token's `repo` scope of its owner.

### Testing Strategy

- **Unit tests:** WireMock-based HTTP mocking for all API interactions
- **Recording/playback:** Use WireMock's recording mode to capture real API responses and replay them in CI
- **No live test org required for CI**

## CI Integration

The tool is run **on-demand** (e.g. via `workflow_dispatch`). No scheduled cron or PR-triggered checks.

## Future Considerations

These are explicitly out of scope for the initial version but acknowledged as potential additions:

- **Repository lifecycle** — create/delete/transfer repos is out of scope. drifty only manages settings of existing repos plus archival.
- **Per-target rule validation for rulesets** — drifty writes whatever rules the config puts on a `push` or `repository` ruleset and lets GitHub reject the ones the target does not take; the schema could refuse them at config eval once the vocabulary is stable.
- **Enterprise-owned entities** of any kind — rulesets, custom properties, teams — drifty drops before comparing; managing them is the enterprise's API, not the organization's.
