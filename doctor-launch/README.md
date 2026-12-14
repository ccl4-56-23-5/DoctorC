# LaunchDoctorC

LaunchDoctorC是面向Windows 10/11 x64的轻量登录启动项管理工具。它可以查看和切换Windows原生启动状态，也可以用延迟队列分批启动程序。设置窗口按需打开，队列结束后后台进程退出。

[下载Windows测试版](https://github.com/ccl4-56-23-5/DoctorC/releases/tag/launchdoctorc-v0.1.9beta%2B10)

- 从列表选择应用，在操作面板切换「原生启用」「延迟队列」「原生禁用」。原生开关与Windows启动应用共享状态。
- 延迟队列默认在登录后30秒启动，项目间隔3秒。可在时序栏调整顺序与规则。
- 对目标文件明确缺失的当前用户注册表入口，可选「清理残留」。清理前在本机登记原始值。
- 系统级启动项需要对应注册表权限。独立计划任务、服务与打包应用的专用启动任务由Windows或应用自身管理。

## 构建

使用Zig 0.17.1和Inno Setup 6.7.4。在PowerShell中运行：

    ./build.ps1 -ZigPath <zig.exe> -InnoPath <ISCC.exe>

没有指定输出目录时，安装器生成在dist。使用-Fixture可构建隔离测试版本。详细说明见[维护文档](维护文档.md)。
