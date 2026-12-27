# Contributing to kim4

## The rule that matters

Every change keeps `ReferenceCorpusTest` green on **every target**. It compares the
decoder with [im4](https://github.com/jp-bennett/im4)'s own over 17,000 inputs, valid
and damaged. kim4 reads packets from strangers, so what it rejects matters as much as
what it decodes.

Cross-compiling a target isn't testing it. A passing JVM test run says nothing about
Kotlin/Native or Wasm. CI runs the tests on `jvm`, `js`, `wasmJs`, `linuxX64`,
`macosArm64`, `iosSimulatorArm64` and `mingwX64`, plus the relabeled Catalyst
binaries. The visionOS run and the XCFramework build happen in the merge queue, not on
pull requests. A pull request that changes only docs, the changelog or a workflow other
than `ci.yml` skips the macOS and Windows jobs, and `main` reruns them only for a commit
the merge queue did not test; meshtastic/kmp-toolchain's `actions/ci-scope` has the
rules.

## Environment

The build is the [Kotlin Toolchain](https://github.com/JetBrains/kotlin-toolchain):
the `./kotlin` wrapper (`kotlin.bat` on Windows) provisions the Toolchain and
its own JDK, so no JDK needs installing. Kotlin/Native targets need their host:
Apple targets build and test only on macOS, `mingwX64` tests on Windows, and
`linuxX64` tests on Linux. Packaging the XCFramework and setting the version
need [mikefarah/yq](https://github.com/mikefarah/yq) v4.

## Before opening a PR

```shell
./kotlin build
./kotlin test -m kim4 -p jvm -p wasmJs -p linuxX64        # Linux host
scripts/js-test.sh kim4                                   # the js tests, under Node 20.6+
./kotlin test -m kim4 -p macosArm64 -p iosSimulatorArm64  # macOS host
./kotlin check detekt lint -m kim4                        # detekt, ktlint, license headers
./kotlin do lintFormat -m kim4                            # fixes formatting and stamps headers
./kotlin check abi -m kim4                                # macOS host, after ./kotlin build
```

After a public-API change, run
`./kotlin do updateAbi -m kim4` on a macOS host: Apple targets build nowhere else, and the abi plugin
refuses to dump without them. Commit both `api/kim4.api` and `api/kim4.klib.api`.

## Commits and PRs

- Sign off every commit (DCO): `git commit -s`.
- Conventional Commits, imperative mood, with a body that says what and why.
  ktlint and detekt gate CI, and `.editorconfig` is the single source of
  style.
- A change a consumer can notice adds a `changelog.d/<name>.<section>.md`
  fragment and never edits `CHANGELOG.md`: a new or changed public API, a
  behavior change, or a fix to something they could have hit. `<name>` is the PR
  number or a short slug and `<section>` is `breaking`, `added`, `changed`,
  `deprecated`, `removed`, `fixed` or `security`; `changelog.d/README.md` has the
  format. Anything that moves an `api/*.api` dump always needs one, `breaking` if
  the consumer has to change code rather than recompile. Refactors and test-only
  changes need none.
- `CHANGELOG.md` is hand-written and nothing generates it.
  `scripts/changelog.sh check` validates the fragments in CI and `preview` shows
  what the next release folds in. At release `scripts/changelog.sh cut` folds
  them into Unreleased and cuts it without re-rendering the file, and the
  GitHub Release body carries that section verbatim after the library summary.
- Releases are cut from `main` following [RELEASING.md](RELEASING.md), so don't
  bump versions in a feature PR.

## Following im4

The format lives in [jp-bennett/im4](https://github.com/jp-bennett/im4), so propose a
change to it there first. `Im4Tables.kt` and `ReferenceFixtures.kt` are generated from
one pinned im4 commit. [`scripts/README.md`](scripts/README.md) names it and has the
commands. Regenerating from a newer im4 is a deliberate bump of that commit, in its own
commit, with the regenerated files and whatever the decoder needs to match.
