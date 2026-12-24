<div align="center">

<img src="docs/assets/app-icon.png" alt="热点传输 Hotspot Transfer" width="110" height="110" />

# 热点传输 · Hotspot Transfer

**手机 ⇄ 电脑 · 局域网直连传输**

免登录 · 免流量 · 不经过中转服务器 · 扫码即连

[![GitHub Pages](https://img.shields.io/badge/官网-GitHub%20Pages-2563eb?style=flat-square)](https://yuanshang000.github.io/Android-Window/)
[![Source](https://img.shields.io/badge/开源地址-yuanshang000%2FAndroid--Window-1d4ed8?style=flat-square)](https://github.com/yuanshang000/Android-Window)
[![Release](https://img.shields.io/badge/下载-Releases-15803d?style=flat-square)](https://github.com/yuanshang000/Android-Window/releases/latest)
[![Platform](https://img.shields.io/badge/Android%207.0%2B%20%7C%20Windows%2010%2F11-0f172a?style=flat-square)](#下载)

</div>

同处一个热点或一个 Wi-Fi 下，电脑传手机、手机传电脑、手机传手机、电脑传电脑，
文件 / 文本 / 剪贴板一次发送，数据只在你自己的局域网里走。

---

## 界面预览

<table>
<tr>
<td width="52%" valign="top">

**Windows 端**

<img src="docs/assets/screenshots/windows-client.png" alt="Windows 客户端界面" />

</td>
<td width="48%" valign="top">

**Android 端**（界面预览，按现有布局绘制）

<img src="docs/assets/screenshots/android-preview.png" alt="Android 界面预览" width="320" />

</td>
</tr>
</table>

### 三种连接方式

<img src="docs/assets/screenshots/modes.svg" alt="三种使用模式：电脑↔手机、手机↔手机、电脑↔电脑" />

---

## 功能特性

### 传输能力

| 功能 | 说明 |
| --- | --- |
| **文件双向传输** | 按帧分块传输，支持任意大小文件（几 GB 视频也没问题）；接收端自动加 `_1`、`_2` 后缀，不会覆盖同名文件 |
| **实时进度条** | 发送端与接收端同时显示进度条 + 百分比 + 已传 / 总大小，日志中带时间戳 |
| **文本消息** | 两端互发短消息，电脑端按回车即可发送 |
| **剪贴板同步** | 一键把本机剪贴板内容发到对方，对方自动写入系统剪贴板 |
| **双向对等** | 连上之后两端都能主动发文件、发消息、发剪贴板，不区分“发送方向” |

### 连接方式

| 方式 | 说明 |
| --- | --- |
| **扫码连接** | 手机端「显示连接二维码」，电脑端用摄像头扫码或屏幕框选扫码，免手输 IP |
| **一键连接** | 基于 UDP 广播自动发现同一局域网内的服务并连接 |
| **自动连接** | 勾选后后台定时探测并自动重连 |
| **手动连接** | 输入局域网 IP + 端口直连（默认端口 `5050`，可修改并记住） |

### 体验与细节

| 特性 | 说明 |
| --- | --- |
| **单开保护** | 同一台设备只允许运行一个实例。再次打开会提示“程序已经在运行，不支持双开”，避免多窗口把「电脑-手机」和「手机-手机」的会话搞混 |
| **本地持久化** | 端口、IP、接收目录、自动连接开关、传输模式与手机角色全部保存在本机（Windows 存 `client_config.json`，Android 存 SharedPreferences），下次打开自动恢复 |
| **自适应 UI** | 电脑端：卡片式扁平界面 + 自绘图标 + 状态胶囊（未连接 / 监听中 / 已连接）；手机端：Material 3 卡片 + 渐变头部 + 状态色块（蓝 / 橙 / 绿 / 红） |
| **应用图标** | 两端都带有独立应用图标。Windows 端为多尺寸 `.ico` + 内嵌 PNG 图标；Android 端为自适应图标（adaptive icon） |
| **后台发送** | 大文件在后台线程分块发送，界面不会卡死，可边传边操作 |
| **自定义接收目录** | 两端均可自由选择接收目录，默认 Android 为 `/storage/emulated/0/Download`，Windows 为系统「下载」文件夹 |

---

## 下载

前往 [Releases](https://github.com/yuanshang000/Android-Window/releases/latest) 下载最新版本：

| 文件 | 平台 | 说明 |
| --- | --- | --- |
| `HotspotTransfer.apk` | Android 7.0+ | 安装包，**固定密钥签名**，可直接覆盖升级旧版本 |
| `HotspotTransfer-<版本>.apk` | Android 7.0+ | 同一个安装包，文件名带版本号，便于归档 |
| `HotspotTransferClient.exe` | Windows 10/11 | 免安装单文件客户端，已内嵌图标资源 |
| `SHA256SUMS.txt` | — | 上述文件的 SHA-256 校验和 |

也可以从 [GitHub Pages 官网](https://yuanshang000.github.io/Android-Window/) 直接下载。

---

## 快速上手

### 步骤 1：让两端处于同一局域网

任选其一：

- 电脑连接手机热点
- 手机与电脑连接同一个 Wi-Fi 路由器

### 步骤 2：手机端启动服务

1. 打开 App，模式保持「电脑-手机」
2. 端口默认 `5050`（可修改，会自动记住）
3. 点击「启动服务」，状态变为「监听中」

### 步骤 3：电脑端连接

三种方式任选：

1. **一键连接**（推荐，自动发现同网段服务）
2. **扫码连接**（先在手机点「显示连接二维码」）
3. 手动填入手机显示的 `IP:端口` 后点「连接」

连上后，两端都可以发送文件、剪贴板与文本消息。

### 可选：手机 ↔ 手机

1. A 机：模式选「手机-手机」，角色选「服务端」，启动服务
2. B 机：模式选「手机-手机」，角色选「客户端」，一键连接 / 扫码 / 手输 IP

### 可选：电脑 ↔ 电脑

1. A 电脑：模式切「服务端」，确认端口后「启动服务」，记下「本机 IP」
2. B 电脑：保持「客户端」，一键连接或手动输入 A 的 `IP:端口`
3. 连上后双方对等，均可主动发送

---

## 进度显示规则

格式：`xx.x% (已传输/总大小)`

- **已传输**：按当前已传大小动态切换单位（B → K → M → G）
- **总大小**：按总文件大小固定单位（≥ 1G 用 G，≥ 1M 用 M，否则用 K / B）

示例（总大小 1.60G）：

| 进度 | 显示 |
| --- | --- |
| 初期 | `12.0% (820K/1.60G)` |
| 中期 | `41.3% (661M/1.60G)` |
| 后期 | `73.1% (1.17G/1.60G)` |

---

## 安全与隐私

- 无账号体系、无登录、无云端中转服务器
- 数据仅在局域网内点对点传输（TCP + UDP 局域网发现）
- 仅申请必要权限：网络、相机（扫码）、存储（保存文件）
- 连接握手使用明文 JSON 帧协议，仅面向可信局域网使用

---

## 从源码构建

需要：JDK 17、Android SDK（`platforms;android-34`、`build-tools;34.0.0`）、Python 3.11。

### Android

```bash
cd android-server
./gradlew.bat :app:assembleRelease        # Windows
# ./gradlew :app:assembleRelease          # macOS / Linux
```

输出：`android-server/app/build/outputs/apk/release/HotspotTransfer-2.0.0-release.apk`

也可以临时指定版本号（CI 就是这么注入的）：

```bash
./gradlew.bat :app:assembleRelease ^
  -PhotspotVersionName=2.1.0 -PhotspotVersionCode=20100
```

**签名说明**：`android-server/keystore/hotspot-transfer.jks` 与 `android-server/keystore.properties`
随仓库一起维护，release 构建固定使用这把密钥。同一把密钥签出的新版本才能覆盖安装旧版本
（否则 Android 会报「应用未安装 / 签名不一致」）。证书指纹：

```bash
apksigner verify --print-certs app/build/outputs/apk/release/HotspotTransfer-*-release.apk
# SHA-256: c454ff475ec2a176c572fb9b6e8aa7f5a1627330a6a65417180262440d8d6dd1
```

### Windows

直接运行：

```bash
cd windows-client
python -m pip install --upgrade pip opencv-python zxing-cpp pillow
python tools/generate_icons.py            # 重新生成图标（可选，图标已提交到仓库）
python client.py
```

打包为单文件 EXE：

```bash
cd windows-client
python tools/generate_icons.py
pyinstaller --noconfirm --clean --onefile --windowed ^
  --name HotspotTransferClient ^
  --icon assets/icon.ico ^
  --add-data "assets;assets" ^
  client.py
```

> `assets/` 目录必须随 EXE 一起打包，否则窗口与按钮图标不会显示（传输功能不受影响）。

### GitHub Actions

| 工作流 | 作用 |
| --- | --- |
| [build-hotspot-transfer.yml](.github/workflows/build-hotspot-transfer.yml) | 构建签名 APK 与 EXE；打 tag 或手动指定 tag 时创建 GitHub Release |
| [pages.yml](.github/workflows/pages.yml) | 将 `docs/` 部署到 GitHub Pages |

`build-hotspot-transfer.yml` 的执行结构：

| Job | 说明 |
| --- | --- |
| `prepare` | 解析版本号：`v2.1.3` → `versionName=2.1.3`、`versionCode=20103` |
| `build-android-apk` | `assembleRelease` 签名构建，`apksigner verify` 校验签名后上传产物 |
| `build-windows-exe` | PyInstaller 打包单文件 EXE（内嵌图标资源） |
| `publish-release` | 仅当存在 tag 时执行，把 APK / EXE / SHA256SUMS.txt 发到 Release |

触发方式：

- 推送形如 `v2.1.3` 的 tag → 构建并发布该版本
- Actions 页手动运行并填写 `release_tag` → 发布到指定 tag
- 推送到 `main` / `master` 或开 PR → 只构建、不发布，用于验证能否编译通过

发布产物命名：

| 文件 | 说明 |
| --- | --- |
| `HotspotTransfer-<版本>.apk` | 带版本号，便于归档 |
| `HotspotTransfer.apk` | 固定文件名，官网与 README 的下载链接指向它 |
| `HotspotTransferClient.exe` | Windows 客户端 |
| `SHA256SUMS.txt` | 上述文件的校验和 |

启用 Pages：仓库 **Settings → Pages → Build and deployment → Source** 选择 **GitHub Actions**。

> 签名密钥 `android-server/keystore/hotspot-transfer.jks` 与 `android-server/keystore.properties`
> 随仓库提交，CI 直接读取同一把密钥。这意味着密钥对下载者也是公开的——开源项目常见的
> “发布密钥公开”取舍；如需更严格，可改用 GitHub Secrets 注入并在 `app/build.gradle.kts` 中读取环境变量。

---

## 项目结构

```
Android-Window/
├─ android-server/                    # Android 工程（Kotlin）
│  ├─ app/src/main/
│  │  ├─ java/.../MainActivity.kt     # 全部逻辑：服务端/客户端/发现/传输
│  │  └─ res/
│  │     ├─ layout/activity_main.xml  # Material 3 卡片布局
│  │     ├─ values/                   # colors / strings / themes / styles
│  │     ├─ drawable/                 # 图标与圆角背景
│  │     └─ mipmap-anydpi-v26/        # 自适应应用图标
│  └─ gradle/wrapper/                 # Gradle 8.9
├─ windows-client/
│  ├─ client.py                       # Windows 客户端（Tkinter）
│  ├─ assets/                         # 应用图标（icon.ico / icon.png）与按钮图标
│  └─ tools/generate_icons.py         # 图标生成脚本（Pillow）
├─ docs/                              # GitHub Pages 官网
│  ├─ index.html
│  └─ assets/
│     ├─ app-icon.png
│     └─ screenshots/                 # 界面截图与模式示意图
└─ .github/workflows/                 # 构建与 Pages 部署
```

---

## 常见问题

**电脑连不上手机怎么办？**

先确认电脑已经连上手机热点（或与手机处于同一 Wi-Fi），手机端状态是「监听中」，且两端端口一致（默认 `5050`）。仍不通时，试试「扫码连接」或手动输入手机显示的局域网 IP —— 不要填 4G/5G 的蜂窝地址。

**为什么提示“程序已经在运行”？**

这是单开保护：同一台设备只允许运行一个实例，避免同时建立多个会话、把「电脑-手机」与「手机-手机」的连接搞混。切换到已经打开的窗口继续使用即可；Windows 端关闭主窗口后即可再次启动。

**大文件传输时界面像卡住了？**

文件是在后台线程分块发送的，界面不会真的卡死。现在发送端和接收端都有进度条与日志，可以对照进度确认仍在传输。

**接收到的文件存在哪里？**

Android 默认保存在 `/storage/emulated/0/Download`，可以在 App 内改成任意目录；Windows 默认保存在当前用户的「下载」文件夹，同样可以自定义。遇到同名文件会自动加 `_1`、`_2` 后缀。

**需要联网或注册账号吗？**

都不需要。传输完全在局域网内点对点进行，没有中转服务器，也不收集任何账号信息。

---

## English (Brief)

`Hotspot Transfer` is a LAN-only direct transfer tool for **Android ↔ Windows**, **Windows ↔ Windows**, and **Android ↔ Android**.

- No login, no cloud relay — data stays on your local network.
- File / text / clipboard transfer with real-time progress bars on both ends.
- QR connect, one-click LAN discovery, auto-connect, or manual `IP:port`.
- Single-instance guard: launching a second copy warns "already running" so sessions never get mixed up.
- Settings (port, IP, receive folder, auto-connect, mode) persist locally.
- Custom card UI with app icons on both Android and Windows.

**Downloads:** [Releases](https://github.com/yuanshang000/Android-Window/releases/latest)
**Website:** [yuanshang000.github.io/Android-Window](https://yuanshang000.github.io/Android-Window/)
**Source:** [github.com/yuanshang000/Android-Window](https://github.com/yuanshang000/Android-Window)
