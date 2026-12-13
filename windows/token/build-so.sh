#!/bin/bash
# Compila libpocketdeskscard.so (ponte do token, Android arm64) e a põe no jniLibs do app.
# Precisa do Android NDK: ANDROID_NDK_HOME, ou a versão mais nova em ~/android-sdk/ndk.
set -e
AQUI="$(cd "$(dirname "$0")" && pwd)"
APP="$AQUI/../../client/Android/Studio/pocketdesk"
NDK="${ANDROID_NDK_HOME:-$(ls -d ~/android-sdk/ndk/* | sort -V | tail -1)}"
CC="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android30-clang"
OPT="-O2 -fPIC -shared -fvisibility=hidden -Wall -Wextra -Wno-unused-parameter -Wl,-Bsymbolic -Wl,-soname,libpocketdeskscard.so"

mkdir -p "$APP/src/main/jniLibs/arm64-v8a"
"$CC" $OPT -o "$APP/src/main/jniLibs/arm64-v8a/libpocketdeskscard.so" "$AQUI/pocketdeskscard.c" -llog
"$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" "$APP/src/main/jniLibs/arm64-v8a/libpocketdeskscard.so"
ls -l "$APP/src/main/jniLibs/arm64-v8a/libpocketdeskscard.so"
