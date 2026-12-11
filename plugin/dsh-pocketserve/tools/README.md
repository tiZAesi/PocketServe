# Android 构建工具链（arm64 / aarch64 Linux）

两个脚本，把「在手机上构建 LanDrop APK」这件事变成一条命令：

| 脚本 | 作用 |
| --- | --- |
| `setup-android-env.sh` | 装 JDK 17、Android cmdline-tools、`platforms;android-35`、`build-tools;35.0.0`、Gradle 8.9，并生成能在 arm64 上跑的 `aapt2` 包装脚本 |
| `build-apk.sh` | 调用上面的环境构建 APK：`gradle assembleRelease`、按需生成 keystore、报告路径与大小、失败时打印日志尾部 |

适用：Android 手机上的 Linux 容器、Termux + proot、Cloud IDE 的 arm64 实例，或任何 aarch64 Linux。
x86_64 主机也能跑，脚本会自动跳过 qemu 包装。

## 目录约定

| 路径 | 内容 |
| --- | --- |
| `$ANDROID_SDK_ROOT`（默认 `~/android-sdk`） | SDK 根目录，含 `cmdline-tools/latest`、`platforms/android-35`、`build-tools/35.0.0` |
| `$SDK_ROOT/aapt2` | **生成的包装脚本**：`exec qemu-x86_64-static <真实 aapt2> "$@"` |
| `$SDK_ROOT/build-tools/35.0.0/aapt2` | Google 官方 aapt2（x86_64 ELF），arm64 上不能直接执行 |
| `~/gradle/gradle-8.9` | Gradle 发行版（腾讯云镜像下载，失败回退官方源） |
| `~/android-sdk`、`~/.local/jdk-17` | Temurin JDK 回退安装位置 |
| `<repo>/local.properties` | `sdk.dir=...`，由 `build-apk.sh` 在缺失时写入（`.gitignore` 已忽略） |
| `<repo>/app/landrop-release.jks` | 自签名 keystore，缺失时由 `build-apk.sh` 生成（`.gitignore` 已忽略） |
| `<repo>/build/apk-build.log` | 构建日志（`--log` 可改） |

## 用法

```bash
# 1. 装环境（幂等，可反复运行）
bash plugin/dsh-pocketserve/tools/setup-android-env.sh

# 2. 构建 release APK
bash plugin/dsh-pocketserve/tools/build-apk.sh

# 一步到位（环境已就绪时不要 --setup）
bash plugin/dsh-pocketserve/tools/build-apk.sh --setup

# 调试版
bash plugin/dsh-pocketserve/tools/build-apk.sh --debug
```

常用环境变量：

```bash
export ANDROID_SDK_ROOT=$HOME/android-sdk   # SDK 目录
export JAVA_HOME=$HOME/.local/jdk-17        # JDK 17
export LANDROP_GRADLE_HOME=$HOME/gradle     # Gradle 安装目录
export LANDROP_STORE_PASSWORD=...           # keystore 口令（默认 landrop2024）
export LANDROP_KEY_ALIAS=landrop            # 密钥别名
export LANDROP_GRADLE_EXTRA="-Dorg.gradle.jvmargs=-Xmx1024m"  # 追加 gradle 参数
```

`setup-android-env.sh` 结束时会打印需要 export 的变量，以及可选的
`-Pandroid.aapt2FromMavenOverride=<wrapper>`；`build-apk.sh` 会自动带上这个参数，
所以**不需要手改仓库的 `gradle.properties`**（该文件里若写死了别的路径，命令行参数会覆盖它）。

## 为什么要 aapt2 包装

Google 的 `build-tools` 与 Maven 上的 `aapt2` 只提供 **x86_64 Linux** 二进制。
在 arm64 上直接跑会得到：

```
/app/build-tools/35.0.0/aapt2: cannot execute: required file not found    # 或
Syntax error: "(" unexpected / exec format error
```

处理办法（脚本自动完成）：

1. `qemu-user-static` 提供 `qemu-x86_64-static`，用用户态模拟执行 x86_64 程序；
2. qemu 需要 x86_64 的 `ld-linux-x86-64.so.2` / `libstdc++`：脚本在 Debian/Ubuntu 上启用
   `dpkg --add-architecture amd64` 并安装 `libc6:amd64 libstdc++6:amd64 zlib1g:amd64`；
3. 生成 `$SDK_ROOT/aapt2`：

   ```sh
   #!/bin/sh
   exec qemu-x86_64-static /root/android-sdk/build-tools/35.0.0/aapt2 "$@"
   ```

4. 用 `-Pandroid.aapt2FromMavenOverride=$SDK_ROOT/aapt2` 让 AGP 用这个包装，而不是自己去 Maven 下 x86_64 副本。

验证包装是否可用：

```bash
$ANDROID_SDK_ROOT/aapt2 version      # 期望输出 "Android Asset Packaging Tool (aapt) 2.19-..."
```

已有的 x86_64 根文件系统（例如 proot-distro 装的 Debian amd64）可以直接复用，免装 multiarch：

```bash
LANDROP_X86_SYSROOT=/path/to/x86_64/rootfs bash tools/setup-android-env.sh
# 生成：exec qemu-x86_64-static -L /path/to/x86_64/rootfs <aapt2> "$@"
```

## 脚本对系统做了什么（可回滚）

`setup-android-env.sh` 在 Debian/Ubuntu arm64 上会：

1. `apt-get install` 若干包（`openjdk-17-jdk-headless`、`qemu-user-static`、`unzip`、`libc6:amd64` 等）；
2. `dpkg --add-architecture amd64`；
3. 写 `/etc/apt/sources.list.d/landrop-amd64.sources`（只取 amd64 索引）；
4. 对指向 `ports.ubuntu.com` / `ports.debian.org` 的 deb822 源补一行 `Architectures: arm64`
   （因为 ports 镜像没有 amd64 索引，不限定会让 `apt-get update` 报 404），
   原文件备份为 `*.sources.landrop.bak`。

回滚：

```bash
sudo dpkg --remove-architecture amd64
sudo rm -f /etc/apt/sources.list.d/landrop-amd64.sources
sudo mv /etc/apt/sources.list.d/ubuntu.sources.landrop.bak /etc/apt/sources.list.d/ubuntu.sources
sudo apt-get update
```

## 常见错误

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| `aapt2: cannot execute` / `exec format error` / `required file not found` | arm64 上跑了 x86_64 的 aapt2，或没装 qemu / x86_64 运行时 | 重跑 `setup-android-env.sh`；确认 `$SDK_ROOT/aapt2 version` 有输出；再确认 gradle 带了 `-Pandroid.aapt2FromMavenOverride` |
| `qemu-x86_64-static: Could not open '/lib64/ld-linux-x86-64.so.2'` | 缺 x86_64 动态链接器 | 装 `libc6:amd64`（脚本的第 5b 步），或设 `LANDROP_X86_SYSROOT` |
| `Failed to install the following Android SDK packages ... licenses not accepted` | 未接受 licenses | `yes \| $SDK_ROOT/cmdline-tools/latest/bin/sdkmanager --sdk_root=$SDK_ROOT --licenses` |
| `apt-get update` 报 `ports.ubuntu.com/.../binary-amd64/Packages 404` | arm64 ports 源被要求提供 amd64 索引 | 脚本会给 ports 源补 `Architectures: arm64`；手动修法同上，或删掉 `landrop-amd64.sources` 后不用 qemu |
| `OutOfMemoryError` / Gradle 被杀 | 手机内存小（`gradle.properties` 里 `-Xmx1536m`） | `export LANDROP_GRADLE_EXTRA="-Dorg.gradle.jvmargs=-Xmx1024m -Dkotlin.daemon.jvmargs=-Xmx768m"`，并关闭其它大应用 |
| `Could not download gradle-8.9-bin.zip` / `Read timed out` | 网络到 services.gradle.org 慢 | 脚本先试腾讯云镜像 `https://mirrors.cloud.tencent.com/gradle/gradle-8.9-bin.zip`；仍失败就手动下载解压到 `~/gradle/gradle-8.9`，或用仓库自带 `./gradlew` 并配代理 |
| `Could not resolve com.android.tools.build:gradle:8.7.3` | Maven 仓库不可达 | 仓库 `settings.gradle.kts` 已配阿里云/腾讯云镜像；公司网络下配 `HTTPS_PROXY` |
| `Keystore was tampered with, or password was incorrect` | `LANDROP_STORE_PASSWORD` 与已生成 keystore 不一致 | 删掉 `app/landrop-release.jks` 重新生成，或 export 正确口令 |
| `apksigner: 未通过` | 未签名构建（`--no-keystore`）或口令不匹配 | 需要安装包就重新生成 keystore；未签名 APK 无法直接安装 |
| `SDK location not found` | 没有 `local.properties` 也没设 `ANDROID_HOME` | `build-apk.sh` 会自动写 `local.properties`；手动构建时 `export ANDROID_HOME=$SDK_ROOT` |
| 构建成功但找不到 APK | 构建任务不是 `assembleRelease`/`assembleDebug` | 检查 `--debug` 与输出的 `APK 目录` 提示 |

## 在 DSH 里用

`skills/landrop/SKILL.md` 的「在手机上构建这个 APK」一节就是调用这两个脚本。
在 DSH 会话里通常只需要：

```json
// mcp__landrop__term_exec
{ "cmd": "bash plugin/dsh-pocketserve/tools/build-apk.sh", "timeoutMs": 600000 }
```

首次构建要下依赖，给足超时（10 分钟）；失败时脚本会打印最后 40 行日志和可能原因。
