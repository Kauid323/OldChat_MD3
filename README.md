# OldChat MD3

旧聊 Android 客户端，使用 Kotlin、Jetpack Compose 和 Material 3 Expressive。Android 12 及以上支持系统动态配色。

## 页面与入口

- 会话列表、联系人和个人资料页都通过 `ChatActivity` 进入聊天。聊天页沿用 Yhchat_MD3 的 `ChatScreen`、`ChatComponents` 消息气泡和 `components` 输入栏，使用旧聊协议收发消息。支持滑动引用、长按操作、长按群成员头像 @、历史分页、图片预览、拍照及语音和文件发送。仅文字消息可带引用。
- 点联系人头像或朋友圈作者，进入独立的用户详情页。点右上角菜单的「推荐给好友」，搜索并选中好友，确认后发送名片。
- 在「我的」编辑资料、领取每日奖励或打开公共法庭。进入「设置」可调整主题、字号、组件大小、聊天交互、群成员标识和导航栏。只提供当前客户端有对应功能的设置。
- 群成员与群文件列表会自动续页。群文件支持文件名搜索、类型筛选和查看已下载的文件。切换类型在本地筛选，列表不满时会继续加载后续分页。
- 「联系人 → 群发现」支持搜索、换一批、查看公告、申请加入和打开已加入的群聊。
- 「我的 → 表情包商店」可搜索广场、预览大图和收藏原图。聊天输入栏点「＋ → 表情包」可从广场或本机收藏选择并确认发送。
- 「小程序 → 小程序商店」可浏览热门、最新和我发布的作品，搜索、安装、更新或打开。安装前核对商店 ID 对应的应用标识、版本和服务端提供的 SHA-256。
- 在「朋友圈」切换好友动态和全部动态，支持看图、点赞、评论、回复和删除自己的动态。
- 从「朋友圈」或个人资料页点「发朋友圈」进入全屏编辑器。最多添加 9 张图，默认仅好友可见，也可以选择公开或仅自己可见。发布失败后可继续编辑，放弃未发布内容前会请求确认。
- 在「我的 → 公共法庭」按审理中、待终审、已结案查看案件。点案件卡片看双方陈述，点「审判员列表」看本案公开的陪审员、二审审核员和终审裁定人。盲投期间隐藏陪审意见和分票数。
- 从底部「小程序」导入可信来源的 `.cip` 包。脚本可发起 HTTP 和 WebSocket 请求，使用独立的应用存储。卸载小程序会保留本地数据。原版专有的 `oc`、音视频和 WASM 等接口尚未全部移植。

## 本地数据

会话、消息、群成员、资料、朋友圈和媒体按账号持久化。会话使用活动时间、消息使用序号、成员使用版本号同步。没有增量游标的接口复用本地分页，按有效期、操作和事件更新。刷新朋友圈会检查首页，已浏览的旧页从本地复用。退出登录保留本机缓存。系统下载的文件会通过下载记录校验，文件仍在时直接打开。

## 项目与构建

- `app` 提供 Android 启动入口、Hilt 注入和 APK 打包，应用 ID 为 `com.oldchat.md3`。
- `oldchat` 包含登录、会话、联系人、群管理、动态、个人资料、小程序和网络协议。所需的数据模型已随源码迁入，不需要云湖工程或其他本地仓库。
- 使用 JDK 21、Android SDK 37.1 和仓库内的 Gradle Wrapper。签名密钥不随仓库分发，CI 使用仓库 Secrets 中的签名密钥为 Release APK 签名。
- 本地构建签名：在仓库根目录创建不提交的 `keystore.properties`（`storeFile`、`storePassword`、`keyAlias`、`keyPassword`），或设置同名环境变量 `ANDROID_KEYSTORE_FILE`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD`。未配置密钥时 Release 输出未签名 APK。
- 推送到 `main` 会自动构建。也可以在 [OldChat Android](https://github.com/Kauid323/OldChat_MD3/actions/workflows/android.yml) 选择 **Run workflow → main → Run workflow** 手动触发。[工作流配置](.github/workflows/android.yml)
- 打开对应运行记录，在 **Artifacts** 分别下载 `OldChat-MD3-debug` 和 `OldChat-MD3-release`。解压后两个 APK 都可直接安装，Release APK 已启用 R8 并完成签名。两个构建并行执行，Debug APK 上传后再运行单元测试。

## 来源与授权

从 [Yhchat_MD3](https://github.com/Kauid323/Yhchat_MD3) 的 `experimental` 分支拆出，包含旧聊模块及适配后的密码表单、会话搜索与菜单、联系人分组、头像加载、消息引用、时间格式化和图片预览手势等组件。沿用 GPL v3，详见 [LICENSE](LICENSE)。



# 声明
此项目（OldChat_MD3）是个人为了兴趣而开发, 仅用于学习和测试，请于下载后24小时内删除。 所用API皆从官方网站收集, 不提供任何破解内容。
