# Follow-ups

Things carried here only because something upstream is unfinished. Each entry
says what to delete once it lands, and how to check.

**An entry is named, never numbered.** The slug before the em dash is its
identifier, and code and commits cite that. A number would be a position, and a
position moves the moment an entry above it is deleted — which is how three
`@GitHubEndpoint` reasons came to point at "entry 3" after the entry above them
went away, naming the wrong follow-up with nothing to notice it. A slug outlives
a deletion above it and a reworded title beside it; renaming one is a rename,
which `grep` finds.

## jna-metadata — self-supplied JNA reachability metadata

**Carrying:** `"com.sun.jna."` in `MAIN_TYPE_PREFIXES`
(`src/test/java/io/github/arlol/githubcheck/ReachabilityMetadata.java`), which
routes the 21 agent-traced `com.sun.jna.*` reflection entries into the
production image instead of the test scope. One of the 21 is required.

**Why:** lazysodium binds through direct mapping (`Native.register`), which
builds the libffi call descriptors in Java rather than native code and
instantiates the parameter types reflectively. `PointerType` implements
`NativeMapped`, so `NativeMappedConverter` constructs a default value for every
`ByReference` parameter, and the metadata repository registers no
`com.sun.jna.ptr.*` type at all. With the block removed the production image
dies at `new SodiumJava()` with

```
NoSuchMethodException: com.sun.jna.ptr.IntByReference.<init>()
    at com.sun.jna.NativeMappedConverter.defaultValue(NativeMappedConverter.java:65)
    at com.sun.jna.Structure$FFIType.get(Structure.java:2255)
    at com.sun.jna.Native.register(Native.java:1982)
```

Verified 2026-09-18 on native-maven-plugin 1.1.10 with JNA 5.19.1: with
`com.sun.jna.ptr.IntByReference` as the only self-supplied entry, `--self-test`
passes both with and without `--config`. The other twenty now come from the
repository:
<https://github.com/oracle/graalvm-reachability-metadata/pull/9121> merged, and
the `Structure$FFIType`, `Structure$FFIType$size_t` and `NativeLong`
constructors it added ship in the plugin's bundled snapshot. Narrowing the carry
to that one type therefore waits on nothing.

**Waiting on:**
<https://github.com/oracle/graalvm-reachability-metadata/pull/10114> —
registers the no-arg constructor of all eight `com.sun.jna.ptr` by-reference
types, with a direct-mapping test that fails if any one of them is dropped.
Still open as of 2026-09-19.

Merging is not enough on its own: the entries have to reach us through a
`native-maven-plugin` release that bundles a metadata repository snapshot
containing them. Re-run the check below after a plugin bump, not after the merge
notification. Renovate raises those bumps — 1.1.12 was awaiting its schedule on
2026-09-19 against the pinned 1.1.10 — so the trigger to watch for is its pull
request landing, not a version appearing on Maven Central.

**How to check whether it can go:**

```bash
# delete every com.sun.jna.* entry from
# src/main/resources/META-INF/native-image/reachability-metadata.json
./mvnw -DskipTests package
./target/drifty-linux-0.0.1-SNAPSHOT --self-test   # must print "self-test OK"
```

A pass means `"com.sun.jna."` comes out of `MAIN_TYPE_PREFIXES`; regenerate both
metadata files afterwards with the sequence in `docs/native-image.md`.

Keep `--self-test` and `NativeExecutableIT.selfTest` regardless — they are the
guard that catches this class of breakage in the shipped binary, not just a
scaffold for this particular workaround.
