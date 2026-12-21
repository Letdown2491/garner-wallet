#!/bin/sh
# Build scruple-mint's ecash library for Garner: arm64 phones only, stripped of debug symbols,
# which scruple-mint's own script leaves in and which would add 5 MB to the app.
#
#   ANDROID_NDK_HOME=... scripts/build-cash.sh [path to scruple-mint]
set -eu
mint=${1:-$(dirname "$0")/../../scruple-mint}
"$mint/sdk/kotlin/scripts/build-native.sh" android --release --abis arm64-v8a --api 26
lib="$mint/sdk/kotlin/scruple-cash-android/src/main/jniLibs/arm64-v8a/libscruple_cash_ffi.so"
"$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded "$lib"
