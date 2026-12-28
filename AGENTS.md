# AGENTS.md

Guidance for AI coding agents and maintainers working in this repo. `CLAUDE.md`
imports this file and `GEMINI.md` points here.

## First read

1. `README.md`: what kim4 is, its API, and its limits.
2. `CONTRIBUTING.md`: environment, the gate, DCO sign-off, and PR flow.
3. `scripts/README.md`: which im4 commit this follows, and how the tables and
   fixtures are made from it.
4. The design invariants in this file. Don't violate them.

## What this is

kim4 encodes and decodes im4, the Meshtastic format for a small vector and raster image in one
packet, in pure Kotlin Multiplatform with **zero runtime dependencies**. The format
and its reference implementations (Dart, and a C++ decoder) are in
[jp-bennett/im4](https://github.com/jp-bennett/im4). A change to the format starts
there.

## Layout

- `kim4/src/org/meshtastic/kim4/` holds the whole library. The public API is
  `Im4.kt` (`Im4.decode()`, `Im4Result`), `Im4Document.kt`, `Im4Figure.kt` (the three
  things a document draws) and `Im4MapBounds.kt` (map placement). The rest is
  internal, in two steps. `DocumentDecoder.kt`, `RasterDecoder.kt` and
  `TextDecoder.kt`, one per layer of the format, read a packet into the
  `RawDocument.kt` model, over the bit readers in `Im4Bits.kt`. Then
  `DocumentResolver.kt` and `Outline.kt` turn that into colors and outlines ready
  to draw. `Im4Tables.kt` is **generated**.
  Encoding goes the other way. `Im4Sketch.kt`, `Im4Encoder.kt` and `Im4PacketBudget.kt`
  are its public API. `SketchMapper.kt` turns a sketch into the `RawDocument` model,
  `Fitter.kt` searches for the size and colors that fit, and `DocumentEncoder.kt` and
  `TextEncoder.kt` write the bytes, over `BitWriter.kt`.
- `kim4/src@apple/` adds the functions that take and give Swift's `Data`.
- `samples/im4-png/` draws a packet to a PNG through the public API. Not published.
- `kim4/test/` runs im4's reference corpora. `ReferenceFixtures.kt` is
  **generated**, and `ReferenceCorpusTest.kt` reads it. `EncoderFixtures.kt` is
  **generated** too, and `DocumentEncoderReferenceTest.kt` reads it.
- `kim4/test@jvm/` holds `Im4Dump.kt`, a command line tool for comparing with im4's
  C++ decoder (see `scripts/README.md`).
- `scripts/` holds the generators, pinned to one im4 commit, and the Swift package
  scripts: `swift-package.sh` packages the XCFramework for Swift Package Manager
  (SwiftPM), and `apple-retag.sh` builds it and relabels the iOS binaries as Mac
  Catalyst and visionOS.
- `plugins/` holds Toolchain plugins vendored from
  [meshtastic/kmp-toolchain](https://github.com/meshtastic/kmp-toolchain):
  `abi`, `lint` (ktlint, license headers, Native-safe test names), `kover`,
  `dokka` and `detekt`. Change them there, then re-run
  `scripts/sync-toolchain-plugins.sh <ref> abi detekt dokka kover lint`; CI's
  `--verify` fails on a local edit.

The build is the [Kotlin Toolchain](https://github.com/JetBrains/kotlin-toolchain)
(`./kotlin`): `project.yaml` lists the modules and
`kim4/module.yaml` is the library. The `./kotlin` wrapper provisions the
Toolchain and its own JDK, so the machine's JDK doesn't matter. The library is
a single module, with no BOM.

## Design invariants

- **im4 is the reference.** kim4 accepts and rejects exactly what im4's own decoders
  do, down to their quirks. When the two differ, kim4 is wrong, or im4 has a bug to
  report there. Never fix one side only.
- **The document, text and thorough raster encoders write what Dart writes, byte for
  byte.** Candidates are tried in Dart's order and the first shortest wins.
- **The quick raster encoder is the thorough one with switches.** It has no Dart twin,
  so it is checked by decoding.
- **`Im4.decode` never throws on bad input.** It reads packets from strangers.
  Internal code fails with `invalid()` or `unsupported()`, which `decode` turns into
  a result.
- **The corpus checks the raw model, and nothing checks the drawing against im4 in CI.**
  After a change to `DocumentResolver.kt` or `Outline.kt`, draw a few packets with
  `samples/im4-png` and compare them with im4's Dart renderer.
- **A new kind of figure is a breaking change for callers.** Draw a new command with the
  three there are when it can be.
- **Count, then copy.** A repeat costs a few bits however much it repeats, so
  `DocumentDecoder` counts a figure against the format's limits before it makes the
  copy. New figures and new kinds of repeat go through `counted()`.
- **One common source set.** No `expect`/`actual`, no cinterop of our own and no
  runtime dependency. `src@apple` holds only the `NSData` functions, which need
  Foundation, so an iOS binary still runs unchanged as Mac Catalyst and visionOS
  once `scripts/apple-retag.sh` rewrites its platform.
- **Generated files are generated.** Never hand-edit `Im4Tables.kt` or a
  `*Fixtures.kt`. Regenerate them from the im4 commit named in
  `scripts/README.md`. Following a newer im4 bumps that commit, in its own commit
  with the regenerated files.
- **The corpus runs on every target the Toolchain can run.** Fixtures are embedded as
  Kotlin strings because Kotlin/Native and Wasm have no filesystem in common test
  code. Cross-compiling a target isn't testing it, so CI runs the tests on `jvm`,
  `js`, `wasmJs`, `linuxX64`, `macosArm64`, `iosSimulatorArm64` and `mingwX64`,
  plus the relabeled Catalyst and visionOS binaries and, through
  `scripts/apple-retag.sh`, the tvOS and watchOS simulators. The Toolchain has no
  test runner for wasmWasi; the device, `iosX64` and `linuxArm64`
  targets have no runner in CI. To fit the test runners' time limits, `wasmJs`,
  `js` and the native targets check one raster and document encoder fixture in
  seven; `jvm` checks them all.
- **`explicitApi: strict` and an ABI check with the klib dump.** After any
  public-API change, run `./kotlin build` and then
  `./kotlin do updateAbi -m kim4` on macOS, and commit both `api/kim4.api`
  and `api/kim4.klib.api`. Off a Mac the Toolchain skips the Apple targets, and
  the abi plugin refuses to dump or check without them.
- **Bytecode 17, API 17.** `settings.jvm.release` in `kim4/module.yaml` fixes what
  consumers get, Android included.

## Commands

```shell
./kotlin build                                             # every module; Apple targets only on macOS
./kotlin test -m kim4 -p jvm -p wasmJs -p linuxX64         # Linux host
scripts/js-test.sh kim4                                    # the js tests, under Node
./kotlin test -m kim4 -p macosArm64 -p iosSimulatorArm64   # macOS host
kotlin.bat test -m kim4 -p mingwX64                        # Windows host
scripts/apple-retag.sh test                                # macOS host, after ./kotlin build: Catalyst, visionOS, tvOS, watchOS
./kotlin check detekt lint                                 # detekt, ktlint, license headers, test names
./kotlin do lintFormat -m kim4                             # ktlint --format, and stamps missing headers
./kotlin do dokka -m kim4                                  # HTML API docs in build/dokka/kim4
./kotlin check abi -m kim4                                 # ABI check, macOS, after ./kotlin build
scripts/apple-retag.sh xcframework build/Kim4.xcframework  # macOS host, after ./kotlin build
scripts/swift-package.sh <ZIP_URL>                         # SwiftPM zip and Package.swift
scripts/changelog.sh notes X.Y.Z                           # what a release says
scripts/changelog.sh check                                 # validate changelog.d fragments
scripts/changelog.sh preview                               # [Unreleased] as the cut will fold it
scripts/changelog.sh fold                                  # apply the fragments to CHANGELOG.md
```

`<ZIP_URL>` is the URL the zip will be served from. The `lint` plugin
(`plugins/lint`) runs ktlint, which reads `.editorconfig`, and checks the license
header. JVM coverage: `./kotlin do koverAgent -m kim4`, then
`./kotlin test -m kim4 -p jvm --jvm-args="$(cat build/kover/kim4.jvm-args)"`,
then `./kotlin do koverReport -m kim4` writes `build/kover/kim4.xml`.

## Publishing

Maven Central via `./kotlin publish mavenCentral` (`org.meshtastic:kim4`). The
committed version is the placeholder `0.0.0-SNAPSHOT`; the release tag is the
only version source, and `scripts/set-version.sh` writes it into
`kim4/module.yaml` in CI. Merging a release PR starts `release.yml`; a
dispatch is only for a retry or a dry run. See `RELEASING.md`. Record a
changelog entry as a `changelog.d/<name>.<section>.md` fragment (format in
`changelog.d/README.md`); never edit `CHANGELOG.md` in a PR. Cut sections with
`scripts/changelog.sh`, never by re-rendering the file.

## Conventions

- Commits are **signed off** (DCO): `git commit -s`. The repo owner is the
  commit author, so don't add `Co-Authored-By` trailers.
- Conventional Commits, imperative mood, and a body that says what and why.
- Every source file carries the license header from
  `config/license-header.txt`; `./kotlin do lintFormat` stamps it and
  `./kotlin check lint` checks it.
- A change a consumer can notice gets a `changelog.d` fragment. Anything that
  moves an `api/*.api` dump always does, in the `breaking` section if the
  consumer has to change code rather than recompile.
- Don't auto-commit. Stage changes and describe what you did.
