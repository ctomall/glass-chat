# 页面规划与框架

先定骨架，再填功能。所有新增功能都必须挂到下面已有的屏或弹层上，不再临时加页面。

> 实施状态：页面已按本文件迁移到**原生 View**（`NativeActivity` + `NativeUi`），WebView 仅保留扫码配对兜底。

## 信息架构

```
根
├── ① 配对屏  screen-pair        （未登录时唯一入口）
│   ├── 二维码卡            状态：connecting / qr / scanned / error
│   ├── 状态行              网络探测、登录记录大小
│   ├── 折叠：8 位配对码     备用登录通道
│   └── 折叠：诊断日志       唯一线上排障通道
├── ② 会话列表 screen-chats      （已登录默认）
│   ├── 顶栏：我 / 搜索 / ＋ / 设置 / 更多
│   ├── 空状态              三个按钮 + 状态行
│   └── 会话项              头像 / 名称 / 最后一条 / 时间
├── ③ 会话 screen-thread
│   ├── 顶栏：返回 / 头像 / 名称（点开 → 群信息）/ AI
│   ├── 消息流              文本、图片、文件、语音、视频、系统占位
│   ├── 输入区              ＋ / 🎤 / 引用条 / @ 补全 / 发送
│   └── 长按气泡            引用、表情回应
├── ④ 设置 sheet-settings
│   ├── 隐私四开关          幽灵 / 隐藏已读 / 隐藏输入 / 保留已删除
│   ├── 外观                纯黑主题
│   └── 版本与状态          版本、桥版本、连接状态、会话数、复制诊断
├── ⑤ 新建会话 sheet-new
├── ⑥ 群信息 sheet-group
├── ⑦ 消息操作 sheet-msg
├── ⑧ AI 助手 sheet-ai
└── ⑨ 令牌屏 screen-token     （仅远程模式，APK 内不出现）
```

## 导航图

```
pair ──(status=open)──► chats ──(点会话/新建)──► thread ──(返回)──► chats
  ▲                      │
  │                      ├──(设置)──► settings
  └──(resetSession)──────┘
```

规则：

- **单一入口**：`show(name)` 统一切屏，任何地方不直接改 `hidden`
- **弹层不走导航**：sheet 叠在当前屏上，关闭即恢复
- **返回键**：thread → chats；其它屏 → 退出

## 每个屏的状态

| 屏 | 状态 | 判据 |
|---|---|---|
| pair | `connecting` | 桥 idle/connecting 且无二维码 |
| pair | `qr` | `session.hasQr` |
| pair | `reconnecting` | `linked && status!=open` → 显示「重新配对」 |
| pair | `error` | `status` 以 `error`/`failed` 开头 |
| chats | `empty` | `chats.length === 0`（显示状态行 + 三个按钮） |
| chats | `list` | 有会话 |
| thread | `loading` | 正在拉 `/api/messages` |
| thread | `messages` | 有数据，按 ts 升序 |
| settings | 常驻 | 开关立即写 localStorage + POST `/api/settings` |

## 组件清单（只用这些，不新造）

- `.glass` 玻璃底 / `.card` 卡片 / `.sheet` 弹层
- `.bubble` 气泡（`.me` 自己、`.gap` 时间间隔、`.meta` 时间+回执、`.reactions`）
- `.chip` 胶囊按钮 / `.icon-btn` 圆形图标按钮 / `.link-btn` 文字按钮
- `.member-row` 名单行（新建会话、群成员共用）
- `.toggle` 开关

## 数据流

```
Rust 桥  ──HTTP──►  app.js 每 3s 轮询 /api/session + /api/chats
   │                    │
   └─ WebSocket 推送 ────┘（当前以轮询为准，WS 仅作加速）
UI 操作 ──POST──► /api/send /api/quote /api/react /api/upload /api/settings /api/typing
```

## 现状矩阵

| 屏/能力 | 状态 |
|---|---|
| ① 配对（码、配对码、诊断、重新配对） | ✅ |
| ② 会话列表 + 空状态 | ✅ |
| ③ 会话：文本、回执、引用、reaction、图片、文件、语音、视频 | ✅ |
| ③ 会话：已读回执发送、@ 真提及、媒体下载 | 🚧 进行中 |
| ④ 设置：隐私四开关 + 状态 | ✅（「保留已删除」尚未接协议） |
| ⑤ 新建会话 | ✅ |
| ⑥ 群信息 | ✅ |
| ⑦ 消息操作 | ✅ |
| ⑧ AI 助手 | ✅（旧 Node 桥的功能，嵌入版待接） |
| ⑨ 令牌屏 | 远程模式保留 |

## 构建节奏（这轮改的架构）

- **UI 改动**：只跑 `android\build.ps1`（约 1 分钟），网页资源以 APK assets 形式随包，首次启动解压到 `filesDir/web`，桥优先读磁盘
- **协议改动**：才需要 `cargo ndk build`（约 4 分钟）+ APK
- 两者解耦后，界面迭代不再被 Rust 编译拖住
