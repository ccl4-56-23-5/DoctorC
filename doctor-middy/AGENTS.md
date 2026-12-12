# Release authorization

On 2026-10-29 the user authorized direct local installation to the existing target followed by publication of future updates to this existing GitHub repository after compilation and necessary automated validation, without waiting for personal testing or another confirmation. Publish source, tags and release assets, then verify actual downloaded source and executable hashes. Record automated checks and human acceptance separately.

Preserve user data and existing licenses. Exclude credentials, user settings, private paths, runtime logs and build caches. Verify downloaded source and release hashes before recycling older ordinary local versions; preserve registered baselines.

After verified publication, retain only the latest local source and current deliverables for each component. Keep protected baselines and uncommitted work. A standalone plugin release must use make_latest=false so that the host updater continues to receive its Setup release.

## 2026-12-12 · LiteLaunch1.1.3+36与幕布1.0.8+8

「你看你马」的插件程序和安装登记放在LiteLaunch.exe同目录下的Plugins/privacy-curtain中。密码记录沿用原Windows用户目录。用户要求无操作时前慢后快降至全黑，低亮度首次操作仅唤醒。当前默认时长60秒，阈值20%。

## 2026-12-12 · 你看你马1.0.9+9

用户要求以现场遮挡且不影响Codex Computer Use为首要目标。禁止通过关闭显示器、锁定Windows会话或更改系统电源计划实现幕布黑屏。幕布全黑时请求Windows隐藏系统光标，唤醒或退出时恢复。显示器保持开启，液晶面板可能仍有背光。幕布排除在截图之外，Codex Computer Use可继续读取和操作底层窗口。

## 2026-12-12 · MiddyDoctorC 1.2.0+36

LiteLaunch更名为MiddyDoctorC。主程序归入ccl4-56-23-5/DoctorC的doctor-middy，插件分别保存在该项目的plugins子目录。仅更名沿用累计序号。主程序使用middydoctorc-v标签前缀，插件独立发布，按组件检查更新。

安装目录随产品更名。保留用户原有的应用列表、托盘状态、启动选项、插件槽、插件配置及数据。沿用原插件的程序身份和用户数据位置。升级时先让旧程序正常退出。
