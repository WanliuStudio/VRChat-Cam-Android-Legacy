# VRChat-Cam-Android (Legacy)

在 Android 真机上复刻 VRChat 游戏内相机 UI 的原生相机 App，并**把 VRChat 风格的白色相框与信息行烧进拍出来的 JPEG**。

> An Android camera that looks and behaves like the in-game VRChat camera, with the white photo frame and `拍摄者 / 日期 / 定位` caption baked into every saved JPEG.

| 项 | 值 |
|---|---|
| 包名 | `com.oscar.vrcam.legacy` |
| 最低支持 | API 19（Android 4.4 KitKat） |
| 目标 / 编译 | `targetSdk 34` / `compileSdk 35`（build-tools 36.0.0） |
| 语言 | Java 8 |
| 依赖 | 无第三方库，纯 Android SDK；全部 UI 与 20+ 矢量字形由代码绘制 |

## 功能

**相机**
- 原生 `android.hardware.Camera` 预览 + `takePicture`，后摄 / 前摄切换，不自动跳镜头
- 分辨率档位：HD 720p / FHD 1080p / QHD 1440p / 4K / 8K / 16K（按设备支持能力就近选取，高档位重采样）
- 拍照模式：单张（照片）／视频（`MediaRecorder` 落盘 `Movies/VRCam`）
- 倒计时 0 / 3 / 5 / 10 秒，逐秒滴答音 + 快门音
- 对焦：关闭 / 全自动 / 半自动（点击对焦点）/ 手动（手动档在 Camera1 API 19 下不可用）
- E / Z 双竖滑条：曝光补偿、变焦（倍率范围取决于摄像头 HAL 的 `zoomRatios`）
- 夜景模式与固定曝光时长：自动 / 1/60 / 1/15 / 1/4 / 1/2 / 1s（尽力写入 HAL 私有键，不支持时保持 AE）
- 滤镜：无 / 黑白 / 暖调 / 冷调 / 胶片，另支持导入 `.cube` LUT（`LutPanel` + `LutStore`）

**相框（Photoframe）**
- 只作用于照片，预览和录像不加框
- 比例按真实 VRChat 打印件量：白边 3.1%W、底部信息带 13.8%W、字号 1.85%W，文字压底
- 左侧 `拍摄者` + 人像图标 + 名字，右侧 `日历图标 日期` + `定位图标 地点`
- 任意一项为空就整块不画；日期留空自动填拍摄当天（`MM/dd/yyyy`）
- 信息在应用内「设置」卡片里录入，存 SharedPreferences，不落任何配置文件

## 架构

```
MainActivity        界面组装、权限、HUD 事件分发、子面板
HudView             整个相机 UI 的自绘 View：两页方形磁贴菜单、取景框、滑条、命中测试
CameraEngine        Camera1 绑定、分辨率/对焦/曝光/夜景、拍照与录像、LUT 与相框应用
CameraPreviewView   TextureView 预览（API 19 兼容，替代 CameraX PreviewView）
PhotoFrame          JPEG 落盘前合成白框 + 信息行（支持 8K/16K 按目标尺寸直接绘制）
ShotMeta            SharedPreferences 读写相框四项信息
Lut / LutStore / LutPanel   .cube 解析、存放、导入面板
Glyphs              所有图标与字形，纯 Path / Canvas 绘制
```

HUD 取景框为透明镂空；Camera1 只能驱动一个预览 SurfaceTexture，因此内层取景面隐藏，全屏背景预览透过 HUD 边框显示，视觉布局与原 CameraX 版一致。

## 编译与安装

需要 JDK 17 与 Android SDK 35（build-tools 36.0.0）：

```bash
./gradlew assembleDebug
# 产物 app/build/outputs/apk/debug/app-debug.apk
```

安装到设备：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

API 19–22 的权限在安装时授予；API 23+ 首次启动会请求相机权限，录音权限在切换到视频模式时按需请求。照片与视频落盘路径为 `Pictures/VRCam` 与 `Movies/VRCam`（API 29+ 使用 MediaStore，API < 29 使用公共目录 + MediaScanner）。

## 已知限制

- Camera1 API 19 没有标准的手动焦距 / 快门 / ISO 接口：手动对焦（`M`）不可用；固定曝光与夜景仅对支持对应 HAL 私有键的设备生效。
- 8K / 16K 超出多数传感器物理分辨率，画面由全分辨率裁切 + 重采样得到；在 2 GB 内存设备上，高分辨率相框合成可能因 OOM 自动回退到原生尺寸后再合成，照片仍可正常保存。
- 已在 Android 5.1（API 22，800×1280，C960HL 板机，后置 3328×1872）实机验证编译、启动、相机绑定与拍照落盘；其他机型未逐一验证。

## 作者

- **oscar-ikun** — 上游作者（VRChat-Cam-Android 原项目）
- **WanliuStudio**
- **Hy4.1 flash**

## 历史协作声明

这个项目是和多个 AI 助手一轮轮迭代出来的，实机调试、代码、文档都由它们共同参与：

- **豆包 Doubao**（字节跳动）— 早期主力开发：CameraX 管线、HUD 自绘、相框合成、ADB 实机调参
- **DeepSeek** — 相机参数与疑难问题排查讨论
- **Kimi**（月之暗面）— 方案讨论与文本整理

## License

MIT
