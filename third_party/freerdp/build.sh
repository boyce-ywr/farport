#!/usr/bin/env bash
# FreeRDP 3.x + OpenSSL 交叉编译（Android NDK），产出 libwaypoint-rdp.so（JNI 层 + FreeRDP + OpenSSL 全部静态链进一个 so）。
#
# 用法：third_party/freerdp/build.sh [abi...]         默认 arm64-v8a x86_64
# 环境：WORK=~/.cache/waypoint-freerdp（源码、中间产物）；NDK、CMAKE 可覆盖
# 产物：third_party/freerdp/out/jniLibs/<abi>/libwaypoint-rdp.so，以及 third_party/freerdp/out/rdp-pack-<abi>.zip（按需下载用的包）
set -euo pipefail

FREERDP_VERSION=3.34.2
FREERDP_SHA256=257b0a89562166adc3e752a2425a4e26dead741f2eaed8afefb741c8f631d187
OPENSSL_VERSION=3.5.10
OPENSSL_SHA256=809c73022dfbda5dc7c6c6908cb838d59cbbace61c02f4e6b5cbf0b3c456ca03
API=26

HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="${WORK:-$HOME/.cache/waypoint-freerdp}"
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
NDK="${NDK:-$SDK/ndk/28.2.13676358}"
CMAKE="${CMAKE:-$SDK/cmake/3.31.6/bin/cmake}"
PROXY="${PROXY:-http://127.0.0.1:8899}"
JOBS="${JOBS:-$(nproc)}"
ABIS=("$@")
[ ${#ABIS[@]} -eq 0 ] && ABIS=(arm64-v8a x86_64)

mkdir -p "$WORK/dl" "$WORK/src"

fetch() { # url file sha256
  local f="$WORK/dl/$2"
  if [ ! -f "$f" ]; then curl -sSL --fail -x "$PROXY" -o "$f.part" "$1" && mv "$f.part" "$f"; fi
  echo "$3  $f" | sha256sum -c - >/dev/null || { echo "校验失败：$f" >&2; exit 1; }
}
fetch "https://github.com/FreeRDP/FreeRDP/archive/refs/tags/$FREERDP_VERSION.tar.gz" "FreeRDP-$FREERDP_VERSION.tar.gz" "$FREERDP_SHA256"
fetch "https://github.com/openssl/openssl/releases/download/openssl-$OPENSSL_VERSION/openssl-$OPENSSL_VERSION.tar.gz" "openssl-$OPENSSL_VERSION.tar.gz" "$OPENSSL_SHA256"
[ -d "$WORK/src/FreeRDP-$FREERDP_VERSION" ] || tar -C "$WORK/src" -xf "$WORK/dl/FreeRDP-$FREERDP_VERSION.tar.gz"
[ -d "$WORK/src/openssl-$OPENSSL_VERSION" ] || tar -C "$WORK/src" -xf "$WORK/dl/openssl-$OPENSSL_VERSION.tar.gz"

TOOLBIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"

build_openssl() { # abi
  local abi=$1 target prefix="$WORK/prefix/$1"
  case $abi in
    arm64-v8a) target=android-arm64 ;;
    x86_64) target=android-x86_64 ;;
    *) echo "不支持的 ABI $abi" >&2; exit 1 ;;
  esac
  [ -f "$prefix/lib/libcrypto.a" ] && return 0
  local b="$WORK/build/openssl-$abi"
  rm -rf "$b" && mkdir -p "$b"
  ( cd "$b"
    export ANDROID_NDK_ROOT="$NDK" PATH="$TOOLBIN:$PATH"
    # 只要 libssl/libcrypto 静态库；关掉用不到的算法与模块（体积）
    "$WORK/src/openssl-$OPENSSL_VERSION/Configure" "$target" -D__ANDROID_API__=$API \
      --prefix="$prefix" --libdir=lib \
      no-shared no-module no-tests no-apps no-docs no-engine no-dso no-ui-console \
      no-ssl3 no-comp no-idea no-camellia no-seed no-bf no-cast no-rc2 no-rc5 no-mdc2 no-whirlpool \
      no-sm2 no-sm3 no-sm4 no-aria no-siphash no-srp no-gost no-cms no-ts no-ocsp no-ct \
      -Os -ffunction-sections -fdata-sections
    make -j"$JOBS" build_libs >/dev/null
    make install_dev >/dev/null )
}

build_freerdp() { # abi
  local abi=$1 prefix="$WORK/prefix/$1" b="$WORK/build/freerdp-$1"
  [ -f "$prefix/lib/libfreerdp3.a" ] && return 0
  rm -rf "$b" && mkdir -p "$b"
  # v1 能力：NLA/CredSSP + TLS、单显示器、剪贴板、鼠标键盘；其余全关（体积）
  "$CMAKE" -S "$WORK/src/FreeRDP-$FREERDP_VERSION" -B "$b" -G Ninja -DCMAKE_MAKE_PROGRAM="$SDK/cmake/3.31.6/bin/ninja" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-$API \
    -DCMAKE_BUILD_TYPE=MinSizeRel -DCMAKE_INSTALL_PREFIX="$prefix" -DCMAKE_PREFIX_PATH="$prefix" \
    -DCMAKE_FIND_ROOT_PATH="$prefix" -DOPENSSL_ROOT_DIR="$prefix" -DOPENSSL_USE_STATIC_LIBS=ON \
    -DCMAKE_C_FLAGS="-ffunction-sections -fdata-sections" \
    -DBUILD_SHARED_LIBS=OFF -DBUILD_TESTING=OFF -DWITH_MANPAGES=OFF -DWITH_SAMPLE=OFF \
    -DWITH_CLIENT_COMMON=ON -DWITH_CLIENT=OFF -DWITH_CLIENT_SDL=OFF -DWITH_SERVER=OFF -DWITH_SHADOW=OFF -DWITH_PROXY=OFF \
    -DWITH_CHANNELS=ON -DWITH_CLIENT_CHANNELS=ON -DWITH_SERVER_CHANNELS=OFF \
    -DCHANNEL_URBDRC=OFF -DCHANNEL_RDPSND=OFF -DCHANNEL_AUDIN=OFF -DCHANNEL_TSMF=OFF -DCHANNEL_VIDEO=OFF \
    -DCHANNEL_RDPDR=OFF -DCHANNEL_DRIVE=OFF -DCHANNEL_PRINTER=OFF -DCHANNEL_SERIAL=OFF -DCHANNEL_PARALLEL=OFF \
    -DCHANNEL_SMARTCARD=OFF -DCHANNEL_RAIL=OFF -DCHANNEL_RDPEI=OFF -DCHANNEL_GEOMETRY=OFF -DCHANNEL_ECHO=OFF \
    -DCHANNEL_RDPECAM=OFF -DCHANNEL_RDPEMSC=OFF -DCHANNEL_LOCATION=OFF -DCHANNEL_SSHAGENT=OFF -DCHANNEL_AINPUT=OFF \
    -DCHANNEL_ENCOMSP=OFF -DCHANNEL_REMDESK=OFF -DCHANNEL_RDP2TCP=OFF -DCHANNEL_TELEMETRY=OFF -DCHANNEL_RDPAPPLIST=OFF \
    -DCHANNEL_CLIPRDR=ON -DCHANNEL_DISP=ON -DCHANNEL_RDPGFX=ON \
    -DWITH_FFMPEG=OFF -DWITH_SWSCALE=OFF -DWITH_DSP_FFMPEG=OFF -DWITH_VIDEO_FFMPEG=OFF -DWITH_OPENH264=OFF \
    -DWITH_CAIRO=OFF -DWITH_JPEG=OFF -DWITH_OPUS=OFF -DWITH_FAAD2=OFF -DWITH_FAAC=OFF -DWITH_SOXR=OFF -DWITH_LAME=OFF \
    -DWITH_OPENSLES=OFF -DWITH_AAUDIO=OFF -DWITH_MEDIACODEC=OFF -DWITH_PCSC=OFF -DWITH_SMARTCARD_EMULATE=OFF \
    -DWITH_PKCS11=OFF -DWITH_KRB5=OFF -DWITH_CJSON_REQUIRED=OFF -DWITH_JSONC_REQUIRED=OFF -DWITH_URIPARSER=OFF \
    -DWITH_WEBVIEW=OFF -DWITH_AAD=OFF -DWITH_FUSE=OFF -DWITH_LIBSYSTEMD=OFF -DWITH_ICU=OFF -DWITH_UNICODE_BUILTIN=ON \
    -DWITH_WINPR_TOOLS=OFF -DWITH_CCACHE=OFF -DWITH_CLANG_FORMAT=OFF -DWITH_VERBOSE_WINPR_ASSERT=OFF \
    -DWITH_SIMD=ON -DWITH_NEON=ON -DWITH_SSE2=ON -DWITH_RDPEUDP=OFF -DWITH_TIMEZONE_ICU=OFF -DWITH_TIMEZONE_FROM_FILE=OFF \
    -DCMAKE_INTERPROCEDURAL_OPTIMIZATION=OFF \
    > "$WORK/build/freerdp-$abi.configure.log" 2>&1 || { tail -40 "$WORK/build/freerdp-$abi.configure.log"; exit 1; }
  "$CMAKE" --build "$b" -j "$JOBS" > "$WORK/build/freerdp-$abi.build.log" 2>&1 || { grep -m20 -B2 -A8 "error" "$WORK/build/freerdp-$abi.build.log"; exit 1; }
  "$CMAKE" --install "$b" > /dev/null
}

build_jni() { # abi
  local abi=$1 prefix="$WORK/prefix/$1" b="$WORK/build/jni-$1" out="$HERE/out/jniLibs/$1"
  rm -rf "$b" && mkdir -p "$b" "$out"
  "$CMAKE" -S "$HERE/jni" -B "$b" -G Ninja -DCMAKE_MAKE_PROGRAM="$SDK/cmake/3.31.6/bin/ninja" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-$API -DCMAKE_BUILD_TYPE=MinSizeRel \
    -DDEPS_PREFIX="$prefix" > "$WORK/build/jni-$abi.log" 2>&1 || { tail -30 "$WORK/build/jni-$abi.log"; exit 1; }
  "$CMAKE" --build "$b" >> "$WORK/build/jni-$abi.log" 2>&1 || { grep -m20 -A6 "error" "$WORK/build/jni-$abi.log"; exit 1; }
  "$TOOLBIN/llvm-strip" --strip-unneeded -o "$out/libwaypoint-rdp.so" "$b/libwaypoint-rdp.so"
}

mkdir -p "$WORK/build" "$HERE/out"
for abi in "${ABIS[@]}"; do
  echo "== $abi: OpenSSL $OPENSSL_VERSION"; build_openssl "$abi"
  echo "== $abi: FreeRDP $FREERDP_VERSION"; build_freerdp "$abi"
  [ "${STAGE:-all}" = deps ] && continue
  echo "== $abi: JNI";   build_jni "$abi"
  python3 -I -c 'import sys,zipfile
z=zipfile.ZipFile(sys.argv[1],"w",zipfile.ZIP_DEFLATED,compresslevel=9)
i=zipfile.ZipInfo("libwaypoint-rdp.so",(2020,1,1,0,0,0)); i.compress_type=zipfile.ZIP_DEFLATED
z.writestr(i,open(sys.argv[2],"rb").read()); z.close()' "$HERE/out/rdp-pack-$abi.zip" "$HERE/out/jniLibs/$abi/libwaypoint-rdp.so"
  ls -l "$HERE/out/jniLibs/$abi/libwaypoint-rdp.so" "$HERE/out/rdp-pack-$abi.zip"
  sha256sum "$HERE/out/rdp-pack-$abi.zip"
done
