// SPDX-License-Identifier: GPL-3.0-or-later
//
// Prints documents and texts as jp-bennett/im4's Dart encoder writes them. Run by gen_encoder_fixtures.py.
//
//   D <document hex>
//   T <utf-8 hex of the text> <bit length> <Im4Txt hex>

import 'dart:convert';
import 'dart:io';
import 'dart:math' as math;

import 'package:im4/im4.dart';
import 'package:im4/src/txt/txt.dart';

const _codec = Im4Codec();
final _random = math.Random(4);

const _sizes = [
  (16, 16),
  (32, 32),
  (40, 24),
  (64, 64),
  (96, 96),
  (128, 96),
  (256, 256),
];

const _profiles = [
  PaletteProfile.master8,
  PaletteProfile.mono,
  PaletteProfile.grayscale16,
  PaletteProfile.dynamicGlobal64,
  PaletteProfile.rgb4096,
];

const _captions = [
  '',
  'a',
  'mesh',
  'On my way',
  'Road closed, use the ridge path',
  'Meet at the north gate at 6:15 PM',
  'TORNADO WARNING until 6:15 PM',
  'QTH Lawton OK 73 de N0CALL',
  'CAPS lock MiXeD case',
  'Battery 42%, back in 10 min.',
  'Ich bin unterwegs',
  'Straße gesperrt, bitte Umweg fahren',
  'Grüße aus Berlin!',
  'Wir treffen uns am Nordtor',
  'Über die Brücke, dann links',
  'Estoy en camino',
  '¿Dónde estás? Aquí no hay nadie',
  'Carretera cortada, usa la otra ruta',
  'Nos vemos en la estación mañana',
  'Batería baja, vuelvo pronto',
  'Я уже в пути',
  'Дорога закрыта, идите по хребту',
  'Встречаемся у северных ворот',
  'Привет, мир!',
  'СРОЧНО: нужна вода',
  'Слава Україні',
  'Добры дзень',
  'Bonjour à tous, ça va ?',
  'Ciao a tutti, è tardi',
  'Mixed English и русский text',
  'line one\nline two',
  'windows\r\nline\rend',
  'cafe\u0301 decompose\u0301 \u0435\u0308ж',
  '1234567890 +-*/=()',
  'emoji 📡🌩️ here',
  '日本語のテキスト and English',
  '«quoted» — “text” … done',
  'ALL CAPS AND then not',
  'iPhone eBay McDonald',
  'a longer run of 中文字符中文字符中文字符中文字符中文字符 text',
];

// Characters the planner has to choose between models, case modes and fallbacks for.
const _alphabet = 'etaoinsrhl dcumfpgwybvkxjqz ETAOINSRHLDCU 0123456789 .,!?:;-\'"()\n'
    'оеаинтсрвлкмдпуяыьгзбчйхжшюцщэфёіїєґў ОЕАИНТСРВЛКМ '
    'éèàçùâêîôûëïüöäßìòÉÀÜÖÄ \u0301\u0300\u0308\u0306 ¿ñáíóú中日📡';

int _margin(int size) => Im4Codec.coordinateMarginForCanvasSize(size);

class _Canvas {
  _Canvas(this.width, this.height, this.palette);
  final int width;
  final int height;
  final List<int> palette;

  int _clamp(int value, int size) => value.clamp(-_margin(size), size + _margin(size) - 1);

  Im4Point point() => _random.nextInt(8) == 0
      ? Im4Point(
          _random.nextInt(width + 2 * _margin(width)) - _margin(width),
          _random.nextInt(height + 2 * _margin(height)) - _margin(height),
        )
      : Im4Point(_random.nextInt(width), _random.nextInt(height));

  Im4Point near(Im4Point from, int reach) => Im4Point(
    _clamp(from.x + _random.nextInt(2 * reach + 1) - reach, width),
    _clamp(from.y + _random.nextInt(2 * reach + 1) - reach, height),
  );

  Im4Point next(Im4Point from) => switch (_random.nextInt(4)) {
    0 => near(from, 3),
    1 => near(from, 8),
    2 => near(from, 30),
    _ => point(),
  };

  int? color(int noneIn) => _random.nextInt(noneIn) == 0 ? null : _random.nextInt(palette.length);

  Im4Style style() => Im4Style(
    fillColor: _random.nextInt(3) == 0 ? color(8) : null,
    strokeColor: color(8),
    strokeWidth: _random.nextInt(3) == 0 ? 1 + _random.nextInt(4) : 1,
  );

  List<Im4Point> path(int count) {
    final points = [point()];
    final reach = [3, 7, 15, 31, 300][_random.nextInt(5)];
    for (var i = 1; i < count; i++) {
      points.add(near(points.last, reach));
    }
    return points;
  }

  List<Im4Point> orthogonal(int count) {
    final points = [point()];
    final reach = [3, 7, 15, 31, 300][_random.nextInt(5)];
    for (var i = 1; i < count; i++) {
      final to = near(points.last, reach);
      points.add(i.isOdd ? Im4Point(to.x, points.last.y) : Im4Point(points.last.x, to.y));
    }
    return points;
  }

  Im4Figure figure({int depth = 0}) {
    final a = point();
    final b = next(a);
    final c = next(a);
    final dot = Im4Style(strokeColor: color(1000) ?? 0, strokeWidth: 1 + _random.nextInt(3));
    switch (_random.nextInt(depth < 2 ? 11 : 10)) {
      case 0:
        return Im4Dot(point: a, style: dot);
      case 1:
        return Im4Line(start: a, end: b, style: style());
      case 2:
        return Im4Line(
          start: a,
          end: _random.nextBool() ? Im4Point(b.x, a.y) : Im4Point(a.x, b.y),
          style: style(),
        );
      case 3:
      case 4:
        // Three different corners.
        final opposite = Im4Point(
          b.x == a.x ? a.x + (a.x > 0 ? -1 : 1) : b.x,
          b.y == a.y ? a.y + (a.y > 0 ? -1 : 1) : b.y,
        );
        final corner = _random.nextBool() ? Im4Point(a.x, opposite.y) : Im4Point(opposite.x, a.y);
        final third = _random.nextInt(3) == 0 && c != a && c != opposite ? c : corner;
        return _random.nextBool()
            ? Im4Rect(first: a, second: opposite, third: third, style: style())
            : Im4Ellipse(first: a, second: opposite, third: third, style: style());
      case 5:
        // An axis along an axis or a 3-4-5 triangle, with the third point square to its middle.
        final k = 1 + _random.nextInt(2);
        final sign = _random.nextBool() ? 1 : -1;
        final x = _random.nextInt(math.max(1, width - 8 * k)), y = 5 * k + _random.nextInt(math.max(1, height - 12 * k));
        final tilted = _random.nextBool();
        final second = tilted ? Im4Point(x + 6 * k, y + 8 * k) : Im4Point(x + 8 * k, y);
        final third = tilted
            ? Im4Point(x + 3 * k - 4 * k * sign, y + 4 * k + 3 * k * sign)
            : Im4Point(x + 4 * k, y + (1 + _random.nextInt(5)) * sign);
        return Im4Ellipse(first: Im4Point(x, y), second: second, third: third, style: style());
      case 6:
        final closed = _random.nextBool();
        return Im4Path(points: path((closed ? 3 : 2) + _random.nextInt(8)), closed: closed, style: style());
      case 7:
        final closed = _random.nextBool();
        return Im4Path(points: orthogonal((closed ? 3 : 2) + _random.nextInt(8)), closed: closed, style: style());
      case 8:
      case 9:
        return Im4Wave(
          start: a,
          end: b,
          depth: (1 + _random.nextInt(math.min(9, math.max(width, height)))) * (_random.nextBool() ? 1 : -1),
          closed: _random.nextBool(),
          style: style(),
        );
      default:
        final children = [for (var i = 0, n = 1 + _random.nextInt(3); i < n; i++) figure(depth: depth + 1)];
        return Im4Group(figures: children, style: _random.nextBool() ? null : style());
    }
  }

  Im4Text text() {
    final size = math.max(width, height);
    return Im4Text(
      origin: point(),
      width: _random.nextBool() ? null : 1 + _random.nextInt(width),
      fontSize: _random.nextInt(3) == 0 ? math.max(1, width * 12 ~/ 100) : 1 + _random.nextInt(size),
      align: Im4TextAlign.values[_random.nextInt(3)],
      text: _captions[_random.nextInt(_captions.length)],
      font: _random.nextInt(4) == 0
          ? Im4TextFont(
              family: Im4FontFamily.values[_random.nextInt(3)],
              bold: _random.nextBool(),
              italic: _random.nextBool(),
            )
          : Im4TextFont.regular,
      style: style(),
    );
  }
}

_Canvas _canvas(int index) {
  final (width, height) = _sizes[index % _sizes.length];
  final profile = _profiles[_random.nextInt(_profiles.length)];
  final palette = <int>{
    Im4Palette.whiteIndexFor(profile),
    Im4Palette.blackIndexFor(profile),
  };
  final entries = profile == PaletteProfile.rgb4096
      ? null
      : profile.isDynamic
      ? Im4DynamicPalette.indicesFor(profile)
      : [for (var i = 0; i < Im4Palette.colorsFor(profile).length; i++) i];
  for (var i = 0; i < 4; i++) {
    palette.add(entries == null ? _random.nextInt(4096) : entries[_random.nextInt(entries.length)]);
  }
  return _Canvas(width, height, palette.toList())..profile = profile;
}

final _profileOf = Expando<PaletteProfile>();

extension on _Canvas {
  set profile(PaletteProfile value) => _profileOf[this] = value;

  Im4Document document(List<Im4Figure> figures) => Im4Document(
    width: width,
    height: height,
    paletteProfile: _profileOf[this]!,
    palette: palette,
    backgroundColor: switch (_random.nextInt(5)) {
      0 => null,
      1 => _random.nextInt(palette.length),
      _ => 0,
    },
    initialStyle: const Im4Style(strokeColor: 1),
    figures: figures,
  );
}

bool _fits(_Canvas canvas, Im4Figure figure) {
  try {
    _codec.encode(canvas.document([figure]));
    return true;
  } on Im4CodecException {
    return false;
  }
}

List<Im4Figure> _vectorFigures(_Canvas canvas) {
  final figures = [for (var i = 0, n = 1 + _random.nextInt(12); i < n; i++) canvas.figure()];
  if (_random.nextInt(3) == 0) {
    var copy = figures[_random.nextInt(figures.length)];
    final dx = _random.nextInt(9) - 4, dy = _random.nextInt(9) - 4;
    final recolor = _random.nextInt(4) == 0;
    final stroke = _random.nextBool();
    for (var i = 0, n = 2 + _random.nextInt(5); i < n; i++) {
      copy = copy.translated(dx, dy);
      // A dot needs a stroke color, so only a fill may go away.
      final next = recolor
          ? copy.withStyle(
              stroke
                  ? copy.style.copyWith(strokeColor: _random.nextInt(canvas.palette.length))
                  : copy.style.copyWith(fillColor: canvas.color(4)),
            )
          : copy;
      if (!_fits(canvas, next)) break;
      figures.add(next);
    }
  }
  if (_random.nextInt(5) == 0) {
    final style = Im4Style(strokeColor: _random.nextInt(canvas.palette.length), strokeWidth: 1 + _random.nextInt(3));
    var at = canvas.point();
    final reach = [3, 7, 31, 300][_random.nextInt(4)];
    for (var i = 0, n = 2 + _random.nextInt(8); i < n; i++) {
      figures.add(Im4Dot(point: at, style: style));
      at = canvas.near(at, reach);
    }
  }
  return figures;
}

String _hex(List<int> bytes) => bytes.map((b) => b.toRadixString(16).padLeft(2, '0')).join();

var _dropped = 0;

/// Prints the document, unless the encoder cannot write it or does not write it the same way twice.
void _emit(Im4Document document) {
  try {
    final bytes = _codec.encode(document);
    if (_hex(_codec.encode(_codec.decode(bytes))) != _hex(bytes)) {
      _dropped++;
      return;
    }
    stdout.writeln('D ${_hex(bytes)}');
  } on Im4CodecException {
    _dropped++;
  }
}

void _emitText(String text) {
  final encoded = Im4TxtCodec.encode(text, options: const Im4TxtEncodeOptions(collectStats: false));
  stdout.writeln('T ${_hex(utf8.encode(text))} ${encoded.bitLength} ${_hex(encoded.data)}');
}

void main() {
  for (var i = 0; i < 1500; i++) {
    final canvas = _canvas(i);
    _emit(canvas.document(_vectorFigures(canvas)));
  }
  for (var i = 0; i < 300; i++) {
    final canvas = _canvas(i);
    final figures = <Im4Figure>[for (var j = 0, n = 1 + _random.nextInt(3); j < n; j++) canvas.text()];
    if (_random.nextInt(3) == 0) figures.insert(_random.nextInt(figures.length), canvas.figure());
    if (_random.nextInt(4) == 0) figures.add(Im4Group(figures: [canvas.text(), canvas.text()]));
    if (_random.nextInt(4) == 0) figures.add(canvas.text());
    _emit(canvas.document(figures));
  }
  _captions.forEach(_emitText);
  final letters = _alphabet.runes.toList();
  for (var i = 0; i < 600; i++) {
    // Runs from one stretch of the alphabet, so that a text reads like one language with others mixed in.
    var from = _random.nextInt(letters.length);
    final runes = <int>[];
    for (var j = 0, n = 1 + _random.nextInt(24); j < n; j++) {
      if (_random.nextInt(6) == 0) from = _random.nextInt(letters.length);
      runes.add(letters[(from + _random.nextInt(14)) % letters.length]);
    }
    _emitText(String.fromCharCodes(runes));
  }
  stderr.writeln('dropped $_dropped documents');
}
