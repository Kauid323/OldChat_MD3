package com.yhchat.oldchat.miniapp

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.graphics.vector.ImageVector
import java.util.Locale

internal data class MiniMaterialIcon(val image: ImageVector, val description: String)

/** LuaUi accepts bare drawable names, ic_ names and theme slot references. */
internal fun miniMaterialIcon(name: String): MiniMaterialIcon? {
    val key = name.trim().lowercase(Locale.ROOT).removePrefix("icon:").trim()
        .removePrefix("slot:").trim().removePrefix("icon.").removePrefix("ic_")
    return when (key) {
        "mine", "me", "profile", "user", "person", "my", "我的" -> MiniMaterialIcon(Icons.Default.Person, "我的")
        "home", "index", "首页" -> MiniMaterialIcon(Icons.Default.Home, "首页")
        "moments", "feed", "world", "朋友圈" -> MiniMaterialIcon(Icons.Default.Public, "朋友圈")
        "discover", "explore", "compass", "发现" -> MiniMaterialIcon(Icons.Default.Explore, "发现")
        "music", "music_note", "音乐" -> MiniMaterialIcon(Icons.Default.MusicNote, "音乐")
        "list", "playlist", "列表" -> MiniMaterialIcon(Icons.Default.List, "列表")
        "star", "favorite", "收藏" -> MiniMaterialIcon(Icons.Default.Star, "收藏")
        "messages", "message", "chat", "消息" -> MiniMaterialIcon(Icons.Default.Chat, "消息")
        "group", "friends", "contacts", "联系人" -> MiniMaterialIcon(Icons.Default.People, "联系人")
        "folder", "files" -> MiniMaterialIcon(Icons.Default.Folder, "文件夹")
        "history" -> MiniMaterialIcon(Icons.Default.History, "历史记录")
        "download" -> MiniMaterialIcon(Icons.Default.Download, "下载")
        "upload" -> MiniMaterialIcon(Icons.Default.Upload, "上传")
        "video", "videocam" -> MiniMaterialIcon(Icons.Default.Videocam, "视频")
        "shop", "store", "storefront" -> MiniMaterialIcon(Icons.Default.Storefront, "商店")
        "photo", "image" -> MiniMaterialIcon(Icons.Default.Image, "图片")
        "edit", "write" -> MiniMaterialIcon(Icons.Default.Edit, "编辑")
        "plus", "add", "+", "＋" -> MiniMaterialIcon(Icons.Default.Add, "添加")
        "check", "done", "✓", "✔" -> MiniMaterialIcon(Icons.Default.Check, "完成")
        "chevron_right" -> MiniMaterialIcon(Icons.Default.ChevronRight, "下一步")
        "search", "搜索" -> MiniMaterialIcon(Icons.Default.Search, "搜索")
        "send" -> MiniMaterialIcon(Icons.AutoMirrored.Filled.Send, "发送")
        "arrow_back", "back", "topbar.back", "←" -> MiniMaterialIcon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
        "bell", "notifications" -> MiniMaterialIcon(Icons.Default.Notifications, "通知")
        "camera", "camera_alt" -> MiniMaterialIcon(Icons.Default.CameraAlt, "拍照")
        "file", "description" -> MiniMaterialIcon(Icons.Default.Description, "文件")
        "red_packet" -> MiniMaterialIcon(Icons.Default.CardGiftcard, "红包")
        "reply" -> MiniMaterialIcon(Icons.Default.Reply, "回复")
        "set_devices", "devices" -> MiniMaterialIcon(Icons.Default.Devices, "设备")
        "set_info", "info" -> MiniMaterialIcon(Icons.Default.Info, "信息")
        "set_zoom", "zoom_in" -> MiniMaterialIcon(Icons.Default.ZoomIn, "放大")
        "launcher", "apps" -> MiniMaterialIcon(Icons.Default.Apps, "小程序")
        "copy", "content_copy" -> MiniMaterialIcon(Icons.Default.ContentCopy, "复制")
        "heart" -> MiniMaterialIcon(Icons.Default.Favorite, "喜欢")
        "heart_outline", "favorite_border" -> MiniMaterialIcon(Icons.Default.FavoriteBorder, "喜欢")
        "play", "play_arrow", "▶", "▷" -> MiniMaterialIcon(Icons.Default.PlayArrow, "播放")
        "pause", "⏸" -> MiniMaterialIcon(Icons.Default.Pause, "暂停")
        "mic" -> MiniMaterialIcon(Icons.Default.Mic, "麦克风")
        "settings", "gear" -> MiniMaterialIcon(Icons.Default.Settings, "设置")
        "refresh", "reload", "刷新" -> MiniMaterialIcon(Icons.Default.Refresh, "刷新")
        "more", "more_horiz", "...", "···", "⋯", "…" -> MiniMaterialIcon(Icons.Default.MoreHoriz, "更多")
        "more_vert", "⋮" -> MiniMaterialIcon(Icons.Default.MoreVert, "更多")
        "menu", "☰" -> MiniMaterialIcon(Icons.Default.Menu, "菜单")
        "close", "clear", "×", "✕", "✖" -> MiniMaterialIcon(Icons.Default.Close, "关闭")
        "emoji", "smile" -> MiniMaterialIcon(Icons.Default.EmojiEmotions, "表情")
        "repeat" -> MiniMaterialIcon(Icons.Default.Repeat, "循环播放")
        "shuffle" -> MiniMaterialIcon(Icons.Default.Shuffle, "随机播放")
        "skip_next" -> MiniMaterialIcon(Icons.Default.SkipNext, "下一首")
        "skip_previous" -> MiniMaterialIcon(Icons.Default.SkipPrevious, "上一首")
        "volume", "volume_up" -> MiniMaterialIcon(Icons.Default.VolumeUp, "音量")
        "volume_off" -> MiniMaterialIcon(Icons.Default.VolumeOff, "静音")
        "disc", "album" -> MiniMaterialIcon(Icons.Default.Album, "专辑")
        "share" -> MiniMaterialIcon(Icons.Default.Share, "分享")
        "delete", "trash" -> MiniMaterialIcon(Icons.Default.Delete, "删除")
        "save" -> MiniMaterialIcon(Icons.Default.Save, "保存")
        "filter", "filter_list" -> MiniMaterialIcon(Icons.Default.FilterList, "筛选")
        "shield", "safe" -> MiniMaterialIcon(Icons.Default.Shield, "安全")
        "report", "flag" -> MiniMaterialIcon(Icons.Default.Flag, "举报")
        else -> null
    }
}

// Existing widgets keep their generic icon fallback; appbar actions use the
// nullable resolver so an unknown icon can retain its accompanying text.
internal fun miniIcon(name: String): ImageVector = miniMaterialIcon(name)?.image ?: Icons.Default.Apps
