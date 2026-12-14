# OldChat MD3

旧聊 Android 客户端，使用 Kotlin、Jetpack Compose 和 Material 3。

- `app` 提供 Android 启动入口、Hilt 注入和 APK 打包，应用 ID 为 `com.oldchat.md3`。
- `oldchat` 包含登录、会话、联系人、群管理、动态、个人资料、小程序和网络协议。所需的数据模型已随源码迁入，不需要云湖工程或其他本地仓库。
- 使用 JDK 21、Android SDK 37.1 和仓库内的 Gradle Wrapper。GitHub Actions 构建 Debug APK，执行模块单元测试，并检查启用 R8 的 Release 构建。签名密钥不随仓库分发。

## 来源与授权

从 [Yhchat_MD3](https://github.com/Kauid323/Yhchat_MD3) 的 `experimental` 分支拆出，包含旧聊模块及适配后的密码表单、会话搜索与菜单、联系人分组、头像加载、消息引用、时间格式化和图片预览手势等组件。沿用 GPL v3，详见 [LICENSE](LICENSE)。
