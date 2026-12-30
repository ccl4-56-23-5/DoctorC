# MiddyDoctorC 1.2.2+38

按鼠标中键唤醒启动面板。单击应用打开，右键编辑。设置菜单可调整页面大小、开机静默启动和中键唤醒黑名单。

原LiteLaunch用户运行安装包即可升级。安装器把原名为LiteLaunch的安装目录更名为同一父目录下的MiddyDoctorC，保留自选目录、面板配置、托盘入口、插件槽和已装插件。升级前请保存编辑并退出运行中的插件。首次启动将%LOCALAPPDATA%\LiteLaunch原位更名为%LOCALAPPDATA%\MiddyDoctorC，主配置和恢复文件随之更名。新旧目录并存时请先备份、核对两边文件，程序会停止迁移以免覆盖。

主程序和插件分别从DoctorC仓库检查更新。右键插件槽可管理、设置或检查更新。批量重命名、鼠标指针样式和「你看你马」分别维护版本。

## 下载与源码

| 组件 | 版本及下载 | 源码 |
| --- | --- | --- |
| Windows x64启动面板 | [1.2.2+38](https://github.com/ccl4-56-23-5/DoctorC/releases/tag/middydoctorc-v1.2.2%2B38) | [主程序](host/) |
| 批量重命名 | [1.0.7](https://github.com/ccl4-56-23-5/DoctorC/releases/tag/middydoctorc-batch-renamer-v1.0.7) | [规则和编辑器](plugins/batch-renamer/1.0.7/) |
| 鼠标指针样式 | [1.0.2](https://github.com/ccl4-56-23-5/DoctorC/releases/tag/middydoctorc-cursor-switcher-v1.0.2) | [指针切换](plugins/cursor-switcher/) |
| 你看你马 | [1.0.13+13](https://github.com/ccl4-56-23-5/DoctorC/releases/tag/middydoctorc-privacy-curtain-v1.0.13) | [隐私幕布](plugins/privacy-curtain/1.0.13%2B13/) |

将本次发布的安装包与三个插件包放在同一目录。基座1.2.2校验已安装的「你看你马」后可直接启动，无须先载入插件管理界面。幕布1.0.13先遮住所有屏幕，再载入壁纸。原密码和插件槽保留。正式版更新通道不自动下载预发行版。

[面板使用说明](host/安装使用说明.md) · [在线插件目录](distribution/MiddyDoctorC-plugins.json) · [构建与维护](维护文档.md) · [第三方许可](THIRD-PARTY-NOTICES.md)
