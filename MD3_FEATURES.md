# MD3 Expressive 功能对照与验证

本次界面复用应用的 Material 3 / Expressive 主题、颜色角色、圆角、图标按钮、分段选择、卡片、对话框及加载组件。

## 通知与主界面

- 会话列表顶栏铃铛进入通知中心，支持好友申请列表、同意、忽略及查看资料；朋友圈顶栏铃铛进入互动通知，支持分页、已读同步、动态详情、点赞及评论/回复。
- 对照原版 `NotificationsPage`，系统通知列表是本地空列表，没有真实系统通知 RPC；当前保留空态，不构造不存在的服务端接口。
- 加号下拉菜单包含发起群聊、加入群聊、添加好友。加入群聊复用可搜索并申请/加入的群发现页；添加好友按原版对所有输入调用 `users.profile(q)`，然后复用资料页的好友申请入口。
- 好友申请处理后失效好友关系缓存；个人资料按内部 ID 和查询条件分别缓存。

## 聊天与小程序

- 按原版线协议解析 type 5 红包 `{packet_id,text}` 和 type 8 小程序 `{miniapp:{...}}`。无效或未知的消息体保留文字回退。
- type 7 名片 `{card:{...}}` 支持个人、群聊和群聊邀请，聊天、搜索及转发记录统一显示 Material 卡片。个人卡按内部 id / 公开 ncuid / 查询串的原版优先级解析资料；群卡读取 chats.preview，进入已有群或通过 chats.join 加入/申请；邀请仅收件人可以调用 chats.invites.respond 同意/拒绝。卡片头像兼容现有 ocmedia 解析，引用预览使用可读名片名称，撤回或损坏消息保留原有回退。写请求不因页面刷新自动重复，结果不明时提示返回会话核对。
- 红包卡可打开实际详情与领取记录，并由服务端 `can_claim` 决定领取入口；领取后重新读取详情，异常不自动重复领取。金额保持整数旧币，缺失金额不假装成功。
- 小程序卡保留 app_id、版本、标题、描述、图标/封面和 page/query；打开时携带 scene=card 和会话来源。已装包使用现有运行时，未装或旧版先展示获取/更新按钮，复用已有验证安装流程。消息 artwork 直接显示 HTTP(S) 图片，其余引用回退通用图标。
- “设置 → 聊天与交互 → 引用消息直接跳转”默认开启：在聊天定位并高亮原消息；关闭后打开引用详情。转发记录内部的引用仍在该记录内定位。
- Lua 顶栏动作桥接保留 text/icon/description；使用共享 Material 图标映射，兼容原版图标名、ic_、icon:、slot: 以及常见工具符号，未知名称保留文字回退，原点击回调索引不变。

## 群聊

- 成员列表接近末尾自动续载，严格刷新不以离线缓存冒充下一页。服务端分页无进展或重复游标时停止并提供手动重试，支持合法重置快照。
- 群详情邀请好友显示可搜索、多选的好友列表，完整读取成员快照后过滤已在群好友，提交实际 chats.invite(user_ids)。
- 补充入群申请审核、必读公告、管理员设置/撤销、群主转让、六档禁言时长和解除禁言；按钮按原版权限显示，服务端继续做最终权限校验。群主可改群名/头像，管理员可调整原版支持的三个群开关。
- 原版没有独立 description 字段；群说明使用现有 announcement，不引入虚构参数。

## 个人卡片取色

仅“我的”顶部个人卡片按自己的头像取色，不修改全局主题。使用已有 Google Material Color Utilities，头像限尺寸采样后执行 Celebi 量化、Score 种子选择、HCT TonalSpot 配色，成对使用 primaryContainer/onPrimaryContainer；尊重当前浅色/深色主题。无头像、透明图、超时或读取失败沿用现有主题配色。图片加载和计算在后台完成，账号/头像变化取消旧任务并立即回退基础颜色。

官方参考（固定版本 f0268a6396f5e97ddef9def2651ed0dd6fefd57a）：

- https://github.com/material-foundation/material-color-utilities/blob/f0268a6396f5e97ddef9def2651ed0dd6fefd57a/typescript/utils/image_utils.ts
- https://github.com/material-foundation/material-color-utilities/blob/f0268a6396f5e97ddef9def2651ed0dd6fefd57a/java/scheme/SchemeTonalSpot.java

新增的 SchemeTonalSpot 保留 Google Apache 许可，仅调整包名/导入以适配仓库已有 MCU 源码，并记录上游 SHA256。

## 验证约束

依用户要求未执行编译、Gradle、测试或应用代码。验证仅包含：与原版源码逐项对照、人工复核、独立静态审阅、Kotlin/Java 语法解析、Lua 语法解析、Manifest XML 解析及 git diff --check。静态语法解析不是编译或设备运行验证。
