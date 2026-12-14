# OldChat MD3

旧聊 Android 客户端，使用 Kotlin、Jetpack Compose 和 Material 3 Expressive。Android 12 及以上支持系统动态配色。

## 页面与入口

- 点联系人头像或朋友圈作者，查看封面、头像、称号、签名、连续签到天数和个人动态。可以添加好友、发消息或推荐名片。
- 在「朋友圈」切换好友动态和全部动态，支持看图、点赞、评论、回复和删除自己的动态。
- 从「朋友圈」或个人资料页点「发朋友圈」进入全屏编辑器。最多添加 9 张图，默认仅好友可见，也可以选择公开或仅自己可见。发布失败后可继续编辑，放弃未发布内容前会请求确认。
- 在「我的 → 公共法庭」按审理中、待终审、已结案查看案件。点案件卡片看双方陈述，点「审判员列表」看本案公开的陪审员、二审审核员和终审裁定人。盲投期间隐藏陪审意见和分票数。
- 从底部「小程序」导入可信来源的 `.cip` 包。运行期间隐藏底部导航，关闭后回到已安装列表。卸载会保留本地数据。

## 项目与构建

- `app` 提供 Android 启动入口、Hilt 注入和 APK 打包，应用 ID 为 `com.oldchat.md3`。
- `oldchat` 包含登录、会话、联系人、群管理、动态、个人资料、小程序和网络协议。所需的数据模型已随源码迁入，不需要云湖工程或其他本地仓库。
- 使用 JDK 21、Android SDK 37.1 和仓库内的 Gradle Wrapper。签名密钥不随仓库分发。
- 如果 Actions 中尚未列出 **OldChat Android**，仓库维护者可[在 GitHub 创建预填的 Android 工作流](<https://github.com/Kauid323/OldChat_MD3/new/main?filename=.github/workflows/android.yml&value=name:%20OldChat%20Android%0A%0Aon:%0A%20%20push:%0A%20%20%20%20branches:%20%5Bmain%5D%0A%20%20workflow_dispatch:%0A%0Apermissions:%0A%20%20contents:%20read%0A%0Ajobs:%0A%20%20android:%0A%20%20%20%20name:%20%24%7B%7B%20matrix.variant%20%7D%7D%0A%20%20%20%20runs-on:%20ubuntu-latest%0A%20%20%20%20timeout-minutes:%2035%0A%20%20%20%20strategy:%0A%20%20%20%20%20%20fail-fast:%20false%0A%20%20%20%20%20%20matrix:%0A%20%20%20%20%20%20%20%20include:%0A%20%20%20%20%20%20%20%20%20%20-%20variant:%20Debug%0A%20%20%20%20%20%20%20%20%20%20%20%20apk:%20app/build/outputs/apk/debug/app-debug.apk%0A%20%20%20%20%20%20%20%20%20%20%20%20artifact:%20OldChat-MD3-debug%0A%20%20%20%20%20%20%20%20%20%20-%20variant:%20Release%0A%20%20%20%20%20%20%20%20%20%20%20%20apk:%20app/build/outputs/apk/release/app-release-unsigned.apk%0A%20%20%20%20%20%20%20%20%20%20%20%20artifact:%20OldChat-MD3-release-unsigned%0A%20%20%20%20steps:%0A%20%20%20%20%20%20-%20uses:%20actions/checkout%40v4%0A%20%20%20%20%20%20-%20uses:%20actions/setup-java%40v4%0A%20%20%20%20%20%20%20%20with:%0A%20%20%20%20%20%20%20%20%20%20distribution:%20zulu%0A%20%20%20%20%20%20%20%20%20%20java-version:%20%2721%27%0A%20%20%20%20%20%20-%20uses:%20android-actions/setup-android%40v3%0A%20%20%20%20%20%20%20%20with:%0A%20%20%20%20%20%20%20%20%20%20packages:%20platform-tools%0A%20%20%20%20%20%20-%20uses:%20gradle/actions/setup-gradle%40v4%0A%20%20%20%20%20%20-%20name:%20Build%20%24%7B%7B%20matrix.variant%20%7D%7D%20APK%0A%20%20%20%20%20%20%20%20run:%20./gradlew%20:app:assemble%24%7B%7B%20matrix.variant%20%7D%7D%20--stacktrace%0A%20%20%20%20%20%20-%20name:%20Upload%20%24%7B%7B%20matrix.artifact%20%7D%7D%20APK%0A%20%20%20%20%20%20%20%20uses:%20actions/upload-artifact%40v4%0A%20%20%20%20%20%20%20%20with:%0A%20%20%20%20%20%20%20%20%20%20name:%20%24%7B%7B%20matrix.artifact%20%7D%7D%0A%20%20%20%20%20%20%20%20%20%20if-no-files-found:%20error%0A%20%20%20%20%20%20%20%20%20%20path:%20%24%7B%7B%20matrix.apk%20%7D%7D%0A%20%20%20%20%20%20-%20name:%20Run%20OldChat%20unit%20tests%0A%20%20%20%20%20%20%20%20if:%20matrix.variant%20%3D%3D%20%27Debug%27%0A%20%20%20%20%20%20%20%20run:%20./gradlew%20:oldchat:testDebugUnitTest%20--stacktrace%0A%20%20%20%20%20%20-%20name:%20Upload%20test%20or%20R8%20reports%0A%20%20%20%20%20%20%20%20if:%20always%28%29%0A%20%20%20%20%20%20%20%20uses:%20actions/upload-artifact%40v4%0A%20%20%20%20%20%20%20%20with:%0A%20%20%20%20%20%20%20%20%20%20name:%20OldChat-MD3-%24%7B%7B%20matrix.variant%20%7D%7D-reports%0A%20%20%20%20%20%20%20%20%20%20if-no-files-found:%20ignore%0A%20%20%20%20%20%20%20%20%20%20path:%20%7C%0A%20%20%20%20%20%20%20%20%20%20%20%20oldchat/build/reports/tests/%0A%20%20%20%20%20%20%20%20%20%20%20%20app/build/outputs/mapping/release/missing_rules.txt%0A>)。确认内容与[构建模板](ci/android.yml)一致，选择 **Commit changes** 提交到 `main`。此后推送到 `main` 会自动构建。也可以打开 [Actions](https://github.com/Kauid323/OldChat_MD3/actions/workflows/android.yml)，选择 **Run workflow → main → Run workflow** 手动触发。
- 打开对应运行记录，在 **Artifacts** 分别下载 `OldChat-MD3-debug` 和 `OldChat-MD3-release-unsigned`。解压后，Debug APK 可直接安装，启用 R8 的 Release APK 需要自行签名。两个构建并行执行，Debug APK 上传后再运行单元测试。

## 来源与授权

从 [Yhchat_MD3](https://github.com/Kauid323/Yhchat_MD3) 的 `experimental` 分支拆出，包含旧聊模块及适配后的密码表单、会话搜索与菜单、联系人分组、头像加载、消息引用、时间格式化和图片预览手势等组件。沿用 GPL v3，详见 [LICENSE](LICENSE)。
