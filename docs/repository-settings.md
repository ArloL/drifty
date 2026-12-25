# Repository settings

drifty manages most of the repository settings GitHub lets you change. This
document accounts for all of them: managed, managed with a known fault, planned,
or left out with the reason. [`SPEC.md`](../SPEC.md#managed-settings) describes
how the managed ones behave.

A setting belongs in drifty when a team managing its organization's repositories
would want it in the config. The list is as of 2026-12-25, from GitHub's REST
description, its GraphQL schema and its documentation. No live repository was
read, so a default those sources do not settle is marked open.

## Managed

drifty compares and fixes these, unless the note says otherwise.

| Area | Settings | Note |
| --- | --- | --- |
| General | description, homepage, topics, default branch, issues, projects, wiki, discussions, template, web commit sign-off, archived | The default branch is chosen among existing branches, never renamed |
| Visibility | public, private, internal | Reported, never changed: going public exposes code, going private detaches forks |
| Forking | allow forking | Organization repositories only |
| Merging | merge, squash and rebase, auto-merge, update branch, delete branch on merge, titles and messages of merge and squash commits | |
| Security | Dependabot alerts and security updates, private vulnerability reporting, immutable releases, Advanced Security, code scanning default setup | Code scanning default setup is on or off only |
| Secret scanning | scanning, push protection, validity checks, non-provider patterns, AI detection, delegated dismissal, delegated bypass and its reviewers | |
| Actions | workflow token permissions, whether Actions may create and approve pull requests | |
| Secrets and variables | of Actions and of environments | GitHub never returns a secret's value, so drifty tracks it in its state file |
| Environments | reviewers, wait timer, self-review, branch and tag policies | Undeclared environments are only reported |
| Rulesets | targets, conditions, enforcement, bypass list, every rule in the REST description | |
| Classic branch protection | per branch | Public repositories only |
| Pages | build type, source | |
| Webhooks | all fields | |
| Access | collaborators, teams | Undeclared ones are only reported |
| Custom properties | values | Organization repositories; only the named properties, and a value cannot be removed |

## Known faults

"Probably" marks what follows from the code and GitHub's description but has not
been tried against GitHub.

### Defaults

`config/drifty.pkl` promises GitHub's defaults, but these differ from what
GitHub documents. Until they are corrected, declare the value you want.

| Field | drifty | GitHub's documentation |
| --- | --- | --- |
| `defaultWorkflowPermissions`, `canApprovePullRequestReviews` | `write`, `true` | `read`, `false`; a repository inherits from its organization, so no fixed default fits one that changed its own |
| `vulnerabilityAlerts` | `true` | Off; open until read from an untouched repository |
| `requireExtraApprovalForUnattributedChanges` in a ruleset | `false` | On, for new and existing rulesets |

### Rulesets

- Code scanning rules are compared by tool name, so a changed alert threshold
  goes unreported.
- Name and e-mail pattern rules are compared by pattern, so a changed operator,
  negation or label goes unreported.
- With an empty bypass list in the config, actors on GitHub's list go unreported.
- With no merge methods in the config, which means all of them, a restriction on
  GitHub goes unreported.
- The schema lacks `sha` and `do_not_enforce_on_create` of a required workflow,
  and a fix of the ruleset probably removes them. The default of
  `do_not_enforce_on_create` is open.
- A rule drifty does not know is not reported, and a fix of the ruleset probably
  removes it.

### Classic branch protection

- Protection on a private repository is never read. A declared one is reported
  missing and written again on every run.
- A rule with a pattern is read as one rule for each branch it matches, and not
  at all when it matches none.
- "Nobody may push" and "nobody may dismiss reviews" read the same as no
  restriction, and a fix of another field turns them off.
- A required check without an app is meant to accept any app. GitHub instead
  picks the app that last reported the check, so the check probably drifts again.

### Pages, webhooks and collaborators

- Pages are never switched off, although SPEC.md says `--fix` does so when the
  config declares none.
- HTTPS is always demanded for Pages, so a site that cannot have it drifts on
  every run.
- Of two webhooks with the same URL, only the first is compared, and the second
  is not reported.
- The collaborator role `moderate` is read, and exported, as `pull`.
- On a personal account's repository, any collaborator role but `push` probably
  drifts on every run, because GitHub takes roles only for organizations.

## Planned

"When declared" means the field is unset by default, and a check neither reads
nor compares the setting until the config names it. That saves requests, and
avoids imposing a default where GitHub's is unknown or depends on the
organization.

| Setting | Compared | GitHub's default |
| --- | --- | --- |
| Pull requests on or off | always | on |
| Who may open pull requests | always | everyone |
| Who may open issues; Sponsor button (GraphQL only) | when declared | open |
| Signed commits in classic branch protection | always | off |
| Pages: custom domain | when declared | none |
| Pages: HTTPS as a choice | always | on |
| Actions on or off, which actions may run, SHA pinning | when declared | on; the other two open |
| The list of allowed actions | when declared and "selected" | open |
| Approval for workflows on pull requests from forks | when declared, public | first-time contributors |
| Retention of logs, artifacts and checks | when declared | 90 days |
| Use of this repository's actions by other private repositories | always, private | open |
| Workflows from forks of a private repository | always, private | open |
| Workflows enabled or disabled | always | enabled; GitHub disables scheduled ones in public repositories after 60 days without activity |
| Actions policies: who and which events may start workflows | when declared | in public repositories, one that blocks `pull_request_target`; whether the API lists it is open |
| OIDC subject claim | when declared | depends on when the repository was created, renamed or moved |
| Actions cache: retention and size | when declared | 7 days, 10 GB |
| Dependabot secrets | always | none |
| Codespaces secrets; secrets and variables for the Copilot cloud agent | when declared | none |
| Dependabot on self-hosted runners | when declared, private and internal | open |
| Code scanning default setup: query suite, threat model, runner | when declared | `default`, `remote`, `standard` |
| `code_security`, sold apart from Advanced Security | always, private repositories of organizations on a paid plan | open |
| Mode of a secret scanning bypass reviewer | always, organizations | `ALWAYS` |
| GitHub Code Quality | when declared, organizations | open |
| Copilot code review | when declared | partly open |
| Limit on an outsider's open pull requests, and who is exempt | when declared | open |
| Collaborator role `moderate`, custom roles | always, organizations | no collaborators |
| Deploy keys | always | none |
| Autolinks | always | none |
| Labels | only those the config names | GitHub's or the organization's own set |

Whether `--fix` deletes undeclared deploy keys is open: the config can recreate
one, but a key is also a grant of access, and those are only reported.

## Left out

### Settings with an API

| Setting | Reason |
| --- | --- |
| Name | The name is how drifty finds the repository, so a new name is a new entry. |
| Creating, deleting, transferring | These are one-off actions, not settings. |
| Watching the repository | It belongs to a person's account. |
| Temporary interaction limits | They expire, so a declared one would drift again every time. |
| Open invitations | An invitation is a step towards access; drifty reports the person as missing until they accept. |
| Self-hosted runners and their labels | A runner is a machine that registers itself, which a config cannot create. |
| GitHub Apps with access | Access belongs to the app's installation on the account. |
| What an organization grants a repository: secrets, variables, runner groups, immutable releases, Copilot agent, Dependabot access | These are the organization's settings, some of them [managed there](../SPEC.md#organizations). |
| Automatic check suites per app | GitHub offers no way to read the setting back. |
| Custom secret scanning patterns | The API can create a pattern but not publish it. |
| Third-party protection rules on environments | They are a preview, need a separately installed app and cost a request per environment. |
| Languages of code scanning default setup | GitHub detects them as the code changes; a fixed list would hide a new one. |
| AI Scan | It is a preview that spends AI credits, which a bulk tool should not start. |
| Copilot automations and their tags | They are users' tasks with prompts, closer to workflows than to settings. |
| Pages visible to members only | It exists on Enterprise Cloud only. |
| Order and pinning of environments | It only affects display and needs GraphQL, through which drifty does not write yet. |
| Classic protection by pattern, its required deployments and its force-push list | REST lacks them; rulesets cover patterns and required deployments. |
| Second spellings such as `private` or a status check's `contexts` | drifty already writes the same setting through another field. |

### Settings without a usable API

GitHub offers these on its website, and neither REST nor GraphQL can write them
for a repository:

- General: social preview image, closing issues when a linked pull request
  merges, Git LFS files in archives, limiting approvals to people with explicit
  access, limit on branches and tags per push, wiki editing by everyone, commit
  comments, discussion categories, the GitHub Archive Program, reporting content
  to maintainers, automatic exemptions from the pull request limit.
- Environments and Codespaces: administrators bypassing an environment's rules,
  Codespaces prebuilds.
- Security: Copilot Autofix, Dependabot auto-triage rules, who else may see
  alerts, extended metadata for detected secrets, and grouped Dependabot security
  updates, which `dependabot.yml` can set. The dependency graph and approval
  before an alert is dismissed can be set through an organization's
  [code security configurations](../SPEC.md#code-security-configurations).
- Rulesets: the preview rule "Require secret scanning alerts are resolved".
- Copilot: the cloud agent's firewall, MCP servers, checks, workflow approval and
  sandbox size; the remaining code review options; content exclusion, which has
  an API for organizations and enterprises only; Copilot Memory.

E-mail on push and the boxes on the repository's front page have no API field
either, and no current help page confirms that they still exist.

## Checking the list against GitHub

No test notices a new endpoint. `GitHubApiContractTest` reports new fields, but
only at endpoints drifty already models. To see the rest, list every write
operation with its request fields:

```bash
python3 download-schemas.py --filter '/repos/{owner}/{repo}'
jq --raw-output '
  .paths | to_entries[]
  | select(.key | startswith("/repos/{owner}/{repo}"))
  | .key as $path | .value | to_entries[]
  | select(.key | IN("post", "put", "patch", "delete"))
  | [.value.requestBody | .. | objects | .properties? | objects | keys[]] as $fields
  | "\(.key) \($path) \($fields | unique | join(","))"
' schemas/openapi.json | sort
```

On 2026-12-25 this printed 274 operations, and each was a setting listed here, an
action such as starting a workflow, or content such as issues and releases.
[github/rest-api-description](https://github.com/github/rest-api-description)
keeps earlier versions of the description; run the `jq` command on the one from
the date above and `diff` the two outputs. Every added line needs a place in this
document or is an action or content. Then move the date.

Three places need reading by hand: the mutations in GitHub's
[GraphQL schema](https://docs.github.com/public/fpt/schema.docs.graphql), the
help pages for settings that exist only on the website, and the endpoints outside
`/repos` that affect one repository, such as team access. The REST description is
incomplete, so a field missing there does not prove that the setting has no API:
the repository update accepts `has_discussions` without listing it.
