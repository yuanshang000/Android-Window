# Hotspot Transfer（Android ↔ Windows）

> 默认中文说明（English section is at the bottom）

一个用于 **Android 手机与 Windows 电脑** 之间、以及 **Windows 电脑与 Windows 电脑** 之间的局域网直连传输工具：

- 手机（Android）作为服务端
- 电脑（Windows）作为客户端
- Windows 也可切换为「服务端模式」，被另一台 Windows 连接（电脑 ↔ 电脑）
- 免登录、同一局域网/热点内直连
- 支持文件、文本、剪贴板传输

---

## 中文说明（默认）

## 1) 功能

- 文件双向传输（Android ↔ Windows）
- 文件双向传输（Windows ↔ Windows，一端开服务端模式、一端开客户端模式）
- 文本消息互发
- 剪贴板发送
- Android 显示连接二维码，Windows 扫码连接
- Windows 一键连接 / 自动连接（同网段探测）
- Windows 服务端模式自带 UDP 局域网发现，对方一键连接/自动连接即可找到
- 大文件传输进度显示（发送端 + 接收端）
- Android 日志一键清空

## 2) 默认路径

- Android 默认接收目录：`/storage/emulated/0/Download/`
- Windows 默认接收目录：`C:\Users\<你的用户名>\Downloads`

## 3) 快速使用步骤

### 步骤 A：先让手机和电脑在同一局域网

可选任意一种：

1. 电脑连接手机热点
2. 手机和电脑连接同一个 Wi‑Fi 路由器

### 步骤 B：启动 Android 服务端

1. 打开手机 App
2. 端口保持默认 `5050`（或自定义）
3. 点击 `Start Server`
4. 确认状态进入监听中

### 步骤 C：Windows 连接手机

可选三种方式：

1. `一键连接`（推荐）
2. `扫码连接`（先在手机点“显示连接二维码”）
3. 手动输入 `IP + 端口` 后点击连接

### 步骤 D：电脑 ↔ 电脑传输（可选）

两台 Windows 在同一局域网内：

1. 在 A 电脑客户端顶部「模式」选择 **服务端（被对方连接）**
2. 确认监听端口（默认 `5050`），点击 `启动服务`
3. 记下界面显示的「本机IP」（例如 `192.168.x.x`）
4. 在 B 电脑保持「客户端」模式，用以下任一方式连接 A：
   - `一键连接`（推荐，自动探测同网段服务）
   - `自动连接`（勾选后后台定期探测）
   - 手动输入 A 的 `IP + 端口` 后点击连接
5. 连上后双方均可主动 `发送文件` / `发送剪贴板` / `发送消息`，双向对等

> 服务端模式为单连接：新对端接入会自动断开旧对端；点击 `断开对端` 只断当前连接，`停止服务` 会同时断开并关闭监听。

---

## 4) 传输进度显示规则

当前版本的进度格式是：

`xx.x% (已传输/总大小)`

单位规则：

- 前面的“已传输”单位：按当前已传大小动态变化（B → K → M → G）
- 后面的“总大小”单位：按总文件大小固定（总>=1G 用 G；总>=1M 用 M；否则 K/B）

例如总大小 1.60G 时：

- 初期：`12.0% (820K/1.60G)`
- 中期：`41.3% (661M/1.60G)`
- 后期：`73.1% (1.17G/1.60G)`

---

## 5) Android 端按钮说明

- `选择接收目录（可选）`：改接收目录
- `打开下载文件夹`：打开系统下载目录
- `显示连接二维码`：展示/隐藏二维码
- `清空日志`：清空当前日志

> 日志滚动优化：在日志区域内滑动只滚日志，日志区域外滑动滚动整页。

## 6) Windows 端按钮说明

- `模式`：客户端（连接对方）/ 服务端（被对方连接）切换
- `连接`：按 IP+端口连接（客户端模式）
- `一键连接`：立即探测并连接（客户端模式）
- `自动连接`：后台定期探测并连接（客户端模式）
- `扫码连接`：摄像头扫码/屏幕框扫码（客户端模式）
- `启动服务` / `停止服务`：服务端模式监听/关闭端口
- `断开对端`：服务端模式断开当前接入的连接（保留监听）
- `发送文件`：后台线程发送，避免 UI 卡死
- `选择目录` / `打开目录`：管理接收目录

---

## 7) 本地运行

### Android

```powershell
cd android-server
./gradlew.bat :app:assembleDebug --stacktrace
```

输出 APK：

`android-server/app/build/outputs/apk/debug/app-debug.apk`

### Windows

```powershell
cd windows-client
python -m pip install --upgrade pip pyinstaller opencv-python zxing-cpp pillow
python client.py
```

---

## 8) GitHub Actions 打包

工作流：`.github/workflows/build-hotspot-transfer.yml`

产物：

- Android：`android-apk-debug`（`app-debug.apk`）
- Windows：`windows-client-exe`（`HotspotTransferClient.exe`）

---

## 9) 常见问题

### 连不上

- 确认手机端服务已启动
- 确认两端在同一局域网
- 先用扫码或手动 IP 验证

### 大文件传输看起来“没反应”

- 现已改为后台发送，不会卡住主界面
- 看日志里的传输进度即可确认仍在传输

---

## English (Brief)

`Hotspot Transfer` is a LAN direct transfer tool between Android and Windows.

- Android acts as server, Windows acts as client.
- No login required, same hotspot/Wi‑Fi LAN required.
- Supports file, text and clipboard transfer.
- Supports QR connect, one-click connect, and manual IP:port connect.

### Quick start

1. Put Android and Windows in the same LAN (phone hotspot or same router).
2. Start Android server on port `5050`.
3. Connect from Windows by One-click / QR / IP:port.
4. Transfer files both ways.

### Progress display

- Sent/received progress is shown in logs.
- `done` size uses dynamic unit (B/K/M/G).
- `total` size uses fixed unit based on total file size.

