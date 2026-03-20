# Hotspot Transfer MVP

安卓作为服务端，Windows 作为客户端，在同一热点/局域网通过 `IP:端口` 直连传输。

## 当前功能

- 文件双向传输
- 文本消息互发
- 手动剪贴板同步
- 两端支持“打开下载文件夹”快捷按钮

## 接收目录

### Windows

- 默认接收目录：`C:\Users\<用户名>\Downloads`
- 可在客户端点击 `选择目录` 自定义
- 可点击 `打开目录` 打开当前接收目录
- 可点击 `打开下载` 直接打开系统下载目录

### Android

- 默认接收目录：`/storage/emulated/0/Download/`
- 可点击 `选择接收目录（可选）` 选择自定义目录
- 可点击 `打开下载文件夹` 快速打开下载目录
- 自定义目录显示为可读路径（不再只显示 `content://...`）

## 本地运行

### Android

1. Android Studio 打开 `android-server/`
2. 手机开启热点
3. 启动 App 并点击 `Start Server`
4. 在 Windows 客户端输入显示的 `IP:端口`

### Windows

```powershell
cd windows-client
python client.py
```

## GitHub Actions

工作流：`.github/workflows/build-hotspot-transfer.yml`

- Android：构建 `app-debug.apk`
- Windows：构建 `HotspotTransferClient.exe`
