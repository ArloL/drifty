# drifty

A tool to detect and fix drift in GitHub organization and repository settings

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
organization with nothing unusual configured contributes nothing to the file.
A repository's Actions policy is always written, because drifty compares it
only where the config declares it:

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
        actionsPermissions {
          enabled = true
          allowedActions = "all"
          shaPinningRequired = false
        }
        forkPullRequestApproval = "first_time_contributors"
        artifactAndLogRetentionDays = 90
      }
    }
  }
}
```

A setting drifty can see but never writes — a repository's `visibility`, ten
check-only organization settings — is exported as a field with a `//` note
beside it, so the file still matches GitHub without promising a `--fix` that
can never happen.

A group the token could not read at all is named in that entry's `managed`
block and gets a `//` note saying why, so the exported file is one drifty can
check as written rather than one that fails on the same request the export
did. Drop the name once the token can read the group.

See [SPEC.md](SPEC.md#export) for the full set of flags and what does not
round-trip.

## Contributing

[CONTRIBUTING.md](CONTRIBUTING.md) covers the build and what it checks;
[AGENTS.md](AGENTS.md) and the documents it lists are the design documentation
behind it.

Found a vulnerability? Please report it privately — see
[SECURITY.md](SECURITY.md). It also covers what the token drifty is given can
do and what the state file holds.
