# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project
adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [0.1.0] - 2026-12-27

### Added

- `Im4.decode` decodes an im4 document, vector or mixed, in every palette profile and text language of
  [jp-bennett/im4](https://github.com/jp-bennett/im4), and rejects one that passes a limit of the format.
- `Im4MapBounds` places an image on a Web Mercator map from the three edges its sender gives.
- An XCFramework for Swift Package Manager covers iOS, macOS, tvOS, watchOS, visionOS and Mac Catalyst,
  and `Im4.decode` takes a Swift `Data`.
- The im4 format is still a draft and its limits are [proposed](https://github.com/jp-bennett/im4/pull/4), so a later
  0.x release may follow a change to either.
