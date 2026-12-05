#!/bin/bash
# Compila libcrypto (OpenSSL) per Android e la copia dove la cerca CMake.
# Uso: ./native-deps/build-openssl.sh
set -euo pipefail

VERSION=3.5.10
SHA256=809c73022dfbda5dc7c6c6908cb838d59cbbace61c02f4e6b5cbf0b3c456ca03
API=28

HERE="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
NDK="$SDK/ndk/27.3.13750724"
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin"
TARBALL="openssl-$VERSION.tar.gz"
OUT="$HERE/../app/src/main/cpp/third_party/openssl"

mkdir -p "$HERE/downloads" "$HERE/work"
if [ ! -f "$HERE/downloads/$TARBALL" ]; then
    curl -fL -o "$HERE/downloads/$TARBALL" \
        "https://github.com/openssl/openssl/releases/download/openssl-$VERSION/$TARBALL"
fi
echo "$SHA256  $HERE/downloads/$TARBALL" | shasum -a 256 -c -

for ABI in armeabi-v7a arm64-v8a; do
    case "$ABI" in
        armeabi-v7a) TARGET=android-arm ;;
        arm64-v8a)   TARGET=android-arm64 ;;
    esac
    BUILD="$HERE/work/openssl-$ABI"
    rm -rf "$BUILD"
    mkdir -p "$BUILD"
    tar -xzf "$HERE/downloads/$TARBALL" -C "$BUILD" --strip-components=1

    echo "== OpenSSL $VERSION per $ABI"
    (
        cd "$BUILD"
        export ANDROID_NDK_ROOT="$NDK"
        export PATH="$TOOLCHAIN:$PATH"
        ./Configure "$TARGET" "-D__ANDROID_API__=$API" no-shared no-tests no-docs no-apps -fPIC >configure.log
        make -j"$(sysctl -n hw.ncpu)" build_generated >build.log 2>&1
        make -j"$(sysctl -n hw.ncpu)" libcrypto.a >>build.log 2>&1
    )

    rm -rf "$OUT/$ABI"
    mkdir -p "$OUT/$ABI/lib" "$OUT/$ABI/include"
    cp "$BUILD/libcrypto.a" "$OUT/$ABI/lib/"
    cp -R "$BUILD/include/openssl" "$OUT/$ABI/include/"
    rm -f "$OUT/$ABI/include/openssl/"*.in
done

cp "$HERE/work/openssl-armeabi-v7a/LICENSE.txt" "$OUT/"
rm -rf "$HERE/work"
echo "Fatto: $OUT"
