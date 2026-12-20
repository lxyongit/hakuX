#!/usr/bin/env bash
# Build the native core and package it into the Android release APK.
set -Eeuo pipefail

repo=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
jobs=${BUILD_JOBS:-4}
install=false
serial=${ANDROID_SERIAL:-}
while [ "$#" -gt 0 ]; do
  case "$1" in
    --install) install=true; shift ;;
    --serial) serial=${2:?Missing device serial}; shift 2 ;;
    --jobs) jobs=${2:?Missing job count}; shift 2 ;;
    -h|--help)
      cat <<'HELP'
Usage: ./build_apk.sh [--jobs N] [--install] [--serial DEVICE]

Prepares pinned dependencies, builds hakuxcore, copies its native libraries,
and runs android/gradlew :app:assembleRelease. --install also installs the APK
with adb install -r (preserving app data).

Overrides: ANDROID_SDK_ROOT / ANDROID_HOME, ANDROID_NDK / ANDROID_NDK_HOME,
JAVA_HOME, BUILD_JOBS (default 4), NC_DEPS, NATIVE_BUILD_DIR.
Dependencies and outputs are cached under build/. No checksum commands are run.
HELP
      exit 0 ;;
    *) echo "Unknown option: $1 (use --help)" >&2; exit 2 ;;
  esac
done
case "$jobs" in ''|*[!0-9]*|0) echo "--jobs must be a positive integer" >&2; exit 2 ;; esac
for command in cmake ninja python3 git curl tar java patch; do
  command -v "$command" >/dev/null || { echo "Missing required tool: $command" >&2; exit 1; }
done

sdk=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}
if [ -z "$sdk" ] && [ -f "$repo/android/local.properties" ]; then
  sdk=$(python3 - "$repo/android/local.properties" <<'PY'
import sys
from pathlib import Path
for line in Path(sys.argv[1]).read_text().splitlines():
    if line.startswith('sdk.dir='):
        print(line.split('=', 1)[1].replace('\\:', ':').replace('\\\\', '\\'))
        break
PY
  )
fi
if [ -z "$sdk" ]; then
  case "$(uname -s)" in
    Darwin) sdk="$HOME/Library/Android/sdk" ;;
    *) sdk="$HOME/Android/Sdk" ;;
  esac
fi
ndk=${ANDROID_NDK:-${ANDROID_NDK_HOME:-$sdk/ndk/29.0.14206865}}
if [ ! -f "$ndk/build/cmake/android.toolchain.cmake" ]; then
  echo "NDK 29.0.14206865 not found at $ndk; set ANDROID_NDK" >&2
  exit 1
fi
export ANDROID_SDK_ROOT="$sdk" ANDROID_HOME="$sdk" ANDROID_NDK="$ndk"
if [ -z "${JAVA_HOME:-}" ] && [ -x /usr/libexec/java_home ]; then
  JAVA_HOME=$(/usr/libexec/java_home -v 17)
  export JAVA_HOME
fi

deps=${NC_DEPS:-$repo/build/native-deps}
native_build=${NATIVE_BUILD_DIR:-$repo/build/native/core}
mkdir -p "$deps" "$native_build" "$repo/build/logs"
deps=$(cd "$deps" && pwd)
native_build=$(cd "$native_build" && pwd)
log="$repo/build/logs/build-apk-$(date +%Y%m%d-%H%M%S).log"
exec > >(tee -a "$log") 2>&1
trap 'echo "Build failed at line $LINENO. Log: $log" >&2' ERR
echo "Build log: $log"
echo "SDK: $sdk"
echo "NDK: $ndk"
echo "Native dependencies: $deps"

# Extract into staging and mark a completed source tree. The marker records a
# source revision for reuse; it is not a checksum or an integrity check.
fetch_source() {
  local name=$1 url=$2 revision=$3 target="$deps/$1"
  if [ -f "$target/.hakux-source" ] && [ "$(cat "$target/.hakux-source")" = "$revision" ]; then
    echo "Using cached $name ($revision)"
    return
  fi
  if [ -d "$target" ] && [ -n "$(ls -A "$target")" ]; then
    echo "Unmanaged dependency directory: $target; use another NC_DEPS directory" >&2
    return 1
  fi
  local archive="$deps/$name.tar.gz" stage="$deps/.$name.extract"
  echo "Preparing $name ($revision)"
  # A cached archive is only published after curl reports a complete download.
  if [ ! -s "$archive" ]; then
    curl --fail --location --retry 2 --connect-timeout 20 --max-time 600 \
      "$url" --output "$archive.download"
    mv "$archive.download" "$archive"
  fi
  mkdir -p "$stage"
  tar -xzf "$archive" -C "$stage" --strip-components=1
  printf '%s\n' "$revision" > "$stage/.hakux-source"
  rmdir "$target" 2>/dev/null || true
  mv "$stage" "$target"
}

echo "Preparing FEX submodules"
git -C "$repo" submodule update --init external/fex
git -C "$repo/external/fex" submodule update --init \
  External/fmt External/range-v3 External/rpmalloc External/unordered_dense External/xxhash \
  Source/Common/cpp-optparse

fetch_source volk https://codeload.github.com/zeux/volk/tar.gz/refs/tags/vulkan-sdk-1.4.304.0 vulkan-sdk-1.4.304.0
fetch_source glslang https://codeload.github.com/KhronosGroup/glslang/tar.gz/refs/tags/16.1.0 16.1.0
fetch_source spirv_reflect https://codeload.github.com/KhronosGroup/SPIRV-Reflect/tar.gz/refs/tags/vulkan-sdk-1.4.328.0 vulkan-sdk-1.4.328.0
fetch_source vma https://codeload.github.com/GPUOpen-LibrariesAndSDKs/VulkanMemoryAllocator/tar.gz/refs/tags/v3.3.0 v3.3.0
fetch_source SDL3 https://codeload.github.com/libsdl-org/SDL/tar.gz/refs/tags/release-3.4.18 release-3.4.18
fetch_source libslirp https://codeload.github.com/utmapp/libslirp/tar.gz/26be815b86e8d49add8c9a8b320239b9594ff03d 26be815b86e8d49add8c9a8b320239b9594ff03d
fetch_source adrenotools https://codeload.github.com/bylaws/libadrenotools/tar.gz/8fae8ce 8fae8ce
fetch_source linkernsbypass https://codeload.github.com/bylaws/liblinkernsbypass/tar.gz/aa3975893d83ef1bc84c321ec60c65fbf1287887 aa3975893d83ef1bc84c321ec60c65fbf1287887
if [ ! -f "$deps/adrenotools/lib/linkernsbypass/CMakeLists.txt" ]; then
  cp -R "$deps/linkernsbypass/." "$deps/adrenotools/lib/linkernsbypass/"
fi
if [ ! -f "$deps/adrenotools/src/hook/kgsl_context_hook.c" ]; then
  patch -d "$deps/adrenotools" -p1 -N < "$repo/tools/native/adrenotools-kgsl-context-priority.patch"
fi
fetch_source nv2a_vsh_cpu https://codeload.github.com/xemu-project/nv2a_vsh_cpu/tar.gz/561fe80da57a881f89000256b459440c0178a7ce 561fe80da57a881f89000256b459440c0178a7ce
mkdir -p "$deps/root/subprojects"
if [ ! -e "$deps/root/subprojects/nv2a_vsh_cpu" ]; then
  ln -s "$deps/nv2a_vsh_cpu" "$deps/root/subprojects/nv2a_vsh_cpu"
fi

echo "Configuring native core"
cmake -S "$repo/native" -B "$native_build" -G Ninja \
  "-DCMAKE_TOOLCHAIN_FILE=$ndk/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 -DCMAKE_BUILD_TYPE=Release \
  "-DNC_DEPS=$deps" "-DHAKUX_FEX_DIR=$repo/external/fex"
echo "Building native core ($jobs jobs)"
cmake --build "$native_build" --target hakuxcore --parallel "$jobs"
bash "$repo/tools/native/app-libs.sh" "$native_build"
echo "Packaging Android release"
(cd "$repo/android" && ./gradlew :app:assembleRelease)
apk="$repo/android/app/build/outputs/apk/release/app-release.apk"
if [ ! -s "$apk" ]; then
  echo "No signed release APK at $apk; configure android/key.properties" >&2
  exit 1
fi
echo "APK: $apk"
if "$install"; then
  command -v adb >/dev/null || { echo "adb not found" >&2; exit 1; }
  if [ -n "$serial" ]; then
    adb -s "$serial" install -r "$apk"
  else
    adb install -r "$apk"
  fi
fi
