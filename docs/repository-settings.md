# Repository settings

drifty manages most of the repository settings GitHub lets you change. This
document accounts for all of them: managed, managed with a known fault, or
left out with the reason. [`SPEC.md`](../SPEC.md#managed-settings) describes
how the managed ones behave.

A setting belongs in drifty when a team managing its organization's repositories
would want it in the config. The list is as of 2026-12-25, from GitHub's REST
description, its GraphQL schema and its documentation. Some settings
were also tried on test repositories of a personal account and on a private one
of an organization, on the Free plan, and since 2026-12-28 on private ones of an
organization in an Enterprise Cloud trial. A default that none of this settles is
marked open.

## Managed

drifty compares and fixes these, unless the note says otherwise.

| Area | Settings | Note |
| --- | --- | --- |
| General | description, homepage, topics, default branch, issues, projects, wiki, discussions, pull requests on or off, who may open them, template, web commit sign-off, archived | The default branch is chosen among existing branches, never renamed; who may open pull requests is compared only when declared; a wiki on a private repository only on a paid plan |
| Visibility | public, private, internal | Reported, never changed: going public exposes code, going private detaches forks |
| Issue creation | open to everyone or to collaborators only | Compared only when declared; GraphQL only |
| Sponsor button | shown or not | Compared only when declared; GraphQL only; its links come from `FUNDING.yml` |
| Limit on pull requests | how many somebody without write access may have open, whether drafts count, who is exempt | Compared only when declared; public repositories only; undeclared exemptions are only reported; reading takes write access to Administration |
| Copilot code review | effort, severities left out, custom instructions, MCP servers, search of public repositories | Compared only when declared; a ruleset switches the reviews on |
| Forking | allow forking | Compared only when declared; off only on private and internal repositories of an organization, elsewhere reported as unavailable |
| Merging | merge, squash and rebase, auto-merge, update branch, delete branch on merge, titles and messages of merge and squash commits | Auto-merge on a private repository only on a paid plan; the title and message of a method that is off cannot be changed, so its defaults are not compared and other values are reported as unavailable |
| Security | Dependabot alerts and security updates, private vulnerability reporting, immutable releases, Advanced Security, Code Security, code scanning default setup | Compared only when declared, each by itself; private vulnerability reporting on public repositories only |
| Code Quality | on or off, runner, AI findings | Compared only when declared; organization repositories only; costs money; reading takes write access to Administration |
| AI Scan | pull requests, whole repository, every week | Compared only when declared; uses AI credits; what the organization has off cannot be switched on |
| Secret scanning | scanning, push protection, validity checks, non-provider patterns, AI detection, delegated dismissal, delegated bypass and its reviewers with their mode | All but scanning and push protection are compared only when declared |
| Actions | workflow token permissions, whether Actions may create and approve pull requests | |
| Actions policy | Actions on or off, which actions may run, SHA pinning, the list of allowed actions, approval for workflows on pull requests from forks, retention of logs, artifacts and checks | Compared only when declared; the approval on public repositories only |
| Actions policies | which events may start which workflows, who may start them, whether a lockfile is required | Compared only when declared; undeclared ones are then deleted, except those for certain actors, which are only reported; in public repositories the schema keeps `pull_request_target` blocked; reading takes write access to Administration |
| Actions of a private repository | which other private repositories may use its actions and reusable workflows; whether workflows run for pull requests from forks, with a write token, with secrets, after approval | Compared only when declared; private and internal repositories only |
| Actions cache | days kept, maximum size | Compared only when declared; only for an owner with a payment method on file or a Pro, Team or Enterprise Cloud plan |
| OIDC subject claim | default or chosen claim keys, immutable form | Compared only when declared; an export writes a customized one only |
| Workflows | enabled or disabled | One GitHub disabled for inactivity is enabled again; one somebody disabled by hand is only reported |
| Secrets and variables | secrets of Actions, Dependabot and environments; variables of Actions and environments | GitHub never returns a secret's value, so drifty tracks it in its state file |
| Environments | reviewers, wait timer, self-review, whether administrators may bypass the rules, branch and tag policies | Reviewers, wait timer and self-review on private repositories only with GitHub Enterprise; undeclared environments are only reported; the administrators' bypass is compared only when declared |
| Rulesets | targets, conditions, enforcement, bypass list, every rule in the REST description | Private repositories only on a paid plan; one with a rule drifty does not know is reported, never updated or deleted |
| Classic branch protection | per branch, signed commits included | Private repositories only on a paid plan; the app of a status check is compared only when declared; rules for a pattern are only reported; "nobody may dismiss reviews" is reported, never changed |
| Pages | build type, source, custom domain, HTTPS | The domain is compared only when declared; an undeclared site is only reported |
| Webhooks | all fields | |
| Autolinks | all fields | Compared only when declared; undeclared ones are then deleted |
| Labels | name, color, description, archived | Compared only when declared, and only the labels and fields the config names; others are neither reported nor deleted |
| Access | collaborators, teams, custom roles | Undeclared ones are only reported |
| Deploy keys | title, public key, read-only or not | Compared only when declared; undeclared ones are then only reported, as is a title that differs |
| Custom properties | values | Organization repositories; only the named properties, and a value cannot be removed |
| Codespaces secrets | names and whether drifty's value is still there | Compared only when declared; reading takes write access to Codespaces secrets; undeclared ones are deleted only if drifty pushed them |
| Dependabot's runner | standard, or the label and group of another | Compared only when declared; a labeled one on private and internal repositories with Actions enabled only |
| Secrets and variables of Copilot's cloud agent | secrets as for Codespaces; variables with their values | Compared only when declared; undeclared secrets are deleted only if drifty pushed them, undeclared variables only reported |

## Known faults

"Probably" marks what follows from the code and GitHub's description but has not
been tried against GitHub.

### Defaults

- `defaultWorkflowPermissions` and `canApprovePullRequestReviews` default to
  `read` and `false`, like a personal repository. One in an organization starts
  with the organization's values, so where those are wider it drifts although
  nobody touched it. Declare the value you want.

### Classic branch protection

- A rule for a pattern is reported and neither compared nor changed.
- A declared branch that does not exist and that no rule covers is offered as a
  fix, which GitHub refuses.

### Webhooks and collaborators

- Of two webhooks with the same URL, only the first is compared, and the second
  is not reported.
- A custom role the config does not declare is read at the level GraphQL answers.
  `--fix` asks for the highest role first and leaves a custom one, but a higher
  standard role from a team or the organization hides it, and it is replaced.
- A declared custom role that a higher role hides drifts on every run.
- What GitHub's list of teams answers for the role `moderate` or a custom one is
  not documented.
- On a personal account's repository, any collaborator role but `push` probably
  drifts on every run, because GitHub takes roles only for organizations.

## Left out

### Settings with an API

| Setting | Reason |
| --- | --- |
| Name | The name is how drifty finds the repository, so a new name is a new entry. |
| Creating, also as a fork or from a template, deleting, transferring | These are one-off actions, not settings. |
| Watching the repository | It belongs to a person's account. |
| Temporary interaction limits | They expire, so a declared one would drift again every time. |
| Open invitations | An invitation is a step towards access; drifty reports the person as missing until they accept. |
| Self-hosted runners and their labels | A runner is a machine that registers itself, which a config cannot create. |
| GitHub Apps with access | Access belongs to the app's installation on the account. |
| What an organization grants a repository: secrets, variables, runner groups, immutable releases, Copilot agent, Dependabot access | These are the organization's settings, [managed there](../SPEC.md#organizations). |
| Automatic check suites per app | GitHub offers no way to read the setting back. |
| Custom secret scanning patterns | The API can create a pattern but not publish it. |
| Third-party protection rules on environments | They are a preview, need a separately installed app and cost a request per environment. |
| Languages of code scanning default setup and of Code Quality | GitHub detects them as the code changes; a fixed list would hide a new one. |
| Copilot automations and their tags | They are users' tasks with prompts, closer to workflows than to settings. |
| Pages visible to members only | It exists on Enterprise Cloud only. |
| Projects linked to a repository | Only GraphQL can link them, and they belong to planning. |
| Git hash algorithm | It is fixed when the repository is created. |
| Order and pinning of environments | It only affects display, and only GraphQL has it. |
| Declaring classic protection by pattern | REST lacks it; rulesets cover it. |
| Required deployments of a classic protection | REST lacks them; rulesets have them. `--fix` keeps them, and [never deletes a protection with them](../SPEC.md#settings-only-graphql-shows). |
| Merge queue of a classic protection | No API has it; rulesets have it. `--fix` [never deletes the default branch's protection with one](../SPEC.md#a-merge-queue-from-a-classic-protection). |
| Who may force-push, in a classic protection | REST lacks the list. The nearest is a ruleset of its own that only blocks force pushes, with those people on its bypass list. `--fix` keeps the list, and [never deletes a protection with one](../SPEC.md#settings-only-graphql-shows). |
| Other spellings of settings listed here, such as `private` or a status check's `contexts` | They are the same setting under another field name. |

### Settings without a usable API

GitHub offers these on its website, and neither REST nor GraphQL can write them
for a repository:

- General: social preview image, closing issues when a linked pull request
  merges, Git LFS files in archives, limiting approvals to people with explicit
  access, limit on branches and tags per push, wiki editing by everyone, commit
  comments, discussion categories, the GitHub Archive Program, reporting content
  to maintainers, automatic exemptions from the pull request limit.
- Codespaces: prebuilds.
- Security: Copilot Autofix, opting out of the scan of AI applications, which is
  separate from AI Scan, Dependabot auto-triage rules, who else may see
  alerts, extended metadata for detected secrets, Dependabot malware alerts, which
  have a switch of their own, and grouped Dependabot security updates, which
  `dependabot.yml` can set. GitHub's documentation also mentions a setting for the
  code scanning severities that fail the pull request check. It was not found; what
  blocks a merge is the ruleset rule with alert thresholds, which drifty manages.
  The dependency graph, automatic dependency submission, extended metadata and
  approval before an alert is dismissed can be set through an organization's
  [code security configurations](../SPEC.md#code-security-configurations).
- Rulesets: the preview rule "Require secret scanning alerts are resolved". REST
  shows it, but GitHub's REST description does not name it.
- Copilot: the cloud agent's firewall, MCP servers, checks, workflow approval and
  sandbox size; the remaining code review options; content exclusion, which has
  an API for organizations and enterprises only; Copilot Memory; whether
  automations are allowed and whether starting one takes write access, which the
  API only reads.

E-mail on push and the boxes on the repository's front page have no API field
either, and no current help page confirms that they still exist.

### Content

Milestones, pinned issues and discussions, and whatever is kept in files, such as
issue templates, `CODEOWNERS` and `dependabot.yml`, are a repository's content and
not its settings.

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
keeps earlier versions of the description. Take
`descriptions/api.github.com/dereferenced/api.github.com.2026-03-10.deref.json`
as it was on the date above, run the `jq` command on it and `diff` the two
outputs. Every added line needs a place in this document or is an action or
content. Then move the date. The output holds field names only, so a new value of
an existing enum does not show up.

Three places need reading by hand: the mutations in GitHub's
[GraphQL schema](https://docs.github.com/public/fpt/schema.docs.graphql), the
help pages for settings that exist only on the website, and the endpoints outside
`/repos` that affect one repository, such as team access. The REST description is
incomplete, so a field missing there does not prove that the setting has no API:
the repository update accepts `has_discussions` without listing it.
