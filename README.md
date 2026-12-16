# SerialDebug（串口助手）

运行在安卓手机上的**串口调试助手**，支持 USB OTG 转串口与蓝牙 SPP 两种连接方式，用于和单片机、传感器、串口模块等设备收发数据。

纯 Java 实现。

## 功能

- **USB OTG 转串口**：基于 `usb-serial-for-android`，支持 CH340 / CP210x / FT232 / PL2303 等常见芯片；插入后申请 USB 权限、枚举设备并打开。
- **蓝牙 SPP**：从已配对设备列表选择蓝牙串口模块建立连接。
- **参数设置**：波特率 1200 / 2400 / 4800 / 9600 / 19200 / 38400 / 57600 / 115200 / 230400 / 460800 / 921600，数据位 / 校验 / 停止位（8N1 等）。
- **收发**：ASCII / HEX（十六进制）两种收发格式；发送可加回车换行；支持定时自动发送。
- **报文设置与日志**：可保存/回放常用报文，接收记录可保存为文件；上次参数自动记忆。
- 顶栏实时显示当前连接参数摘要（如 `115200 · 8N1`）。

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
        │   ├── MainActivity.java        # 主界面、连接与收发
        │   ├── SerialTransport.java      # 串口传输抽象
        │   ├── UsbSerialTransport.java   # USB OTG 实现
        │   └── BluetoothSppTransport.java# 蓝牙 SPP 实现
        └── res/                         # 布局、按钮、图标资源
```

## 许可

仅供个人/学习使用，按现状提供。
