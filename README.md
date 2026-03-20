# Hotspot Transfer（Android ↔ Windows）

本项目是一个**免登录、局域网直连**的文件/文本传输工具：

- 手机（Android）作为服务端
- 电脑（Windows）作为客户端
- 通过同一热点或同一 Wi‑Fi 网络传输
- 当前版本：`v1.0.0`

> 说明：当前方案为“仅局域网直连，不加密”，适合你这种个人自用场景，追求速度与易用性。

---

## 1. 功能总览

- 文件双向传输（Android ↔ Windows）
- 文本消息互发
- 剪贴板内容发送
- Android 显示连接二维码，Windows 扫码连接
- Windows 一键连接 / 自动连接（同网段服务发现）
- 大文件传输进度显示（发送端 + 接收端）
- Android 日志支持一键清空

---

## 2. 默认路径与按钮说明

## Windows 客户端

- 默认接收目录：`C:\Users\<你的用户名>\Downloads`
- `选择目录`：自定义接收目录
- `打开目录`：打开当前接收目录
- `一键连接`：立即搜索同网段手机服务
- `自动连接`：后台定期搜索并自动连接
- `扫码连接`：支持摄像头扫码 / 屏幕框扫码

## Android 服务端

- 默认接收目录：`/storage/emulated/0/Download/`
- `选择接收目录（可选）`：设置自定义接收目录
- `打开下载文件夹`：打开系统下载目录
- `显示连接二维码`：展示/隐藏连接二维码
- `清空日志`：一键清空当前日志

---

## 3. 使用步骤（推荐顺序）

## 第一步：先让两端在同一局域网

可选任意一种：

1. 电脑连接手机热点
2. 手机和电脑连接同一个路由器 Wi‑Fi

> 必须同网段，否则无法直连。

## 第二步：启动 Android 服务端

1. 手机打开 App
2. 确认端口（默认 `5050`）
3. 点击 `Start Server`
4. 看到状态变为“监听中/已连接”即服务可用

## 第三步：连接 Windows 客户端

Windows 端有 3 种连接方式：

1. **一键连接（推荐）**
   - 打开客户端后点击 `一键连接`
   - 若手机服务已启动，通常会自动连接

2. **扫码连接**
   - 手机点 `显示连接二维码`
   - Windows 点 `扫码连接`，按提示选择扫码方式

3. **手动 IP:端口**
   - Windows 输入手机显示的 `IP` 和端口（默认 `5050`）
   - 点击 `连接`

---

## 4. 传输与进度显示

## 电脑发送到手机

1. Windows 点击 `发送文件`
2. 选择文件后开始传输
3. 日志会输出进度，例如：
   - `文件传输进度 12.4% (820K/1.60G)`

## 手机发送到电脑

1. Android 点击 `发送文件给 Windows`
2. 选择文件后开始传输
3. 双端日志都会看到接收进度

## 进度单位规则（当前版本）

- 前面已传输大小：按当前已传大小动态单位（B/K/M/G）
- 后面总大小：按总文件大小固定单位（总>=1G 用 G，总>=1M 用 M）

---

## 5. 本地开发运行

## Android

1. Android Studio 打开 `android-server/`
2. 连接手机并运行，或直接构建 APK

本地命令（可选）：

```powershell
cd android-server
./gradlew.bat :app:assembleDebug --stacktrace
```

输出 APK：

`android-server/app/build/outputs/apk/debug/app-debug.apk`

## Windows

```powershell
cd windows-client
python -m pip install --upgrade pip pyinstaller opencv-python zxing-cpp pillow
python client.py
```

---

## 6. GitHub Actions 打包

工作流文件：`.github/workflows/build-hotspot-transfer.yml`

触发方式：

- Push 到 `main/master`
- Pull Request
- 手动 `workflow_dispatch`

产物：

- Android：`android-apk-debug`（`app-debug.apk`）
- Windows：`windows-client-exe`（`HotspotTransferClient.exe`）

---

## 7. 常见问题

## Q1：连不上

- 确认手机服务端已启动（监听中）
- 确认两端在同一局域网
- 先用扫码或手动 IP 测试

## Q2：大文件会不会卡

- 已优化为后台发送，UI 不会因大文件长时间无响应
- 建议保持屏幕常亮、网络稳定，避免系统省电中断

## Q3：日志太长

- Android 端可点击 `清空日志`

