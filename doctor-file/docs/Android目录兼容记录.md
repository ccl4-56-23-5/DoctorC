# Android 目录兼容记录

## 1.2.9+43

- FileDoctorC从原目录入口请求Shizuku授权，授权后文件列表、打开和文件操作使用同一个服务。用真实的其他应用目录检查读写，验收入口为`AndroidDirectoryNavigationTest`中的两个`authorizedAndroidData`用例，并传入`-e fdTestAuthorizedAndroidData true`。
- Android/data的目录及权限状态以设备当前挂载为准。拒绝或停止服务后保留普通应用可访问的目录。以下条目用于复验旧版。

## 1.2.8+42

- 从「文件 → 我的手机 → Android」可进入data、obb和media。目录列表使用系统提供的普通路径。
- data或obb枚举为空，或缺少可访问的本应用目录时，使用`getExternalFilesDirs(null)`或`getObbDirs()`补充对应存储卷的自有目录入口。常规列表、书签、返回和页面恢复指向同一个普通路径。
- Android 11及以上的其他应用专属外部目录受系统限制。「所有文件访问」权限的覆盖范围由Android规定。[Android存储限制](https://developer.android.com/about/versions/11/privacy/storage) [所有文件访问权限](https://developer.android.com/training/data-storage/manage-all-files#operations-allowed-manage-external-storage)

## 早期记录

ZipDoctorC早期在特定Android 15镜像和安全补丁组合上验证过兼容访问。旧版记录及其源码可查本项目历史。1.2.8+42中的路径转换用于读取旧书签和导航状态。
