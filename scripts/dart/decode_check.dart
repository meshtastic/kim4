// Decodes what kim4 encoded with im4's decoder. Each line on stdin is a document in hex, a space, and what kim4
// makes of those bytes, as Im4Dump.kt writes it. Exits 1 when a line differs or none came.
//
// Run from an im4 checkout, after `dart pub get`: dart run <this file>
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:im4/im4.dart';

Future<void> main() async {
  var cases = 0, wrong = 0;
  await for (final line in stdin.transform(utf8.decoder).transform(const LineSplitter())) {
    final space = line.indexOf(' ');
    final hex = line.substring(0, space);
    final ours = jsonDecode(line.substring(space + 1)) as Map<String, dynamic>;
    final bytes = Uint8List.fromList([
      for (var i = 0; i < hex.length; i += 2) int.parse(hex.substring(i, i + 2), radix: 16),
    ]);
    Object? theirs;
    try {
      theirs = jsonDecode(jsonEncode(Im4Json.fromDocument(Im4Codec().decode(bytes))));
    } catch (error) {
      theirs = '$error';
    }
    cases++;
    if (ours['ok'] != true || !same(ours['document'], theirs)) {
      wrong++;
      if (wrong <= 5) stdout.writeln('$hex\n  kim4 ${line.substring(space + 1)}\n  im4  ${jsonEncode(theirs)}');
    }
  }
  stdout.writeln('$wrong of $cases documents differ');
  if (wrong != 0 || cases == 0) exitCode = 1;
}

bool same(Object? a, Object? b) {
  if (a is Map && b is Map) {
    return a.length == b.length && a.keys.every((k) => b.containsKey(k) && same(a[k], b[k]));
  }
  if (a is List && b is List) {
    return a.length == b.length && Iterable<int>.generate(a.length).every((i) => same(a[i], b[i]));
  }
  return a == b;
}
