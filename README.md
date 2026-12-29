# drifty

A tool to detect and fix drift in GitHub organization and repository settings,
from rulesets and branch protection to the Actions policy, secrets and access.
[docs/repository-settings.md](docs/repository-settings.md) lists what it covers
for a repository, and [docs/organization-settings.md](docs/organization-settings.md)
for an organization, both with what it leaves out and the reason.

## Install

```bash
mise use github:ArloL/drifty
brew install arlol/tap/drifty
```

Or take the archive for your platform from the
[latest release](https://github.com/ArloL/drifty/releases/latest) — each one
holds a single `drifty` binary. Apple silicon is the only macOS build: GraalVM
cannot cross-compile and GitHub no longer runs Intel macOS runners.

## Usage

`drifty --help` lists every flag; `drifty` on its own reports what has drifted
from `./drifty.pkl` and `drifty --fix` applies what it can. An argument drifty
does not recognise is refused rather than ignored, so a typo cannot quietly
turn a fix into a check. See [SPEC.md](SPEC.md#cli-interface).

## Export

Starting a config by hand means guessing at every field GitHub already has an
opinion on. `--export` writes one from what is actually there instead:

```bash
export DRIFTY_GITHUB_TOKEN=ghp_...
drifty --export acme
```

This writes `export.pkl` in the working directory, amending the project's
schema, with only the settings that differ from its defaults — an
organization or repository with nothing unusual configured contributes
nothing to the file:

```pkl
/// Exported by drifty 1.2.3 from acme.
/// Only settings that differ from the schema defaults are listed; everything
/// absent is at GitHub's default or, where a note says so, the organization's.
amends "https://raw.githubusercontent.com/ArloL/drifty/refs/heads/main/config/drifty.pkl"

organizations {
  ["acme"] {
    description = "Widgets, Inc."
    repositories {
      new {
        name = "widget"
        deleteBranchOnMerge = true
      }
    }
  }
}
```

A setting drifty can see but never writes — a repository's `visibility`, nine
check-only organization settings — is exported as a field with a `//` note
beside it, so the file still matches GitHub without promising a `--fix` that
can never happen.

A group the token could not read at all is named in that entry's `managed`
block and gets a `//` note saying why, so the exported file is one drifty can
check as written rather than one that fails on the same request the export
did. Drop the name once the token can read the group. A setting drifty compares
only when declared, such as `pullRequestLimit`, gets the note alone: a check
does not read it until you declare it.

### Adopting an account

The exported file is a config you can use as it is: a check of it exits with 0, and
`--fix` runs. GitHub never shows the value of a secret, so the file lists every
secret at the top as one nobody has the value of:

```pkl
unknownSecrets {
  "widget-OLD_TOKEN"
  "widget-webhook-ci.example.com/hook"
}
```

drifty names these on every run, with the date of their last change, and sends
nothing that would replace or remove them. For a webhook, that is the date on
which any of its settings last changed. `--fix` still corrects the other settings
of a listed webhook, and GitHub keeps the secret. That gives you time to find
whoever set the secrets. Once you have a value:

1. Set it under the same key in `DRIFTY_GITHUB_SECRETS`, such as
   `{"widget-OLD_TOKEN": "..."}`. If another config already has a value under that
   key, list the [key with the account](SPEC.md#repositories-of-the-same-name-in-several-accounts)
   instead, `@acme/widget/OLD_TOKEN`, and set yours under that.
2. Then delete its line from `unknownSecrets`. Until you do, drifty stops and names
   this step. The other way round, `--fix` could push another config's value.
3. Run `drifty --fix`, which pushes the value and records that it did.

If nobody needs the secret any more, delete its declaration and its line, and
then the secret on GitHub: drifty deletes no secret it did not push. An undeclared
webhook, however, is deleted by `--fix`.

See [SPEC.md](SPEC.md#export) for the full set of flags and what does not
round-trip.

## Upgrading

These changes came after v2612.0.155. Most matter to a config that leaves the
named field out. That includes an exported one, since an export omits what is at
its default. A new export writes what your accounts have now, except a protection
that is off: it does not write `false` for one, so add that yourself where a
switch should stay off.

- **Workflow token**: a config without `defaultWorkflowPermissions` or
  `canApprovePullRequestReviews` meant `"write"` and `true`, and now means
  `"read"` and `false`. The next `--fix` takes the wider rights away, so declare
  them first where workflows need them.
- **Dependabot alerts**: a config without `vulnerabilityAlerts` meant on. Now
  drifty neither reports alerts that are off nor switches them on. Declare `true`
  to keep that.
- **Other security settings**: `automatedSecurityFixes`,
  `privateVulnerabilityReporting`, `codeScanningDefaultSetup`,
  `immutableReleases`, `advancedSecurity`, and `secretScanningValidityChecks`,
  `...NonProviderPatterns`, `...AiDetection`, `...DelegatedAlertDismissal` and
  `...DelegatedBypass` meant off where the config left them out. Now drifty leaves
  them alone. Declare `false` where they should stay off.
- **Actions policy of an organization**: `actionsPermissions` without
  `enabledRepositories`, `allowedActions` or `shaPinningRequired` meant `"all"`,
  `"all"` and `false`, `selectedActions` without `githubOwnedAllowed`,
  `verifiedAllowed` or `patternsAllowed` meant `true`, `false` and none, and
  `"selected"` without `selectedRepositories` meant none. Now what is left out
  stays as GitHub has it. Declare what should be enforced. A list
  (`selectedActions`, `selectedRepositories`) declared without its switch, or a
  policy field declared while Actions is off, is now reported as drift. Turning
  Actions on from `"none"` with `"selected"` needs `selectedRepositories` declared;
  without it, `--fix` changes nothing and says so.
- **Required custom properties**: a config with `required = true` and no
  `defaultValue` (`defaultValues` for `multi_select`) no longer loads, because
  GitHub refuses such a property. That also holds where `managed` excludes
  `org_custom_properties`. Declare the default value, or remove the property.
  To make a property optional that has `requireExplicitValues` on at GitHub, now
  declare `requireExplicitValues = false` too.
- **What everybody may do**: a config without `allowForking` or
  `pullRequestCreationPolicy`, or an organization without
  `defaultRepositoryPermission`, `membersCanCreateRepositories`,
  `...PublicRepositories`, `...PrivateRepositories`, `membersCanCreatePages`,
  `...PublicPages` or `...PrivatePages` meant GitHub's default. `--fix` gave back
  a right somebody had taken away, and lowered a higher default permission to
  `"read"`. Now it does neither. Declare what should be enforced.
- **Creating repositories and Pages as a whole**: declared,
  `membersCanCreateRepositories` and `membersCanCreatePages` now act with a view
  to their public and private kinds, which GitHub switches along with them.
  - `true` while every kind is off is left alone until you declare a kind as
    `true`.
  - `false` beside a kind declared `true` leaves the right on and is reported as
    `FAILED`. Declare that kind `false` too, or drop the `false`.
  - `false` alone works as before, and the report also names the kinds that go
    off with it.
- **What drifty only reports about members**: `twoFactorRequirementEnabled`,
  `membersCanDeleteRepositories`, `membersCanChangeRepoVisibility`,
  `membersCanInviteOutsideCollaborators` and `membersCanViewDependencyInsights`
  meant GitHub's default, so a stricter organization was reported on every run.
  `readersCanCreateDiscussions` meant `false`, where GitHub's default is `true`.
  Now an undeclared one is not compared. Declare what should be watched.
- **`membersCanCreateTeams`** is compared only when declared, and `--fix` now
  writes it.
- **Code security configurations**: a config without
  `codeScanningDelegatedAlertDismissal` or
  `secretScanningDelegatedAlertDismissal` meant `"not_set"`, and `--fix` lifted
  the protection where somebody had enabled it. Now drifty leaves them alone, and
  a configuration it creates gets GitHub's `"disabled"`. One that enables a
  `secretScanning...` switch without `advancedSecurity` no longer loads, because
  GitHub refuses it.
- **Security switches of a repository with a code security configuration**:
  `secretScanning` and `secretScanningPushProtection` meant on where the config left
  them out. Now the configuration attached to the repository decides. Without a
  configuration nothing changes. A repository that declares a switch on, such as
  `vulnerabilityAlerts = true`, is no longer attached to a configuration that has it
  off. Most switches a configuration does not mention are off, so set it there too.
- **Secret scanning in a code security configuration**: a configuration that did not
  mention `secretScanning` or `secretScanningPushProtection` meant `"disabled"`. Now
  drifty leaves them alone, and one it creates gets `"not_set"`, which leaves them to
  each repository. Write `"disabled"` where they should stay off. GitHub refuses
  `"not_set"` without `advancedSecurity`, so there a new configuration needs both lines:
  drifty creates none without them, and says so.
- **Defaults for new repositories**: two code security configurations whose
  `defaultForNewRepos` covers the same kind of repository, such as `"all"` and
  `"public"`, no longer load. GitHub keeps only the one set last, so such a config
  drifted on every run. Change all but one of them, also where `managed` leaves
  `org_code_security_configurations` out.
- **Actions policies of a repository** (new in v2612.0.159): `--fix` now reads the
  organization's policies before it deletes a public repository's last one with
  `allowedEvents`, or takes that rule out, for instance with `actionsPolicies {}`.
  If those have let `pull_request_target` in, or the token may not read them
  (`admin:org`), it reports FAILED and leaves the policy, on every run. Give the
  token that right, keep an active policy with `allowedEvents` for every workflow,
  or accept the event with `allowUnguardedPullRequestTarget = true`. A repository
  that is public though the config calls it private may also see a write held where
  paths in its policies overlap.
- **`allowUnguardedPullRequestTarget = true` of a repository** switched off the safe
  order of the writes. Now it accepts only what the finished config leaves open, so
  `--fix` may create a temporary policy, `drifty: blocks pull_request_target during
  --fix`, and hold a write it used to send.
- **Unarchiving**: `--fix` now leaves a public repository archived, reported as
  FAILED, if `pull_request_target` would then start what the config does not ask for,
  or if the token may not read the policies that decide it. The report names the ways on
  and whether the event stays open if you unarchive it by hand.
- **GitHub Pages**: a site the config does not declare is now reported as drift.
  `--fix` leaves it alone. Declare `pages`, or exclude the group through
  `managed`.
- **Teams**: a config without `privacy` meant `"closed"`, and `--fix` showed a
  secret team to every member of the organization. Now drifty leaves it alone,
  and a new team is secret, unless it has a parent or a declared team names it as
  its parent. Declare `"closed"` where that should be enforced. `--fix` also no
  longer renames a team without `name` to its slug: declare the name if it should.
- **Members of child teams**: an export by an older drifty may list them under the
  parent team too. Take them out of the parent's entry before running `--fix`.
  drifty reports them while they are in the child team, and adds them to the
  parent directly once they leave it.
- **Teams that no longer load**: a login under both `members` and `maintainers`,
  or `privacy = "secret"` on a team that has a parent or is one. Keep one of the
  two roles, and declare such a team `"closed"` or drop the parent.
- **Empty webhook secret**: where `secret = true` and `DRIFTY_GITHUB_SECRETS`
  holds an empty value, `--fix` removed the hook's secret. Now it sends nothing
  for that hook. Set the value, or list the key in `unknownSecrets` if nobody has
  it. `secret = false` has `--fix` remove the hook's secret.
- **Webhook events**: `events { ... }` and `events = new { ... }` also subscribed
  `push`. Now a hook gets exactly what is listed, and `--fix` ends the `push`
  subscription, so list `push` to keep it. `events {}` no longer loads, and a
  webhook that leaves `events` out has no list for `...base.events` to read.
- **Status checks of a branch protection**: a check without `appId` was compared
  as open to any app. Now it is not compared. Declare `appId = -1` where any app
  must be able to satisfy it.
- **Forbidding forks**: `allowForking = false` on a repository of a personal
  account was silently ignored. Now it is reported as unavailable, and the run
  exits with 1, because only an organization can forbid forks. Remove the line
  there.
- **Output of `--fix`**: what GitHub does not offer the repository is now
  `UNAVAILABLE`, where it was `FAILED`, and is missing from the "Failed fixes"
  summary. So is an organization's setting that is read only when declared, where
  GitHub refuses the read over the plan or the token's rights, so the summary alone
  does not show that a token has too few. So are an organization's rulesets on the
  Free plan, and what GitHub does not show the token: a repository's merge settings
  and a ruleset's bypass list. A refused read of teams, members or webhooks still
  ends the organization's check with an error. The run still exits with 1. Adapt a
  script that looks for `FAILED`.
- **What `--fix` leaves alone**: what drifty decides not to write, such as an extra
  environment, collaborator or secret, or a differing `visibility`, is now
  `LEFT ALONE`, where it was `FAILED`, and is missing from the "Failed fixes" summary.
  What somebody has to correct in the config stays `FAILED`, such as a repository
  GitHub does not have or two webhooks with one url. The run still exits with 1. Adapt
  a script that looks for `FAILED`, or that takes an empty summary for a repository in
  line with the config.
- **Undeclared rulesets no config could recreate**: `--fix` deleted one with a rule
  or a bypass actor drifty does not know. Now it is `LEFT ALONE`, and so is one whose
  bypass list GitHub does not show the token. Delete it on GitHub if you do not
  want it. In a repository drifty now also finds rules GitHub's GraphQL API hides,
  such as "Require secret scanning alerts are resolved", before it deletes or
  updates a ruleset, and leaves that one alone.
- **Undeclared runner groups with self-hosted runners or a private network**: a check
  offered to delete them. `--fix` was `FAILED` for one with runners, because GitHub
  refuses that, and one with a network was not held back. Now they are `LEFT ALONE`, and a check
  says so. If you do not want the group, move or remove its runners, or delete the one
  with a network on GitHub.
- **Classic branch protections with required deployments, or with a list of who may
  bypass the force-push block**: `--fix` deleted an undeclared one, and no config
  can bring the two back, because GitHub's REST API lacks them. Now it is
  `LEFT ALONE`. Delete it on GitHub if you do not want it. A declared one is updated
  as before, and GitHub keeps the two. The default branch's undeclared protection is
  also left alone if it has a merge queue; on other branches drifty
  [does not notice one](SPEC.md#a-merge-queue-from-a-classic-protection).
- **Organization rulesets with a repository name in the wrong case**: GitHub
  covers nothing with it, or excludes nothing, and drifty called such a ruleset in
  line. Now it is `FAILED` until the config has the name as GitHub spells it.
- **Answers drifty cannot read**: one, such as an unknown value or a missing field, ended the
  check of the whole organization or repository, so `--fix` wrote nothing there. Now
  only the group that needs the answer is an error, and `--fix` writes the others, and
  also deletes what the config does not have. Read the output of a check first. The
  entry starts with `[ERROR]   <name>:` and lists the groups below, and the run still
  exits with 1.
- **Organizations on the Free plan**: their check ended in an error, because GitHub
  refuses to list their rulesets, so `--fix` wrote nothing to the organization. Now
  it does. Read the output of a check first.
- **Secrets, variables and runner groups for selected repositories**: up to and
  including v2612.0.163, the check of every organization with one ended in an
  error, because GitHub's list of the repositories leaves out a field drifty
  required, so `--fix` wrote nothing to the organization. Now it does, and also
  deletes what the config does not have, such as rulesets and webhooks. Read the
  output of a check first.
- **Tokens without Contents: write**: up to and including v2612.0.163, the check of
  every repository ended in an error, because GitHub does not show such a token the
  merge settings, so `--fix` wrote nothing to the repository. Now it does, and also
  deletes what the config does not have, such as rulesets, webhooks and branch
  protections. Read the output of a check first. The merge settings are
  `UNAVAILABLE` and the run exits with 1 until the token has that right.
- **New teams**: GitHub makes the token's owner a maintainer of every team `--fix`
  creates. Now `--fix` takes them out again right away, if they are an owner of
  the organization. List them under `members` or `maintainers` if they should stay.
- **State file**: an older drifty stored the token that clones a private
  repository. The next completed run removes it, but delete copies of the file,
  such as a CI cache or a backup.

## Contributing

[CONTRIBUTING.md](CONTRIBUTING.md) covers the build and what it checks;
[AGENTS.md](AGENTS.md) and the documents it lists are the design documentation
behind it.

Found a vulnerability? Please report it privately — see
[SECURITY.md](SECURITY.md). It also covers what the token drifty is given can
do and what the state file holds.
