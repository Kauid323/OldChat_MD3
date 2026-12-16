# 小程序兼容进度与验证边界

本轮依据 https://oc.mcl0.cn/miniapp 与 https://oc.mcl0.cn/miniapp.md，并对照设备中的 OldChat 原版反编译源码实现。这里只记录源码实现情况；遵照要求，没有编译、构建 APK、执行项目代码或运行测试，不能视作已经通过真机验证。

## 视频调用失败原因与修正

旧运行时没有注册 `ui.video`，渲染层也没有视频组件，调用缺少从 Lua 到原生播放器的完整链路。现在注册该控件并使用 Media3 ExoPlayer，支持 HTTP(S)、包内资源、数据目录、系统选择器授权的 content URI；`ocmedia://` 在独立 IO 中按当前账号解析后再播放。

支持 `url/src/source`、`poster`、headers、autoplay、loop、muted、controls，以及 play/pause/seek/fullscreen/release、set_url/set_source/set_poster/set_muted、position/duration/is_playing 和 on_ready/on_end/on_error。补充 HLS、DASH 数据源依赖。全屏沿用同一个播放器；退出页面释放播放器，按源代际保存进度；新的播放源从零开始，不会重放旧 seek 或继承旧视频进度；每次 play/pause 有独立命令版本，避免后台暂停或控制条改变状态后同值命令失效。

## 本轮已接入的源码能力

| 模块 | 实现范围 |
| --- | --- |
| 页面与控件 | 子控件过滤与父子关系、嵌套导航返回、push_for_result、自定义弹窗、加载提示、控件尺寸/位置、输入焦点与编辑、滚动、post/animate、列表可见项 |
| Web | 原生 WebView、URL/HTML、受限本地相对资源、JS eval、历史返回、on_url 拦截和 on_load；关闭文件通用访问与 Java bridge |
| 音频 | AAC 录音与权限入口、语音播放、音乐播放/暂停/恢复/定位/音量/状态、音频焦点、准备/结束/错误事件和资源释放 |
| 歌词 | LRC/YRC、翻译与音译、逐词高亮、时间更新、跟随音乐、点击定位与拖动预览 |
| 网络 | HTTP headers/form/JSON、响应 bytes、流式 save_to、WebSocket headers/protocols/超时/自动 ping、状态/二进制/JSON/关闭事件 |
| OldChat 平台 | 账号及连接快照、好友/群/会话/用户/消息、分页与同步、已读、受限 RPC、媒体解析、原生聊天/资料/群/设置/登录/朋友圈/图片入口 |
| 发送与分享 | 文本/图片/语音/文件、图片上传、撤回、无目标时选择已有会话、卡片分享多选、朋友圈附小程序卡片；通过原生确认后提交真实接口 |
| OAuth / 支付 | 专用 oauth.app_info / oauth.authorize 与 pay.prepare / pay.confirm_order；公开身份授权确认、服务器订单金额与余额展示、只提交服务器 prepay_id，不自动重试结果不明的扣款 |
| 输入状态与活动会话 | 既有加密 WS 发送 typing，TTL 本地 typing_text；活动会话只对前台后续收到的他人新消息推进已读，暂停即清有效声明，恢复后还原 |
| 主题与宿主 | 25 语义色、继承/自带主题、模式记忆、主题事件、36 内置图标、系统/包内字体、launch 参数、已安装小程序间最多五层跳转与结果返回、日志/剪贴板/设备信息/文件选择/相机等宿主接口 |
| Canvas | 基础图元、变换与画笔、图片裁切/精灵/平铺、triangles、异步图片资源、帧率/dt/尺寸/触摸、不可变绘制参数快照 |
| 计算与 GL | Little-Endian buf、共享 slice、gfx3d 矩阵与批量投影、OpenGL ES 2.0 shader/buffer/texture/attrib/uniform/绘制、资源界限与生命周期 |

所有账号操作绑定启动该小程序的账号。Lua 回调统一进入运行时工作队列，原生视图操作留在主线程。原始 RPC 继续拒绝 auth/sys/oauth/open/pay 等命名空间；授权与支付只能走专用原生流程。屏幕常亮在退出时恢复，文件访问限制在本包、自己的数据目录或本次系统选择器授予的 URI。

## 尚未达到原版全部行为的部分

- 后台驻留服务尚未实现。`request_background` 和启用后台接口明确返回失败/`UNSUPPORTED`，不承诺退出后继续运行。
- Wasm MVP 执行器尚未实现。`wasm.available=false`，load 检查来源与大小后返回明确错误，没有伪造执行结果。原版反编译解释器存在损坏控制流，未直接移植。
- 歌词尚未复刻原版所有弹簧、模糊、辉光、间奏等高级视觉效果；时间由实际播放器或显式 set_time 驱动。
- Canvas 图片按静态位图处理，未实现 SVG 与动图动画；触摸回调异步，存在 on_touch 时由控件消费，Lua 返回值无法同步决定 Android 的事件分发。
- 主题自定义图标槽位尚未实现；目前映射内置图标与官方别名。
- 分享目标来自已有会话，无目标发送为单选，卡片分享可多选；未实现从陌生好友目录自动创建会话。
- OAuth 当前只允许 `profile` 公开身份 scope；其他 scope 明确拒绝。
- WebSocket 使用 OkHttp 的实际定时 ping；公开 API 不支持主动发 ping 帧，手动 ping 明确返回失败说明。
- 录音首次未授权会请求系统权限，并将此次调用作为失败返回；用户授权后需要再次调用录音。
- 宿主暂没有聊天通知发布器；活动会话已接入新消息已读策略，没有冒造通知 ID 清除其他通知。

## 主要资源边界

- HTTP 内存响应/单个下载最多 16 MiB，文件总配额 48 MiB，最多 4096 条目；最多 8 个 WebSocket。
- 录音最长 60 秒，过短录音拒绝；文件发送先复制已授权来源并展示真实名称和体积，单附件最多 64 MiB，最多 4 个并发快照。
- 平台消息缓存最多观察 32 个会话，每个会话 2000 条，超过历史窗口返回明确错误。
- buf 最多 16 MiB；GL 最多 256 个逻辑资源、64 MiB 资源预算、32 MiB 待渲染数据；越界拒绝，不交由 GPU 越界读取。
- Canvas 单帧最多 4096 个命令、131072 个三角形；图片单源最多 16 MiB，缓存与并发加载有独立预算。

## 验证记录

- 对本轮六个 Lua 脚本做语法解析。
- 对变更和新增 Kotlin 源码做 tree-sitter 语法检查。解析器不能代替 Kotlin 编译器；仅在内存规范化该解析器不接受的合法换行、private companion object 和 soft keyword `open`，没有为迎合解析器改写源码。
- XML 解析检查 manifest，核对新增非导出 Activity、FileProvider 路径和权限声明。
- 静态交叉复核平台协议、账号隔离、线程、生命周期、构造器签名和既有 API 调用，执行 git diff --check。
- 修正既有测试源码的运行时构造器和系统返回事件调用，但未运行测试。
- 群主/管理员标签源码保留；与小程序逻辑分开维护。

下一次获准编译后，应先进行依赖和 Kotlin 类型检查，再在设备上验证 MP4/HLS/DASH、后台返回后 play、seek 后离页返回、切换源、全屏、拒绝权限/选择器取消、跨小程序返回、账号切换、授权与订单异常路径。本文没有把这些未执行的步骤记作通过。
