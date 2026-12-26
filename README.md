# drifty

A tool to detect and fix drift in GitHub organization and repository settings,
from rulesets and branch protection to the Actions policy, secrets and access.
[docs/repository-settings.md](docs/repository-settings.md) lists what it covers
for a repository.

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
/// Exported by drifty 1.2.3 from acme on 2026-09-07T12:00:00Z.
/// Only settings that differ from the schema defaults are listed; everything
/// absent is at GitHub's default.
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

See [SPEC.md](SPEC.md#export) for the full set of flags and what does not
round-trip.

## Upgrading

These changes come with the first release after v2612.0.155. They matter to a
config that leaves the named field out. That includes an exported one, since an
export omits what is at its default. A new export writes what your accounts have
now, except a protection that is off: it does not write `false` for one, so add
that yourself where a switch should stay off.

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
  policy field declared while Actions is off, is now reported as drift.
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
  - `true` while every kind is off stays unfixed until you declare a kind as
    `true`.
  - `false` beside a kind declared `true` leaves the right on and is reported as
    unfixed. Declare that kind `false` too, or drop the `false`.
  - `false` alone works as before, and the report also names the kinds that go
    off with it.
- **`membersCanCreateTeams`** is compared only when declared, and `--fix` now
  writes it.
- **Code security configurations**: a config without
  `codeScanningDelegatedAlertDismissal` or
  `secretScanningDelegatedAlertDismissal` meant `"not_set"`, and `--fix` lifted
  the protection where somebody had enabled it. Now drifty leaves them alone, and
  a configuration it creates gets GitHub's `"disabled"`. One that enables a
  `secretScanning...` switch without `advancedSecurity` no longer loads, because
  GitHub refuses it.
- **Defaults for new repositories**: two code security configurations whose
  `defaultForNewRepos` covers the same kind of repository, such as `"all"` and
  `"public"`, no longer load. GitHub keeps only the one set last, so such a config
  drifted on every run. Change all but one of them, also where `managed` leaves
  `org_code_security_configurations` out.
- **GitHub Pages**: a site the config does not declare is now reported as drift.
  `--fix` leaves it alone. Declare `pages`, or exclude the group through
  `managed`.

## Contributing

[CONTRIBUTING.md](CONTRIBUTING.md) covers the build and what it checks;
[AGENTS.md](AGENTS.md) and the documents it lists are the design documentation
behind it.

Found a vulnerability? Please report it privately — see
[SECURITY.md](SECURITY.md). It also covers what the token drifty is given can
do and what the state file holds.
