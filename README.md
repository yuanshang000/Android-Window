# 热点传输 · Hotspot Transfer（Android ↔ Windows）

> 中文说明为主，文末附 English 简述。
>
> 官网主页：[yuanshang000.github.io/Android-Window](https://yuanshang000.github.io/Android-Window/)
> 开源地址：[github.com/yuanshang000/Android-Window](https://github.com/yuanshang000/Android-Window)

一个在**同一局域网**内直连传输的小工具，支持三种组合：

- 电脑 ↔ 手机（Android 作服务端，Windows 作客户端）
- 电脑 ↔ 电脑（一端切「服务端」等待连接）
- 手机 ↔ 手机（一台服务端、一台客户端）

免登录、不经过任何中转服务器，支持**文件、文本、剪贴板**，大文件带实时进度条。

---

## 1. 功能特性

| 能力 | 说明 |
| --- | --- |
| 文件双向传输 | 电脑 ↔ 手机、手机 ↔ 手机，按帧分块，几 GB 视频也能传 |
| 实时进度条 | 发送端与接收端均有进度条 + 日志百分比 |
| 文本消息 | 两端互发短消息 |
| 剪贴板同步 | 一键把本机剪贴板发到对方（对方自动写入剪贴板） |
| 扫码连接 | 手机显示二维码，电脑摄像头 / 屏幕框选扫码 |
| 一键 / 自动连接 | 基于 UDP 广播的局域网自动发现 |
| **单开保护** | 同一设备只允许运行一个实例，再次打开提示「已经在运行」，避免多窗口把不同会话搞混 |
| 本地持久化 | 端口、IP、接收目录、自动连接开关、应用模式均本地保存 |
| 精美 UI | 电脑端卡片式扁平界面 + 内置图标；手机端 Material 卡片 + 渐变头部 + 状态色块 |

> 单开保护实现：Windows 端使用命名互斥体（`Local\HotspotTransferClient.SingleInstance`）；Android 端使用 `launchMode="singleTask"`，重复点击桌面图标只回到已打开窗口并提示。

---

## 2. 默认接收目录

- Android：`/storage/emulated/0/Download/`（可在 App 内改为任意目录）
- Windows：`C:\Users\<你的用户名>\Downloads`（可自定义）

同名文件自动追加 `_1`、`_2` 后缀，不会覆盖。

---

## 3. 快速上手

### 步骤 1：让两端处于同一局域网

任选其一：

1. 电脑连接手机热点
2. 手机与电脑连接同一个 Wi-Fi 路由器

### 步骤 2：手机端启动服务

1. 打开 App，模式保持「电脑-手机」
2. 端口默认 `5050`（可改，会记住）
3. 点击「启动服务」，状态变为「监听中」

### 步骤 3：电脑端连接

三种任选：

1. **一键连接**（推荐，自动发现同网段服务）
2. **扫码连接**（先在手机点「显示连接二维码」）
3. 手动填入手机显示的 `IP:端口` 后点「连接」

### 可选：手机 ↔ 手机

两台手机都装 App：

- A 机：模式选「手机-手机」，角色选「服务端」，启动服务
- B 机：模式选「手机-手机」，角色选「客户端」，一键连接 / 扫码 / 手输 IP

### 可选：电脑 ↔ 电脑

- A 机：模式切「服务端」，确认端口，点击「启动服务」，记下本机 IP
- B 机：保持「客户端」，一键连接或手输 A 的 IP:端口
- 连上后**双方对等**，都可主动发送

---

## 4. 进度显示规则

格式：`xx.x% (已传输/总大小)`

- 已传输：按当前大小动态切换单位（B → K → M → G）
- 总大小：按总文件大小固定单位（≥1G 用 G，≥1M 用 M，否则 K/B）

示例（总大小 1.60G）：`12.0% (820K/1.60G)` → `41.3% (661M/1.60G)` → `73.1% (1.17G/1.60G)`

---

## 5. 界面说明

### Android 端

- 顶部渐变品牌栏（应用图标 + 名称 + 副标题）
- 「传输模式」卡片：电脑-手机 / 手机-手机 + 手机角色
- 「状态」卡片：状态色块（未启动蓝 / 监听中橙 / 已连接绿 / 出错红）+ IP + 接收目录
- 「连接」卡片：端口、启动/停止服务、显示二维码、客户端 IP/端口/连接/断开/一键/扫码/自动连接
- 「传输」卡片：发送文件、发送剪贴板、输入消息、进度条
- 「接收目录」「日志」卡片

### Windows 端

- 顶部蓝色品牌栏 + 连接状态胶囊（未连接 / 监听中 / 已连接）
- 模式卡片：客户端 · 主动连接 / 服务端 · 等待连接
- 连接卡片：IP、端口、连接、一键连接、自动连接、扫码连接、断开；服务端模式显示监听端口、本机 IP、状态、断开对端
- 传输卡片：发送文件、发送剪贴板、消息输入、进度条
- 接收目录卡片、深色日志面板

---

## 6. 下载

前往 [Releases](https://github.com/yuanshang000/Android-Window/releases/latest) 下载：

- `app-debug.apk`：Android 安装包（Android 7.0+）
- `HotspotTransferClient.exe`：Windows 免安装客户端

或直接从 [官网主页](https://yuanshang000.github.io/Android-Window/) 下载。

---

## 7. 本地构建

### Android

```bash
cd android-server
./gradlew.bat :app:assembleDebug          # Windows
# ./gradlew :app:assembleDebug            # macOS / Linux
```

输出：`android-server/app/build/outputs/apk/debug/app-debug.apk`

需要：JDK 17、Android SDK（`platforms;android-34`、`build-tools;34.0.0`）。

### Windows

```bash
cd windows-client
python -m pip install --upgrade pip opencv-python zxing-cpp pillow
python client.py
```

打包成单文件 EXE：

```bash
python tools/generate_icons.py            # 重新生成图标（可选，图标已提交）
pyinstaller --noconfirm --clean --onefile --windowed ^
  --name HotspotTransferClient --icon assets/icon.ico ^
  --add-data "assets;assets" client.py
```

> `assets/` 目录必须随 EXE 一起打包，否则窗口与按钮图标不显示（功能不受影响）。

---

## 8. GitHub Actions

| 工作流 | 作用 |
| --- | --- |
| [build-hotspot-transfer.yml](.github/workflows/build-hotspot-transfer.yml) | 构建 APK 与 EXE；打 tag 或手动指定时发布到 Release |
| [pages.yml](.github/workflows/pages.yml) | 将 `docs/` 部署到 GitHub Pages |

### 启用 Pages

仓库 **Settings → Pages → Build and deployment → Source** 选择 **GitHub Actions**。
推送到 `master`/`main` 且 `docs/` 有变更时自动部署，也可在 Actions 页手动运行。

---

## 9. 常见问题

**连不上？**
确认两端在同一局域网、手机端处于「监听中」、端口一致。优先用扫码或手输手机显示的局域网 IP（通常是 `192.168.x.x`），不要填蜂窝网络地址。

**提示「程序已经在运行」？**
这是单开保护。切换到已打开的窗口继续使用即可；Windows 端关闭主窗口后才能再次启动（避免两个实例同时连不同设备造成会话错乱）。

**大文件传输像卡住了？**
文件在后台线程分块发送，界面不会真卡死。对照进度条与日志确认仍在传输即可。

**接收的文件在哪？**
Android：`/storage/emulated/0/Download`；Windows：当前用户「下载」文件夹。均可在界面内修改。

---

## 10. 目录结构

```
Android-Window/
├─ android-server/                # Android 工程（Kotlin）
│  └─ app/src/main/
│     ├─ java/.../MainActivity.kt # 全部逻辑：服务端/客户端/发现/传输
│     └─ res/                     # 布局、主题、颜色、字符串、矢量图标
├─ windows-client/
│  ├─ client.py                   # Windows 客户端（Tkinter）
│  ├─ assets/                     # 应用图标 + 按钮图标（PNG/ICO）
│  └─ tools/generate_icons.py     # 图标生成脚本
├─ docs/                          # GitHub Pages 站点
│  ├─ index.html
│  └─ assets/app-icon.png
└─ .github/workflows/             # 构建与 Pages 部署
```

---

## English (Brief)

`Hotspot Transfer` is a LAN-only direct transfer tool for **Android ↔ Windows**, **Windows ↔ Windows**, and **Android ↔ Android**.

- No login, no cloud relay — data stays on your local network.
- File / text / clipboard transfer with real-time progress bars.
- QR connect, one-click LAN discovery, or manual `IP:port`.
- Single-instance guard: launching a second copy warns "already running" so sessions never get mixed up.
- Settings (port, IP, receive folder, auto-connect, mode) persist locally.

Website: [yuanshang000.github.io/Android-Window](https://yuanshang000.github.io/Android-Window/)
Source: [github.com/yuanshang000/Android-Window](https://github.com/yuanshang000/Android-Window)
