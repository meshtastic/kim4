#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Builds the SwiftPM XCFramework from the Kotlin Toolchain's klibs, and runs the tests as Mac Catalyst
# and visionOS and on the tvOS and watchOS simulators. Kotlin/Native has no Mac Catalyst or visionOS target. kim4 uses only the Kotlin standard library
# and Foundation, so its iOS binaries run unchanged on both once relabeled: this rewrites the platform in each Mach-O's
# LC_BUILD_VERSION (scripts/macho_platform.py) and touches nothing else.
#
#   scripts/apple-retag.sh xcframework <out.xcframework>
#       After `./kotlin build` on macOS. Links a static, optimized Kim4.framework per Apple target with the
#       Toolchain's konanc, then writes an XCFramework holding iOS, the iOS simulator (arm64 and x86_64),
#       macOS, tvOS, watchOS (arm64_32 and arm64) and the tvOS and watchOS simulators, plus Mac Catalyst (arm64,
#       x86_64), visionOS and the visionOS simulator relabeled from iOS.
#
#   scripts/apple-retag.sh test [catalyst|visionos|tvos|watchos]
#       After `./kotlin build` on macOS, which links the test binaries. Runs the tests as Mac Catalyst
#       arm64, Mac Catalyst x86_64 under Rosetta, and on visionOS, tvOS and watchOS simulators; an argument
#       runs only that part.
#
# KONANC overrides the konanc the script finds in the Toolchain's shared cache.
set -euo pipefail
command -v yq >/dev/null || { echo "$0 needs mikefarah/yq v4: https://github.com/mikefarah/yq" >&2; exit 1; }

root=$(cd "$(dirname "$0")/.." && pwd)
tasks=$root/build/tasks
frameworks=$root/build/frameworks
patch=$root/scripts/macho_platform.py

# The Toolchain names its task directories after the target; konanc wants the konan name.
konan_target() {
  case $1 in
    iosArm64) echo ios_arm64 ;;
    iosSimulatorArm64) echo ios_simulator_arm64 ;;
    iosX64) echo ios_x64 ;;
    macosArm64) echo macos_arm64 ;;
    tvosArm64) echo tvos_arm64 ;;
    tvosSimulatorArm64) echo tvos_simulator_arm64 ;;
    watchosArm64) echo watchos_arm64 ;;
    watchosDeviceArm64) echo watchos_device_arm64 ;;
    watchosSimulatorArm64) echo watchos_simulator_arm64 ;;
    *) echo "unknown target $1" >&2; exit 1 ;;
  esac
}

# The konanc of the Kotlin/Native prebuilt the Toolchain extracted for the module's Kotlin version.
find_konanc() {
  if [ -n "${KONANC:-}" ]; then echo "$KONANC"; return; fi
  local kotlin cache found
  kotlin=$(yq -r '.settings.kotlin.version' "$root/kim4/module.yaml")
  cache=${KOTLIN_SHARED_CACHE_DIR:-$HOME/Library/Caches/JetBrains/Kotlin}
  found=$(find "$cache/extract.cache" -maxdepth 3 -path "*kotlin-native-prebuilt-$kotlin-macos-*/bin/konanc" 2>/dev/null | head -1)
  [ -n "$found" ] || { echo "no konanc for Kotlin $kotlin under $cache/extract.cache - run ./kotlin build first" >&2; exit 1; }
  echo "$found"
}

# link_framework <target>: an optimized static build/frameworks/<target>/Kim4.framework, with the KDoc the
# klib carries exported into its header.
link_framework() {
  local target=$1 klib out
  # Bash 3.2 on macOS has no ${var^}.
  klib=$tasks/_kim4_compile$(printf %s "${target:0:1}" | tr "[:lower:]" "[:upper:]")${target:1}Debug/kim4.klib
  [ -f "$klib" ] || { echo "no $klib - run ./kotlin build on macOS first" >&2; exit 1; }
  out=$frameworks/$target
  rm -rf "$out"
  mkdir -p "$out"
  "$konanc" -p framework -Xstatic-framework -Xexport-kdoc -opt -target "$(konan_target "$target")" \
    -Xinclude="$klib" -Xbinary=bundleId=org.meshtastic.kim4 -o "$out/Kim4" >/dev/null
  [ -d "$out/Kim4.framework" ] || { echo "konanc wrote no $out/Kim4.framework" >&2; exit 1; }
}

# LC_BUILD_VERSION platforms, and floors matching the iOS 15 that Kotlin/Native builds for.
# Mac Catalyst counts in iOS versions: 15.0 is macOS 12.
CATALYST=6 CATALYST_MIN=15.0
XROS=11 XRSIM=12 XROS_MIN=1.0

# retag_archive <thin static archive> <platform> <minos> <out.a>
retag_archive() {
  local in=$1 platform=$2 minos=$3 dst=$4 work o
  work=$(mktemp -d)
  if [ -n "$(ar -t "$in" | sort | uniq -d)" ]; then
    echo "$in has duplicate member names; ar -x would drop objects" >&2
    exit 1
  fi
  (cd "$work" && ar -x "$in")
  for o in "$work"/*.o; do python3 "$patch" "$o" "$platform" "$minos"; done
  xcrun libtool -static -no_warning_for_no_symbols -o "$dst" "$work"/*.o
  rm -rf "$work"
}

# retag_framework <ios framework> <binary> <dst framework> <plist platform> <minos>
retag_framework() {
  local src=$1 binary=$2 dst=$3 plat=$4 minos=$5
  mkdir -p "$dst"
  cp -R "$src/Headers" "$src/Modules" "$src/Info.plist" "$dst/"
  cp "$binary" "$dst/Kim4"
  plutil -replace CFBundleSupportedPlatforms -json "[\"$plat\"]" "$dst/Info.plist"
  plutil -replace MinimumOSVersion -string "$minos" "$dst/Info.plist"
}

xcframework() {
  local out=${1:?usage: scripts/apple-retag.sh xcframework <out.xcframework>}
  local konanc t
  konanc=$(find_konanc)
  for t in iosArm64 iosSimulatorArm64 iosX64 macosArm64 tvosArm64 tvosSimulatorArm64 \
    watchosArm64 watchosDeviceArm64 watchosSimulatorArm64; do
    link_framework "$t"
  done
  local ios=$frameworks/iosArm64/Kim4.framework
  local iosx64=$frameworks/iosX64/Kim4.framework
  local iossim=$frameworks/iosSimulatorArm64/Kim4.framework
  local f

  local work
  work=$(mktemp -d)

  # An XCFramework takes one slice per platform variant, so the simulator slice holds both architectures.
  local sim=$work/iossimulator/Kim4.framework
  mkdir -p "$(dirname "$sim")"
  cp -R "$iossim" "$sim"
  xcrun lipo -create "$iossim/Kim4" "$iosx64/Kim4" -output "$sim/Kim4"

  # One watchOS device slice too: arm64_32, and arm64 for the newest watches. The arm64_32
  # bundle has the lower minimum OS.
  local watch=$work/watchos/Kim4.framework
  mkdir -p "$(dirname "$watch")"
  cp -R "$frameworks/watchosArm64/Kim4.framework" "$watch"
  xcrun lipo -create "$frameworks/watchosArm64/Kim4.framework/Kim4" \
    "$frameworks/watchosDeviceArm64/Kim4.framework/Kim4" -output "$watch/Kim4"

  # Mac Catalyst takes the macOS bundle layout, one fat binary under Versions/A.
  local cat=$work/maccatalyst/Kim4.framework
  mkdir -p "$cat/Versions/A/Resources"
  retag_archive "$ios/Kim4" "$CATALYST" "$CATALYST_MIN" "$work/catalyst-arm64.a"
  retag_archive "$iosx64/Kim4" "$CATALYST" "$CATALYST_MIN" "$work/catalyst-x86_64.a"
  xcrun lipo -create "$work/catalyst-arm64.a" "$work/catalyst-x86_64.a" -output "$cat/Versions/A/Kim4"
  cp -R "$ios/Headers" "$ios/Modules" "$cat/Versions/A/"
  cp "$ios/Info.plist" "$cat/Versions/A/Resources/Info.plist"
  plutil -replace CFBundleSupportedPlatforms -json '["MacOSX"]' "$cat/Versions/A/Resources/Info.plist"
  plutil -remove MinimumOSVersion "$cat/Versions/A/Resources/Info.plist"
  plutil -replace LSMinimumSystemVersion -string 12.0 "$cat/Versions/A/Resources/Info.plist"
  ln -s A "$cat/Versions/Current"
  for f in Kim4 Headers Modules Resources; do ln -s "Versions/Current/$f" "$cat/$f"; done

  retag_archive "$ios/Kim4" "$XROS" "$XROS_MIN" "$work/xros.a"
  retag_framework "$ios" "$work/xros.a" "$work/xros/Kim4.framework" XROS "$XROS_MIN"
  retag_archive "$iossim/Kim4" "$XRSIM" "$XROS_MIN" "$work/xrsimulator.a"
  retag_framework "$iossim" "$work/xrsimulator.a" "$work/xrsimulator/Kim4.framework" XRSimulator "$XROS_MIN"

  local args=()
  for f in "$ios" "$sim" "$frameworks/macosArm64/Kim4.framework" "$frameworks/tvosArm64/Kim4.framework" \
    "$frameworks/tvosSimulatorArm64/Kim4.framework" "$watch" \
    "$frameworks/watchosSimulatorArm64/Kim4.framework" "$cat" "$work/xros/Kim4.framework" \
    "$work/xrsimulator/Kim4.framework"; do
    args+=(-framework "$f")
  done
  rm -rf "$out"
  xcodebuild -create-xcframework "${args[@]}" -output "$out" >/dev/null
  rm -rf "$work"
  # The framework holds code ported from jp-bennett/im4, whose license asks for its notice with every copy.
  cp "$root/LICENSE" "$root/LICENSE-im4" "$out/"
  echo "$out: $(plutil -extract AvailableLibraries raw "$out/Info.plist") slices"
}

# run_retagged <test.kexe> <platform> <minos> <label> [launcher...]
run_retagged() {
  local kexe=$1 platform=$2 minos=$3 label=$4 work
  shift 4
  [ -f "$kexe" ] || { echo "no $kexe - run ./kotlin build on macOS first" >&2; exit 1; }
  work=$(mktemp -d)
  cp "$kexe" "$work/test.kexe"
  python3 "$patch" "$work/test.kexe" "$platform" "$minos"
  codesign -f -s - "$work/test.kexe" 2>/dev/null
  echo "== $label"
  "$@" "$work/test.kexe"
  rm -rf "$work"
}

test_catalyst() {
  run_retagged "$tasks/_kim4_linkIosArm64TestDebug/kim4_test.kexe" "$CATALYST" "$CATALYST_MIN" "Mac Catalyst arm64"
  run_retagged "$tasks/_kim4_linkIosX64TestDebug/kim4_test.kexe" "$CATALYST" "$CATALYST_MIN" "Mac Catalyst x86_64" /usr/bin/arch -x86_64
}

# Runs a command with the udid of a simulator of the given runtime appended, booting it if needed.
on_simulator() {
  local runtime=$1 udid booted
  shift
  udid=$(xcrun simctl list devices available -j | python3 -c '
import json, sys
devices = json.load(sys.stdin)["devices"]
print(next((d["udid"] for runtime, ds in sorted(devices.items()) if sys.argv[1] in runtime for d in ds), ""))' "$runtime")
  [ -n "$udid" ] || { echo "no $runtime simulator available - see xcodebuild -downloadPlatform" >&2; exit 1; }
  booted=$(xcrun simctl list devices booted | grep -c "$udid" || true)
  [ "$booted" -gt 0 ] || xcrun simctl boot "$udid"
  xcrun simctl bootstatus "$udid" -b >/dev/null
  "$@" "$udid"
  [ "$booted" -gt 0 ] || xcrun simctl shutdown "$udid"
}

visionos_tests() {
  run_retagged "$tasks/_kim4_linkIosSimulatorArm64TestDebug/kim4_test.kexe" "$XRSIM" "$XROS_MIN" "visionOS simulator" \
    xcrun simctl spawn "$1"
}

# The Toolchain starts tvOS and watchOS test binaries outside a simulator, where they abort.
native_tests() {
  echo "== $1"
  xcrun simctl spawn "$2" "$tasks/_kim4_link$1TestDebug/kim4_test.kexe"
}

test_visionos() { on_simulator xrOS visionos_tests; }
test_tvos() { on_simulator tvOS native_tests TvosSimulatorArm64; }
test_watchos() { on_simulator watchOS native_tests WatchosSimulatorArm64; }

case ${1:-} in
  xcframework) xcframework "${2:-}" ;;
  test)
    case ${2:-} in
      "") test_catalyst; test_visionos; test_tvos; test_watchos ;;
      catalyst) test_catalyst ;;
      visionos) test_visionos ;;
      tvos) test_tvos ;;
      watchos) test_watchos ;;
      *) echo "usage: scripts/apple-retag.sh test [catalyst|visionos|tvos|watchos]" >&2; exit 2 ;;
    esac
    ;;
  *) echo "usage: scripts/apple-retag.sh xcframework <out.xcframework> | test [catalyst|visionos|tvos|watchos]" >&2; exit 2 ;;
esac
