# Flowloom

[![Build & Release](https://github.com/HualiNox/Flowloom/actions/workflows/build.yml/badge.svg?branch=release)](https://github.com/HualiNox/Flowloom/actions/workflows/build.yml?query=branch%3Arelease)
[![Release](https://img.shields.io/github/v/release/HualiNox/Flowloom?label=release&color=0f766e)](https://github.com/HualiNox/Flowloom/releases/latest)

[![Core](https://img.shields.io/github/check-runs/HualiNox/Flowloom/release?nameFilter=Core%20%28Kotlin%20%2F%20Gradle%29&label=Core)](https://github.com/HualiNox/Flowloom/actions/workflows/build.yml?query=branch%3Arelease)
[![Web](https://img.shields.io/github/check-runs/HualiNox/Flowloom/release?nameFilter=Web%20%28Vue%203%20%2F%20TypeScript%29&label=Web)](https://github.com/HualiNox/Flowloom/actions/workflows/build.yml?query=branch%3Arelease)
[![Agent Linux x86_64](https://img.shields.io/github/check-runs/HualiNox/Flowloom/release?nameFilter=Agent%20%28linux-x86_64%29&label=Agent%20Linux%20x86_64)](https://github.com/HualiNox/Flowloom/actions/workflows/build.yml?query=branch%3Arelease)
[![Agent Linux arm64](https://img.shields.io/github/check-runs/HualiNox/Flowloom/release?nameFilter=Agent%20%28linux-arm64%29&label=Agent%20Linux%20arm64)](https://github.com/HualiNox/Flowloom/actions/workflows/build.yml?query=branch%3Arelease)
[![Agent macOS arm64](https://img.shields.io/github/check-runs/HualiNox/Flowloom/release?nameFilter=Agent%20%28macos-arm64%29&label=Agent%20macOS%20arm64)](https://github.com/HualiNox/Flowloom/actions/workflows/build.yml?query=branch%3Arelease)
[![Agent macOS x86_64](https://img.shields.io/github/check-runs/HualiNox/Flowloom/release?nameFilter=Agent%20%28macos-x86_64%29&label=Agent%20macOS%20x86_64)](https://github.com/HualiNox/Flowloom/actions/workflows/build.yml?query=branch%3Arelease)
[![Agent Windows x86_64](https://img.shields.io/github/check-runs/HualiNox/Flowloom/release?nameFilter=Agent%20%28windows-x86_64%29&label=Agent%20Windows%20x86_64)](https://github.com/HualiNox/Flowloom/actions/workflows/build.yml?query=branch%3Arelease)
[![Docker Core](https://img.shields.io/github/check-runs/HualiNox/Flowloom/release?nameFilter=Docker%20%28core%29&label=Docker%20Core)](https://github.com/HualiNox/Flowloom/actions/workflows/build.yml?query=branch%3Arelease)
[![Docker Web](https://img.shields.io/github/check-runs/HualiNox/Flowloom/release?nameFilter=Docker%20%28web%29&label=Docker%20Web)](https://github.com/HualiNox/Flowloom/actions/workflows/build.yml?query=branch%3Arelease)
[![Docker Agent](https://img.shields.io/github/check-runs/HualiNox/Flowloom/release?nameFilter=Docker%20%28agent%29&label=Docker%20Agent)](https://github.com/HualiNox/Flowloom/actions/workflows/build.yml?query=branch%3Arelease)

Flowloom 是一个面向跨平台主机设备编排、远程终端与声明式流水线执行的轻量级控制系统，包含 **Core 控制端（Kotlin / Spring Boot）**、**Agent 终端代理与 CLI（Rust）** 以及 **Web 管理控制台（Vue 3 / TypeScript）**。

## 快速下载

> 最新版本的所有安装包、镜像与校验文件均可在 [GitHub Releases（Latest）](https://github.com/HualiNox/Flowloom/releases/latest) 获取（含 [SHA256SUMS.txt](https://github.com/HualiNox/Flowloom/releases/latest/download/SHA256SUMS.txt)）。

| 组件 / 平台                               | 架构 / 形式              | 下载与获取方式                                                                                                                                                                                                                                                                                                                                     |
| ----------------------------------------- | ------------------------ | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| **Web 管理控制台**                        | 在线托管 / 容器 / 静态包 | [打开 GitHub Pages 控制台](https://hualinox.github.io/Flowloom/) · `ghcr.io/hualinox/flowloom-web:latest` · [flowloom-web-\<version\>.tar.gz](https://github.com/HualiNox/Flowloom/releases/latest)                                                                                                                                                |
| **Core 控制端**                           | 容器 / Java 25 JAR       | `ghcr.io/hualinox/flowloom-core:latest` · [flowloom-core-\<version\>.jar](https://github.com/HualiNox/Flowloom/releases/latest)                                                                                                                                                                                                                    |
| **Agent · Linux (Debian / Ubuntu)**       | `amd64` / `arm64`        | [flowloom-agent\_\<version\>-1\_amd64.deb](https://github.com/HualiNox/Flowloom/releases/latest) · [flowloom-agent\_\<version\>-1\_arm64.deb](https://github.com/HualiNox/Flowloom/releases/latest)                                                                                                                                                |
| **Agent · Linux (RHEL / Fedora / Rocky)** | `x86_64` / `aarch64`     | [flowloom-agent-\<version\>-1.x86\_64.rpm](https://github.com/HualiNox/Flowloom/releases/latest) · [flowloom-agent-\<version\>-1.aarch64.rpm](https://github.com/HualiNox/Flowloom/releases/latest)                                                                                                                                                |
| **Agent · Linux (Arch)**                  | `x86_64` / `aarch64`     | [flowloom-agent-\<version\>-1-x86\_64.pkg.tar.zst](https://github.com/HualiNox/Flowloom/releases/latest) · [flowloom-agent-\<version\>-1-aarch64.pkg.tar.zst](https://github.com/HualiNox/Flowloom/releases/latest) · [PKGBUILD](https://github.com/HualiNox/Flowloom/releases/latest/download/PKGBUILD)                                           |
| **Agent · Linux (通用二进制 / 容器)**     | `x86_64` / `arm64`       | [linux-x86\_64.tar.gz](https://github.com/HualiNox/Flowloom/releases/latest) · [linux-arm64.tar.gz](https://github.com/HualiNox/Flowloom/releases/latest) · `ghcr.io/hualinox/flowloom-agent:latest`                                                                                                                                               |
| **Agent · macOS**                         | Apple Silicon / Intel    | `brew install HualiNox/tap/flowloom-agent` · [macos-arm64.tar.gz](https://github.com/HualiNox/Flowloom/releases/latest) · [macos-x86\_64.tar.gz](https://github.com/HualiNox/Flowloom/releases/latest) · [flowloom-agent.rb](https://github.com/HualiNox/Flowloom/releases/latest/download/flowloom-agent.rb)                                      |
| **Agent · Windows**                       | `x86_64`                 | [windows-x86\_64.msi](https://github.com/HualiNox/Flowloom/releases/latest) · [windows-x86\_64.zip](https://github.com/HualiNox/Flowloom/releases/latest) · [Scoop (flowloom-agent.json)](https://github.com/HualiNox/Flowloom/releases/latest/download/flowloom-agent.json) · [WinGet 清单](https://github.com/HualiNox/Flowloom/releases/latest) |

## Docker 快速部署（Core 控制端）

仓库根目录的 [docker-compose.yml](./docker-compose.yml) 仅用于启动 **Flowloom Core 控制端**（数据库类型选择与连接、管理员初始化及 Agent 注册均在启动后通过控制台引导完成，无需预先配置数据库服务）。

### 1. 需要下载哪些文件

无需克隆整个仓库，只需创建一个部署目录并下载以下文件：

- 必选：[docker-compose.yml](./docker-compose.yml) —— Core 容器编排文件
- 可选：[`.env.example`](./.env.example) —— 环境变量模板（需重命名为 `.env`；若全部保持默认配置可不下载）

```bash
mkdir -p flowloom && cd flowloom
curl -fsSLO https://raw.githubusercontent.com/HualiNox/Flowloom/release/docker-compose.yml
curl -fsSL https://raw.githubusercontent.com/HualiNox/Flowloom/release/.env.example -o .env
```

### 2. 需要修改哪些配置

按实际部署需求编辑 `.env`（未设置时均会自动回退到默认值）：

| 变量名                                   | 默认值                                  | 说明与修改建议                                                                             |
| ---------------------------------------- | --------------------------------------- | ------------------------------------------------------------------------------------------ |
| `FLOWLOOM_CORE_IMAGE`                    | `ghcr.io/hualinox/flowloom-core:latest` | Core 镜像地址与版本标签，生产环境建议固定为具体版本（如 `:1.0.1`）                         |
| `FLOWLOOM_CORE_PORT`                     | `8080`                                  | 宿主机对外映射端口，如 `8080` 已被占用可改为其他端口                                       |
| `TZ`                                     | `Asia/Shanghai`                         | 容器时区，影响日志时间戳与 Cron 调度触发时间                                               |
| `FLOWLOOM_JAVA_OPTS`                     | `-Xms256m -Xmx512m`                     | Core JVM 内存参数，可根据宿主机可用内存调整                                                |
| `FLOWLOOM_SESSION_TIMEOUT`               | `30m`                                   | Web 管理员登录会话超时时间（支持 `m` / `h` 等 Spring Duration 格式）                       |
| `FLOWLOOM_SESSION_SECURE_COOKIE`         | `false`                                 | 是否为会话 Cookie 添加 `Secure` 标记；通过 **HTTPS 反向代理**对外提供服务时建议改为 `true` |
| `FLOWLOOM_EXECUTION_MAX_CONCURRENT_RUNS` | `64`                                    | Core 同时允许调度的最大并发工作流运行数                                                    |

> **数据持久化说明**：`docker-compose.yml` 默认挂载命名卷 `flowloom_core_data` 到容器内 `/data`（对应 `FLOWLOOM_LAUNCH_HOME=/data`），用于持久化保存信封加密密钥、引导配置及 SQLite 数据文件（若引导时选择外部 PostgreSQL，也可随时切换）。

### 3. 启动与读取初始密码

```bash
# 启动 Core 控制端
docker compose up -d

# 查看启动日志（日志会提示初始密码文件路径，不直接输出明文）
docker compose logs -f core

# 快速读取首次启动生成的随机管理员初始密码（默认用户名：admin，追加换行避免与命令行提示符混在一行）
docker compose exec core sh -c 'cat /data/secrets/initialAdminPassword && echo'
# 或直接通过容器名读取
docker exec flowloom-core sh -c 'cat /data/secrets/initialAdminPassword && echo'
```

> 首次引导确认或重置管理员账号密码后，`/data/secrets/initialAdminPassword` 会自动删除。

启动完成后：

1. **打开 Web 控制台**：可直接使用托管在 GitHub Pages 的静态控制台（`https://hualinox.github.io/Flowloom/`），在底部「API 地址」填入 Core 的访问地址（如 `http://localhost:8080` 或反向代理后的 HTTPS 域名）完成引导与登录；如需自托管前端，也可单独运行 `ghcr.io/hualinox/flowloom-web:latest`（通过 `CORE_UPSTREAM` 指向 Core 地址）。
2. **接入 Agent 节点**：在目标主机按下方方式安装并注册 Agent；如需以容器运行 Agent，也可使用 `ghcr.io/hualinox/flowloom-agent:latest`（支持通过 `FLOWLOOM_CORE_URL`、`FLOWLOOM_REGISTER_TOKEN`、`FLOWLOOM_AGENT_TAGS` 自动注册并绑定标签）。

## Setup

每次发布均会在 [GitHub Releases](https://github.com/HualiNox/Flowloom/releases) 提供多平台压缩包、系统安装包、包管理器清单与 `SHA256SUMS.txt` 校验文件。下方各平台均提供**直接下载最新版**与**指定历史版本**两套可独立复制运行的命令。

### Linux（systemd 发行版 / 通用二进制：`amd64` / `arm64`）

提供 `.deb`（Debian / Ubuntu）、`.rpm`（RHEL / Fedora / CentOS / Rocky）、`.pkg.tar.zst`（Arch Linux）与通用 `.tar.gz` 二进制包。系统安装包内置 `flowloomd.service`，安装后自动通过 `systemd` 启用与托管 `flowloomd`（数据目录 `/var/lib/flowloom`，配置文件 `/etc/default/flowloom`）。

**下载安装最新版**（自动获取最新 Release 版本号）：

```bash
VERSION=$(curl -fsSLI -o /dev/null -w '%{url_effective}' https://github.com/HualiNox/Flowloom/releases/latest | sed 's|.*/tag/v||')

# Debian / Ubuntu（amd64 / arm64）
ARCH=$(dpkg --print-architecture) && curl -fsSLO "https://github.com/HualiNox/Flowloom/releases/download/v${VERSION}/flowloom-agent_${VERSION}-1_${ARCH}.deb" && sudo apt install "./flowloom-agent_${VERSION}-1_${ARCH}.deb"

# Fedora / RHEL / Rocky（x86_64 / aarch64）
ARCH=$(uname -m) && curl -fsSLO "https://github.com/HualiNox/Flowloom/releases/download/v${VERSION}/flowloom-agent-${VERSION}-1.${ARCH}.rpm" && sudo dnf install "./flowloom-agent-${VERSION}-1.${ARCH}.rpm"

# Arch Linux（x86_64 / aarch64）
ARCH=$(uname -m) && curl -fsSLO "https://github.com/HualiNox/Flowloom/releases/download/v${VERSION}/flowloom-agent-${VERSION}-1-${ARCH}.pkg.tar.zst" && sudo pacman -U "./flowloom-agent-${VERSION}-1-${ARCH}.pkg.tar.zst"

# 通用二进制压缩包（适用于非 systemd 环境或手动部署至 /usr/local/bin）
ARCH=$(uname -m | sed 's/aarch64/arm64/') && curl -fsSLO "https://github.com/HualiNox/Flowloom/releases/download/v${VERSION}/flowloom-agent-${VERSION}-linux-${ARCH}.tar.gz" && tar -xzf "flowloom-agent-${VERSION}-linux-${ARCH}.tar.gz" && sudo install -m 0755 flowloom flowloomd /usr/local/bin/
```

**下载安装历史版本**（将 `VERSION` 替换为目标版本号，全部版本见 [Releases](https://github.com/HualiNox/Flowloom/releases)）：

```bash
VERSION=1.0.1

# Debian / Ubuntu（amd64 / arm64）
ARCH=$(dpkg --print-architecture) && curl -fsSLO "https://github.com/HualiNox/Flowloom/releases/download/v${VERSION}/flowloom-agent_${VERSION}-1_${ARCH}.deb" && sudo apt install "./flowloom-agent_${VERSION}-1_${ARCH}.deb"

# Fedora / RHEL / Rocky（x86_64 / aarch64）
ARCH=$(uname -m) && curl -fsSLO "https://github.com/HualiNox/Flowloom/releases/download/v${VERSION}/flowloom-agent-${VERSION}-1.${ARCH}.rpm" && sudo dnf install "./flowloom-agent-${VERSION}-1.${ARCH}.rpm"

# Arch Linux（x86_64 / aarch64）
ARCH=$(uname -m) && curl -fsSLO "https://github.com/HualiNox/Flowloom/releases/download/v${VERSION}/flowloom-agent-${VERSION}-1-${ARCH}.pkg.tar.zst" && sudo pacman -U "./flowloom-agent-${VERSION}-1-${ARCH}.pkg.tar.zst"

# 通用二进制压缩包
ARCH=$(uname -m | sed 's/aarch64/arm64/') && curl -fsSLO "https://github.com/HualiNox/Flowloom/releases/download/v${VERSION}/flowloom-agent-${VERSION}-linux-${ARCH}.tar.gz" && tar -xzf "flowloom-agent-${VERSION}-linux-${ARCH}.tar.gz" && sudo install -m 0755 flowloom flowloomd /usr/local/bin/
```

**校验与注册到 Core**：

```bash
# 可选：校验当前目录已下载的产物（若安装历史版本请先确保上方 VERSION 已设置）
curl -fsSLO "https://github.com/HualiNox/Flowloom/releases/download/v${VERSION}/SHA256SUMS.txt"
sha256sum -c --ignore-missing SHA256SUMS.txt

# 查看服务状态并注册到 Core
sudo systemctl status flowloomd
sudo flowloom register --url <CORE_URL> --token <REGISTER_TOKEN>
```

### macOS（Homebrew Tap / 二进制包：Apple Silicon & Intel）

macOS 支持通过 Homebrew Tap 安装并由 `brew services` 管理守护进程（在仓库 Secrets 配置 `HOMEBREW_TAP_TOKEN` 后会在发布时自动同步至 `HualiNox/homebrew-tap`），也可直接下载最新版或历史版本的 `flowloom-agent.rb` 与 `.tar.gz` 压缩包。

**下载安装最新版**：

```bash
# 方式 1：通过 Homebrew Tap 安装最新版（推荐）
brew tap HualiNox/tap
brew install flowloom-agent

# 方式 2：或直接通过 latest 直链 Formula 安装最新版
# brew install https://github.com/HualiNox/Flowloom/releases/latest/download/flowloom-agent.rb

# 方式 3：或下载最新版 .tar.gz 手动安装（arm64 / x86_64）
# VERSION=$(curl -fsSLI -o /dev/null -w '%{url_effective}' https://github.com/HualiNox/Flowloom/releases/latest | sed 's|.*/tag/v||') && ARCH=$(uname -m) && curl -fsSLO "https://github.com/HualiNox/Flowloom/releases/download/v${VERSION}/flowloom-agent-${VERSION}-macos-${ARCH}.tar.gz" && tar -xzf "flowloom-agent-${VERSION}-macos-${ARCH}.tar.gz" && sudo install -m 0755 flowloom flowloomd /usr/local/bin/
```

**下载安装历史版本**（示例：`1.0.1`）：

```bash
# 方式 1：通过指定版本 Release 中的 Formula 安装
brew install https://github.com/HualiNox/Flowloom/releases/download/v1.0.1/flowloom-agent.rb

# 方式 2：或下载指定历史版本 .tar.gz 手动安装（arm64 / x86_64）
# VERSION=1.0.1 && ARCH=$(uname -m) && curl -fsSLO "https://github.com/HualiNox/Flowloom/releases/download/v${VERSION}/flowloom-agent-${VERSION}-macos-${ARCH}.tar.gz" && tar -xzf "flowloom-agent-${VERSION}-macos-${ARCH}.tar.gz" && sudo install -m 0755 flowloom flowloomd /usr/local/bin/
```

**启动守护进程并注册到 Core**：

```bash
brew services start flowloom-agent
flowloom register --url <CORE_URL> --token <REGISTER_TOKEN>
```

### Windows（`.msi` / `.zip` / Scoop / WinGet）

- **安装包 / 压缩包**：提供 `flowloom-agent-<version>-windows-x86_64.msi`（自动安装至 `C:\Program Files\Flowloom` 并加入系统 `PATH`）与便携版 `.zip`。
- **包管理器清单**：Release 附件自动生成 `flowloom-agent.json`（Scoop）与 `HualiNox.FlowloomAgent*.yaml`（WinGet Portable）清单，支持安装最新版或指定历史版本。

**下载安装最新版（PowerShell）**：

```powershell
# 方式 1：自动获取最新版并下载安装 MSI（安装至 C:\Program Files\Flowloom 并加入系统 PATH）
$VERSION = (Invoke-RestMethod https://api.github.com/repos/HualiNox/Flowloom/releases/latest).tag_name.TrimStart('v')
Invoke-WebRequest "https://github.com/HualiNox/Flowloom/releases/download/v$VERSION/flowloom-agent-$VERSION-windows-x86_64.msi" -OutFile "flowloom-agent-$VERSION.msi"
Start-Process msiexec.exe -ArgumentList "/i `"$PWD\flowloom-agent-$VERSION.msi`"" -Wait

# 方式 2：或使用 Scoop 直接安装最新版（无需获取版本号）
# scoop install https://github.com/HualiNox/Flowloom/releases/latest/download/flowloom-agent.json

# 方式 3：或下载最新版便携版 ZIP 并解压
# $VERSION = (Invoke-RestMethod https://api.github.com/repos/HualiNox/Flowloom/releases/latest).tag_name.TrimStart('v')
# Invoke-WebRequest "https://github.com/HualiNox/Flowloom/releases/download/v$VERSION/flowloom-agent-$VERSION-windows-x86_64.zip" -OutFile "flowloom-agent-$VERSION.zip"
# Expand-Archive "flowloom-agent-$VERSION.zip" -DestinationPath "$env:LOCALAPPDATA\Flowloom\bin" -Force
```

**下载安装历史版本（PowerShell，示例：`1.0.1`）**：

```powershell
$VERSION = "1.0.1"

# 方式 1：下载并安装指定历史版本 MSI
Invoke-WebRequest "https://github.com/HualiNox/Flowloom/releases/download/v$VERSION/flowloom-agent-$VERSION-windows-x86_64.msi" -OutFile "flowloom-agent-$VERSION.msi"
Start-Process msiexec.exe -ArgumentList "/i `"$PWD\flowloom-agent-$VERSION.msi`"" -Wait

# 方式 2：或使用 Scoop 安装指定历史版本
# scoop install "https://github.com/HualiNox/Flowloom/releases/download/v$VERSION/flowloom-agent.json"

# 方式 3：或下载指定历史版本便携版 ZIP 并解压
# Invoke-WebRequest "https://github.com/HualiNox/Flowloom/releases/download/v$VERSION/flowloom-agent-$VERSION-windows-x86_64.zip" -OutFile "flowloom-agent-$VERSION.zip"
# Expand-Archive "flowloom-agent-$VERSION.zip" -DestinationPath "$env:LOCALAPPDATA\Flowloom\bin" -Force
```

**注册后台计划任务并接入 Core**：

```powershell
$action = New-ScheduledTaskAction -Execute "flowloomd.exe" -Argument "--home `"$env:LOCALAPPDATA\Flowloom`""
$trigger = New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME
Register-ScheduledTask -TaskName "FlowloomAgent" -Action $action -Trigger $trigger
Start-ScheduledTask -TaskName "FlowloomAgent"

flowloom register --url <CORE_URL> --token <REGISTER_TOKEN>
```

### 自更新（CLI 与守护进程）

已安装的 Agent 可直接通过 `flowloom update`（别名 `upgrade`）从 GitHub Releases 自动检测当前安装方式、完成下载前权限校验与 `SHA256SUMS.txt` 验签，并完成更新与守护进程热重启：

- **Linux `.deb` / `.rpm` / `.pkg.tar.zst` 与 Windows `.msi`**：自动下载对应的系统安装包，调用 `apt-get` / `dnf` / `pacman` 或 `msiexec.exe` 完成升级、降级或重装（需使用 `sudo` / 管理员终端）。
- **通用 `.tar.gz` / `.zip` 二进制部署**：下载对应平台压缩包并原子替换 `flowloom` / `flowloomd`，随后重启运行中的 `flowloomd`。

```bash
# 仅检查是否有可用新版本
flowloom update --check

# 更新至最新稳定版并自动重启运行中的 flowloomd
flowloom update

# 跟踪或切换至 dev 更新通道（每次 push 到 dev 分支自动构建更新；亦可切回 --channel stable）
flowloom update --channel dev --check
flowloom update --channel dev
flowloom update --channel stable

# 切换或固定到指定版本（支持升级与降级；系统包或系统目录安装需使用 sudo / 管理员终端）
flowloom update --version 1.0.2
```

> 通过 Homebrew（`brew upgrade flowloom-agent`）、Scoop（`scoop update flowloom-agent`）、WinGet（`winget upgrade HualiNox.FlowloomAgent`）或 Docker 容器安装的节点默认会提示使用对应升级方式（如需强行原地替换可附加 `--force`）。

### Docker（容器运行 Agent）

**拉取并启动最新版**：

```bash
docker pull ghcr.io/hualinox/flowloom-agent:latest
docker run -d --name flowloom-agent \
  -v flowloom_agent_data:/data \
  -e FLOWLOOM_CORE_URL=<CORE_URL> \
  -e FLOWLOOM_REGISTER_TOKEN=<REGISTER_TOKEN> \
  ghcr.io/hualinox/flowloom-agent:latest
```

**拉取并启动 `dev` 通道镜像或历史版本（示例：`1.0.1`）**：

```bash
# dev 通道滚动预发布镜像（Core / Web / Agent 均提供 :dev 标签）
docker pull ghcr.io/hualinox/flowloom-agent:dev

# 或指定历史版本
docker pull ghcr.io/hualinox/flowloom-agent:1.0.1
docker run -d --name flowloom-agent \
  -v flowloom_agent_data:/data \
  -e FLOWLOOM_CORE_URL=<CORE_URL> \
  -e FLOWLOOM_REGISTER_TOKEN=<REGISTER_TOKEN> \
  ghcr.io/hualinox/flowloom-agent:1.0.1
```

## 文档目录

### Core (`docs/core/`)

- [架构与配置说明](./docs/core/架构与配置.md) —— 模块划分、路由与过滤器链、统一响应体与配置属性参考
- [本地存储与信封加密](./docs/core/本地存储与信封加密.md) —— Home 目录结构、原子文件存储、KEK/DEK 双层信封加密与密钥轮换
- [引导初始化与实例管理](./docs/core/引导初始化与实例管理.md) —— 首次启动引导状态机、数据库三阶段预检、迁移与实例可达性校验
- [认证与会话管理](./docs/core/认证与会话管理.md) —— 初始管理员账号、Argon2id 密码哈希、HttpOnly 会话 Cookie 滑动续期与管理员头像
- [Agent 通信协议与管理接口](./docs/core/Agent通信协议与管理接口.md) —— 加密 WebSocket 主通道、HTTP 验签与加密兜底、远程终端中继、设备指纹与管理接口
- [工作流编排与环境变量](./docs/core/工作流编排与环境变量.md) —— 声明式工作流 DSL、虚拟线程调度、Agent 远端 DAG 执行、SSE 日志流与 `env` / `runtimeEnv` 环境变量体系

### Agent (`docs/agent/`)

- [设备注册与安全通道](./docs/agent/设备注册.md) —— 一次性 Token 注册、S2C 密钥交换、确认握手与异常恢复策略
- [CLI 与守护进程](./docs/agent/CLI与守护进程.md) —— `flowloom` 命令集、`flowloomd` WS 主通道、OS 鉴权远程终端、Boa JS 工作流与多线程 DAG 执行引擎

### Web (`docs/web/`)

- [架构与页面说明](./docs/web/架构与页面说明.md) —— 路由与会话守卫、引导向导、设备终端、Buildkite 风格流水线与 DAG 画布、Monaco TypeScript LSP 与变量管理
