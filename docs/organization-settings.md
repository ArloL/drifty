# Organization settings

drifty manages most of the settings GitHub lets an organization on the Free or
Team plan change. This document accounts for all of them, and
[`SPEC.md`](../SPEC.md#organizations) describes how the managed ones behave and
what about them has not been tried on GitHub:

- [Managed](#managed): drifty compares these.
- [With an API](#settings-with-an-api): GitHub's API has something for these, and
  drifty leaves them out.
- [On the website only](#settings-without-a-usable-api): nothing can write them.
- [Enterprise Cloud only](#settings-of-enterprise-cloud).

The list is as of 2026-12-26, from GitHub's REST description, its GraphQL schema
and its documentation. The settings of a single repository have
[a list of their own](repository-settings.md).

## Managed

drifty compares and fixes these, unless the note says otherwise. What it calls
undeclared is on GitHub and not in the config.

| Area | Settings | Note |
| --- | --- | --- |
| [General](../SPEC.md#organization-settings) | name, description, website, company, e-mail, location, Twitter user name, projects of the organization and of repositories, sign-off for commits on the website, deploy keys allowed or not | |
| [Billing e-mail](../SPEC.md#organization-settings) | the address | Compared only when declared; only for an owner's token; GitHub refuses an unverified address |
| [Link of push protection](../SPEC.md#organization-settings) | the address shown to whoever it stops | Compared only when declared; only for an owner's token |
| [Rights of members](../SPEC.md#organization-settings) | base permission for repositories; creating repositories, Pages and teams; forking private repositories | Compared only when declared, except creating internal repositories and forking |
| [Shown by GitHub only](../SPEC.md#organization-settings) | two-factor login required, name of the default branch, names of commenters, starting discussions, and members deleting repositories or issues, changing visibility, inviting outsiders, seeing dependency insights | Reported, never changed; six of the nine compared only when declared |
| [Members](../SPEC.md#organization-members) | who is a member or an owner | A missing one is invited; undeclared ones are only reported |
| [Teams](../SPEC.md#teams) | name, description, secret or not, notifications, parent, members, maintainers | Name and secrecy are compared only when declared; undeclared teams and people are only reported |
| [Organization roles](../SPEC.md#organization-roles) | which teams and people have one | Compared only when declared; undeclared holders are only reported |
| [Limit on pull requests](../SPEC.md#pull-request-limit-of-an-organization) | how many somebody without write access may have open, whether drafts count | Compared only when declared; public repositories only |
| [Issue types](../SPEC.md#issue-types) | name, color, description, on or off | Compared only when declared; undeclared ones are only reported |
| [Issue fields](../SPEC.md#issue-fields) | kind, description, who sees them, options | Compared only when declared; the kind of an existing one is never changed; undeclared fields and options are only reported |
| [Custom properties](../SPEC.md#custom-property-definitions) | the definitions, all fields | Undeclared ones are only reported |
| [Rulesets](../SPEC.md#organization-rulesets) | as for a repository, but for what [GitHub refuses there](../SPEC.md#organization-rulesets), and which repositories they cover | From the Team plan on; undeclared ones are deleted, except those with a rule, a bypass actor or repositories no config can declare |
| [Webhooks](../SPEC.md#organization-webhooks) | as for a repository | Undeclared ones are deleted |
| [Actions policy](../SPEC.md#organization-actions-permissions) | which repositories may run Actions, which actions, SHA pinning, the list of allowed actions | Compared only when declared |
| [Workflow token](../SPEC.md#organization-workflow-permissions) | permissions, whether Actions may create and approve pull requests | |
| [Actions policies](../SPEC.md#actions-policies-of-an-organization) | which events may start which workflows, who may start them, whether a lockfile is required, in which repositories | Compared only when declared; undeclared ones are then deleted, except those for certain actors, or with a rule or repositories no config can declare, which are only reported |
| [Actions, one rule for all repositories](../SPEC.md#one-rule-for-all-repositories) | approval for workflows on pull requests from forks, retention of logs and artifacts, workflows from forks of private repositories, who may have self-hosted runners | Compared only when declared |
| [Actions cache](../SPEC.md#cache-limits-of-an-organization) | most days and gigabytes a repository may allow itself | Compared only when declared; only with a payment method on file |
| [Runner groups](../SPEC.md#runner-groups) | which repositories and workflows may use them | Undeclared ones are deleted, except the default one and those with a runner or a private network |
| [Larger runners](../SPEC.md#larger-runners) | image, size, group, maximum, static addresses | Compared only when declared; paid plans only; costs money; undeclared ones are only reported |
| [OIDC subject claim](../SPEC.md#cloud-logins-of-an-organization) | claim keys, immutable form, custom properties in the token | Compared only when declared; a template can be changed but not removed |
| [Immutable releases](../SPEC.md#immutable-releases-of-an-organization) | enforced in all, chosen or no repositories | Compared only when declared |
| [Code security configurations](../SPEC.md#code-security-configurations) | their switches, enforcement, the default for new repositories, the repositories attached | Undeclared ones are only reported, as are undeclared attachments; GitHub's own can be attached and made the default |
| [Push protection patterns](../SPEC.md#push-protection-patterns) | which kinds of secret it blocks | Compared only when declared; needs a paid plan |
| [AI Scan](../SPEC.md#one-rule-for-all-repositories) | pull requests, whole repositories | Compared only when declared; uses AI credits |
| [Secrets and variables of Actions](../SPEC.md#organization-action-secrets) | value, which repositories get them | GitHub never returns a secret's value, so drifty tracks it in its state file; undeclared secrets are deleted only if drifty pushed them, undeclared variables only reported |
| [Secrets of Dependabot and Codespaces, secrets and variables of Copilot's cloud agent](../SPEC.md#organization-secrets-and-variables-beside-actions) | as for Actions | Compared only when declared; undeclared ones as for Actions |
| [Private registries](../SPEC.md#private-registries) | type, address, login, which repositories use them | Compared only when declared; undeclared ones are deleted only if drifty wrote their password or token |
| [Private repositories Dependabot may read](../SPEC.md#private-repositories-dependabot-may-read) | the list | Compared only when declared; undeclared ones are then taken off it |
| [Copilot](../SPEC.md#copilot-in-an-organization) | code review on or off and its effort, where the cloud agent may work, files it must ignore | Compared only when declared; takes a Copilot plan; ignored files are added only with `allowOverwrite`, undeclared ones stay |
| [Budgets](../SPEC.md#budgets) | product, scope, amount, whether usage stops there, who is told | Compared only when declared; undeclared ones are only reported |

## Settings with an API

### Organization and people

| Setting | Reason |
| --- | --- |
| Login, creating, deleting, archiving | The login is how drifty finds the organization. The others are one-off actions, of which the API of an organization has only the deletion. |
| Creating a repository | It is a one-off action. A declared repository that does not exist is [reported as missing](../SPEC.md#missing-repos). |
| Rules of a ruleset with target `repository`: who may create, delete or transfer a repository, change its visibility, and which names it may have (`repository_create`, `repository_delete`, `repository_transfer`, `repository_name`, `repository_visibility`) | GitHub's REST description does not list these rules. The API took and showed each of them in a disabled ruleset on 2026-12-28. drifty [leaves such a ruleset alone](../SPEC.md#organization-rulesets). |
| Invitations | An invitation is a step towards membership. `--fix` invites a declared [member](../SPEC.md#organization-members) and reports them as missing until they accept. |
| When a user's budget ends | The declared budget would drift from then on. The [budgets](../SPEC.md#budgets) themselves are managed. |
| Billing managers | GitHub has no list of them, only an answer for one person at a time. drifty could check a declared one, with a request each, but never find one the config does not name. |
| Outside collaborators | They are declared as collaborators of [each repository](../SPEC.md#collaborators). Turning a member into one is a one-off action. |
| Blocked people | Blocking somebody answers a single incident. |
| Temporary limit on who may comment, open issues or pull requests | It expires, so a declared one would drift again every time. The lasting [limit on pull requests](../SPEC.md#pull-request-limit-of-an-organization) is managed. |
| Whether a membership is public | Only the member can show it. |
| Automatic choice of reviewers in a team | GitHub shows four of its eight options. A write sets every option it leaves out to its default, so a fix would change the hidden ones unseen. |
| Verified domains | Verifying one takes an entry in the domain's DNS and is done once. |
| Sponsoring, and being sponsored | It is about money and publicity, and only GraphQL can write it. |
| Who may export the organization with GitHub's migration tools | It is granted for one move and then taken back. Only GraphQL can write it. |

### Actions, runners and apps

| Setting | Reason |
| --- | --- |
| Self-hosted runners, their labels, which runner is in which group | A runner is a machine that registers itself, which a config cannot create. |
| Custom images for larger runners, and which runner builds them | A workflow builds an image, so it is content. The [larger runners](../SPEC.md#larger-runners) that use one are managed. |
| Private networks for GitHub-hosted runners, and which runner group uses one | The network is set up in Azure first; GitHub only gets its id. An undeclared [runner group](../SPEC.md#runner-groups) with one is left alone. |
| Who may use Codespaces at the organization's cost | GitHub offers no way to read it back, and is withdrawing the request that writes it. |
| Approving or revoking the access tokens of others | Each is a decision about one person's request, and GitHub lets only apps make it through the API. |
| Installed GitHub Apps, and the repositories they reach | Installing one means that somebody accepts its permissions in the browser. What it reaches belongs to that installation. |
| Custom property values an app supplies, and which app may | They are the app's. The [definitions](../SPEC.md#custom-property-definitions) and the [values on a repository](../SPEC.md#custom-property-values) are managed. |
| User name and password of a webhook | GitHub's description has them, but GitHub refuses both. |

### Security

| Setting | Reason |
| --- | --- |
| Security features switched on for every new repository, or for all at once | GitHub is withdrawing these requests in favor of the [code security configurations](../SPEC.md#code-security-configurations), which drifty manages. |
| Code Security and Secret Protection as separate fields of such a configuration | GitHub takes them but does not show them, so drifty could not compare them. It manages [`advancedSecurity`](../SPEC.md#code-security-configurations) instead, which can be read. That has no `not_set` for each of the two, and GitHub calls its values `code_security` and `secret_protection` deprecated in favor of the separate fields. |
| Custom secret scanning patterns | The API can create a pattern but not publish it. Whether push protection blocks a published one is [managed](../SPEC.md#push-protection-patterns). |
| Security campaigns | A campaign is a piece of work with a deadline. |

### Copilot

| Setting | Reason |
| --- | --- |
| Seats | Adding one buys it. |
| Runner of the code reviews, and whether repositories may choose their own | Once set, it can no longer follow the cloud agent's runner: GitHub has [no request that returns to that](../SPEC.md#copilot-in-an-organization). |
| Plugins of a team | The team's maintainers may assign them too, and a write [replaces them all](../SPEC.md#copilot-in-an-organization), so a fix would take theirs away. |
| Copilot Spaces | They are content. |

### Same setting, other name

- `members_allowed_repository_creation_type` is the old form of the
  `membersCanCreate...Repositories` settings.
- The endpoints for security managers are the old form of
  [`organizationRoles`](../SPEC.md#organization-roles).
- Endpoints that add or remove a single repository, or address a team by its id,
  write what drifty writes as a whole.

### Content and actions

Projects with their fields and entries, packages, migrations, attestations,
deployment records, stopping a member's codespace and resending a webhook are the
organization's content or one-off actions, and not its settings. What belongs to
an enterprise, such as its rulesets and teams, is managed there.

## Settings without a usable API

GitHub offers these on its website, and neither REST nor GraphQL can write them
for an organization. Nine more it at least shows, such as whether two-factor login
is required: drifty [reports those](../SPEC.md#organization-settings).

- **Pull requests and repositories:** allowing only people with explicit access to
  approve pull requests, letting repository administrators rename branches an
  organization ruleset covers, comments on commits, default labels for new
  repositories ([`labels`](../SPEC.md#labels) sets them per repository).
- **Rulesets:** the preview rule "Require secret scanning alerts are resolved".
  REST shows it, but GitHub's REST description does not name it.
- **Sign-in and tokens:** allowing only secure two-factor methods, which kinds of
  personal access token may be used, how long they may live and whether they need
  approval.
- **Apps:** who may request or install GitHub Apps, restrictions on OAuth apps, who
  manages a single GitHub App.
- **People and communication:** moderators, scheduled reminders in Slack, the
  organization's discussions and the repository they live in, the address for
  e-mails from sponsored accounts, IP addresses in the audit log.
- **Profile:** picture, pinned repositories, profile page.
- **Issues:** which [issue types](../SPEC.md#issue-types) show which of the
  [issue fields](../SPEC.md#issue-fields), and in what order.
- **Projects:** basic permission, who may change a project's visibility.
- **Pages and packages:** verified domains for Pages, who may create which kind of
  package, whether packages inherit access from their repository.
- **Dependabot, for all repositories:** grouped security updates, auto-triage
  rules, running on Actions runners, the type of runner
  ([`dependabotRunner`](../SPEC.md#dependabot-runner) sets it per repository).
- **Code scanning, for all repositories:** recommending the extended queries,
  Copilot Autofix, scanning of AI applications, CodeQL model packs, scans of
  inactive repositories.
- **Codespaces:** machine types, idle timeout, retention, number per person, port
  visibility, base images, who owns and pays for them.
- **Copilot:** which features members may use, such as chat, the command line,
  the mobile app and MCP servers, and suggestions that match public code. GitHub
  shows some of these to the API.

## Settings of Enterprise Cloud

drifty is built for what the Free and Team plans offer. These need GitHub
Enterprise Cloud:

| Setting | Besides the plan |
| --- | --- |
| Custom repository roles | drifty gives out [roles that exist](../SPEC.md#custom-repository-roles) and does not define any. |
| Custom organization roles | The same: [`organizationRoles`](../SPEC.md#organization-roles) gives them out. |
| Allowed IP addresses | A mistake locks everybody out, drifty included. |
| SAML single sign-on, SSH certificate authorities | Only the website can set them up, and a mistake locks people out. |
| Revoking somebody's single sign-on credentials | It is an action. |
| Teams filled by the identity provider | The provider decides who is in them. |
| E-mail notifications to verified domains only | Only GraphQL can write it. |
| Announcement banner | It is a message. |
| Validity checks for secrets, as a switch of the organization | The [code security configurations](../SPEC.md#code-security-configurations) have the same switch. |
| Whether Dependabot may read internal repositories | Only Enterprise Cloud has internal repositories. The [list of private ones](../SPEC.md#private-repositories-dependabot-may-read) is managed. |
| Whether new Copilot features start switched on, and which models Copilot may use | GitHub calls both a preview. |
| Values of the properties an enterprise gives its organizations | They are the enterprise's. |

## Checking the list against GitHub

[The way it is done for repositories](repository-settings.md#checking-the-list-against-github)
works here too, with these two lines instead:

```bash
python3 download-schemas.py --filter /orgs --filter /organizations --filter /teams
```

```
  | select(.key | test("^/(orgs|organizations|teams)/"))
```

On 2026-12-26 this printed 223 operations, and each was a setting drifty manages
or one listed here, an action or content.
