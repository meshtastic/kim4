# Scripts

The generators here carry [jp-bennett/im4](https://github.com/jp-bennett/im4) over to
Kotlin. Every generated file comes from commit
[`968f500e`](https://github.com/jamesarich/im4/commit/968f500e20b3ea97fd5b9ccccbd0a31bc387a7a9), on a
fork: im4 `b5db0f5` plus the format's limits, which are proposed in
[im4#4](https://github.com/jp-bennett/im4/pull/4). Move the pin to im4 itself once that merges.

| Script | Writes |
| --- | --- |
| `gen_tables.py <im4 checkout>` | `Im4Tables.kt`: palettes and text models, from the C++ decoder's tables |
| `gen_fixtures.py <commit> <corpus dir>...` | `ReferenceFixtures.kt`: inputs, and what im4's Dart decoder makes of them |
| `gen_encoder_fixtures.py <im4 checkout>` | `EncoderFixtures.kt`: documents and texts as im4's Dart encoder writes them |
| `gen_raster_fixtures.py <im4 checkout>` | `RasterFixtures.kt`: raster documents as im4's Dart encoder writes them |

## Regenerating

You need the Dart SDK. The two raster corpora take up to half an hour each.

```shell
git clone https://github.com/jamesarich/im4 && cd im4
git checkout 968f500e20b3ea97fd5b9ccccbd0a31bc387a7a9
dart pub get
dart run tool/cpp_corpus.dart build/corpus/main
dart run tool/cpp_corpus_raster_extra.dart build/corpus/raster_extra
dart run tool/cpp_corpus_text_extra.dart build/corpus/text_extra
dart run tool/cpp_corpus_limits.dart build/corpus/limits
cd ../kim4
scripts/gen_tables.py ../im4
scripts/gen_fixtures.py "$(git -C ../im4 rev-parse HEAD)" \
    ../im4/build/corpus/{main,raster_extra,text_extra,limits}
```

The encoder fixtures come from `dart/encoder_fixtures.dart`, run against the checkout after `dart pub get`.
Set `DART` when `dart` is not on the `PATH`.

`check_encoder_with_dart.sh <im4 checkout>` has Dart decode what kim4's encoder writes for seeded sketches and
compares the results. CI has no Dart, so run it by hand before a release.
A count and a first seed may follow the checkout. [`docs/encoder-quality.md`](../docs/encoder-quality.md)
has how to look at what the fit makes of photos.

The generators in im4 use fixed random seeds, so the same commit gives the same files. Following a newer im4
is a deliberate change: update the commit above and commit the regenerated files with it.

The committed fixtures hold every 25th case of `raster_extra`, because all of it is a 15 MB source file. After a
change to `RasterDecoder.kt`, run the JVM tests once with `gen_fixtures.py --all` and don't commit that file.

## Finding a difference

`ReferenceCorpusTest` names the input that decodes differently, in hex. To see where the result differs, or
to compare on inputs of your own, `Im4Dump.kt` in `kim4/test@jvm` speaks the protocol of im4's C++ `im4dump`:
one hex document per line in, one JSON result per line out. im4's `cpp/tools/conformance.mjs` takes a script
that starts `org.meshtastic.kim4.Im4DumpKt` in place of `im4dump`.

## The rest

| Script | Does |
| --- | --- |
| `apple-retag.sh` | Builds the XCFramework, and runs the tests as Mac Catalyst and visionOS |
| `swift-package.sh` | Zips the XCFramework and writes the `Package.swift` that names it |
| `js-test.sh` | Runs the Kotlin/JS tests under Node |
| `set-version.sh` | Sets the published version from the release tag |
| `changelog.sh` | Checks, previews and folds `changelog.d` |
| `sync-toolchain-plugins.sh` | Vendors `plugins/` from meshtastic/kmp-toolchain |
