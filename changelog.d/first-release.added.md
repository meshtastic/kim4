- `Im4.decode` decodes an im4 document, vector or mixed, in every palette profile and text language of
  [jp-bennett/im4](https://github.com/jp-bennett/im4), and rejects one that passes a limit of the format.
- An `Im4Document` is ready to draw: final colors, outlines traced into any path type, bitmaps, and text with its
  box, line height and line breaks. `texts` holds the words it shows, for screen readers.
- `mapBoundsOrNull` places an image on a Web Mercator map from the three edges its sender gives, and `baseId` matches
  `PacketMedia.im4_base`. Both are experimental until the Meshtastic protobufs are final.
- An XCFramework for Swift Package Manager covers iOS, macOS, tvOS, watchOS, visionOS and Mac Catalyst. In Swift,
  `Im4.decode` takes a `Data` and `Im4Raster.argbData()` gives one.
- The im4 format is still a draft and its limits are [proposed](https://github.com/jp-bennett/im4/pull/4), so a later
  0.x release may follow a change to either.
