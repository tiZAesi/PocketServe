#!/usr/bin/env bash
# 交叉编译 PTY 原生库：在 arm64 主机上用 qemu 跑 x86_64 的 NDK clang/lld。
# 产物：app/src/main/jniLibs/arm64-v8a/libpty.so
set -euo pipefail
NDK="${ANDROID_NDK_HOME:-/root/android-sdk/ndk/27.0.12077973}"
TOOL="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
SYS="$NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot"
QEMU="${QEMU_X86:-/usr/bin/qemu-x86_64-static}"
QROOT="${QEMU_X86_ROOT:-/opt/x86root}"
API=21
ABI=arm64-v8a
OUT="$(cd "$(dirname "$0")/.." && pwd)/app/src/main/jniLibs/$ABI"
mkdir -p "$OUT" /tmp/pty-build

run() { "$QEMU" -L "$QROOT" "$@"; }

echo "==> 编译 pty.c"
run "$TOOL/clang" --target=aarch64-linux-android$API -fPIC -O2 -Wall \
  -I"$SYS/usr/include" -I"$SYS/usr/include/aarch64-linux-android" \
  -c app/src/main/cpp/pty.c -o /tmp/pty-build/pty.o

echo "==> 链接 libpty.so"
run "$TOOL/ld.lld" -shared -soname libpty.so -z max-page-size=16384 -o /tmp/pty-build/libpty.so /tmp/pty-build/pty.o \
  -L"$SYS/usr/lib/aarch64-linux-android/$API" -lc -llog -landroid

cp /tmp/pty-build/libpty.so "$OUT/libpty.so"
python3 - "$OUT/libpty.so" <<'PY'
import sys
d = open(sys.argv[1], 'rb').read(20)
machine = int.from_bytes(d[18:20], 'little')
print("ELF machine:", hex(machine), "(0xb7 = aarch64)")
PY
ls -l "$OUT/libpty.so"
