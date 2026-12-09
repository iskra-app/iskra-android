#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 3 ]]; then
    echo "Usage: bash $0 ISKRA_X_SOURCE OPENSSL_TARBALL NEW_ARTIFACT_DIRECTORY" >&2
    exit 2
fi

fail() { echo "$*" >&2; exit 1; }
pin_file=$(cd "$(dirname "$0")" && pwd)/iskra-x-openssl.properties
pin() { awk -F= -v key="$1" '$1 == key { print substr($0, length(key) + 2) }' "$pin_file"; }
sha256() { shasum -a 256 "$1" | awk '{ print $1 }'; }

source_dir=$(cd "$1" && pwd)
archive=$(cd "$(dirname "$2")" && pwd)/$(basename "$2")
output=$(cd "$(dirname "$3")" && pwd)/$(basename "$3")
[[ ! -e "$output" ]] || fail "Artifact directory already exists: $output"
openssl_version=$(pin openssl.version)
openssl_hash=$(pin openssl.sha256)
ndk_version=$(pin ndk.version)
[[ -r "$archive" && $(sha256 "$archive") == "$openssl_hash" ]] || fail "OpenSSL release SHA-256 mismatch"

export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to NDK $ndk_version}"
export ANDROID_NDK_ROOT="$ANDROID_NDK_HOME"
[[ -r "$ANDROID_NDK_HOME/source.properties" ]] || fail "Android NDK source.properties is missing"
actual_ndk=$(sed -n 's/^Pkg.Revision[[:space:]]*=[[:space:]]*//p' "$ANDROID_NDK_HOME/source.properties")
[[ "$actual_ndk" == "$ndk_version" ]] || fail "Android NDK $ndk_version is required, found $actual_ndk"
case $(uname -s) in
    Darwin) toolchain="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/darwin-x86_64/bin" ;;
    Linux) toolchain="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin" ;;
    *) fail "Unsupported Android NDK host" ;;
esac
[[ -x "$toolchain/llvm-readelf" ]] || fail "Android NDK LLVM tools are missing"
export PATH="$toolchain:$PATH"

work=$(mktemp -d "${TMPDIR:-/tmp}/iskra-x-android-sdk.XXXXXX")
staged=
trap 'rm -rf -- "$work"; if [[ -n "$staged" ]]; then rm -rf -- "$staged"; fi' EXIT
mkdir "$work/sdk" "$work/openssl-build"
tar -C "$source_dir" -cf - Cargo.toml Cargo.lock crates tests/fixtures bindings/kotlin | tar -C "$work/sdk" -xf -
source_commit=$(git -C "$source_dir" rev-parse HEAD)
export SOURCE_DATE_EPOCH=$(git -C "$source_dir" show -s --format=%ct "$source_commit")
source_hash=$(cd "$work/sdk"; find . -type f | LC_ALL=C sort | while IFS= read -r file; do shasum -a 256 "$file"; done | shasum -a 256 | awk '{ print $1 }')

tar -C "$work" -xzf "$archive"
(
    cd "$work/openssl-build"
    "$work/openssl-$openssl_version/Configure" android-arm64 -D__ANDROID_API__=29 \
        -Wl,-z,max-page-size=16384 "-ffile-prefix-map=$work=/usr/src/iskra-x" \
        no-shared no-tests no-module no-autoload-config --prefix=/usr --openssldir=/etc/ssl --libdir=lib
    make -j "${ISKRA_X_BUILD_JOBS:-4}" build_libs
    make DESTDIR="$work/openssl-install" install_dev
)

openssl_dir="$work/openssl-install/usr"
export OPENSSL_NO_VENDOR=1 OPENSSL_STATIC=1 OPENSSL_DIR="$openssl_dir"
export AARCH64_LINUX_ANDROID_OPENSSL_NO_VENDOR=1 AARCH64_LINUX_ANDROID_OPENSSL_STATIC=1
export AARCH64_LINUX_ANDROID_OPENSSL_DIR="$openssl_dir"
export AARCH64_LINUX_ANDROID_OPENSSL_LIBS=ssl:crypto
export AARCH64_LINUX_ANDROID_OPENSSL_LIB_DIR="$openssl_dir/lib"
export AARCH64_LINUX_ANDROID_OPENSSL_INCLUDE_DIR="$openssl_dir/include"
export CARGO_ENCODED_RUSTFLAGS="-Clink-arg=-Wl,-z,max-page-size=16384"$'\037'"--remap-path-prefix=$work=/usr/src/iskra-x"
export CARGO_TARGET_DIR="$work/cargo"
(
    cd "$work/sdk"
    cargo ndk --platform 29 -t arm64-v8a build -p iskra-x-sdk --release --locked --offline
)

library="$CARGO_TARGET_DIR/aarch64-linux-android/release/libiskra_x_sdk.so"
llvm-readelf -h "$library" | awk '/Machine:/ && /AArch64/ { found = 1 } END { exit !found }' || fail "SDK ELF is not AArch64"
llvm-readelf -lW "$library" | awk '$1 == "LOAD" { count++; if ($NF != "0x4000") bad = 1 } END { exit !count || bad }' \
    || fail "SDK ELF LOAD alignment is not 16 KiB"
if llvm-readelf -d "$library" | awk '/\(NEEDED\).*lib(crypto|ssl)\.so/ { found = 1 } END { exit !found }'; then
    fail "SDK ELF imports dynamic OpenSSL"
fi
if llvm-nm -D --undefined-only "$library" | awk '/[[:space:]](OPENSSL_|EVP_|CRYPTO_|ERR_|HMAC_|RAND_|PKCS|AES_)/ { found = 1 } END { exit !found }'; then
    fail "SDK ELF imports unresolved OpenSSL symbols"
fi
versions=$(strings "$library" | grep -E '^OpenSSL [0-9]+\.[0-9]+\.[0-9]+' | awk '{print $2}' | LC_ALL=C sort -u)
[[ "$versions" == "$openssl_version" ]] || fail "Unexpected OpenSSL version in SDK ELF: $versions"

staged=$(mktemp -d "$(dirname "$output")/.iskra-x-sdk.XXXXXX")
cp "$library" "$staged/"
cp "$work/sdk/bindings/kotlin/AccountSession.kt" "$staged/"
cp "$work/sdk/bindings/kotlin/android/AndroidAccountStorage.kt" "$staged/"
sdk_version=$(sed -n 's/^version = "\(.*\)"$/\1/p' "$work/sdk/crates/iskra-sdk/Cargo.toml")
{
    cat "$pin_file"
    printf 'sdk.version=%s\nsdk.commit=%s\nsdk.source.sha256=%s\ncargo.lock.sha256=%s\n' \
        "$sdk_version" "$source_commit" "$source_hash" "$(sha256 "$work/sdk/Cargo.lock")"
    printf 'rustc=%s\ncargo.ndk=%s\nabi=arm64-v8a\napi=29\nelf.page.size=16384\n' \
        "$(rustc -V)" "$(cargo ndk --version)"
} > "$staged/build.properties"
(cd "$staged"; shasum -a 256 libiskra_x_sdk.so AccountSession.kt AndroidAccountStorage.kt build.properties > SHA256SUMS)
mv "$staged" "$output"
staged=
printf 'Verified Android SDK: %s\n' "$output"
