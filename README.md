# Hotspot Transfer MVP

这是一个自用快速版的跨端传输工具：

- 安卓手机作为服务端（开热点 + 启动监听）
- Windows 电脑作为客户端（手动输入 `IP:端口`）
- 支持文件双向传输、文本消息、手动剪贴板同步

当前版本定位：**先跑通、先可用**。

- 无登录
- 无公网中转
- 无传输加密（仅建议在可信网络中使用）

## 项目结构

- `android-server/`：Android Kotlin 服务端
- `windows-client/`：Windows Python 客户端（Tkinter）
- `.github/workflows/build-hotspot-transfer.yml`：GitHub Actions 打包流程

## 传输协议（MVP）

统一使用 TCP 帧协议：

- `1 byte`：帧类型
- `4 bytes`：大端长度
- `N bytes`：负载

帧类型：

- `1`：JSON 控制消息（UTF-8）
- `2`：文件字节流分片

JSON 消息类型：

- `hello`
- `text`
- `clipboard`
- `file_meta`
- `file_done`
- `error`

文件发送流程：

1. 发送 `file_meta`
2. 连续发送 `frame_type=2` 的分片
3. 发送 `file_done`

## 本地运行

### Android 服务端

1. 用 Android Studio 打开 `android-server/`
2. 手机开启热点
3. 运行 App，点击 `Start Server`
4. 记录显示的 `IP` 和端口（默认 `5050`）

### Windows 客户端

```powershell
cd windows-client
python client.py
```

输入手机 `IP:端口` 即可连接。

## GitHub Actions 打包

工作流文件：`.github/workflows/build-hotspot-transfer.yml`

触发方式：

- 手动触发（`workflow_dispatch`）
- 推送到 `main/master`
- `pull_request`

### Android APK Job

- 运行环境：`ubuntu-latest`
- Java：`Temurin 17`
- Android SDK：`platforms;android-34`、`build-tools;34.0.0`
- Gradle：`8.7`
- 构建命令：`gradle :app:assembleDebug --stacktrace`
- 产物：`android-apk-debug`（`app-debug.apk`）

### Windows EXE Job

- 运行环境：`windows-latest`
- Python：`3.11`
- 打包工具：`pyinstaller`
- 校验命令：`python -m py_compile client.py`
- 构建命令：`pyinstaller --noconfirm --clean --onefile --windowed --name HotspotTransferClient client.py`
- 产物：`windows-client-exe`（`HotspotTransferClient.exe`）

## 产物下载与安装

1. 进入 GitHub 仓库 `Actions`
2. 打开某次 workflow run
3. 在 `Artifacts` 区域下载：
   - `android-apk-debug`（解压得到 `app-debug.apk`）
   - `windows-client-exe`（解压得到 `HotspotTransferClient.exe`）

## 接收文件保存位置

- Android：应用专属外部目录 `Downloads`
- Windows：`windows-client/received_files/`
