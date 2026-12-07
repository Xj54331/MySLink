# SonnyLink

<img src="docs/icon-512.png" width="96" alt="SonnyLink 光圈与无线信号图标">

SonnyLink 用 Wi-Fi 把老款索尼相机里的照片导入 Android 手机。可以先浏览卡内照片、放大挑片，再批量保存。相机关机后，也能在「已导入」里找回照片。

**Android 10 及以上 · 适用于具备「发送到智能手机」功能的索尼相机 · 已记录 Sony α6300（ILCE-6300）的连接方式**

## 当前功能

| 你要做什么 | 在哪里操作 |
| --- | --- |
| 浏览相机卡内照片 | 打开「相机」，进入按日期分组的照片网格。支持查看预览、筛选可下载原图的照片和多选导入。 |
| 保存照片 | 选中后点「导入」。默认保存到系统相册的 `Pictures/SonnyLink`，也可在设置里选目录。导入结果会显示成功数、失败数和保存位置。 |
| 找到刚导入的照片 | 打开「已导入」，可以按最近批次查看，也可以按拍摄日期浏览系统相册里的记录。无需重新连接相机。 |
| 放大检查细节 | 本地全屏查看器先显示完整照片，支持拖动、缩放和双击复位。相机端可先看预览，支持原图时可继续加载原图。 |
| 调整外观 | 进入「设置 → 外观」，选择跟随系统、浅色或深色。强调色可以单独选海松绿、海蓝、雾紫或赤陶。 |

## 最新更新

- **全屏查看器** · 最近导入和按拍摄日期入口共用查看器，支持适屏显示和 EXIF 方向。
- **外观** · 新增深浅模式、四套强调色和光圈信号图标。
- **连接帮助** · 调整手动连接窗口，输入法弹出时仍可触达「按地址直连」。

| 本地照片适屏 | 设置 · 浅色 | 设置 · 深色 |
| --- | --- | --- |
| <img src="docs/shots/r2-03-viewer-fit.png" width="190" alt="本地照片完整适屏"> | <img src="docs/shots/r2-07-settings-light.png" width="190" alt="浅色设置页"> | <img src="docs/shots/r2-08-settings-dark.png" width="190" alt="深色设置页"> |

模拟器已验证整图适屏、双击放大、拖动、翻页、EXIF 旋转和主题设置。真机双指捏合、索尼热点回流及自选目录的完整查看流程仍待验证。[查看本轮改动与验证记录](docs/交付说明-第二轮-查看器与外观.md)

## 连接相机并导入

1. 在相机上打开「发送到智能手机」，让相机停留在该界面。α6300 通常从相机菜单里的「应用程序」进入。
2. 在手机系统 Wi-Fi 设置里选择相机显示的 `DIRECT-…` 热点。若手机提示该网络没有互联网，选择继续保持连接。
3. 回到 SonnyLink 的「相机」页，等待重新检测。热点名称无法读取时，可选择「检测当前 Wi-Fi」。已知设备描述地址时，可在连接帮助中使用「按地址直连」。
4. 浏览或多选照片，点击「导入」。完成后可以直接「查看本次照片」，也可以稍后从「已导入」进入。

设备固件决定可导入的资源。α6300 的相机媒体服务仅提供静态照片，RAW（.ARW）可保存相机生成的 JPEG 预览。其他机型的支持情况取决于固件。[α6300 机型记录](docs/camera-profiles/ILCE-6300.md)

## 下载与构建

Android 10 及以上可下载 [SonnyLink v2.0.0 APK](https://github.com/Xj54331/MySLink/releases/download/v2.0.0/SonnyLink-v2.0.0.apk)。[查看发布说明](https://github.com/Xj54331/MySLink/releases/tag/v2.0.0)

源码构建需要 **JDK 17** 和 **Android SDK 36**。在仓库根目录运行：

```bash
./gradlew :core-dlna:test :core-import:test :app:testDebugUnitTest :app:assembleDebug
```

Windows 使用 `gradlew.bat` 代替 `./gradlew`。调试包默认输出到 `app/build/outputs/apk/debug/`。

- `app/` · Jetpack Compose 界面、相机连接、导入和本地相册
- `core-dlna/` · 设备发现、媒体浏览及分页
- `core-import/` · 导入队列、去重索引和进度统计
- `tools/mockcam/` · 本地联调用的模拟相机

## 许可与声明

本项目采用 [MIT 许可](LICENSE)。

这是第三方非官方应用，与索尼公司（Sony Corporation）无关联，未获其授权或认可。请用于连接自己拥有的相机。SONY、ILCE 等商标归各自所有者所有。
