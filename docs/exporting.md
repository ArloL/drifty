# Exporting a config

- **The export's byte-identity comes from the exporter's section order, and
  within a section from `Collecting`'s sort.** An export of an unchanged
  account has to produce the identical file twice running, or an adopter who
  commits it reads a later diff as GitHub changing when it was only drifty
  running again. So the header has drifty's version, which may explain a
  difference, and no time; the commit has that.
  `anExportIsByteIdenticalEveryTimeItRuns` pins that, and establishes where it
  comes from by reversing each candidate in turn: `addUnmanagedGroups`' own
  `sorted()` orders the `managed` block, and `addFailureNote` emits each note
  where the exporter puts that group's section, so which section a note lands
  under is the exporter's fixed order and never arrival order. Inside a section
  it is not: `addFailureNote` emits every failure whose group matches, in list
  order, and sorts nothing. A group can fail more than once for one entity —
  `ENVIRONMENT_CONFIG`, `ENVIRONMENT_SECRETS` and `ENVIRONMENT_VARIABLES` read
  per environment, on parallel threads — so `Collecting.failures()`'s sort by
  `(group, reason)` is the only thing ordering those, and it is redundant only
  while a group fails at most once. Keep it, and do not delete a downstream
  `sorted()` believing it is the one carrying the order. A fixture with one
  failure per entity proves none of this: there is one `Collecting` per entity,
  so a single failure sorts trivially — which is why removing the sort leaves
  the suite green and breaks a repository with two failing environments.

- **The exported file is `pkl format` output, not merely valid Pkl.** An
  adopter commits it as their starting config and CI runs `pkl format
  --diff-name-only` over it, so `PklWriter` writes what the formatter would:
  an empty body is `{}` on the line that opens it, and a scalar assignment
  or `amends` clause past `LINE_WIDTH` moves its value to its own line one level
  in. 100 is the formatter's width; the narrower `NOTE_WIDTH` is only where comments wrap,
  which is drifty's own choice — `pkl format` never rewraps one. Those two
  shapes, with the third below, are the whole of it: a block header, a listing
  element and a comment are left where they are however long they get, so do
  not bring them to 80 columns too. Issue #138 was the export failing that check on its first CI
  run.
- **Three shapes, and the third one looks wrong.** `PklWriter`'s model of
  `pkl format` is: an empty body is `{}` on the line that opens it, a scalar
  assignment or `amends` clause past `LINE_WIDTH` moves its value to its own
  line one level in, and a body holding nothing but notes keeps them at the *enclosing* indent
  rather than one level in. The formatter indents a comment to the member it
  precedes, and with no member to precede it falls back to the block's own
  line — so `security {` is followed by `// ...` at `security`'s indent, not
  two spaces past it. The writer reproduces it for the same reason it
  reproduces the other two: the alternative is a rule saying no exporter may
  leave a block holding only notes, spread across a dozen exporters with
  nothing to check it. A pkl release that indents these properly fails
  `PklWriterAgreesWithTheFormatterTest` on the version bump, which is where
  finding out belongs.
- **A note's text is normalised, because a `//` comment ends at a line
  break.** `PklWriter.wrap` splits on any run of whitespace, so a note
  carrying a newline stays one comment instead of dropping everything after
  the break into the file as bare Pkl — no exception, a file that does not
  evaluate. `FetchFailures.firstLine` takes the first line of the one reason
  that comes from somebody else's text, and that is a guard a layer away from
  the syntax it protects; this is the layer that owns the syntax.
- **The writer is also checked against trees nobody wrote down.**
  `PklWriterAgreesWithTheFormatterTest` generates `PklNode` trees and asserts
  the formatter leaves the writer's output alone — which covers parsing too,
  since the formatter cannot format what it cannot parse. Every file the other
  two formatter tests see came out of an exporter, so every string in it is a
  GitHub value somebody put in a fixture; the input space is what this
  reaches, and it is where both shapes above came from. The seeds are fixed:
  a generative test that picks a new one every run reports a failure the next
  run cannot reproduce, and this one runs in CI where nobody is watching. Its
  `shrink` is what replaces a property-testing dependency — the tree that
  fails is a hundred nodes and what a reader needs is the three that matter.
  It only ever removes, so it terminates. Adding a seed is a commit; adding
  jqwik would be a test dependency the native test image needs metadata for.
- **The formatter is asked, not described.** Those three shapes are
  `PklWriter`'s model of `pkl format`, and a model agrees with itself: before
  `pkl-formatter` was a test dependency the only thing that ever disagreed
  with it was an adopter's CI. `PklFormat.assertFormatted` runs the formatter
  the command runs, `ExportRoundTripTest` holds all three exported files to
  it, and `TrackedPklFilesAreFormattedTest` holds the repository's own four —
  which is also where a library that stopped agreeing with the binary would
  show up, since `main.yaml`'s `pkl-format` job checks those same files with
  the CLI. `pom.xml`'s `pkl.version` is the one pin: the generator, the
  formatter and the CLI the workflow downloads all resolve it, and the
  workflow reads it out of the pom with `sed` rather than repeating it.
  Keep `PklWriterTest` anyway — it is what says which shape a change broke,
  where the formatter only says the file differs.
- **A new schema field needs an exporter line.** `SchemaCoverageTest` fails
  the build otherwise, and nothing else would: a field the export omits is one
  the config leaves at its default, so the round-trip test agrees with itself
  and passes.
- **A field the schema leaves unset is held against GitHub's own value.** Unset
  means "not compared", so writing every value would make each exported
  repository pay for reads that find nothing. For a
  protection a written `false` would also have `--fix` undo a later `true`, so
  `Fields.whenOn` writes it only where it is on, and `Fields.whenOff` a right only
  where it is taken away. `UntouchedActionsPolicy` and
  `UntouchedCodeScanning` hold those values with their source. A schema passed
  with `--schema` that declares the field wins over them. `UntouchedLabels`
  knows the labels nobody chose (GitHub's default sets, Dependabot's, those
  without a chosen colour), and an export leaves out each one that is
  unchanged. The OIDC subject claim has no untouched value to hold against,
  since the default form depends on the repository's age, so only a customized
  one is written. A value
  GitHub withheld is not written: `null` would say "not compared" for a reason
  nobody can see.
- **In an organization, its value takes the place of GitHub's own**
  (`OrganizationValues`), for the Actions settings and the AI Scan a repository
  inherits. It is the organization's state on GitHub, not its config. GitHub's
  answer for a repository does not say whether the value is inherited or set
  there, so a deliberate pin to the same value is lost. That is the lesser harm:
  the inherited value written down has `--fix` undo the organization's next
  change in every repository. It works only for a field whose absence means "not
  compared": the workflow permissions have defaults in the schema, so leaving
  them out would drift. The caches stay out of it, since an organization's
  limit there is a maximum. `RepositoryExporter.leftToTheOrganization`
  compares the output with and without the organization, so the note above the
  repositories needs no rule of its own. What a repository has like its code
  security configuration (`OrganizationValues.own`) is left out where the file has
  all configurations.
  `webCommitSignoffRequired = true` is left out too while the organization
  requires it: the schema has a default there, but a check then leaves the
  `false` out of the comparison (`docs/drift-groups.md`).
- **`Fields.nested` is not for a section whose absence means "not compared",
  unless the schema leaves its fields unset.** Those are held against GitHub's
  values (above), so an untouched section is meant to go. Elsewhere the drop
  loses a comparison: `Fields.nested` drops an object with nothing but defaults
  in it. An organization whose
  allow-list equalled the schema's defaults was exported without one, and no
  check compared it again. Build the `PklNode.Field` directly, as the allow-list
  and a ruleset's `pullRequest` do.
- **A setting drifty reports but cannot write is exported as a field AND a
  note.** `OrgSettingsDriftGroup` compares a check-only setting like any
  other and only its writer is null, so a file that omitted the field would
  carry the schema default against GitHub's real value and report drift no
  `--fix` could ever clear. Where the schema leaves the setting unset, no check
  would notice a protection being lifted. The field is what makes the file round-trip; the
  note is what tells a reader drifty will not change it. `visibility` on the
  repository side and the nine check-only organization settings are the
  cases.
- **A group the export could not read is exported as a `managed` exclusion AND
  a note.** `AccountExporter.addUnmanagedGroups` names every
  `FetchFailures.Failure` in the entry's own `managed` block; the note beside
  the section says why. The note alone is what issue #136 was: a `//` comment
  is the one form a later run cannot act on, so the exported file failed on
  exactly the request the export had already failed on. Emit the block before
  the archived branch in `RepositoryExporter.entry` —
  `RepositoryStateReader.fetchState` reads a group for an archived repository
  too.
  A group compared only when declared gets the note alone
  (`leftUnmanaged` in both exporters). A check of the file sends no request for
  it, and the exclusion was a trap: whoever declared the setting later got an OK
  from `--fix`, whose output does not name unmanaged groups; only a check prints
  `Unmanaged: <group>`. Where the schema
  passed with `--schema` declares the setting, a check does send the request, so
  the exclusion stays. `OptInReads` and `OrgOptInReads` answer both. GitHub's own
  code security configurations share a group with the organization's, which are
  always compared, so their read is a part of its own (`FetchFailures.readOptIn`):
  a refusal leaves out `githubCodeSecurityConfigurations` with a note and nothing
  else. The exclusion stays as well where a check
  of the part that was read would find drift (`Failure.partly`): the deploy keys
  of an organization that has disabled them. A value drifty does not know in the
  Copilot code review, Code Quality or issue creation settings, or a rule of the
  Copilot content exclusion in another form than a path, or two of its keys that
  differ only in case, gets the note alone too, and so does a Dependabot runner the config cannot express. The reader hands an export
  `null` for it (`FetchFailures.declarable`), so the file has the known fields
  and loads.
  Classic protection rules GitHub hides from the token without an error count as
  unreadable too (`docs/request-shape.md`).
- **A group read in part is excluded the same way.** GitHub withholds a
  ruleset's bypass list from a token that cannot edit the ruleset, and a file
  without the list says "nobody": a later `--fix` with a stronger token would
  remove everyone on it. The readers record that through
  `FetchFailures.incomplete`, which a check ignores because the drift group
  reports the gap itself. A ruleset rule or bypass actor drifty does not know
  goes the same way (`ActualTypes.unreadParts`), except a rule GraphQL hides,
  which an export does not see (`docs/request-shape.md`). So does `org_settings` for a
  token without owner rights, which does not get to see what members may do
  (`ActualOrganization.showsMemberSettings`). Some of that is compared without
  being declared, so a note alone would not do.
  An organization ruleset whose repositories no config can declare is left out
  besides, since the file would not load with it or would drift
  (`ActualTypes.undeclarableRulesets`). So are a code security configuration the
  schema refuses, and a repository GitHub lists both under one and under a
  configuration of GitHub's (`ActualTypes.attachedTwice`).
  A classic protection rule for a pattern is another case: read in full, but
  no config can declare it, so the file would drift on every run.

- **A key drifty makes up has to be unique in its mapping.** Pkl refuses the
  whole file over one key written twice. Webhooks are the only mapped entries without a
  name on GitHub, so `WebhookExporter.entries` sees all of a mapping at once: host
  and path, and the hook's id where that is not enough. Every hook that clashes
  gets its id, and a key that spells another's with its id does too. If the first
  kept the plain key, deleting that hook would pass it on in the next export, and
  `--fix` would send the other receiver the first one's secret. Not a hash of the
  url either: whoever reads a report could test guesses at the token in it.
  Of several hooks with the same url it writes the first alone, with a note: a
  second entry for a url is a config error, whatever its key.
  All other keys are GitHub's names as GitHub spells them. Where nobody knows
  whether GitHub allows a name twice, the export leaves the entries out with a
  note: organization roles (`OrgOptInExporter`) and larger runners
  (`ActualLargerRunner.undeclarable`).

- **`unknownSecrets` is read back from the file.** `ExportRunner.secretKeys`
  loads the text it is about to write and lists what `DeclaredSecrets` finds
  in it, which is also what a check compares the list with. Gathering the keys
  from GitHub's answers would be a second rule for what each exporter leaves
  out (a webhook with a taken url, a registry no config can declare, the
  secrets of an archived repository), and an entry too many is a config error.
  Which form a key takes also depends on every account in the file: where two
  secrets share a short key, each gets its full one, or its line would go for
  a value that then reaches both. A file that does not load is written without
  the list, with a warning.
- **A schema without `unknownSecrets` gets no list and other notes.**
  `export-defaults.pkl` asks the schema with `hasProperty`, since `--schema`
  may name an older one, in which the property is an error.
