// Prints raster bodies from im4's encoder at level Normal, one per line: profile index, header flags, body in
// hex. The body is what a raster layer carries after its flags, so kim4 decodes it back to the pixels.
//
// Run from an im4 checkout, after `dart pub get`: dart run <this file> <seed> <count>
import 'dart:math' as math;

import 'package:im4/src/palette.dart';
import 'package:im4/src/raster_codec.dart';
import 'package:im4/src/types.dart';

const profiles = [
  PaletteProfile.rgb4096,
  PaletteProfile.rgb4096,
  PaletteProfile.rgb4096,
  PaletteProfile.rgb4096,
  PaletteProfile.mono,
  PaletteProfile.grayscale16,
  PaletteProfile.master8,
  PaletteProfile.master64,
  PaletteProfile.dynamicGlobal64,
  PaletteProfile.dynamicGlobal128,
  PaletteProfile.dynamicGlobal512,
];

void main(List<String> args) {
  final random = math.Random(int.parse(args[0]));
  final count = int.parse(args[1]);
  for (var i = 0; i < count; i++) {
    final image = generate(random);
    final body = Im4RasterCodec().encode(image, compressionLevel: 1, includePacketNonce: false).body;
    final hex = body.skip(1).map((b) => b.toRadixString(16).padLeft(2, '0')).join();
    print('${image.paletteProfile.index} ${body[0] >> 4} $hex');
  }
}

List<int> entriesOf(PaletteProfile profile) {
  if (profile.isDynamic) {
    final size = int.parse(profile.name.substring('dynamicGlobal'.length));
    return [for (var i = 0; i < size; i++) Im4DynamicPalette.globalIndexForProfileColorId(profile, i)];
  }
  final size = switch (profile) {
    PaletteProfile.mono => 2,
    PaletteProfile.grayscale16 => 16,
    PaletteProfile.master8 => 8,
    PaletteProfile.master64 => 64,
    _ => 4096,
  };
  return List.generate(size, (i) => i);
}

Im4RasterImage generate(math.Random random) {
  final profile = profiles[random.nextInt(profiles.length)];
  final entries = entriesOf(profile);
  // Small layers: the Kotlin test re-encodes all of them, and a browser ends a test run after 30 seconds.
  final large = random.nextInt(100) == 0;
  int side() => large ? 65 + random.nextInt(16) : (random.nextBool() ? 1 + random.nextInt(16) : 8 + random.nextInt(25));
  final width = side();
  final height = random.nextInt(3) == 0 ? width : side();
  final colorCount = 1 + random.nextInt(random.nextInt(8) == 0 ? 40 : 8);
  // Neighbors in the profile, or anywhere in it: the two decide which palette form is shortest.
  final base = random.nextInt(entries.length);
  final near = random.nextInt(3) == 0;
  final colors = List.generate(
    colorCount,
    (i) => entries[near ? (base + i) % entries.length : random.nextInt(entries.length)],
  );
  if (random.nextBool() && profile == PaletteProfile.rgb4096) colors[0] = 0xfff;
  int pick() => colors[random.nextInt(colors.length)];
  final pixels = List.filled(width * height, colors[0]);
  void set(int x, int y, int c) {
    if (x >= 0 && y >= 0 && x < width && y < height) pixels[y * width + x] = c;
  }

  switch (random.nextInt(10)) {
    case 0: // smooth, as a quantized photo is
      final a = random.nextDouble() * 0.3, b = random.nextDouble() * 0.3, noise = random.nextDouble() * 1.5;
      for (var y = 0; y < height; y++) {
        for (var x = 0; x < width; x++) {
          final v = math.sin(x * a) + math.cos(y * b) + 2 + random.nextDouble() * noise;
          set(x, y, colors[(v * colors.length / 3).floor() % colors.length]);
        }
      }
    case 1: // noise
      for (var i = 0; i < pixels.length; i++) {
        pixels[i] = pick();
      }
    case 2: // runs
      var color = pick();
      for (var i = 0; i < pixels.length; i++) {
        if (random.nextInt(9) == 0) color = pick();
        pixels[i] = color;
      }
    case 3: // specks on a background
      for (var i = 0; i < 1 + pixels.length ~/ (4 + random.nextInt(40)); i++) {
        set(random.nextInt(width), random.nextInt(height), pick());
      }
    case 4: // rectangles, often apart
      for (var i = 0; i < 1 + random.nextInt(7); i++) {
        final x = random.nextInt(width), y = random.nextInt(height), c = pick();
        final w = 1 + random.nextInt(1 + width ~/ 3), h = 1 + random.nextInt(1 + height ~/ 3);
        for (var dy = 0; dy < h; dy++) {
          for (var dx = 0; dx < w; dx++) {
            set(x + dx, y + dy, c);
          }
        }
      }
    case 5: // pixel art drawn larger than its grid
      final scale = 2 + random.nextInt(4);
      final cells = [for (var i = 0; i < 1024; i++) pick()];
      for (var y = 0; y < height; y++) {
        for (var x = 0; x < width; x++) {
          set(x, y, cells[((y ~/ scale) * 31 + x ~/ scale) % 1024]);
        }
      }
    case 6: // rows that drift from the one above
      final row = [for (var x = 0; x < width; x++) pick()];
      for (var y = 0; y < height; y++) {
        if (random.nextInt(3) == 0) row.add(row.removeAt(0));
        for (var i = 0; i < random.nextInt(3); i++) {
          row[random.nextInt(width)] = pick();
        }
        for (var x = 0; x < width; x++) {
          set(x, y, row[x]);
        }
      }
    case 7: // separate textured patches, as text or a radar picture leaves
      for (var i = 0; i < 2 + random.nextInt(14); i++) {
        final x = random.nextInt(width), y = random.nextInt(height), size = 2 + random.nextInt(6);
        final density = 2 + random.nextInt(3);
        for (var dy = 0; dy < size; dy++) {
          for (var dx = 0; dx < size; dx++) {
            if (random.nextInt(density) != 0) set(x + dx, y + dy, random.nextInt(4) == 0 ? pick() : colors.last);
          }
        }
      }
    case 8: // outlines and lines
      for (var i = 0; i < 1 + random.nextInt(6); i++) {
        var x = random.nextInt(width).toDouble(), y = random.nextInt(height).toDouble();
        final dx = random.nextDouble() * 2 - 1, dy = random.nextDouble() * 2 - 1, c = pick();
        for (var t = 0; t < width + height; t++) {
          set(x.round(), y.round(), c);
          x += dx;
          y += dy;
        }
      }
    default: // one or two solid parts
      final split = random.nextInt(height), other = pick();
      if (random.nextBool()) {
        for (var i = split * width; i < pixels.length; i++) {
          pixels[i] = other;
        }
      }
  }
  final transparent = random.nextInt(12) == 0 ? (random.nextBool() ? pick() : entries[random.nextInt(entries.length)]) : null;
  return Im4RasterImage(
    width: width,
    height: height,
    paletteProfile: profile,
    pixels: pixels,
    transparentColor: transparent,
    encodingVersion: Im4EncodingVersion.v3,
  );
}
