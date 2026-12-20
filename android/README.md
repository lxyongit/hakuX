# Building hakuX

The app (this directory) builds no native code itself: it packs the native
core's libraries from `app/src/main/jniLibs`. Build the core first, copy its
libraries in, then build the APK.

## One-command release build

From the repository root:

```sh
./build_apk.sh
```

From this `android` directory, use `../build_apk.sh`. The script prepares fixed
dependency versions under `build/native-deps`, builds the native `hakuxcore`
target, copies the libraries, then runs `./gradlew :app:assembleRelease` here.
Subsequent runs reuse downloaded dependencies and incremental build outputs.
Build logs are saved under `build/logs`.

To also install the signed release while preserving app data:

```sh
./build_apk.sh --install --serial <adb-device-serial>
```

`--jobs N` controls native compilation parallelism (default 4). The existing
`android/key.properties` provides release signing. `NC_DEPS` and
`NATIVE_BUILD_DIR` override dependency and native output directories; a custom
dependency directory must be managed by this script. No checksum commands are
used.

`./gradlew assembleRelease` alone does not compile the emulator core. The app's
`verifyNativeLibraries` task stops the build if `libSDL3.so` or `libhakuxcore.so`
is missing or empty in `app/src/main/jniLibs/arm64-v8a`. If native loading fails
on the device, the activity keeps SDL's error dialog visible without calling
the unavailable JNI methods.

## Toolchain

- Android SDK 36, Build Tools 36.1.0
- NDK 29.0.14206865
- CMake 3.20 or later, Ninja
- JDK 17

## Sources

- The FEX fork ([rfandango/FEX](https://github.com/rfandango/FEX), branch
  `hakuX`) is the submodule `external/fex`, with the FEX submodules it builds
  with:

  ```
  git submodule update --init external/fex
  git -C external/fex submodule update --init External/fmt External/range-v3 \
    External/rpmalloc External/unordered_dense External/xxhash Source/Common/cpp-optparse
  ```

  CMake `HAKUX_FEX_DIR` names another checkout instead.
- The core's third-party sources, outside the repository (CMake `NC_DEPS`):

| Path in `NC_DEPS` | Revision |
|---|---|
| `volk` | 1.4.304 |
| `glslang` | 16.1.0 |
| `spirv_reflect` | vulkan-sdk-1.4.328.0 |
| `vma` | v3.3.0 |
| `SDL3` | release-3.4.18 |
| `adrenotools` | 8fae8ce, with `tools/native/adrenotools-kgsl-context-priority.patch` applied (`git apply`): the KGSL draw context priority hook |
| `root/subprojects/nv2a_vsh_cpu` | 561fe80 |
| `libslirp` | 4.7.0 (26be815b), unmodified: the network's NAT (`native/net/nat.c`) |

## Steps

From the repository root:

```
cmake -S native -B build/native/core -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE=<ndk>/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 -DCMAKE_BUILD_TYPE=Release \
  -DNC_DEPS=<native-deps>
ninja -C build/native/core hakuxcore
bash tools/native/app-libs.sh
cd android
./gradlew assembleDebug
```

`app-libs.sh` copies the core, SDL3 and adrenotools' hook libraries into
`app/src/main/jniLibs`, stripped. Run it again after each core build: the
APK packs whatever is there.

On macOS, `app-libs.sh` detects the NDK at
`$HOME/Library/Android/sdk/ndk/29.0.14206865` and uses its Darwin tools. Set
`ANDROID_NDK` explicitly if your NDK is elsewhere. `ANDROID_NDK_HOME` and
the SDK variables `ANDROID_SDK_ROOT` / `ANDROID_HOME` are also supported.

A release build (`assembleRelease`) is signed with the keystore that
`key.properties` names (`storeFile`, `storePassword`, `keyAlias`,
`keyPassword`).

## Host tests

The HLE layer's pure modules have host tests (any C compiler with CMake):

```
cmake -S tests/hle -B build/hle-tests -G Ninja
ninja -C build/hle-tests
cd build/hle-tests && ctest
```

## Debug builds

Debug builds also carry the Khronos validation layer, which Android loads
on request (see [app/src/debug/jniLibs/arm64-v8a/README.md](app/src/debug/jniLibs/arm64-v8a/README.md)).
