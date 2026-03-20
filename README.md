# Hotspot Transfer MVP

安卓手机作为服务端，Windows 电脑作为客户端，在同一热点或局域网内通过 `IP:端口` 直连传输。

## 功能

- 文件双向传输
- 文本消息互发
- 手动剪贴板同步

## 目录

- `android-server/`：Android Kotlin 服务端
- `windows-client/`：Windows Python 客户端（Tkinter）
- `.github/workflows/build-hotspot-transfer.yml`：GitHub Actions 打包流程

## 接收目录（当前版本）

### Windows

- 默认接收目录：`C:\Users\<用户名>\Downloads`
- 可在客户端点击 `选择目录` 自定义
- 接收时日志会打印完整保存路径
- 目录配置保存在：`%APPDATA%\HotspotTransferClient\client_config.json`

### Android

- 默认接收目录：`/storage/emulated/0/Download/`
- 可点击 `选择接收目录（可选）` 使用系统文件选择器设置自定义目录
- 接收时日志会打印可读路径（自定义目录会显示实际路径样式，而不是原始 `content://...`）

## 运行

### Android

1. Android Studio 打开 `android-server/`
2. 手机开启热点
3. 启动 App，点击 `Start Server`
4. 使用界面显示的 IP 和端口（默认 `5050`）

### Windows

```powershell
cd windows-client
python client.py
```

输入手机 `IP:端口` 后连接。

## GitHub Actions

工作流：`.github/workflows/build-hotspot-transfer.yml`

- Android：构建 `app-debug.apk`
- Windows：构建 `HotspotTransferClient.exe`
