#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Fits seeded sketches with kim4 and decodes every result with jp-bennett/im4's Dart decoder, which must read the
# same document.
#
#   scripts/check_encoder_with_dart.sh <im4 checkout> [sketches] [first seed]
#
# The checkout is read, not changed. DART and JAVA name those executables when they are not on the PATH.
set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
checkout=$(cd "$1" && pwd)
shift
dart=${DART:-dart}
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

(cd "$root" && ./kotlin build -m kim4 -p jvm)
artifacts=$root/build/artifacts/CompiledJvmArtifact
version=$(sed -n '/^settings:/,/jvm:/s/^ *version: *//p' "$root/kim4/module.yaml")
caches=()
for cache in "$HOME/.cache/JetBrains/Kotlin" "$HOME/Library/Caches/JetBrains/Kotlin"; do
  if [ -d "$cache" ]; then caches+=("$cache"); fi
done
stdlib=$(find "${caches[@]}" -name "kotlin-stdlib-$version.jar" -print -quit)
"${JAVA:-java}" \
  -cp "$artifacts/kim4jvm/kotlin-output:$artifacts/kim4jvmTest/kotlin-output:$stdlib" \
  org.meshtastic.kim4.Im4EncodeDump "$@" | grep -E '^[0-9a-f]+ \{' > "$work/dump.txt"

mkdir "$work/bin"
cp "$root/scripts/dart/decode_check.dart" "$work/bin/"
printf 'name: kim4_check\npublish_to: none\nenvironment:\n  sdk: ^3.9.0\ndependencies:\n  im4:\n    path: %s\n' \
  "'$checkout'" > "$work/pubspec.yaml"
(cd "$work" && "$dart" pub get >/dev/null && "$dart" run bin/decode_check.dart < dump.txt)
