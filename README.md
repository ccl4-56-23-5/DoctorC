# DoctorC 系列软件

DoctorC提供Android文件管理、局域网互传、本地阅读和媒体播放，也提供Windows登录启动项管理和鼠标中键启动面板。

## 软件与下载

- [FileDoctorC（doctor-file）](doctor-file/) · Android 文件管理、压缩解压与局域网互传。[下载1.2.21+56 ARM64](https://github.com/ccl4-56-23-5/DoctorC/releases/tag/filedoctorc-v1.2.21%2B56)
- [MookDoctorC（doctor-mook）](doctor-mook/) · Android 本地阅读、播客及音乐播放器，支持通过 FileDoctorC 迁移资料。[下载Android测试版1.2.17+68](https://github.com/ccl4-56-23-5/DoctorC/releases/tag/mookdoctorc-v1.2.17%2B68) · [稳定版1.0.24+33](https://github.com/ccl4-56-23-5/DoctorC/releases/tag/mookdoctorc-v1.0.24%2B33)
  - [CLM Studio](doctor-mook/clm-studio/) · MookDoctorC 配套的 Windows 音视频封装工具，[下载Windows安装包0.2.5+9](https://github.com/ccl4-56-23-5/DoctorC/releases/tag/clm-studio-v0.2.5%2B9)。

- [LaunchDoctorC（doctor-launch）](doctor-launch/) · Windows登录启动项管理与延迟队列。[下载0.1.10beta+11 Windows x64](https://github.com/ccl4-56-23-5/DoctorC/releases/tag/launchdoctorc-v0.1.10beta%2B11)

- [MiddyDoctorC（doctor-middy）](doctor-middy/) · Windows鼠标中键启动面板，原名LiteLaunch。[测试版1.2.2+38](https://github.com/ccl4-56-23-5/DoctorC/releases/tag/middydoctorc-v1.2.2%2B38) · [稳定版1.2.0+36 Windows x64](https://github.com/ccl4-56-23-5/DoctorC/releases/tag/middydoctorc-v1.2.0%2B36)
  - [批量重命名](doctor-middy/plugins/batch-renamer/) · [鼠标指针样式](doctor-middy/plugins/cursor-switcher/) · [你看你马](doctor-middy/plugins/privacy-curtain/1.0.13%2B13/)

各组件在同一个仓库独立发版。下载时按 `filedoctorc-`、`mookdoctorc-`、`launchdoctorc-` 或 `middydoctorc-` 标签选对应产品。各项目目录提供使用和构建方法，安装包的 SHA-256 附于发行说明。

[FileDoctorC ↔ MookDoctorC 资料迁移接口](doctor-mook/FileDoctorC迁移接口.md)

## 开源致谢

感谢 ZipXtract、Liquid-Glass-Android、7-Zip、Legado、EpubLib、ICU、AndroidX Media3 与 .NET 桌面运行时的作者和维护者，以及本项目所用其他开源组件的贡献者。

- FileDoctorC 基于 WirelessAlien 的 ZipXtract，并使用 7-Zip 绑定及其他归档组件。液态玻璃折射实现改编自 pandadog 的 Liquid-Glass-Android。[源码来源与第三方许可](doctor-file/THIRD_PARTY.md)
- MookDoctorC 复用了 gedoor 的 Legado 所集成的 EPUB 解析与 ICU 字符集检测源码，播放使用 AndroidX Media3。配套 CLM Studio 使用 .NET 和 WPF。[源码来源与第三方许可](doctor-mook/THIRD_PARTY.md)
- MiddyDoctorC使用NanoSVG、Scintilla等组件。[第三方许可与来源](doctor-middy/THIRD-PARTY-NOTICES.md)
