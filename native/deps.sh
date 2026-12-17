#!/usr/bin/env bash
# Fetch the OpenVPN 3 core and its dependencies at pinned versions, patch asio,
# and build a static OpenSSL for Android arm64. Output: native/third_party/.
# Run again after changing a version: it rebuilds only what is missing.
set -euo pipefail

OPENVPN3_REF=736792f13868fe0a387c98f531a965e16ff4f173
ASIO_TAG=asio-1-38-2
FMT_TAG=12.2.1
LZ4_TAG=v1.11.1
OPENSSL_TAG=openssl-3.5.9
API=26
# Features OpenVPN never uses are left out to keep the engine small.
OPENSSL_OPTS="no-shared no-module no-tests no-docs no-apps no-engine no-ssl3 no-comp no-dtls \
  no-cms no-ts no-ocsp no-cmp no-srp no-ct no-sm2 no-sm3 no-sm4 no-gost no-idea no-seed no-aria \
  no-mdc2 no-rc5 no-whirlpool no-quic no-siphash no-slh-dsa no-ml-dsa no-ec2m no-ocb no-srtp no-sctp"

ROOT="$(cd "$(dirname "$0")" && pwd)"
TP="$ROOT/third_party"
mkdir -p "$TP"

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
NDK="${ANDROID_NDK_ROOT:-$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -1)}"
[ -d "$NDK" ] || { echo "Android NDK not found. Install it with sdkmanager 'ndk;28.2.13676358'." >&2; exit 1; }

fetch() { # dir url ref
  local dir="$TP/$1"
  [ -f "$dir/.ref" ] && [ "$(cat "$dir/.ref")" = "$3" ] && return 0
  rm -rf "$dir"
  git init -q "$dir"
  git -C "$dir" fetch -q --depth 1 "$2" "$3"
  git -C "$dir" checkout -q FETCH_HEAD
  echo "$3" > "$dir/.ref"
  echo "fetched $1 $3"
}

fetch openvpn3 https://github.com/OpenVPN/openvpn3.git "$OPENVPN3_REF"
fetch fmt https://github.com/fmtlib/fmt.git "refs/tags/$FMT_TAG"
fetch lz4 https://github.com/lz4/lz4.git "refs/tags/$LZ4_TAG"

if [ ! -f "$TP/asio/.ref" ] || [ "$(cat "$TP/asio/.ref")" != "refs/tags/$ASIO_TAG" ]; then
  fetch asio https://github.com/chriskohlhoff/asio.git "refs/tags/$ASIO_TAG"
  # OpenVPN 3 needs its asio patches (socket hooks, resolver data access).
  for p in "$TP"/openvpn3/deps/vcpkg-ports/asio/*.patch; do
    git -C "$TP/asio" apply --whitespace=nowarn "$p"
  done
  echo "patched asio"
fi

OSSL_OUT="$TP/openssl-arm64"
if [ ! -f "$OSSL_OUT/.ref" ] || [ "$(cat "$OSSL_OUT/.ref")" != "$OPENSSL_TAG $OPENSSL_OPTS" ]; then
  fetch openssl https://github.com/openssl/openssl.git "refs/tags/$OPENSSL_TAG"
  HOST_TAG=$(ls "$NDK/toolchains/llvm/prebuilt" | head -1)
  rm -rf "$OSSL_OUT"
  (
    cd "$TP/openssl"
    export ANDROID_NDK_ROOT="$NDK"
    export PATH="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin:$PATH"
    # no-module builds the legacy provider into libcrypto (BF-CBC profiles).
    make -s distclean >/dev/null 2>&1 || true
    # shellcheck disable=SC2086
    ./Configure android-arm64 -D__ANDROID_API__=$API --prefix="$OSSL_OUT" --libdir=lib $OPENSSL_OPTS \
      -ffunction-sections -fdata-sections -fvisibility=hidden
    make -s -j"$(sysctl -n hw.ncpu 2>/dev/null || nproc)" build_libs
    make -s install_dev
  )
  echo "$OPENSSL_TAG $OPENSSL_OPTS" > "$OSSL_OUT/.ref"
  echo "built openssl $OPENSSL_TAG"
fi

echo "native deps ready in $TP"
