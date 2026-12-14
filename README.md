# OldChat MD3

旧聊 Android 客户端，使用 Kotlin、Jetpack Compose 和 Material 3 Expressive。Android 12 及以上支持系统动态配色。

## 页面与入口

- 点联系人头像或朋友圈作者，查看封面、头像、称号、签名、连续签到天数和个人动态。可以添加好友、发消息或推荐名片。
- 在「朋友圈」切换好友动态和全部动态，支持看图、点赞、评论、回复和删除自己的动态。
- 从「朋友圈」或个人资料页点「发朋友圈」进入全屏编辑器。最多添加 9 张图，默认仅好友可见，也可以选择公开或仅自己可见。发布失败后可继续编辑，放弃未发布内容前会请求确认。
- 从底部「小程序」导入可信来源的 `.cip` 包。运行期间隐藏底部导航，关闭后回到已安装列表。卸载会保留本地数据。

## 项目与构建

- `app` 提供 Android 启动入口、Hilt 注入和 APK 打包，应用 ID 为 `com.oldchat.md3`。
- `oldchat` 包含登录、会话、联系人、群管理、动态、个人资料、小程序和网络协议。所需的数据模型已随源码迁入，不需要云湖工程或其他本地仓库。
- 使用 JDK 21、Android SDK 37.1 和仓库内的 Gradle Wrapper。签名密钥不随仓库分发。
- [GitHub Actions 构建模板](ci/android.yml) 需复制到 `.github/workflows/android.yml` 并提交到 `main` 才会启用。工作流会构建 Debug APK，执行模块单元测试，并检查启用 R8 的 Release 构建。

## 来源与授权

从 [Yhchat_MD3](https://github.com/Kauid323/Yhchat_MD3) 的 `experimental` 分支拆出，包含旧聊模块及适配后的密码表单、会话搜索与菜单、联系人分组、头像加载、消息引用、时间格式化和图片预览手势等组件。沿用 GPL v3，详见 [LICENSE](LICENSE)。
