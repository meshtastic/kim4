# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project
adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [0.1.1] - 2026-12-30

### Added

- `Im4Encoding.elementBytes` says about how many bytes each sketch element takes.
- `Im4EncodeSession.restart` starts an encode of an edited sketch that reuses the photo work, so
  that its first result comes sooner.
- `Im4Sketch.strokeShape` says which line, arrow, rectangle or ellipse a pen stroke nearly is,
  as an `Im4StrokeShape`.

### Changed

- A bending pen stroke that is not closed is sent as a few curves that keep its corners, when
  they cost about as little as the straight pieces did.

## [0.1.0] - 2026-12-28

### Added

- kim4 encodes im4. Describe a drawing, a photo or both with `Im4SketchBuilder`, and
  `Im4Encoder` fits it into the bytes you allow, in steps through an `Im4EncodeSession` or all
  at once with `fit`.
- `Im4PacketBudget` gives the bytes of im4 one Meshtastic packet holds. It is experimental
  until the Meshtastic protobufs are final.
- `Im4.decode` decodes an im4 document, vector or mixed, in every palette profile and text language of
  [jp-bennett/im4](https://github.com/jp-bennett/im4), and rejects one that passes a limit of the format.
- An `Im4Document` is ready to draw: final colors, outlines traced into any path type, bitmaps, and text
  broken into placed lines. `texts` holds the words it shows, for screen readers.
- `mapBoundsOrNull` places an image on a Web Mercator map from the three edges its sender gives, and `baseId` matches
  `PacketMedia.im4_base`. Both are experimental until the Meshtastic protobufs are final.
- An XCFramework for Swift Package Manager covers iOS, macOS, tvOS, watchOS, visionOS and Mac Catalyst. In Swift,
  `Im4.decode` takes a `Data` and `Im4Raster.argbData()` gives one.
- The im4 format is still a draft, so a later 0.x release may follow a change to it.
