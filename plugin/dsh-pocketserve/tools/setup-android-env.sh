#!/usr/bin/env bash
# LanDrop Android 构建环境（aarch64 / arm64 Linux：手机容器、Termux proot、Cloud IDE）
#
# 目标：JDK 17 + Android cmdline-tools + platforms;android-35 + build-tools;35.0.0
#       + Gradle 8.9 + 可在 arm64 上运行的 aapt2（qemu-user 模拟）
#
# 幂等：每一步先检查、再执行，可反复运行。
# 用法：bash tools/setup-android-env.sh [--sdk-root DIR] [--skip-jdk] [--skip-gradle]
#       bash tools/setup-android-env.sh --help
#
set -Eeuo pipefail

readonly SCRIPT_NAME="setup-android-env"
readonly GRADLE_VERSION="8.9"
readonly BUILD_TOOLS_VERSION="35.0.0"
readonly PLATFORM="android-35"

# ── 输出 ──────────────────────────────────────────────────────────────────────
if [ -t 1 ]; then
  C_RESET=$'\033[0m'; C_STEP=$'\033[1;36m'; C_OK=$'\033[32m'; C_WARN=$'\033[33m'; C_ERR=$'\033[31m'
else
  C_RESET=''; C_STEP=''; C_OK=''; C_WARN=''; C_ERR=''
fi

step()  { printf '\n%s==> %s%s\n' "$C_STEP" "$*" "$C_RESET"; }
ok()    { printf '  %s✓%s %s\n' "$C_OK" "$C_RESET" "$*"; }
info()  { printf '    %s\n' "$*"; }
warn()  { printf '  %s!%s %s\n' "$C_WARN" "$C_RESET" "$*" >&2; }

die() {
  local message="$1"; shift || true
  printf '\n%s✗ %s%s\n' "$C_ERR" "$message" "$C_RESET" >&2
  if [ "$#" -gt 0 ]; then
    printf '  下一步：\n' >&2
    local line
    for line in "$@"; do printf '    - %s\n' "$line" >&2; done
  fi
  exit 1
}

trap 'code=$?; [ "$code" -eq 0 ] || printf "\n%s脚本在第 %s 行失败（退出码 %s）。%s\n" "$C_ERR" "${BASH_LINENO[0]:-?}" "$code" "$C_RESET" >&2' ERR

usage() {
  cat <<'EOF'
LanDrop Android 构建环境安装脚本（arm64 / aarch64 Linux）

用法：
  bash tools/setup-android-env.sh [选项]

选项：
  --sdk-root DIR      Android SDK 安装目录（默认 $ANDROID_SDK_ROOT / $HOME/android-sdk）
  --skip-jdk          跳过 JDK 17 安装
  --skip-gradle       跳过 Gradle 8.9 安装
  -h, --help          显示本帮助

环境变量：
  LANDROP_SDK_ROOT           同 --sdk-root
  LANDROP_JDK_DIR            Temurin JDK 解压目录（默认 ~/.local/jdk-17）
  LANDROP_GRADLE_HOME        Gradle 安装目录（默认 ~/gradle）
  LANDROP_CMDLINE_TOOLS_URL  cmdline-tools 压缩包地址（默认 Google 官方）
  LANDROP_X86_SYSROOT        已有 x86_64 根文件系统时，qemu 用 -L 指向它（免装 multiarch）

脚本只写入 SDK 目录、JDK 目录、Gradle 目录和系统包管理器，不改仓库里的任何文件。
EOF
}

# ── 参数 ──────────────────────────────────────────────────────────────────────
SDK_ROOT="${LANDROP_SDK_ROOT:-${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/android-sdk}}}"
JDK_DIR="${LANDROP_JDK_DIR:-$HOME/.local/jdk-17}"
GRADLE_HOME_DIR="${LANDROP_GRADLE_HOME:-$HOME/gradle}"
CMDLINE_TOOLS_URL="${LANDROP_CMDLINE_TOOLS_URL:-https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip}"
X86_SYSROOT="${LANDROP_X86_SYSROOT:-}"
SKIP_JDK=0
SKIP_GRADLE=0

while [ "$#" -gt 0 ]; do
  case "$1" in
    --sdk-root)   [ "$#" -ge 2 ] || die "--sdk-root 需要一个目录参数"; SDK_ROOT="$2"; shift 2 ;;
    --sdk-root=*) SDK_ROOT="${1#*=}"; shift ;;
    --skip-jdk)    SKIP_JDK=1; shift ;;
    --skip-gradle) SKIP_GRADLE=1; shift ;;
    -h|--help)     usage; exit 0 ;;
    *) die "未知参数：$1" "运行 --help 查看支持的选项" ;;
  esac
done

readonly SDK_ROOT JDK_DIR GRADLE_HOME_DIR CMDLINE_TOOLS_URL X86_SYSROOT

# ── 基础工具 ──────────────────────────────────────────────────────────────────
have() { command -v "$1" >/dev/null 2>&1; }

as_root() {
  if [ "$(id -u)" -eq 0 ]; then
    "$@"
  elif have sudo; then
    sudo "$@"
  else
    die "需要 root 权限执行：$*" "用 root 重新运行本脚本，或先手动执行上面这条命令"
  fi
}

download() {
  local url="$1" dest="$2"
  info "下载 $url"
  if have curl; then
    curl -fL --retry 3 --retry-delay 2 --connect-timeout 20 --progress-bar -o "$dest" "$url"
  elif have wget; then
    wget -q --show-progress -O "$dest" "$url"
  else
    die "需要 curl 或 wget 才能下载" "apt-get install -y curl"
  fi
}

# ELF 头第 18-19 字节 = e_machine：3e00 = x86-64，b700 = aarch64
elf_machine() {
  od -An -tx1 -j18 -N2 "$1" 2>/dev/null | tr -d ' \n'
}

arch_is_arm64() {
  case "$(uname -m)" in
    aarch64|arm64) return 0 ;;
    *) return 1 ;;
  esac
}

java_major() {
  local out
  out="$("$1" -version 2>&1 | head -1)" || return 1
  # 形如 17.0.11 或 1.8.0_392
  out="${out#*\"}"; out="${out%%\"*}"
  case "$out" in
    1.*) out="${out#1.}"; printf '%s\n' "${out%%.*}" ;;
    *)   printf '%s\n' "${out%%.*}" ;;
  esac
}

# ── 0. 环境识别 ───────────────────────────────────────────────────────────────
step "0/7 环境识别"
info "uname -m      : $(uname -m)"
info "SDK 目录      : $SDK_ROOT"
info "JDK 目录      : $JDK_DIR"
info "Gradle 目录   : $GRADLE_HOME_DIR"
if arch_is_arm64; then
  ok "arm64 主机：aapt2 需要 qemu-user 模拟（脚本会自动处理）"
else
  case "$(uname -m)" in
    x86_64|amd64) ok "x86_64 主机：官方 aapt2 可直接运行，跳过 qemu 包装" ;;
    *) warn "未验证的架构 $(uname -m)：脚本按 arm64 流程继续，aapt2 可能需要手动处理" ;;
  esac
fi

df -m "$HOME" 2>/dev/null | awk 'NR==2 { if ($4 + 0 < 3000) printf "    注意：%s 只剩 %s MB，Android SDK + Gradle 建议 ≥ 3 GB 空闲\n", $6, $4 }' || true

mkdir -p "$SDK_ROOT" "$GRADLE_HOME_DIR"

# ── 1. JDK 17 ─────────────────────────────────────────────────────────────────
step "1/7 JDK 17"
if [ "$SKIP_JDK" -eq 1 ]; then
  warn "已跳过（--skip-jdk）：请自行保证 JAVA_HOME 指向 JDK 17"
elif have java && [ "$(java_major "$(command -v java)" || echo 0)" = "17" ]; then
  ok "已有 JDK 17：$(command -v java)"
elif [ -x "$JDK_DIR/bin/java" ] && [ "$(java_major "$JDK_DIR/bin/java" || echo 0)" = "17" ]; then
  export JAVA_HOME="$JDK_DIR"
  ok "已有 Temurin JDK 17：$JDK_DIR"
  info "export JAVA_HOME=$JDK_DIR && export PATH=\"\$JAVA_HOME/bin:\$PATH\""
elif have apt-get; then
  info "用 apt 安装 openjdk-17-jdk-headless（下载较慢时请耐心等待）"
  if as_root env DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends openjdk-17-jdk-headless; then
    ok "JDK 17 安装完成：$(command -v java || echo /usr/lib/jvm/java-17-openjdk-*/bin/java)"
  else
    warn "apt 安装失败，改用 Temurin arm64 压缩包"
  fi
fi

if ! { have java && [ "$(java_major "$(command -v java)" || echo 0)" = "17" ]; } \
   && ! { [ -x "$JDK_DIR/bin/java" ] && [ "$(java_major "$JDK_DIR/bin/java" || echo 0)" = "17" ]; }; then
  case "$(uname -m)" in
    aarch64|arm64) TEMURIN_ARCH="aarch64" ;;
    x86_64|amd64)  TEMURIN_ARCH="x64" ;;
    *) die "Temurin 不支持架构 $(uname -m)" "改用系统包管理器安装 OpenJDK 17" ;;
  esac
  TMP_JDK="$(mktemp -d)"
  download "https://api.adoptium.net/v3/binary/latest/17/ga/linux/${TEMURIN_ARCH}/jdk/hotspot/normal/eclipse" "$TMP_JDK/jdk17.tar.gz" \
    || die "Temurin JDK 17 下载失败" "检查网络，或用 apt 安装 openjdk-17-jdk-headless"
  mkdir -p "$JDK_DIR"
  tar -xzf "$TMP_JDK/jdk17.tar.gz" -C "$TMP_JDK" || die "JDK 压缩包解压失败" "删除 $TMP_JDK 后重试"
  rm -rf "$JDK_DIR"
  mv "$(find "$TMP_JDK" -maxdepth 1 -mindepth 1 -type d -name 'jdk-*' | head -1)" "$JDK_DIR" \
    || die "无法定位解压后的 JDK 目录" "手动解压后设置 LANDROP_JDK_DIR"
  rm -rf "$TMP_JDK"
  export JAVA_HOME="$JDK_DIR"
  ok "Temurin JDK 17 → $JDK_DIR"
fi

if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  export PATH="$JAVA_HOME/bin:$PATH"
fi
have java || die "PATH 里仍然没有 java" "export JAVA_HOME=$JDK_DIR && export PATH=\"\$JAVA_HOME/bin:\$PATH\""

# ── 2. cmdline-tools ──────────────────────────────────────────────────────────
step "2/7 Android cmdline-tools"
SDKMANAGER="$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager"
if [ -x "$SDKMANAGER" ]; then
  ok "已安装：$SDKMANAGER"
else
  TMP_CMDLINE="$(mktemp -d)"
  download "$CMDLINE_TOOLS_URL" "$TMP_CMDLINE/cmdline-tools.zip" \
    || die "cmdline-tools 下载失败" \
           "检查网络；或到 https://developer.android.com/studio#command-tools 复制最新 Linux 包地址，" \
           "用 LANDROP_CMDLINE_TOOLS_URL=<url> 重新运行"
  have unzip || as_root env DEBIAN_FRONTEND=noninteractive apt-get install -y unzip
  unzip -q "$TMP_CMDLINE/cmdline-tools.zip" -d "$TMP_CMDLINE/unpacked" \
    || die "cmdline-tools 解压失败（镜像可能返回了 HTML 错误页）" "删除 $TMP_CMDLINE 后重试，或换镜像地址"
  mkdir -p "$SDK_ROOT/cmdline-tools"
  rm -rf "$SDK_ROOT/cmdline-tools/latest"
  mv "$TMP_CMDLINE/unpacked/cmdline-tools" "$SDK_ROOT/cmdline-tools/latest" \
    || die "cmdline-tools 目录结构异常" "检查 $CMDLINE_TOOLS_URL 是否为官方 zip"
  rm -rf "$TMP_CMDLINE"
  ok "cmdline-tools → $SDK_ROOT/cmdline-tools/latest"
fi
[ -x "$SDKMANAGER" ] || die "sdkmanager 不可执行：$SDKMANAGER" "删掉 $SDK_ROOT/cmdline-tools 后重跑本脚本"

# ── 3. SDK licenses ───────────────────────────────────────────────────────────
step "3/7 接受 SDK licenses"
if [ -d "$SDK_ROOT/licenses" ] && [ -n "$(ls -A "$SDK_ROOT/licenses" 2>/dev/null)" ]; then
  ok "licenses 已存在：$(ls "$SDK_ROOT/licenses" | tr '\n' ' ')"
else
  info "以非交互方式接受（等价于逐个输入 y）"
  yes 2>/dev/null | "$SDKMANAGER" --sdk_root="$SDK_ROOT" --licenses >/dev/null 2>&1 || true
  if [ -d "$SDK_ROOT/licenses" ] && [ -n "$(ls -A "$SDK_ROOT/licenses" 2>/dev/null)" ]; then
    ok "licenses 写入 $SDK_ROOT/licenses"
  else
    warn "licenses 可能未写入；后续 sdkmanager 安装若报 'licenses not accepted'，请运行："
    info "yes | $SDKMANAGER --sdk_root=$SDK_ROOT --licenses"
  fi
fi

# ── 4. platform-tools / platform / build-tools ────────────────────────────────
step "4/7 SDK 组件（platform-tools, $PLATFORM, build-tools;$BUILD_TOOLS_VERSION）"
need_packages=()
[ -x "$SDK_ROOT/platform-tools/adb" ] || have adb || need_packages+=("platform-tools")
[ -f "$SDK_ROOT/platforms/$PLATFORM/android.jar" ] || need_packages+=("platforms;$PLATFORM")
[ -x "$SDK_ROOT/build-tools/$BUILD_TOOLS_VERSION/aapt2" ] || need_packages+=("build-tools;$BUILD_TOOLS_VERSION")

if [ "${#need_packages[@]}" -eq 0 ]; then
  ok "三个组件都在：$SDK_ROOT"
else
  info "安装：${need_packages[*]}"
  "$SDKMANAGER" --sdk_root="$SDK_ROOT" --install "${need_packages[@]}" \
    || die "sdkmanager 安装失败" \
           "确认 licenses 已接受：yes | $SDKMANAGER --sdk_root=$SDK_ROOT --licenses" \
           "确认 java 是 JDK 17：java -version" \
           "网络受限时给 sdkmanager 加代理：export HTTPS_PROXY=http://host:port"
  ok "组件安装完成"
fi

# ── 5. aapt2：arm64 上用 qemu 模拟 x86_64 ─────────────────────────────────────
step "5/7 aapt2（arm64 上模拟 x86_64）"
REAL_AAPT2="$SDK_ROOT/build-tools/$BUILD_TOOLS_VERSION/aapt2"
WRAPPER="$SDK_ROOT/aapt2"

[ -f "$REAL_AAPT2" ] || die "找不到 $REAL_AAPT2" "重新运行本脚本安装 build-tools;$BUILD_TOOLS_VERSION"
chmod +x "$REAL_AAPT2" 2>/dev/null || true

MACHINE="$(elf_machine "$REAL_AAPT2")"
info "aapt2 ELF e_machine = ${MACHINE:-未知}（3e00=x86-64，b700=aarch64）"

if [ "$MACHINE" = "b700" ]; then
  ok "官方 aapt2 已是 aarch64，不需要包装"
  rm -f "$WRAPPER"
  OVERRIDE_PATH="$REAL_AAPT2"
elif [ "$MACHINE" = "3e00" ] && arch_is_arm64; then
  QEMU_BIN="$(command -v qemu-x86_64-static || command -v qemu-x86_64 || true)"
  if [ -z "$QEMU_BIN" ]; then
    if have apt-get; then
      info "安装 qemu-user-static（提供 qemu-x86_64-static）"
      as_root env DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends qemu-user-static \
        || die "qemu-user-static 安装失败" "apt-get install -y qemu-user-static" \
               "Termux 上改用：pkg install qemu-user-x86_64，并设置 LANDROP_X86_SYSROOT"
      QEMU_BIN="$(command -v qemu-x86_64-static || command -v qemu-x86_64 || true)"
    fi
  fi
  [ -n "$QEMU_BIN" ] || die "找不到 qemu-x86_64-static" \
    "apt-get install -y qemu-user-static" \
    "或在 Termux / proot 里 pkg install qemu-user-x86_64，并把 LANDROP_X86_SYSROOT 指向 x86_64 根文件系统"

  # qemu 需要 x86_64 的动态链接器与 libstdc++；没有就装 multiarch 运行时
  if [ -n "$X86_SYSROOT" ]; then
    [ -e "$X86_SYSROOT/lib64/ld-linux-x86-64.so.2" ] \
      || warn "LANDROP_X86_SYSROOT=$X86_SYSROOT 里没有 lib64/ld-linux-x86-64.so.2，aapt2 可能仍然跑不起来"
    ok "使用现有 x86_64 sysroot：$X86_SYSROOT"
  elif [ ! -e /lib64/ld-linux-x86-64.so.2 ]; then
    step "5b/7 x86_64 运行时库（qemu 依赖）"
    # 优先方案：只下载 libc6/libgcc-s1 的 amd64 包，解压到 $SDK_ROOT/x86root，
    # 用 qemu -L 指过去。这样不改动系统 apt 源与 multiarch 配置。
    LOCAL_SYSROOT="$SDK_ROOT/x86root"
    try_local_sysroot() {
      have curl || { warn "没有 curl，跳过本地 sysroot"; return 1; }
      have dpkg-deb || { warn "没有 dpkg-deb，跳过本地 sysroot"; return 1; }
      . /etc/os-release 2>/dev/null || true
      local base codename tmp
      case "${ID:-ubuntu}" in
        debian) base="http://deb.debian.org/debian" ;;
        *)      base="http://archive.ubuntu.com/ubuntu" ;;
      esac
      codename="${VERSION_CODENAME:-noble}"
      tmp="$(mktemp -d)"
      info "尝试用 amd64 的 libc6/libgcc-s1 包构建本地 x86_64 运行库（不改系统 apt）"
      local ok_index=0 s
      for s in "$codename" "$codename-updates"; do
        if curl -fsSL --max-time 90 "$base/dists/$s/main/binary-amd64/Packages.gz" -o "$tmp/$s.gz"; then
          gunzip -f "$tmp/$s.gz" && ok_index=1
        fi
      done
      [ "$ok_index" = "1" ] || { warn "拉取 amd64 包索引失败，回退 multiarch"; rm -rf "$tmp"; return 1; }
      local pkg file
      for pkg in libc6 libgcc-s1; do
        file="$(cat "$tmp"/Packages_* 2>/dev/null | awk -v p="$pkg" '
          /^Package: /{cur=$2}
          cur==p && /^Filename: /{f=$2}
          END{print f}')"
        if [ -z "$file" ]; then
          warn "索引里找不到 $pkg，回退 multiarch"
          rm -rf "$tmp"
          return 1
        fi
        info "下载 $pkg（$file）"
        if ! curl -fsSL --max-time 180 "$base/$file" -o "$tmp/$pkg.deb"; then
          warn "$pkg 下载失败，回退 multiarch"
          rm -rf "$tmp"
          return 1
        fi
        mkdir -p "$LOCAL_SYSROOT"
        if ! dpkg-deb -x "$tmp/$pkg.deb" "$LOCAL_SYSROOT"; then
          warn "$pkg 解压失败，回退 multiarch"
          rm -rf "$tmp"
          return 1
        fi
      done
      rm -rf "$tmp"
      # usr-merge：qemu 按绝对路径找 /lib64/ld-linux-x86-64.so.2
      [ -e "$LOCAL_SYSROOT/lib64" ] || ln -sfn usr/lib64 "$LOCAL_SYSROOT/lib64" 2>/dev/null || true
      [ -e "$LOCAL_SYSROOT/lib" ] || ln -sfn usr/lib "$LOCAL_SYSROOT/lib" 2>/dev/null || true
      [ -e "$LOCAL_SYSROOT/lib64/ld-linux-x86-64.so.2" ] || { warn "本地 sysroot 缺少动态链接器"; return 1; }
      X86_SYSROOT="$LOCAL_SYSROOT"
      ok "本地 x86_64 运行库就绪：$LOCAL_SYSROOT"
      return 0
    }
    if try_local_sysroot; then
      :
    else
    have apt-get || die "本机没有 apt，且缺少 x86_64 动态链接器 /lib64/ld-linux-x86-64.so.2" \
      "把 x86_64 根文件系统解压到某目录，然后 LANDROP_X86_SYSROOT=<dir> 重新运行" \
      "或在 Termux 里用 proot-distro 装一个 x86_64 发行版再运行本脚本"
    info "启用 amd64 multiarch 并安装 libc6 / libstdc++6 / zlib1g（约 30 MB）"
    as_root dpkg --add-architecture amd64
    if [ ! -f /etc/apt/sources.list.d/landrop-amd64.sources ]; then
      . /etc/os-release 2>/dev/null || true
      case "${ID:-ubuntu}" in
        debian) AMD64_URI="http://deb.debian.org/debian/"; AMD64_COMPONENTS="main" ;;
        *)      AMD64_URI="http://archive.ubuntu.com/ubuntu/"; AMD64_COMPONENTS="main universe" ;;
      esac
      CODENAME="${VERSION_CODENAME:-bookworm}"
      as_root tee /etc/apt/sources.list.d/landrop-amd64.sources >/dev/null <<EOF
# 由 LanDrop 的 setup-android-env.sh 添加：只取 amd64 包给 qemu 用
Types: deb
URIs: $AMD64_URI
Suites: $CODENAME $CODENAME-updates
Components: $AMD64_COMPONENTS
Architectures: amd64
Signed-By: /usr/share/keyrings/${ID:-ubuntu}-archive-keyring.gpg
EOF
      ok "写入 /etc/apt/sources.list.d/landrop-amd64.sources"
    fi
    # arm64 的 ports 镜像没有 amd64 索引，必须显式限定，否则 apt 会 404
    for f in /etc/apt/sources.list.d/*.sources; do
      [ -f "$f" ] || continue
      if [ "$f" = "/etc/apt/sources.list.d/landrop-amd64.sources" ]; then
        continue
      fi
      if grep -Eq 'ports\.ubuntu\.com|ports\.debian\.org' "$f" && ! grep -q '^Architectures:' "$f"; then
        cp "$f" "$f.landrop.bak"
        sed -i 's/^Types: deb$/Types: deb\nArchitectures: arm64/' "$f"
        ok "已把 $(basename "$f") 限定为 arm64（备份：$f.landrop.bak）"
      fi
    done
    as_root env DEBIAN_FRONTEND=noninteractive apt-get update -o Acquire::Retries=2 || warn "apt 索引更新有错误，继续尝试安装"
    as_root env DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
      libc6:amd64 libstdc++6:amd64 zlib1g:amd64 \
      || die "x86_64 运行时库安装失败" \
             "检查 /etc/apt/sources.list.d/landrop-amd64.sources 是否可用" \
             "或改用 LANDROP_X86_SYSROOT=<解压好的 x86_64 根文件系统>"
      ok "x86_64 运行时库就绪"
    fi
  else
    ok "x86_64 运行时已存在（/lib64/ld-linux-x86-64.so.2）"
  fi

  info "写包装脚本：$WRAPPER"
  {
    printf '#!/bin/sh\n'
    printf '# 由 %s 生成：用 qemu 模拟 x86_64 的 aapt2（AGP 通过 android.aapt2FromMavenOverride 使用它）\n' "$SCRIPT_NAME"
    printf 'exec %s' "$QEMU_BIN"
    if [ -n "$X86_SYSROOT" ]; then
      printf ' -L %s' "$X86_SYSROOT"
    fi
    printf ' %s "$@"\n' "$REAL_AAPT2"
  } > "$WRAPPER"
  chmod +x "$WRAPPER"
  OVERRIDE_PATH="$WRAPPER"

  # 注意：aapt2 把 version 输出到 stderr，所以两路都收进同一个文件
  if "$WRAPPER" version >/tmp/aapt2-version.txt 2>&1; then
    ok "包装脚本可用：$(head -1 /tmp/aapt2-version.txt)"
  else
    sed -n '1,5p' /tmp/aapt2-version.txt >&2 || true
    die "aapt2 包装脚本运行失败" \
      "确认 qemu-x86_64-static 可执行：$QEMU_BIN --version" \
      "确认 x86_64 动态链接器存在：ls -l /lib64/ld-linux-x86-64.so.2（或设置 LANDROP_X86_SYSROOT）" \
      "确认 libstdc++：ls /lib/x86_64-linux-gnu/libstdc++.so.6"
  fi
  rm -f /tmp/aapt2-version.txt
else
  warn "未识别的 aapt2 架构（${MACHINE:-空}），直接使用原文件"
  OVERRIDE_PATH="$REAL_AAPT2"
fi

# ── 6. Gradle 8.9 ─────────────────────────────────────────────────────────────
step "6/7 Gradle $GRADLE_VERSION"
GRADLE_BIN="$GRADLE_HOME_DIR/gradle-$GRADLE_VERSION/bin/gradle"
if [ -x "$GRADLE_BIN" ]; then
  ok "已安装：$GRADLE_BIN"
elif have gradle && gradle --version 2>/dev/null | grep -q "Gradle $GRADLE_VERSION"; then
  GRADLE_BIN="$(command -v gradle)"
  ok "PATH 里已有 Gradle $GRADLE_VERSION：$GRADLE_BIN"
elif [ "$SKIP_GRADLE" -eq 1 ]; then
  warn "已跳过（--skip-gradle）；仓库自带的 ./gradlew 会自行下载 $GRADLE_VERSION"
else
  TMP_GRADLE="$(mktemp -d)"
  ZIP="$TMP_GRADLE/gradle-$GRADLE_VERSION-bin.zip"
  if ! download "https://mirrors.cloud.tencent.com/gradle/gradle-$GRADLE_VERSION-bin.zip" "$ZIP"; then
    warn "腾讯云镜像失败，改用官方源"
    download "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip" "$ZIP" \
      || die "Gradle $GRADLE_VERSION 下载失败" \
             "见 tools/README.md「Gradle 下载超时」：可手动下载后放到 $GRADLE_HOME_DIR" \
             "或直接用仓库自带 ./gradlew（它会从 services.gradle.org 拉取）"
  fi
  unzip -q "$ZIP" -d "$GRADLE_HOME_DIR" || die "Gradle 压缩包损坏" "删除 $ZIP 后重试"
  rm -rf "$TMP_GRADLE"
  [ -x "$GRADLE_BIN" ] || die "解压后找不到 $GRADLE_BIN" "检查 $ZIP 是否完整"
  ok "Gradle $GRADLE_VERSION → $GRADLE_HOME_DIR"
fi

# ── 7. 汇总 ───────────────────────────────────────────────────────────────────
step "7/7 完成"
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"

# 汇总里给出真正可用的 JAVA_HOME：优先已导出的，其次从 java 可执行文件反推
EFFECTIVE_JAVA_HOME="${JAVA_HOME:-}"
if [ -z "$EFFECTIVE_JAVA_HOME" ] && have java; then
  EFFECTIVE_JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")"
fi

cat <<EOF

接下来需要让 Gradle 找到 SDK 与 aapt2。二选一：

A. 每次都带上参数（不改仓库文件）：
   cd "$REPO_ROOT"
   ANDROID_HOME="$SDK_ROOT" ANDROID_SDK_ROOT="$SDK_ROOT" \\
     "$GRADLE_BIN" :app:assembleRelease \\
     -Pandroid.aapt2FromMavenOverride="$OVERRIDE_PATH"

B. 写 local.properties（仓库 .gitignore 已忽略）+ 用命令行覆盖 aapt2：
   echo "sdk.dir=$SDK_ROOT" > "$REPO_ROOT/local.properties"

推荐直接跑封装脚本（自动处理上面两项）：

   bash "$REPO_ROOT/plugin/dsh-pocketserve/tools/build-apk.sh"

需要导出的环境变量：

   export ANDROID_HOME="$SDK_ROOT"
   export ANDROID_SDK_ROOT="$SDK_ROOT"
   export JAVA_HOME="${EFFECTIVE_JAVA_HOME:-$JDK_DIR}"
   export PATH="\$JAVA_HOME/bin:\$GRADLE_HOME_DIR/gradle-$GRADLE_VERSION/bin:\$PATH"

aapt2 覆盖路径（arm64 上必须）：

   -Pandroid.aapt2FromMavenOverride=$OVERRIDE_PATH

EOF

if [ -f "$REPO_ROOT/gradle.properties" ]; then
  configured="$(sed -n 's/^android\.aapt2FromMavenOverride=//p' "$REPO_ROOT/gradle.properties" | head -1)"
  if [ -n "$configured" ] && [ "$configured" != "$OVERRIDE_PATH" ]; then
    warn "仓库 gradle.properties 里的 aapt2 覆盖路径是 $configured，与当前 $OVERRIDE_PATH 不同"
    info "build-apk.sh 会用命令行参数覆盖它；手动跑 gradle 时记得加 -Pandroid.aapt2FromMavenOverride=..."
  fi
fi

ok "环境就绪"
