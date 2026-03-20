# Hotspot Transfer MVP

安卓作为服务端，Windows 作为客户端，通过热点/局域网 `IP:端口` 直连传输。

## 功能

- 文件双向传输
- 文本消息互发
- 手动剪贴板同步
- 安卓生成连接二维码
- Windows 扫码自动填充并连接

## 目录与按钮说明

### Windows 客户端

- 默认接收目录：`C:\Users\<用户名>\Downloads`
- `选择目录`：自定义接收目录
- `打开目录`：打开当前接收目录
- `扫码连接`：点击后可选择“摄像头扫码”或“屏幕框选扫码”
- 摄像头扫码失败会自动切到“屏幕框选扫码”
- 扫码引擎：`zxing-cpp`（专门二维码/条码解码，识别率高于 OpenCV 内置检测器）

> 已按要求移除重复的 `打开下载` 按钮，仅保留 `打开目录`。

### Android 服务端

- 默认接收目录：`/storage/emulated/0/Download/`
- `选择接收目录（可选）`：设置自定义目录
- `打开下载文件夹`：跳转系统下载目录
- `显示连接二维码`：再次点击可隐藏二维码（开关式）
- 当客户端连接成功时，二维码会自动收起，避免遮挡下方区域

## 本地运行

### Android

1. Android Studio 打开 `android-server/`
2. 手机开启热点
3. 启动 App，点击 `Start Server`
4. Windows 端可手输 `IP:端口` 或点击 `扫码连接`

### Windows

```powershell
cd windows-client
python client.py
```

## GitHub Actions

工作流：`.github/workflows/build-hotspot-transfer.yml`

- Android：构建 `app-debug.apk`
- Windows：构建 `HotspotTransferClient.exe`（含 OpenCV 依赖）
