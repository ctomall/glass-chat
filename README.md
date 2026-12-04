# Glass Chat — 个人用 WhatsApp 玻璃客户端

手机扫码把自己的 WhatsApp 账号连到一台常驻的服务上，然后用一个液态玻璃风格的移动端界面收发消息。

**这是非官方客户端**：它复刻 WhatsApp Web 的多设备协议（[Baileys](https://github.com/WhiskeySockets/Baileys)），违反 WhatsApp 服务条款，账号可能被封。只给自己用，别用于群发、营销、多开。要卖给别人做客服系统，走官方 Cloud API，不要用这个。

## 架构

```
┌──────────────┐   HTTP + WebSocket   ┌────────────────────┐   Noise/WS   ┌──────────┐
│ 手机浏览器    │ ◄──────────────────► │ Node 服务           │ ◄──────────► │ WhatsApp │
│ / PWA 玻璃 UI │   QR / 配对码 / 消息  │ Baileys + JSONL 存储 │   多设备协议   │  服务器   │
└──────────────┘                      └────────────────────┘              └──────────┘
```

会话凭据只落在服务端 `server/data/<id>/auth/`，手机端只拿令牌和消息。凭据泄露等于账号被接管，别把它同步到手机或云盘。

## 快速开始

```powershell
cd server
npm install            # 或者 pnpm add（依赖已装好则可跳过）
copy .env.example .env # 按需改端口和代理
node src/server.mjs
```

启动后会打印三个东西：本机地址、手机地址、访问令牌。

```
local : http://127.0.0.1:8787/?token=xxxx
phone : http://192.168.x.x:8787/?token=xxxx
```

手机和电脑在同一个 Wi-Fi 下，用手机浏览器打开 `phone` 地址：

1. 页面显示二维码 → 手机 WhatsApp → 设置 → **已连接的设备** → 连接设备 → 扫码；
2. 或者展开「改用 8 位配对码」→ 填手机号（含国家码）→ 手机 WhatsApp 里输入那 8 位码；
3. 连上后页面自动进入会话列表。

### 代理（重要）

Baileys 的 WebSocket **不会**读取 `HTTP_PROXY`，直连 `web.whatsapp.com:443` 在墙内或走了本地代理的机器上会一直卡在「正在生成二维码」。

在 `.env` 里填：

```
WA_PROXY=http://127.0.0.1:7897
```

没有代理就留空。判断方法：`node scripts/probe.mjs tcp` 会打印直连是否超时。

## 已实现 / 未实现

已实现：

- 二维码 + 8 位配对码两种连接方式
- 会话列表、会话内消息、发文字、搜索会话
- 实时推送（WebSocket，断线自动重连 + 3 秒兜底轮询）
- 断线重连、重启后复用凭据（无需重新扫码）
- 消息本地持久化（`data/<id>/messages.jsonl`），重启不丢
- 手机端 PWA：加到主屏幕后全屏运行，safe-area 适配

未实现（按需再加）：

- 图片/语音/文件的消息体下载（现在显示 `[imageMessage]` 占位）
- 引用回复、表情回应、已读回执、输入中状态
- 系统级推送（需要另配 FCM/APNs；PWA 只能靠 WebSocket 在线时收）
- 多账号同时在线（一个 `SESSION_ID` 一个账号）
- 群成员昵称、@ 提及解析

## 安全须知

- 令牌相当于密码，写在 URL 里方便手机打开，但别截图外发；轮换就删 `data/token.txt` 重启。
- 服务默认监听 `0.0.0.0`，只适合家里内网。要放公网必须加 HTTPS 反代 + 更强的认证。
- 不要用自己的主号测试；先拿一个备用号扫码，确认能收发再考虑迁移。
- `data/` 已在 `.gitignore` 里，别提交。

## 目录

```
server/
  src/server.mjs    HTTP API + WebSocket + 静态文件（单进程，无框架）
  src/wa.mjs        Baileys 会话封装：连接、二维码、配对码、发消息、重连
  src/store.mjs     JSONL 消息存储 + 会话索引
  public/           玻璃风格的 Web 客户端（无构建步骤）+ 分发的 APK
  scripts/probe.mjs 出网/握手诊断
  scripts/shot.mjs  CDP 截图（改动 UI 后自检）
  scripts/seed-demo.mjs  demo 会话样例数据
  data/             凭据、令牌、消息（不进 git）
android/
  AndroidManifest.xml / res/ / src/   WebView 壳
  build.ps1          aapt2 + d8 + apksigner 打包脚本
  make-icons.py      生成各密度图标
  GlassChat.apk      产物
```

## AI 助手

会话页右上角 ✦ 打开玻璃质感的 AI 面板，三个动作：

- **总结对话**：把最近 40 条消息压成 3-5 条要点；
- **回复建议**：给 3 条短回复，点一下直接填进输入框；
- **翻译最后一条**：把对方最后一条消息翻成中文。

引擎是任意 OpenAI 兼容接口，`.env` 里配：

```
AI_BASE_URL=https://api.deepseek.com/v1
AI_API_KEY=sk-...
AI_MODEL=deepseek-chat
```

没配 key 时自动降级到**本地规则**（摘要给人数/最后一条/提示，回复给模板），按钮不会变成死按钮，面板右上角会标明当前用的是「本地规则」还是模型名。

接口：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/ai/status` | 是否配置了模型 |
| POST | `/api/ai/summary` | `{chat, limit}` → 要点 |
| POST | `/api/ai/replies` | `{chat}` → 3 条回复 |
| POST | `/api/ai/translate` | `{text, to}` → 译文 |

## 内置协议桥（进行中）

目标是把 WhatsApp 多设备协议塞进 APK，不再依赖电脑上的 Node 服务。

已完成（v0.7.3 真机验证）：

- 协议实现：[whatsapp-rust](https://github.com/oxidezap/whatsapp-rust)（上游 main，锁 commit），**native Android companion** 档案
- 关键点：web 档案（wss `web.whatsapp.com`）在这台网络环境里握手不通；换成 `MobileCompanionSession`（TCP `g.whatsapp.net:443`，Android device props）后**真机扫码登录成功**
- 编译：`cargo ndk -t arm64-v8a -t x86_64 -o ../android/jniLibs build --release`
- 形态：`lib/<abi>/libglassbridge.so`（7.3 MB / 8.9 MB），JNI 启动，Rust 里跑 tokio + SQLite + 协议 + 本地 HTTP
- 界面：`index.html` / `app.js` / `style.css` 用 `include_str!` 编进 .so，WebView 读 `http://127.0.0.1:8788/`
- 接口：`/api/health`、`/api/session`、`/api/qr.svg`、`/api/chats`、`/api/messages`、`/api/send`、`/api/logs`
- 会话库：`wa_mobile.db`（与早期 web 档案的 `wa.db` 分开，避免 role mismatch）

还没做：历史同步（所以登录后列表是空的）、联系人名、媒体、回执、隐私开关接到协议层。

改 UI 时注意：`include_str!` 是编译期嵌入，改完 `server/public/` 必须重新编 `.so`，否则 APK 里还是旧页面。


## 保活

`BridgeService` 是前台服务（`dataSync` 类型），启动后常驻通知「WhatsApp 连接保持中」。没有它，App 一进后台系统就会冻结进程、掐断 socket，消息直接断。

首次启动会请求通知权限（Android 13+）；拒绝的话服务仍在跑，但通知不可见，系统也可能限制其存活。

实测（模拟器）：Home 键退到后台 40 秒后，进程仍在、`/api/session` 仍可访问、服务仍是 `isForeground=true`。

## 接口

所有 `/api/*` 需要 `Authorization: Bearer <token>`（`/api/health` 除外）。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/session` | 当前状态、是否已有二维码、配对码 |
| POST | `/api/session/start` | 建立/恢复连接 |
| POST | `/api/session/pair` | `{phone}` → 8 位配对码 |
| POST | `/api/session/send` | `{to, text}`，`to` 可以是 jid 或纯号码 |
| POST | `/api/session/logout` | 解绑当前设备 |
| GET | `/api/chats` | 会话列表 |
| GET | `/api/messages?chat=<jid>&limit=200` | 单个会话的消息 |
| GET | `/api/qr.png` | 二维码 PNG |
| WS | `/ws?token=` | 事件流：`hello` `qr` `status` `message` `history` `sync` |

## 安装包（APK）

`android/GlassChat.apk` 已经打好并签名，服务也把它挂出来了：手机打开页面底部的「下载 Android 安装包（APK）」，或者在浏览器里直接访问

```
http://192.168.10.39:8787/glass-chat.apk
```

装之前要在系统里允许「安装未知来源应用」；Play Protect 会弹「未知开发者」，选继续安装。

## 在线 OTA 升级

更新器（自 0.3.2 起，0.8.1 起支持 GitHub 源）：

1. 启动 4 秒后自动检查；页面底部「检查更新」也可手动触发
2. 拉取版本清单 `update.json`，对比 `versionCode`
3. 有新版弹窗（版本号 / 大小 / 说明）→「立即更新」
4. 下载后按清单里的 `sha256` 校验，不一致丢弃
5. 调起系统安装器覆盖安装（同签名，数据保留）

### 更新源怎么配

两种方式，二选一：

**A. App 内配置（不用重打包）**

设置 → 更新源，填 `owner/repo` 或完整的 `update.json` 地址：

```
yourname/glass-chat
或
https://raw.githubusercontent.com/yourname/glass-chat/main/update.json
```

`owner/repo` 会被展开成 `https://raw.githubusercontent.com/<repo>/main/update.json`。保存在本机，重启后仍有效。

**B. 编译期烘进去**

```powershell
cd android
.\build.ps1 -VersionCode 21 -VersionName 0.8.2 `
  -UpdateUrl https://raw.githubusercontent.com/你的名字/glass-chat/main/update.json
```

### 发布到 GitHub Releases

用 `gh` CLI，不需要额外配 token（`gh auth login` 一次即可）：

```powershell
cd android
.\build.ps1 -VersionCode 22 -VersionName 0.8.3 -Notes "修复了 xxx"
cd ..
.\tools\publish-github.ps1 -Notes "修复了 xxx"
```

脚本会：从 APK 读 versionCode/versionName → 建 Release（已存在则 `--clobber` 覆盖）→ 用真实 size/sha256 重写 `update.json` → commit + push。最后打印 release / manifest / apk 三个地址。

先跑 `-DryRun` 可以只看版本号和 sha、不动远程。

> GitHub 的 raw / Release 下载在国内可能不稳定，手机端要能直连；不行就把更新源指向自己的服务器，格式完全一样。


这个 APK 只有 50 多 KB，因为它是个**壳**：原生 WebView + 一处服务地址，界面仍然从电脑上的服务加载。好处是改 UI 不用重新打包；代价是电脑不开机或换 IP 就打不开（会显示「连不上服务，点这里重试」，长按可以改地址）。

### 重新打包

换了局域网 IP、换了令牌，或者改了 `MainActivity.java`，重新跑一次：

```powershell
cd android
powershell -ExecutionPolicy Bypass -File build.ps1
```

脚本会自动取当前 LAN IP + `server/data/token.txt` 里的令牌烘进 `strings.xml`，然后走 `aapt2 → javac → d8 → zipalign → apksigner`，不依赖 Gradle（本机没有 Gradle 缓存，走 Gradle 要下几百 MB）。签名用的是 `android/debug.keystore`（口令 `android`），只适合自己装，不能上架。

依赖本机环境：`E:\dev\android-sdk`（build-tools 36.0.0 + platforms/android-36）和 JDK 21。

### 这个壳做了哪些事

- 启动直接加载服务地址，不再先弹设置框
- 加载期间顶部显示「正在连接 http://…」，不会出现纯黑屏
- 失败（连不上 / HTTP 4xx / 超时 8 秒 / 渲染进程被杀）时顶部出现原生面板：错误原因 + 目标地址 + 「手机和电脑要在同一个 Wi-Fi 下」，带 **重试 / 改地址 / 关闭**
- 页面底部有「服务器地址」入口（走 `AndroidShell.openSettings()` 桥），浏览器里打开时该入口只提示
- 返回键先问页面（`window.__back`），会话里返回列表，列表再退出
- `usesCleartextTraffic` 允许内网 HTTP；`adjustResize` 让输入框跟着键盘走
- 状态栏/导航栏深色，避免白闪

### 还是黑屏怎么查

先看顶部那条提示：

| 看到什么 | 含义 | 怎么办 |
| --- | --- | --- |
| 一直「正在连接」 | 手机连不到电脑 | 确认同一 Wi-Fi；关掉手机上的 VPN/代理；路由器别开 AP 隔离 |
| 「连不上服务（-102）」 | 端口不通 | 电脑上服务没跑，或端口不是 8787 |
| 「加载超时」 | 网络能到但没响应 | 检查电脑防火墙、代理 |
| 「服务返回 HTTP 401」 | 令牌不对 | 点「改地址」，粘贴最新的 `?token=` 全地址 |

