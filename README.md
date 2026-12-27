# kim4

[![Maven Central](https://img.shields.io/maven-central/v/org.meshtastic/kim4)](https://central.sonatype.com/artifact/org.meshtastic/kim4)
[![CI](https://github.com/meshtastic/kim4/actions/workflows/ci.yml/badge.svg)](https://github.com/meshtastic/kim4/actions/workflows/ci.yml)
[![codecov](https://codecov.io/gh/meshtastic/kim4/graph/badge.svg)](https://codecov.io/gh/meshtastic/kim4)
[![License: GPL-3.0](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Kotlin Multiplatform](https://img.shields.io/badge/Kotlin-Multiplatform-blue.svg?logo=kotlin)](https://kotlinlang.org)

Decoder for [im4](https://github.com/jp-bennett/im4), the Meshtastic format for a
small vector and raster image in one packet, in pure Kotlin Multiplatform. It runs
on Android, Apple platforms, the JVM, Linux, Windows, JS and Wasm, with zero
runtime dependencies.

```kotlin
when (val result = Im4.decode(packet)) {
    is Im4Result.Decoded -> draw(result.document)
    is Im4Result.Unsupported -> showUpdateHint() // sent by a newer version of the format
    is Im4Result.Invalid -> log(result.reason)
}
```

kim4 decodes. It doesn't encode, and it doesn't draw: `Im4Document` lists the
figures for your canvas, and im4's
[rendering rules](https://github.com/jp-bennett/im4#rendering) say how each one
looks.

The im4 format is still a draft, so a kim4 release follows the im4 commit named in
[`scripts/README.md`](scripts/README.md).

## Colors

A figure's `fill` and `stroke` index the document's palette, and raster pixels name
a color of the profile directly:

```kotlin
val stroke = style.stroke?.let { document.profile.argb(document.palette[it]) }
val pixel = raster.pixels[i].takeIf { it != raster.transparent }?.let(document.profile::argb)
```

Colors are `0xAARRGGBB`.

## On a map

An im4 image carries no position. The message around it gives the north, west and
east edges in 1e-7 degrees, and `Im4MapBounds` works out the south edge from the
image's shape:

```kotlin
val bounds = Im4MapBounds.of(northE7, westE7, eastE7, document.width, document.height)
```

It's null when the edges name no area. `bounds.center(x, y, width, height)` gives
the latitude and longitude of one cell.

## Limits

`Im4.decode` never throws on bad input, and a small packet can't make it build a
huge image. im4 can repeat a figure or a whole group for a few bits, so a document
is rejected as `Invalid` when, with its repeats expanded, it passes any of these:

| Limit | Most |
| --- | --- |
| figures, counting groups and the figures in them | 4096 |
| path points | 16384 |
| bytes of text, in UTF-8 | 16384 |
| raster pixels, all layers together | 262144 |
| nested groups | 8 |

They're proposed for the format in [im4#4](https://github.com/jp-bennett/im4/pull/4).

## Install

```kotlin
implementation("org.meshtastic:kim4:<version>")
```

A snapshot of an unreleased commit has its version in the summary of its
[Snapshot run](https://github.com/meshtastic/kim4/actions/workflows/snapshot.yml), and
it needs the snapshot repository. Central deletes a snapshot after 90 days.

```kotlin
maven("https://central.sonatype.com/repository/maven-snapshots/")
```

Android consumes the `jvm` artifact, which is Java 17 bytecode. There's no Android
target, so building the library needs no Android SDK.

Swift takes a static `Kim4.xcframework` through Swift Package Manager (SwiftPM).
Each GitHub release attaches `Kim4.xcframework.zip` and a `Package.swift` whose
`binaryTarget` names it by URL and checksum. Copy that `binaryTarget` into your own
package. A Snapshot run attaches the same framework, to use as a local
`binaryTarget(name:path:)`.

```swift
import Kim4

switch Im4.shared.decode(data: packet) {
case let decoded as Im4ResultDecoded:
    for case let path as Im4FigurePath in decoded.document.figures {
        draw(path.points, closed: path.closed)
    }
case let failure as Im4ResultInvalid:
    log(failure.reason)
default:
    showUpdateHint()
}
```

It covers iOS 15, macOS 12, tvOS 15, watchOS 9, Mac Catalyst 15 and visionOS 1,
device and simulator; macOS and the tvOS and watchOS simulators are Apple silicon only. Kotlin/Native has no Catalyst or visionOS target, so those
slices are the iOS binaries relabeled, and CI runs the tests on them the same way.

## Conformance

The tests hold 17,000 inputs, valid and damaged, and what im4's own Dart decoder
makes of each: documents, raster layers and texts from the corpora im4 checks its
C++ decoder with, on both sides of every limit. They're compiled into the common
test sources, so CI runs them on `jvm`, `js`, `wasmJs`, `linuxX64`, `macosArm64`,
`iosSimulatorArm64` and `mingwX64`, plus the relabeled Mac Catalyst and visionOS
binaries. The other targets are compiled but not run. `scripts/` regenerates the
inputs from a pinned im4 commit.

## Targets

`jvm` · `js` · `wasmJs` · `wasmWasi` · `iosArm64` · `iosSimulatorArm64` ·
`iosX64` · `macosArm64` · `tvosArm64` · `tvosSimulatorArm64` · `watchosArm64` ·
`watchosDeviceArm64` · `watchosSimulatorArm64` · `linuxX64` · `linuxArm64` ·
`mingwX64` · `androidNativeArm32` · `androidNativeArm64` · `androidNativeX64` ·
`androidNativeX86`

## License

GPL-3.0-or-later. The decoder and its tables are ported from
[jp-bennett/im4](https://github.com/jp-bennett/im4), Copyright (c) 2025 zjs81 and
(c) 2026 Jonathan Bennett, under the MIT license in [LICENSE-im4](LICENSE-im4).
