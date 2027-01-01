# SerialDebug（串口助手）

运行在安卓手机上的**串口调试助手**，支持 USB OTG 转串口与蓝牙 SPP 两种连接方式，用于和单片机、传感器、4G / WiFi / 蓝牙模块等设备收发数据。

纯 Java 实现。

## 功能

### 连接

- **USB OTG 转串口**：基于 `usb-serial-for-android`，支持 CH340 / CP210x / FT232 / PL2303 等常见芯片；插入后申请 USB 权限、枚举设备并打开。
- **蓝牙 SPP**：从已配对设备列表选择蓝牙串口模块建立连接。
- **掉线自动复位**：USB 被拔出或读取失败时自动清除连接状态、恢复成「连接」按钮，不用重启应用。
- **后台继续接收**：连接期间以前台服务常驻，切到后台仍继续收数据，通知栏显示当前连接方式。

### 参数

- 波特率 1200 / 2400 / 4800 / 9600 / 19200 / 38400 / 57600 / 115200 / 230400 / 460800 / 921600，数据位 / 校验 / 停止位（8N1 等）。
- 顶栏实时显示参数摘要（如 `115200 · 8N1`），点摘要打开参数弹窗；参数与设置项自动记忆。

### 收发

- ASCII / HEX（十六进制）两种收发格式；发送可加回车换行；支持定时自动发送。
- 接收区报文一律顶格显示，时间戳为蓝色短格式 `[mm:ss.S]`，可按分包间隔合并时间戳。
- 日志工具条：自动滚动开关、清空、齿轮设置入口（齿轮常态缓慢旋转，点击转一圈后打开设置）。
- 长日志按帧合并刷新并按长度裁剪，取消自动滚动后视口停在原位，日志很长也能顺滑拖动。
- 接收记录可保存为文件。

### AT 快捷指令

- 按模块分七组：**基础 / 4G 网络 / 2G 短信 / WiFi / 蓝牙 / 定位 / 串口**，横向标签切换，一次只显示一组。
- 指令区固定高度（约 3 行），指令多时在区内上下滚动，不会把设置页越撑越长。
- 每条指令带中文说明，点击即发送；长按可修改指令内容和说明（按组存储）。

## 连接方式

| 方式 | 说明 |
|---|---|
| USB OTG | 手机 OTG 线接 USB 转串口模块，首次连接需允许 USB 权限 |
| 蓝牙 SPP | 先在系统蓝牙设置中与模块配对，再在应用内选择连接 |

## 构建

- Android Studio 或命令行 Gradle；minSdk 21，targetSdk 35，JDK 17，Java。
- 依赖：`com.github.mik3y:usb-serial-for-android:3.11.0`（JitPack）。
- 首次构建自动生成本地 `local.properties`（SDK 路径），无需提交。

### 签名说明

仓库**不包含**签名密钥与 `keystore.properties`。缺失该文件时工程自动回退为 Android 默认 debug 签名，可直接编译运行；需要正式发布签名时，在工程根目录放置 `keystore.properties`：

```
storeFile=/path/to/your.jks
storePassword=your-store-pass
keyAlias=your-alias
keyPassword=your-key-pass
```

## 目录结构

```
serial port/
├── settings.gradle / build.gradle / gradle.properties
├── gradle/wrapper/                 # Gradle wrapper
├── preview/                        # 界面预览截图与 HTML 参考
└── app/
    ├── build.gradle
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/example/serialdebug/
        │   ├── MainActivity.java         # 主界面、连接、收发、快捷指令
        │   ├── SerialKeepAliveService.java# 前台常驻服务，后台继续接收
        │   ├── SerialTransport.java       # 串口传输抽象
        │   ├── UsbSerialTransport.java    # USB OTG 实现
        │   └── BluetoothSppTransport.java # 蓝牙 SPP 实现
        └── res/
            ├── layout/                    # main / dialog_params / dialog_settings / dialog_cmd / item_quick_cmd
            └── drawable/                  # 按钮、底板、标签与齿轮圆钮
```

## 许可

仅供个人/学习使用，按现状提供。
