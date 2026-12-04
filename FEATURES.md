# Wupp 功能清单 → 我们的实现方案

参考：[hanzalaramz/Wupp](https://github.com/hanzalaramz/Wupp)（MIT，Kotlin/Compose + 自家 `whatsapp-rust` 桥）。
我们和它同源（同一套 `whatsapp-rust`、同一个 Android companion 档案），所以它的功能边界基本就是我们能做的边界。

标记：✅ 已有 · 🚧 部分 · ⏳ 待做 · 🧱 阻塞（依赖前面某项）
工作量：S（<1 天）· M（2-3 天）· L（1 周+）· XL（独立项目）

## 0. 地基（没有这些，上面全是空中楼阁）

| # | 能力 | 我们现状 | 实现要点 | 量 |
|---|---|---|---|---|
| 0.1 | 配对链接 | ✅ 已通 | `MobileCompanionSession` + TCP `g.whatsapp.net:443` | — |
| 0.2 | 保活 | ✅ 已通 | `BridgeService` 前台服务（dataSync） | — |
| 0.3 | 历史同步 | ✅ 已通 | `on_event_for(&[EventKind::HistorySync])` → conversations + messages | — |
| 0.4 | 发送 | ✅ 已通 | `client.send_text(jid, text)` | — |
| 0.5 | 本地存储 | ✅ | `glass.db`（SQLite，与库共用 libsqlite3-sys 0.40），冷启动实测恢复 3 会话 6 条 | — |
| 0.6 | 重连/断线恢复 | 🚧 库内建 | 库自带 backoff 重连；要补"连接状态"到 UI | S |

## 1. 隐私

| # | 功能 | Wupp 行为 | 我们的实现 | 状态 | 量 |
|---|---|---|---|---|---|
| 1.1 | 幽灵模式 | 冻结 last seen，隐身在线 | `client.presence().set_unavailable()`，连接时与开关切换时生效 | ✅ 0.13.1 | S |
| 1.2 | 隐藏已读 | 关闭已读勾 | 收消息时不调 `mark_as_read`（开关控制） | ✅ 0.13.1 | S |
| 1.3 | 隐藏输入中 | 不显示"正在输入" | 输入时 `chatstate().send_composing()`，开关关闭即不发 | ✅ 0.13.1 | S |
| 1.4 | 保留已删除 | 撤回消息留在本机 | 监听 `protocolMessage.type=REVOKE`，先把原消息标记 `deleted=true` 存档再隐藏 | ⏳ | M |
| 1.5 | App 锁 | 启动/回前台要验证 | `BiometricPrompt` + 冷启动遮罩；纯 Android 层 | ⏳ | S |
| 1.6 | 会话锁 | 单个会话隐藏内容 | 本地 `locked_jids` 表；列表里显示"🔒 已锁定"，点开才验证 | ⏳ | S |

## 2. 消息体验

| # | 功能 | 实现要点 | 状态 | 量 |
|---|---|---|---|---|
| 2.1 | 已读/送达回执 | `EventKind::Receipt` → 气泡 ✓ / ✓✓ / 蓝色 ✓✓ | ✅ 0.13.1 | M |
| 2.2 | 引用回复 | 长按气泡 → 引用 → `build_quote_context_with_info` + `text_with_context` | ✅ 0.14.0 | M |
| 2.3 | 表情回应 | 长按选 emoji → `send_reaction_raw`；收到 `reactionMessage` 挂到气泡 | ✅ 0.14.0 | S |
| 2.4 | 编辑/撤回 | `edit_message` / `revoke`；历史里已见到 `protocolMessage` | ⏳ | M |
| 2.5 | 多选 / 批量转发 / 删除 / 消息详情 | 纯 UI；转发用库的 `forward_message` | ⏳ | M |
| 2.6 | 搜索（会话内 + 全局） | 本地 SQLite `LIKE` 或内存过滤；全局搜索要索引消息表 | ⏳ | M |
| 2.7 | 草稿 | ✅ localStorage 按会话存 | ✅ | — |
| 2.8 | 定时消息 | 本地队列（WorkManager/AlarmManager）+ 到点调 `/api/send` | ⏳ | M |
| 2.9 | 未知号码警告 | 发送前查是否有历史，没有就提示 Error 463 风险 | ⏳ | S |

## 3. 媒体

| # | 功能 | 实现要点 | 状态 | 量 |
|---|---|---|---|---|
| 3.1 | 图片收发 | 收：`client.download` → `/api/media/<id>`；发：`upload` + `ImageMessage` | ✅ 0.32.0 | L |
| 3.2 | 语音条 | 原生 `MediaRecorder` OGG/Opus → `AudioMessage{ptt:true}`；播放待做 | 🚧 0.19.2 | M |
| 3.3 | 文件 | 上传 `MediaType::Document` + 入站显示文件名；下载待做 | 🚧 0.18.0 | M |
| 3.4 | 视频 | `VideoMessage` 上传发送；入站占位 | ✅ 0.32.0（发送） | M |
| 3.5 | View-once | 收/发一次性媒体；Web 档案拿不到密钥，需 Android 档案（我们已是） | ⏳ | M |
| 3.6 | 转写 | 本地 whisper.cpp（小模型 ~40MB）或云端 STT；对语音条做 | ⏳ | L |
| 3.7 | 贴纸 | 收贴纸包 → WebP；"贴纸工坊"= 抠图 + 打包 + 上传 | ⏳ | L |
| 3.8 | 头像/缩略图 | 联系人头像通过 `usync` 拉取，本地缓存 | ⏳ | M |

## 4. 会话与联系人

| # | 功能 | 实现要点 | 状态 | 量 |
|---|---|---|---|---|
| 4.1 | 联系人名 | 历史里的 `name` 已有；补 contacts 同步与备注名 | 🚧 | S |
| 4.2 | 新建会话 | ✅ "＋ 输入手机号" | ✅ | — |
| 4.3 | 联系人选择器 | 读 contacts → 搜索 → 建会话 | ⏳ | M |
| 4.4 | 群列表 / 群信息 | `group metadata`：成员、管理员、邀请链接 | ⏳ | M |
| 4.5 | @ 补全 / 真提及 | 原生 @ 按钮选成员；发送时带 `context_info.mentioned_jid`，被 @ 的人收到提醒 | ✅ 0.31.1 | M |
| 4.6 | 成员卡片 | 点头像弹快速卡片（发消息/复制号码） | ⏳ | S |
| 4.7 | 位置 / 地图卡片 | 发 location message；收到渲染静态地图 + 打开外部地图 | ⏳ | M |
| 4.8 | 联系人卡片 | vCard message 收发 | ⏳ | S |
| 4.9 | 二维码 | 本机生成自己的 `wa.me` 二维码 / 扫码加人（CameraX） | ⏳ | M |
| 4.10 | 多账号 | 多份 `MobileCompanionSession` + 独立 DB 目录 + 切换器 | ⏳ | L |

## 5. 通话（独立项目）

| # | 功能 | 实现要点 | 状态 | 量 |
|---|---|---|---|---|
| 5.1 | 语音通话 | 库的 `voip-mlow` + `voip-encoded` + `voip-relay-native` 特性；Rust 管信令/加密/编解码，Kotlin 管麦克风与播放 | ⏳ | XL |
| 5.2 | 视频通话 | 同上 + H.264 编解码（MediaCodec）+ 摄像头（CameraX）+ 画中画 | ⏳ | XL |
| 5.3 | 来电通知 | 前台服务 + 全屏 intent + 铃声 | ⏳ | L |

> Wupp 的通话也是它自己 fork 的 `whatsapp-rust` 带 voip 特性编译的，我们换依赖版本后可以复用同一条路，但这是量级最大的部分，建议单独立项。

## 6. 外观

| # | 功能 | 实现要点 | 状态 | 量 |
|---|---|---|---|---|
| 6.1 | 玻璃 / AMOLED | ✅ 已有玻璃主题 + 纯黑开关 | ✅ | — |
| 6.2 | 主页布局（经典/iOS/紧凑） | 纯 CSS 布局类切换，存 localStorage | ⏳ | S |
| 6.3 | 主题色 / 隐藏底部 tab | CSS 变量 + 开关 | ⏳ | S |
| 6.4 | 动效（气泡、翻页） | 已有基础动画；加强需谨慎（列表性能） | 🚧 | M |

## 7. 运维与安全

| # | 功能 | 实现要点 | 状态 | 量 |
|---|---|---|---|---|
| 7.1 | 应用内更新 | ✅ GitHub Release 资产清单 + sha256 | ✅ | — |
| 7.2 | 反封号限速 | 发送冷却（如 1 条/2 秒）、指数退避、批量保护 | ⏳ | S |
| 7.3 | 14 天心跳提醒 | 记录链接时间，临近到期提醒"保持官方 WhatsApp 登录" | ⏳ | S |
| 7.4 | 密钥加密 | 消息正文 AES-256-GCM 逐行加密，密钥由 Android Keystore 包裹，只在内存传给 Rust | ✅ 0.34.0 | M |
| 7.5 | 崩溃/日志上报 | 只存本地滚动日志（已有 `/api/logs`），不上传 | 🚧 | — |

## 建议的推进顺序

1. **消息可用性**（2.1 回执、2.2 引用、2.3 reaction）→ 让对话"像微信"
2. **媒体管线**（3.1 图片 + 3.2 语音）→ 使用频率最高
3. **联系人/群**（4.4 群信息、4.5 @、4.3 选择器）
4. **隐私开关接线**（1.1–1.3，纯协议层，改动小收益直观）
5. **本地持久化 + 密钥加密**（0.5 + 7.4，越晚做迁移越痛）
6. 通话、贴纸工坊、转写：单独立项

## 我们相对 Wupp 的取舍

- **UI 用 WebView 而不是 Compose**：迭代快、玻璃效果现成，代价是列表性能上限和原生手势不如 Compose；大规模消息列表要配虚拟滚动。
- **协议用上游 `whatsapp-rust`**：Wupp 用自家 fork（带 voip 补丁）。我们要通话时得切到带 voip 特性的版本或 fork。
- **不加壳混淆**：Wupp 有反检测细节（设备指纹、安装来源），我们目前只做了基础速率限制——这也是它"anti-ban"章节的核心，值得抄。
