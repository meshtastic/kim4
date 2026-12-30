# kim4

[![Maven Central](https://img.shields.io/maven-central/v/org.meshtastic/kim4)](https://central.sonatype.com/artifact/org.meshtastic/kim4)
[![CI](https://github.com/meshtastic/kim4/actions/workflows/ci.yml/badge.svg)](https://github.com/meshtastic/kim4/actions/workflows/ci.yml)
[![codecov](https://codecov.io/gh/meshtastic/kim4/graph/badge.svg)](https://codecov.io/gh/meshtastic/kim4)
[![License: GPL-3.0](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Kotlin Multiplatform](https://img.shields.io/badge/Kotlin-Multiplatform-blue.svg?logo=kotlin)](https://kotlinlang.org)

Encoder and decoder for [im4](https://github.com/jp-bennett/im4), the Meshtastic format
for a small vector and raster image in one packet, in pure Kotlin Multiplatform. It runs
on Android, Apple platforms, the JVM, Linux, Windows, JS and Wasm, with zero
runtime dependencies.

```kotlin
when (val result = Im4.decode(packet)) {
    is Im4Result.Decoded -> draw(result.document)
    is Im4Result.Unsupported -> showUpdateHint() // sent by a newer version of the format
    is Im4Result.Invalid -> log(result.reason)
}
```

kim4 turns a drawing or a photo into a packet, and a packet into something your canvas
can draw directly. It doesn't draw, so it needs no graphics library.

The im4 format is still a draft, so a kim4 release follows the im4 commit named in
[`scripts/README.md`](scripts/README.md).

## Make one

Describe what the user made in an `Im4Sketch`, in the units of your canvas, and give the
encoder the most bytes it may use. It picks the number of cells and, for a photo, the
colors.

```kotlin
val sketch = im4Sketch(canvas.width, canvas.height) {
    photo(picked) // Im4Photo(pixels, bitmap.width, bitmap.height), built once
    photoCrop(120f, 0f, 1320f, 900f)
    arrow(40f, 200f, 180f, 90f, 0xFFDD2222.toInt(), 6f)
    text("On my way", 16f, 260f, 28f, 0xFFFFFFFF.toInt())
}
val options = Im4EncodeOptionsBuilder(maxBytes = 163).apply { look(Im4Look.Automatic) }.build()
val session = Im4Encoder.start(sketch, options)
while (!session.isFinished && isActive) {
    if (session.advance()) publish(session.result, session.isRefined)
    yield()
}
```

```swift
let options = Im4EncodeOptionsBuilder(maxBytes: 163)
let session = Im4Encoder.shared.start(sketch: builder.build(), options: options.build())
while !session.isFinished && !Task.isCancelled {
    if session.advance() { await publish(session.result, refined: session.isRefined) }
}
```

A session is plain code with no threads of its own, so run it off the main thread. Each
`advance` is at most one attempt: the first result comes soon and later ones are better.
Read `isRefined` after the loop too, since the last step can set it without changing the
result. To abandon an encode, stop calling `advance`. `Im4Encoder.fit` runs one to the end.

The result is `Encoded`, with the encoding to send and alternatives that look different, or
`TooBig`. An encoding's `document` is what the receiver draws, so use it as the preview, and
`toByteArray()` (`toData()` in Swift) is the `im4` field of the message.

A packet holds less than the field's 230 bytes, and how much less depends on how it travels.
`Im4PacketBudget.maxIm4Bytes` gives the figure. It needs `@OptIn(ExperimentalIm4Api::class)`,
like the other parts that follow protobufs that aren't final.

## Pen strokes

Pass every point of a stroke. The encoder thins them, and sends an open stroke that bends
as curves when that costs about as little, keeping its corners.

`sketch.strokeShape(index)` says which line, arrow, rectangle or ellipse a stroke nearly is,
or null, so an app can swap a shaky stroke for the shape. Its start and end go straight to
the builder's `line`, `arrow`, `rectangle` or `ellipse`.

## Draw it

An `Im4Document` has a size in cells, a background color and a flat list of figures to
draw in order. There are three kinds:

| Figure | Draw it by |
| --- | --- |
| `Im4Shape` | tracing its outline into a path, filling it, then stroking it |
| `Im4Raster` | drawing its bitmap at its place, unsmoothed |
| `Im4Text` | laying it out with your font's measurements, then drawing each line |

Positions are in cells from the top left corner, so scale your canvas by its width over
`document.width` and clip to the image. Colors are `0xAARRGGBB`, and 0 paints nothing.

```kotlin
is Im4Shape -> {
    val path = Path()
    figure.trace(object : Im4PathSink {
        override fun moveTo(x: Float, y: Float) = path.moveTo(x, y)
        override fun lineTo(x: Float, y: Float) = path.lineTo(x, y)
        // quadTo, cubicTo and close likewise
    })
    canvas.fill(path, figure.fillArgb)
    canvas.stroke(path, figure.strokeArgb, figure.strokeWidth) // square caps, mitered to 4
}
```

[`samples/im4-png`](samples/im4-png/src/org/meshtastic/kim4/sample/Main.kt) is a whole renderer in one file. It draws
a packet to a PNG:

```shell
./kotlin run -m im4-png -- 83fd25413fd3464ec56baca5ae698b0b outline.png
```

`document.texts` holds the words the image shows, for a screen reader or a notification.

## In a Meshtastic message

These two follow protobufs that aren't final, so they need
`@OptIn(ExperimentalIm4Api::class)`.

`mapBoundsOrNull` places the image on a map, from the north, west and east edges a
`MapArea` gives in 1e-7 degrees. The south edge follows from the image's shape. It's null
when the edges name no area:

```kotlin
val bounds = document.mapBoundsOrNull(area.north_i, area.west_i, area.east_i)
```

`baseId` is the number a later message's `im4_base` uses to name this image as the one it
is drawn over.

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

They're the format's own, set in [im4#4](https://github.com/jp-bennett/im4/pull/4).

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

guard let document = Im4.shared.decode(data: packet).documentOrNull else { return }
for figure in document.figures {
    switch figure {
    case let shape as Im4Shape: draw(shape)
    case let raster as Im4Raster: draw(raster.argbData(), width: raster.width)
    case let text as Im4Text: draw(text)
    default: break
    }
}
```

It covers iOS 15, macOS 12, tvOS 15, watchOS 9, Mac Catalyst 15 and visionOS 1,
device and simulator. macOS and the tvOS and watchOS simulators are Apple silicon only.
Kotlin/Native has no Catalyst or visionOS target, so those slices are the iOS binaries
relabeled, and CI runs the tests on them the same way.

## Conformance

The tests hold 17,000 inputs, valid and damaged, and what im4's own Dart decoder
makes of each: documents, raster layers and texts from the corpora im4 checks its
C++ decoder with, on both sides of every limit. They're compiled into the common
test sources, so CI runs them on `jvm`, `js`, `wasmJs`, `linuxX64`, `macosArm64`,
`iosSimulatorArm64`, `mingwX64` and the tvOS and watchOS simulators, plus the relabeled
Mac Catalyst and visionOS binaries. The other targets are compiled but not run. `scripts/` regenerates the
inputs from a pinned im4 commit.

The encoder is held to im4's Dart encoder the same way: documents and texts must come out
byte for byte.

## Targets

`jvm` · `js` · `wasmJs` · `wasmWasi` · `iosArm64` · `iosSimulatorArm64` ·
`iosX64` · `macosArm64` · `tvosArm64` · `tvosSimulatorArm64` · `watchosArm64` ·
`watchosDeviceArm64` · `watchosSimulatorArm64` · `linuxX64` · `linuxArm64` ·
`mingwX64`

## License

GPL-3.0-or-later. The encoder, the decoder and their tables are ported from
[jp-bennett/im4](https://github.com/jp-bennett/im4), Copyright (c) 2025 zjs81 and
(c) 2026 Jonathan Bennett, under the MIT license in [LICENSE-im4](LICENSE-im4).
