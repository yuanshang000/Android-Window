# Hotspot Transfer MVP

这是一个自用快速版跨端传输工具：

- 安卓手机作为服务端（开热点 + 启动监听）
- Windows 电脑作为客户端（手动输入 `IP:端口`）
- 支持文件双向传输、文本消息、手动剪贴板同步

当前版本定位：先跑通、先可用。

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
4. 使用 App 显示的 `IP` 和端口（默认 `5050`）

### Windows 客户端

```powershell
cd windows-client
python client.py
```

输入手机 `IP:端口` 即可连接。

## 连接不上时的排查（重点）

如果提示 `timed out`，优先检查以下 4 点：

1. Windows 必须连接到手机热点，不是其他 Wi-Fi。
2. 手机端状态必须是 `监听中`。
3. 端口一致（如 `5050`）。
4. **IP 必须是热点局域网 IP**（通常 `192.168.x.x`），不要用蜂窝网 IP。

### 关于“自动开热点 / 自动连热点”

- Android 普通应用不能稳定地无感自动开启系统热点（受系统权限和厂商限制）。
- 当前实现：点击 `Start Server` 时，若未检测到可用局域网，会提示你去系统网络设置开启热点。
- Windows 端仅凭 `IP:端口` 无法自动加入热点，必须先在系统网络里连上该热点。

新版安卓端会在日志打印：

- `可用 IPv4: xxx(interface)`

优先使用网卡名包含 `ap/wlan/rndis` 且地址像 `192.168.x.x` 的 IP。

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

## 产物下载

1. 打开 GitHub 仓库 `Actions`
2. 进入某次 workflow run
3. 在 `Artifacts` 下载：
   - `android-apk-debug`
   - `windows-client-exe`

## 接收文件保存位置

- Android：应用专属外部目录 `Downloads`
- Windows：`windows-client/received_files/`
