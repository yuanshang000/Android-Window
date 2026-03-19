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

## 接收文件目录（新增）

### Windows

- 客户端界面支持“接收目录”输入、`选择目录` 和 `打开目录`
- 默认目录：`windows-client/received_files/`
- 你改过的目录会保存到 `windows-client/client_config.json`
- 接收文件时日志会打印完整保存路径

### Android

- App 会显示当前“接收目录”
- 默认目录：应用私有目录
  - `${App私有目录}/Android/data/com.example.hotspotserver/files/Download`
- 可点击 `选择接收目录（可选）` 选择自定义目录（系统文件选择器）
- 接收文件时日志会打印保存路径（默认为绝对路径，自定义目录会打印 `content://...` URI）

## 连接不上时排查

如果提示 `timed out`，优先检查：

1. Windows 已连接到手机热点（不是其他 Wi‑Fi）
2. 手机端状态是 `监听中`
3. 端口一致（例如 `5050`）
4. 使用热点局域网 IP（通常 `192.168.x.x`），不要用蜂窝网 IP

## 关于“自动开热点 / 自动连热点”

- Android 普通应用不能稳定无感地强制开启系统热点（受系统权限和厂商限制）
- 当前实现：点击 `Start Server` 时，如果未检测到可用局域网，会提示去系统网络设置
- Windows 端仅输入 `IP:端口` 无法自动加入热点，需先在系统里手动连接热点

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
