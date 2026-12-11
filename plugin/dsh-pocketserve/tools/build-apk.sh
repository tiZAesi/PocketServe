#!/usr/bin/env bash
# LanDrop APK 构建脚本：复用 setup-android-env.sh 装好的环境，gradle assembleRelease，
# 需要时自动生成自签名 keystore，最后报告 APK 路径、大小与校验和。
#
# 用法：bash tools/build-apk.sh [--debug] [--setup] [--no-keystore] [--offline] [--log FILE]
#
set -Eeuo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../../.." && pwd)"

if [ -t 1 ]; then
  C_RESET=$'\033[0m'; C_STEP=$'\033[1;36m'; C_OK=$'\033[32m'; C_WARN=$'\033[33m'; C_ERR=$'\033[31m'
else
  C_RESET=''; C_STEP=''; C_OK=''; C_WARN=''; C_ERR=''
fi
step() { printf '\n%s==> %s%s\n' "$C_STEP" "$*" "$C_RESET"; }
ok()   { printf '  %s✓%s %s\n' "$C_OK" "$C_RESET" "$*"; }
info() { printf '    %s\n' "$*"; }
warn() { printf '  %s!%s %s\n' "$C_WARN" "$C_RESET" "$*" >&2; }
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

usage() {
  cat <<'EOF'
LanDrop APK 构建脚本

用法：
  bash tools/build-apk.sh [选项]

选项：
  --debug        构建 debug APK（默认 release）
  --setup        先运行 setup-android-env.sh 补装环境
  --no-keystore  不自动生成签名 keystore（可产出未签名 APK）
  --offline      Gradle 离线模式（依赖已缓存时可用）
  --log FILE     构建日志路径（默认 <repo>/build/apk-build.log）
  -h, --help     显示本帮助

环境变量：
  ANDROID_SDK_ROOT / ANDROID_HOME   SDK 目录（默认 ~/android-sdk）
  LANDROP_GRADLE_HOME               Gradle 安装目录（默认 ~/gradle）
  LANDROP_STORE_PASSWORD            keystore 口令（默认 landrop2024）
  LANDROP_KEY_PASSWORD              密钥口令（默认同 store 口令）
  LANDROP_KEY_ALIAS                 密钥别名（默认 landrop）
  LANDROP_GRADLE_EXTRA              追加给 gradle 的参数（空格分隔）
EOF
}

VARIANT="release"
DO_SETUP=0
MAKE_KEYSTORE=1
OFFLINE=0
LOG="${LANDROP_BUILD_LOG:-}"

while [ "$#" -gt 0 ]; do
  case "$1" in
    --debug)       VARIANT="debug"; shift ;;
    --setup)       DO_SETUP=1; shift ;;
    --no-keystore) MAKE_KEYSTORE=0; shift ;;
    --offline)     OFFLINE=1; shift ;;
    --log)         [ "$#" -ge 2 ] || die "--log 需要一个文件路径"; LOG="$2"; shift 2 ;;
    --log=*)       LOG="${1#*=}"; shift ;;
    -h|--help)     usage; exit 0 ;;
    *) die "未知参数：$1" "运行 --help 查看支持的选项" ;;
  esac
done

SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/android-sdk}}"
GRADLE_HOME_DIR="${LANDROP_GRADLE_HOME:-$HOME/gradle}"
KEYSTORE="$REPO_ROOT/app/landrop-release.jks"
STORE_PASSWORD="${LANDROP_STORE_PASSWORD:-landrop2024}"
KEY_PASSWORD="${LANDROP_KEY_PASSWORD:-$STORE_PASSWORD}"
KEY_ALIAS="${LANDROP_KEY_ALIAS:-landrop}"
[ -n "$LOG" ] || LOG="$REPO_ROOT/build/apk-build.log"
TASK=":app:assembleRelease"
if [ "$VARIANT" = "debug" ]; then
  TASK=":app:assembleDebug"
fi

step "0/5 检查仓库"
[ -e "$REPO_ROOT/settings.gradle.kts" ] || die "找不到 $REPO_ROOT/settings.gradle.kts" \
  "在 LanDrop 仓库里运行本脚本；或把脚本复制到 plugin/dsh-pocketserve/tools/ 下"
[ -e "$REPO_ROOT/app/build.gradle.kts" ] || die "找不到 app/build.gradle.kts" "确认当前目录是 LanDrop 源码仓库"
ok "仓库：$REPO_ROOT"

if [ "$DO_SETUP" -eq 1 ]; then
  step "0b/5 补装 Android 构建环境"
  bash "$SCRIPT_DIR/setup-android-env.sh" --sdk-root "$SDK_ROOT" || die "环境安装失败" "看上一节的提示"
fi

step "1/5 检查 SDK 与构建工具"
[ -f "$SDK_ROOT/platforms/android-35/android.jar" ] || die "缺少 platforms;android-35（$SDK_ROOT）" \
  "bash \"$SCRIPT_DIR/setup-android-env.sh\" --sdk-root \"$SDK_ROOT\"" \
  "或 bash \"$SCRIPT_DIR/build-apk.sh\" --setup"
[ -x "$SDK_ROOT/build-tools/35.0.0/aapt2" ] || die "缺少 build-tools;35.0.0（$SDK_ROOT）" \
  "bash \"$SCRIPT_DIR/setup-android-env.sh\" --sdk-root \"$SDK_ROOT\""
ok "SDK：$SDK_ROOT"

AAPT2_OVERRIDE=""
if [ -x "$SDK_ROOT/aapt2" ]; then
  AAPT2_OVERRIDE="$SDK_ROOT/aapt2"
  ok "aapt2 包装：$AAPT2_OVERRIDE"
elif [ "$(od -An -tx1 -j18 -N2 "$SDK_ROOT/build-tools/35.0.0/aapt2" 2>/dev/null | tr -d ' \n')" = "3e00" ] \
     && { [ "$(uname -m)" = "aarch64" ] || [ "$(uname -m)" = "arm64" ]; }; then
  die "arm64 上不能直接运行 x86_64 的 aapt2" \
    "bash \"$SCRIPT_DIR/setup-android-env.sh\" --sdk-root \"$SDK_ROOT\"（会生成 $SDK_ROOT/aapt2 包装）"
fi

step "2/5 检查 JDK 与 Gradle"
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  export PATH="$JAVA_HOME/bin:$PATH"
fi
if command -v java >/dev/null 2>&1; then
  JAVA_MAJOR="$(java -version 2>&1 | head -1 | sed -E 's/.*"([0-9]+)[.+"].*/\1/')"
  if [ "$JAVA_MAJOR" = "17" ]; then
    ok "JDK 17：$(command -v java)"
  else
    warn "当前 java 主版本是 ${JAVA_MAJOR:-未知}，AGP 8.7 需要 JDK 17"
    info "export JAVA_HOME=<JDK 17 目录> 后重跑，或先运行 setup-android-env.sh"
  fi
else
  die "PATH 里没有 java" "bash \"$SCRIPT_DIR/setup-android-env.sh\""
fi

GRADLE_CMD=""
if [ -x "$GRADLE_HOME_DIR/gradle-8.9/bin/gradle" ]; then
  GRADLE_CMD="$GRADLE_HOME_DIR/gradle-8.9/bin/gradle"
  ok "Gradle 8.9：$GRADLE_CMD"
elif [ -x "$REPO_ROOT/gradlew" ]; then
  GRADLE_CMD="$REPO_ROOT/gradlew"
  ok "使用仓库自带 wrapper：$GRADLE_CMD（首次会下载 gradle-8.9-bin.zip）"
elif command -v gradle >/dev/null 2>&1; then
  GRADLE_CMD="$(command -v gradle)"
  ok "使用 PATH 里的 gradle：$GRADLE_CMD"
else
  die "找不到 gradle" "bash \"$SCRIPT_DIR/setup-android-env.sh\"" "或用仓库自带 ./gradlew"
fi

step "3/5 配置 local.properties 与签名"
if [ -f "$REPO_ROOT/local.properties" ]; then
  ok "沿用已有 local.properties"
else
  printf 'sdk.dir=%s\n' "$SDK_ROOT" > "$REPO_ROOT/local.properties"
  ok "写入 local.properties（sdk.dir=$SDK_ROOT，仓库 .gitignore 已忽略）"
fi

if [ "$VARIANT" = "debug" ]; then
  info "debug 构建不需要 release keystore"
elif [ -f "$KEYSTORE" ]; then
  ok "已有 keystore：$KEYSTORE"
elif [ "$MAKE_KEYSTORE" -eq 1 ]; then
  command -v keytool >/dev/null 2>&1 || die "没有 keytool（JDK 未装全）" "安装 JDK 17 后重试"
  info "生成自签名 keystore（有效期 36500 天）：$KEYSTORE"
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -alias "$KEY_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 36500 \
    -storepass "$STORE_PASSWORD" -keypass "$KEY_PASSWORD" \
    -dname "CN=LanDrop, OU=Android, O=LanDrop, L=Local, ST=Local, C=CN" \
    >/dev/null 2>&1 || die "keystore 生成失败" \
      "换一个别名或口令：LANDROP_KEY_ALIAS=... LANDROP_STORE_PASSWORD=... 重跑"
  ok "keystore 已生成（口令来自环境变量或默认值，未写入仓库）"
else
  warn "没有 keystore 且指定了 --no-keystore：产物将是未签名 APK"
fi

step "4/5 执行 $TASK"
mkdir -p "$(dirname "$LOG")"
: > "$LOG"
GRADLE_ARGS=("$TASK" "--console=plain" "--no-daemon")
if [ "$VARIANT" = "release" ] && [ -f "$KEYSTORE" ]; then
  export LANDROP_STORE_PASSWORD="$STORE_PASSWORD"
  export LANDROP_KEY_PASSWORD="$KEY_PASSWORD"
  export LANDROP_KEY_ALIAS="$KEY_ALIAS"
fi
if [ -n "$AAPT2_OVERRIDE" ]; then
  GRADLE_ARGS+=("-Pandroid.aapt2FromMavenOverride=$AAPT2_OVERRIDE")
fi
if [ "$OFFLINE" -eq 1 ]; then
  GRADLE_ARGS+=("--offline")
fi
if [ -n "${LANDROP_GRADLE_EXTRA:-}" ]; then
  # shellcheck disable=SC2206 # 故意按空格拆分
  GRADLE_ARGS+=(${LANDROP_GRADLE_EXTRA})
fi
info "ANDROID_HOME=$SDK_ROOT"
info "命令：$GRADLE_CMD ${GRADLE_ARGS[*]}"
info "日志：$LOG"

set +e
( cd "$REPO_ROOT" && ANDROID_HOME="$SDK_ROOT" ANDROID_SDK_ROOT="$SDK_ROOT" \
    "$GRADLE_CMD" "${GRADLE_ARGS[@]}" 2>&1 ) | tee "$LOG"
STATUS=${PIPESTATUS[0]}
set -e

if [ "$STATUS" -ne 0 ]; then
  printf '\n%s✗ 构建失败（退出码 %s）。日志最后 40 行：%s\n' "$C_ERR" "$STATUS" "$C_RESET" >&2
  tail -n 40 "$LOG" >&2 || true
  printf '\n可能原因：\n' >&2
  if grep -qi 'exec format error' "$LOG"; then
    printf '  - aapt2 架构不匹配：重跑 setup-android-env.sh 生成 $SDK_ROOT/aapt2 包装\n' >&2
  fi
  if grep -qi 'licenses.*not accepted\|Failed to install the following SDK' "$LOG"; then
    printf '  - SDK licenses 未接受：yes | %s --sdk_root=%s --licenses\n' \
      "$SDK_ROOT/cmdline-tools/latest/bin/sdkmanager" "$SDK_ROOT" >&2
  fi
  if grep -qi 'OutOfMemoryError\|Java heap space' "$LOG"; then
    printf '  - 内存不足：export LANDROP_GRADLE_EXTRA="-Dorg.gradle.jvmargs=-Xmx1024m"\n' >&2
  fi
  if grep -qi 'Could not resolve\|Could not download\|Read timed out' "$LOG"; then
    printf '  - 依赖下载超时：换网络或代理，或见 tools/README.md「Gradle 下载超时」\n' >&2
  fi
  if grep -qi 'Could not find or load main class\|Unsupported class file' "$LOG"; then
    printf '  - JDK 版本不对：AGP 8.7 需要 JDK 17\n' >&2
  fi
  exit "$STATUS"
fi

step "5/5 产物"
APK_DIR="$REPO_ROOT/app/build/outputs/apk/$VARIANT"
APK="$(find "$APK_DIR" -maxdepth 1 -name '*.apk' -type f 2>/dev/null | head -1 || true)"
[ -n "$APK" ] || die "构建成功但没找到 APK（$APK_DIR）" "检查 app/build.gradle.kts 的 applicationId 与 flavor 配置"

SIZE_BYTES="$(stat -c %s "$APK" 2>/dev/null || wc -c < "$APK")"
SIZE_MB="$(awk -v b="$SIZE_BYTES" 'BEGIN { printf "%.1f", b / 1048576 }')"
ok "APK：$APK"
info "大小：$SIZE_MB MB（$SIZE_BYTES 字节）"
if command -v sha256sum >/dev/null 2>&1; then
  info "SHA256：$(sha256sum "$APK" | awk '{print $1}')"
fi

APKSIGNER="$SDK_ROOT/build-tools/35.0.0/apksigner"
if [ -x "$APKSIGNER" ] && [ "$VARIANT" = "release" ]; then
  if "$APKSIGNER" verify --print-certs "$APK" >/dev/null 2>&1; then
    ok "签名校验通过"
  else
    warn "apksigner 未通过（可能是未签名构建，或 keystore 与口令不匹配）"
  fi
fi

printf '\n安装到手机：\n  adb install -r "%s"\n或在文件站里直接点击该 APK。\n' "$APK"
