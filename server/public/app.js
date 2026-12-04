/* Glass Chat client: pairs with the local WhatsApp bridge over HTTP + WebSocket. */

const $ = (id) => document.getElementById(id)

const LOCAL_HOSTS = ['127.0.0.1', 'localhost', '::1']
const isLocal = LOCAL_HOSTS.includes(location.hostname)

const state = {
  token: null,
  session: null,
  chats: [],
  activeChat: null,
  messages: [],
  screen: 'pair',
  ws: null,
  retry: 0,
  qrStamp: 0,
  sending: false,
}

const screens = {
  pair: $('screen-pair'),
  chats: $('screen-chats'),
  thread: $('screen-thread'),
  token: $('screen-token'),
}

const STATUS_TEXT = {
  idle: '正在连接 WhatsApp…',
  connecting: '正在连接 WhatsApp…',
  qr: '等待扫码',
  open: '已连接',
  reconnecting: '连接断开，正在重连…',
  logged_out: '已被登出，请重新扫码',
  stopped: '已停止',
  error: '连接出错',
}

/* ------------------------------------------------------------------ utils */

function esc(value) {
  return String(value ?? '').replace(/[&<>"']/g, (ch) => {
    return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[ch]
  })
}

function digits(jid) {
  return String(jid || '').split('@')[0]
}

function label(chat) {
  return chat.name || digits(chat.jid)
}

function hue(text) {
  let h = 0
  for (const ch of String(text)) h = (h * 31 + ch.charCodeAt(0)) % 360
  return h
}

const AVATAR_TINTS = [
  ['#5c4a94', '#3d3268'],
  ['#7a4a6b', '#4e2f45'],
  ['#3f6070', '#2a4250'],
  ['#75603f', '#4b3e2a'],
  ['#48597a', '#2f3c56'],
  ['#5e4a5c', '#3f2f3e'],
  ['#41665c', '#2b453f'],
]

function avatarStyle(seed) {
  const index = hue(seed) % AVATAR_TINTS.length
  const [from, to] = AVATAR_TINTS[index]
  return `background:linear-gradient(150deg, ${from}, ${to})`
}

function initials(text) {
  const value = String(text || '?').trim()
  if (!value) return '?'
  const chars = [...value]
  return chars.slice(0, /[a-z]/i.test(chars[0]) ? 1 : 2).join('').toUpperCase()
}

function timeOf(ts) {
  return new Date(ts).toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })
}

function dayLabel(ts) {
  const date = new Date(ts)
  const today = new Date()
  const sameDay = date.toDateString() === today.toDateString()
  if (sameDay) return timeOf(ts)
  const yesterday = new Date(today.getTime() - 86_400_000)
  if (date.toDateString() === yesterday.toDateString()) return '昨天'
  return `${date.getMonth() + 1}/${date.getDate()}`
}

let toastTimer
function toast(text) {
  const node = $('toast')
  node.textContent = text
  node.hidden = false
  clearTimeout(toastTimer)
  toastTimer = setTimeout(() => {
    node.hidden = true
  }, 3200)
}

/* -------------------------------------------------------------------- api */

async function api(path, options = {}) {
  const res = await fetch(path, {
    ...options,
    headers: {
      'content-type': 'application/json',
      authorization: `Bearer ${state.token}`,
      ...(options.headers || {}),
    },
  })
  const data = await res.json().catch(() => ({}))
  if (!res.ok) throw new Error(data.error || `HTTP ${res.status}`)
  return data
}

/* ----------------------------------------------------------------- screens */

function show(name) {
  state.screen = name
  for (const [key, node] of Object.entries(screens)) node.hidden = key !== name
  if (name === 'pair') drawQr()
  window.scrollTo(0, 0)
}

function setMe(me) {
  if (!me) return
  $('me-name').textContent = me.name || me.number
  $('me-number').textContent = `+${me.number}`
  $('me-avatar').textContent = initials(me.name || me.number)
  $('me-avatar').setAttribute('style', avatarStyle(me.id || me.number))
}

function drawQr() {
  const img = $('qr')
  const placeholder = $('qr-placeholder')
  const session = state.session
  if (session?.hasQr) {
    placeholder.hidden = true
    img.classList.add('ready')
    // The embedded Rust bridge renders SVG (no image crate); the Node server
    // serves PNG. Same picture, different encoder.
    const qrPath = isLocal ? '/api/qr.svg' : '/api/qr.png'
    img.src = `${qrPath}?token=${encodeURIComponent(state.token)}&t=${state.qrStamp}`
  } else {
    img.classList.remove('ready')
    img.removeAttribute('src')
    placeholder.hidden = false
    const text = $('qr-placeholder-text')
    if (session?.status === 'open') text.textContent = '已连接'
    else if (session?.status === 'error') text.textContent = '连接出错，查看电脑终端日志'
    else if (session?.status === 'logged_out') text.textContent = '已登出，正在重新生成…'
    else text.textContent = '正在生成二维码…'
  }

  const dot = $('status-dot')
  const text = $('status-text')
  const status = session?.status || 'idle'
  text.textContent = STATUS_TEXT[status] || status
  dot.className = `dot${status === 'open' ? ' open' : status === 'error' || status === 'logged_out' ? ' err' : ''}`

  const net = $('net-info')
  if (net) {
    const info = session?.net || ''
    net.textContent = info ? `网络：${info}` : ''
    net.style.color = info && !info.startsWith('tcp ok')
      ? 'rgba(255,150,150,0.8)'
      : 'rgba(245,245,250,0.42)'
  }

  const store = $('store-info')
  if (store) {
    const bytes = session?.storeBytes || 0
    if (bytes > 0) {
      const kb = Math.max(1, Math.round(bytes / 1024))
      const waiting = status !== 'open' && session?.linked
      store.textContent = waiting
        ? `已有登录记录（${kb} KB），正在重连…`
        : `登录记录 ${kb} KB`
      store.style.color = waiting ? 'rgba(255,214,140,0.85)' : 'rgba(245,245,250,0.42)'
      if (waiting) text.textContent = '已有登录记录，正在重连'
      const reset = $('reset-session')
      if (reset) reset.hidden = !(waiting && window.AndroidShell && window.AndroidShell.resetSession)
    } else {
      store.textContent = '尚无登录记录（首次配对）'
      store.style.color = 'rgba(245,245,250,0.42)'
      const reset = $('reset-session')
      if (reset) reset.hidden = true
    }
  }

  if (session?.pairingCode) {
    const code = $('code')
    code.hidden = false
    code.textContent = session.pairingCode
  }
}

function applySession(session) {
  state.session = session
  $('qr').onload = () => $('qr').classList.add('ready')

  if (session.status === 'open') {
    setMe(session.me)
    if (state.screen !== 'thread') show('chats')
    loadChats()
  } else if (state.screen !== 'thread') {
    show('pair')
    drawQr()
  } else {
    drawQr()
    if (session.status === 'reconnecting') toast('连接断开，正在重连…')
  }

  $('pair-btn').disabled = session.status === 'open'
}

/* ------------------------------------------------------------------- boot */

async function boot() {
  const fromUrl = new URLSearchParams(location.search).get('token')
  if (fromUrl) {
    localStorage.setItem('glass.token', fromUrl)
    history.replaceState(null, '', location.pathname)
  }
  state.token = fromUrl || localStorage.getItem('glass.token') || (isLocal ? 'local' : '')

  if (!state.token) {
    show('token')
    return
  }

  try {
    const data = await api('/api/session')
    applySession(data.session)
    if (data.session.status === 'idle' || data.session.status === 'stopped') {
      setTimeout(() => startSession(), 50)
    }
  } catch (error) {
    if (String(error.message).includes('unauthorized')) {
      localStorage.removeItem('glass.token')
      state.token = ''
      show('token')
      return
    }
    toast(error.message)
    show('pair')
  }

  connectWs()
  syncSettings()
  setInterval(poll, 3000)
  setInterval(() => {
    if (state.session?.hasQr && state.screen === 'pair') {
      state.qrStamp = Date.now()
      drawQr()
    }
  }, 20_000)
}

async function startSession() {
  try {
    const data = await api('/api/session/start', { method: 'POST' })
    applySession(data.session)
  } catch (error) {
    toast(error.message)
  }
}

async function poll() {
  if (document.hidden) return
  try {
    const data = await api('/api/session')
    applySession(data.session)
  } catch {
    // Network blip: the WebSocket reconnect loop handles recovery.
    return
  }

  // Pull-based fallback: the embedded bridge may not expose WebSockets, and
  // phones recycle sockets on sleep anyway.
  try {
    if (state.screen === 'pair' && isLocal) {
      const diag = $('diag')
      if (diag && diag.open) {
        const logs = await api('/api/logs')
        const box = $('diag-lines')
        if (box && logs.lines) box.textContent = logs.lines.join('\n') || '（暂无日志）'
      }
    }
    if (state.screen === 'chats') {
      await loadChats()
    } else if (state.screen === 'thread' && state.activeChat) {
      const data = await api(
        `/api/messages?chat=${encodeURIComponent(state.activeChat)}&limit=200`,
      )
      const list = data.messages || []
      const current = state.messages
      const changed =
        list.length !== current.length ||
        (list.length > 0 && list[list.length - 1].id !== current[current.length - 1]?.id)
      if (changed) {
        const box = $('messages')
        const nearBottom = box.scrollHeight - box.scrollTop - box.clientHeight < 160
        state.messages = list
        renderMessages()
        if (nearBottom) scrollToEnd()
      }
    }
  } catch {
    // Keep the last good view.
  }
}

/* --------------------------------------------------------------------- ws */

function connectWs() {
  if (!state.token) return
  const proto = location.protocol === 'https:' ? 'wss' : 'ws'
  const ws = new WebSocket(`${proto}://${location.host}/ws?token=${encodeURIComponent(state.token)}`)
  state.ws = ws

  ws.onopen = () => {
    state.retry = 0
  }

  ws.onmessage = (event) => {
    let data
    try {
      data = JSON.parse(event.data)
    } catch {
      return
    }
    handleEvent(data)
  }

  ws.onclose = () => {
    state.ws = null
    const delay = Math.min(10_000, 1000 * 2 ** state.retry)
    state.retry += 1
    setTimeout(connectWs, delay)
  }
}

function handleEvent(event) {
  switch (event.type) {
    case 'hello':
      state.chats = event.chats || []
      applySession(event.session)
      renderChats()
      break
    case 'qr':
      state.qrStamp = Date.now()
      if (state.session) state.session.hasQr = true
      if (state.session) state.session.status = 'qr'
      if (state.screen !== 'thread') show('pair')
      drawQr()
      break
    case 'pairing-code':
      if (state.session) state.session.pairingCode = event.code
      drawQr()
      break
    case 'status': {
      if (!state.session) state.session = {}
      state.session.status = event.status
      state.session.me = event.me
      if (event.status !== 'open') {
        state.session.hasQr = event.status === 'qr'
        state.session.pairingCode = null
      }
      applySession(state.session)
      break
    }
    case 'message':
      onMessage(event.message)
      break
    case 'history':
    case 'sync':
      loadChats()
      if (state.activeChat) loadThread(state.activeChat, { keepScroll: true })
      break
    default:
      break
  }
}

/* ------------------------------------------------------------------ chats */

async function loadChats() {
  try {
    const data = await api('/api/chats')
    state.chats = data.chats || []
    renderChats()
  } catch {
    // Ignore: rendered list stays usable.
  }
}

function renderChats() {
  const query = $('chat-search').value.trim().toLowerCase()
  const list = $('chat-list')
  const items = state.chats.filter((chat) => {
    if (!query) return true
    return `${label(chat)} ${chat.lastText || ''}`.toLowerCase().includes(query)
  })

  $('empty-chats').hidden = items.length > 0
  if (items.length === 0) {
    const session = state.session || {}
    const bytes = session.storeBytes || 0
    const parts = [`状态 ${session.status || '未知'}`]
    parts.push(bytes > 0 ? `登录记录 ${Math.max(1, Math.round(bytes / 1024))} KB` : '尚无登录记录')
    parts.push(`${state.messages.length} 条消息已加载`)
    $('empty-status').textContent = parts.join(' · ')
  }
  list.innerHTML = items
    .map((chat) => {
      const name = label(chat)
      return `
      <li class="chat-item" data-jid="${esc(chat.jid)}">
        <div class="avatar" style="${avatarStyle(chat.jid)}">${esc(initials(name))}</div>
        <div class="chat-main">
          <div class="chat-top">
            <span class="chat-name">${esc(name)}</span>
            <span class="chat-time">${esc(dayLabel(chat.lastAt))}</span>
          </div>
          <div class="chat-last">${esc(chat.lastText || '')}</div>
        </div>
      </li>`
    })
    .join('')
}

function onMessage(message) {
  if (!message) return
  const chat = state.chats.find((item) => item.jid === message.chat)
  if (chat) {
    chat.lastAt = message.ts
    chat.lastText = message.text || (message.media ? '[媒体]' : '')
    if (message.name) chat.name = message.name
    state.chats.sort((a, b) => b.lastAt - a.lastAt)
  } else {
    state.chats.unshift({
      jid: message.chat,
      name: message.name,
      lastAt: message.ts,
      lastText: message.text || (message.media ? '[媒体]' : ''),
      count: 1,
    })
  }
  if (state.screen === 'chats') renderChats()

  if (state.activeChat === message.chat) {
    if (state.messages.some((item) => item.id === message.id)) return
    const nearBottom =
      $('messages').scrollHeight - $('messages').scrollTop - $('messages').clientHeight < 160
    state.messages.push(message)
    renderMessages()
    if (nearBottom) scrollToEnd()
  }
}

/* ----------------------------------------------------------------- thread */

async function openThread(jid) {
  const chat = state.chats.find((item) => item.jid === jid) || { jid, name: null }
  state.activeChat = jid
  const name = label(chat)
  $('chat-name').textContent = name
  $('chat-avatar').textContent = initials(name)
  $('chat-avatar').setAttribute('style', avatarStyle(jid))
  $('chat-sub').textContent = jid.includes('@g.us') ? '群聊' : `+${digits(jid)}`
  show('thread')
  restoreDraft(jid)
  await loadThread(jid)
}

async function loadThread(jid, options = {}) {
  try {
    const data = await api(`/api/messages?chat=${encodeURIComponent(jid)}&limit=300`)
    state.messages = data.messages || []
    renderMessages()
    if (!options.keepScroll) scrollToEnd()
  } catch (error) {
    toast(error.message)
  }
}

function renderMessages() {
  const box = $('messages')
  let previous
  box.innerHTML = state.messages
    .map((message) => {
      const mine = message.fromMe
      const body =
        message.text ||
        (message.mediaUrl ? '' : message.media ? `[${message.type.replace(/Message$/, '')}]` : '')
      const document = message.media && !message.mediaUrl
      const image = message.mediaUrl
        ? `<img class="bubble-img" src="${esc(message.mediaUrl)}" alt="" loading="lazy">`
        : document
          ? '<span class="doc-icon">📎</span> '
          : ''
      const time = timeOf(message.ts)
      const gap = previous && (previous.from !== message.from || message.ts - previous.ts > 300_000)
      previous = message
      const reactions =
        message.reactions && message.reactions.length
          ? `<div class="reactions">${message.reactions
              .map((emoji) => `<span>${esc(emoji)}</span>`)
              .join('')}</div>`
          : ''
      return `<div class="bubble${mine ? ' me' : ''}${gap ? ' gap' : ''}${message.text ? '' : ' media'}" data-id="${esc(message.id)}">${image}${esc(body)}${reactions}<span class="meta">${esc(time)}${mine ? tickMark(message.status) : ''}</span></div>`
    })
    .join('')
}

function tickMark(status) {
  if (status === 'read' || status === 'played') return '<span class="ticks read">✓✓</span>'
  if (status === 'delivered') return '<span class="ticks">✓✓</span>'
  if (status === 'sent') return '<span class="ticks">✓</span>'
  return '<span class="ticks pending">✓</span>'
}

function scrollToEnd() {
  const box = $('messages')
  requestAnimationFrame(() => {
    box.scrollTop = box.scrollHeight
  })
}

/* --------------------------------------------------------------- composer */

async function sendMessage(event) {
  event?.preventDefault()
  const input = $('input')
  const text = input.value.trim()
  if (!text || !state.activeChat || state.sending) return

  state.sending = true
  $('send-btn').disabled = true
  try {
    const data = quoteTarget
      ? await api('/api/quote', {
          method: 'POST',
          body: JSON.stringify({
            chat: state.activeChat,
            text,
            quotedId: quoteTarget.id,
            quotedText: quoteTarget.text || '',
            quotedSender: quoteTarget.from,
          }),
        })
      : await api('/api/session/send', {
          method: 'POST',
          body: JSON.stringify({ to: state.activeChat, text }),
        })
    quoteTarget = null
    $('quote-bar').hidden = true
    input.value = ''
    input.style.height = 'auto'
    saveDraft(state.activeChat, '')
    // The bridge acknowledges the send; make sure a brand-new chat shows up
    // in the list even before the echo/history arrives.
    if (state.activeChat && !state.chats.some((chat) => chat.jid === state.activeChat)) {
      state.chats.unshift({
        jid: state.activeChat,
        name: null,
        lastAt: Date.now(),
        lastText: text,
        count: 1,
      })
      if (state.screen === 'chats') renderChats()
    }
    if (data.message && !state.messages.some((item) => item.id === data.message.id)) {
      state.messages.push(data.message)
      renderMessages()
      scrollToEnd()
    }
  } catch (error) {
    toast(error.message)
  } finally {
    state.sending = false
    $('send-btn').disabled = false
  }
}

function autoGrow() {
  const input = $('input')
  input.style.height = 'auto'
  input.style.height = `${Math.min(120, input.scrollHeight)}px`
}

/* ------------------------------------------------------------------ wiring */

$('token-btn').addEventListener('click', () => {
  const value = $('token-input').value.trim()
  if (!value) return
  localStorage.setItem('glass.token', value)
  location.reload()
})

$('pair-btn').addEventListener('click', async () => {
  const phone = $('phone').value.trim()
  if (!phone) return toast('先填手机号，含国家码')
  $('pair-btn').disabled = true
  try {
    const data = await api('/api/session/pair', {
      method: 'POST',
      body: JSON.stringify({ phone }),
    })
    $('code').hidden = false
    $('code').textContent = data.code
  } catch (error) {
    toast(error.message)
  } finally {
    $('pair-btn').disabled = false
  }
})

$('chat-list').addEventListener('click', (event) => {
  const item = event.target.closest('.chat-item')
  if (item) openThread(item.dataset.jid)
})

$('chat-search').addEventListener('input', renderChats)

$('back-btn').addEventListener('click', () => {
  state.activeChat = null
  state.messages = []
  show('chats')
  loadChats()
})

$('device-btn').addEventListener('click', async () => {
  const ok = confirm('退出这个 WhatsApp 连接？（需要重新扫码）')
  if (!ok) return
  try {
    await api('/api/session/logout', { method: 'POST' })
    toast('已退出，重新扫码即可')
  } catch (error) {
    toast(error.message)
  }
})

$('server-btn').addEventListener('click', () => {
  // Only the Android shell exposes this bridge; in a browser the URL is the
  // address bar, so there is nothing to change.
  if (window.AndroidShell && window.AndroidShell.openSettings) {
    window.AndroidShell.openSettings()
  } else {
    toast('网页版不用改地址，直接访问服务即可')
  }
})

$('update-btn').addEventListener('click', () => {
  if (window.AndroidShell && window.AndroidShell.checkUpdate) {
    window.AndroidShell.checkUpdate()
  } else {
    toast('网页版跟随服务端，刷新即最新')
  }
})

$('attach-btn').addEventListener('click', () => $('file-picker').click())

$('file-picker').addEventListener('change', async (event) => {
  const file = event.target.files && event.target.files[0]
  event.target.value = ''
  if (!file || !state.activeChat) return

  const bytes = new Uint8Array(await file.arrayBuffer())
  let binary = ''
  const chunk = 0x8000
  for (let index = 0; index < bytes.length; index += chunk) {
    binary += String.fromCharCode.apply(null, bytes.subarray(index, index + chunk))
  }

  toast(`正在发送 ${file.name}…`)
  try {
    const kind = file.type.startsWith('image/')
      ? 'image'
      : file.type.startsWith('video/')
        ? 'video'
        : 'document'
    await api('/api/upload', {
      method: 'POST',
      body: JSON.stringify({
        chat: state.activeChat,
        kind,
        name: file.name || 'file',
        mimetype: file.type || 'application/octet-stream',
        base64: btoa(binary),
      }),
    })
  } catch (error) {
    toast(error.message)
  }
})

let recording = false
let recTimer

function voiceToggle() {
  const shell = window.AndroidShell
  if (!shell || !shell.startVoice) {
    toast('语音录制需在 App 内使用')
    return
  }
  if (!state.activeChat) {
    toast('先打开一个会话')
    return
  }
  if (!recording) {
    const result = shell.startVoice()
    if (result === 'permission') {
      toast('请允许录音权限后重试')
      return
    }
    if (result === 'unsupported') {
      toast('系统需要 Android 10 及以上')
      return
    }
    if (result !== 'ok') {
      toast(`无法录音：${result}`)
      return
    }
    recording = true
    $('voice-btn').classList.add('recording')
    $('voice-hint').hidden = false
    $('voice-hint').textContent = '录音中 0s · 再点一次麦克风发送'
    recTimer = setInterval(() => {
      $('voice-hint').textContent = `录音中 ${shell.voiceSeconds()}s · 再点一次麦克风发送`
    }, 500)
    return
  }

  clearInterval(recTimer)
  recording = false
  $('voice-btn').classList.remove('recording')
  $('voice-hint').hidden = true
  const result = shell.stopVoice(state.activeChat)
  toast(result && result.startsWith('sent') ? '语音已发送' : `发送失败：${result}`)
}

let mentionCache = { chat: '', list: [] }

async function showMentions(chat) {
  const bar = $('mention-bar')
  if (!chat.endsWith('@g.us')) {
    bar.hidden = true
    return
  }
  if (mentionCache.chat !== chat) {
    try {
      const data = await api(`/api/group?jid=${encodeURIComponent(chat)}`)
      mentionCache = { chat, list: data.ok ? data.participants || [] : [] }
    } catch {
      mentionCache = { chat, list: [] }
    }
  }
  if (!mentionCache.list.length) {
    bar.hidden = true
    return
  }
  bar.innerHTML = mentionCache.list
    .slice(0, 30)
    .map((member) => {
      const number = member.phone ? member.phone.split('@')[0] : member.jid.split('@')[0]
      return `<button class="chip mention-chip" type="button" data-number="${esc(number)}">${esc(number)}</button>`
    })
    .join('')
  bar.hidden = false
}

$('mention-bar').addEventListener('click', (event) => {
  const button = event.target.closest('.mention-chip')
  if (!button) return
  const input = $('input')
  input.value = `${input.value.replace(/@$/, '')}@${button.dataset.number} `
  $('mention-bar').hidden = true
  input.focus()
})

$('voice-btn').addEventListener('click', voiceToggle)

$('composer').addEventListener('submit', sendMessage)
$('input').addEventListener('input', () => {
  autoGrow()
  saveDraft(state.activeChat, $('input').value)
  notifyTyping(state.activeChat, $('input').value.trim().length > 0)
  if ($('input').value.endsWith('@')) {
    showMentions(state.activeChat)
  } else {
    $('mention-bar').hidden = true
  }
})
$('input').addEventListener('keydown', (event) => {
  if (event.key === 'Enter' && !event.shiftKey && window.matchMedia('(pointer: fine)').matches) {
    event.preventDefault()
    sendMessage(event)
  }
})

document.addEventListener('visibilitychange', () => {
  if (!document.hidden) poll()
})

/* ------------------------------------------------------------ new chat */

function renderNewList(query) {
  const needle = (query || '').trim().toLowerCase()
  const rows = state.chats
    .filter((chat) => {
      if (!needle) return true
      return `${label(chat)} ${chat.jid}`.toLowerCase().includes(needle)
    })
    .slice(0, 40)
    .map((chat) => {
      const name = label(chat)
      return `<div class="member-row new-row" data-jid="${esc(chat.jid)}" role="button">
        <span class="avatar small-avatar" style="${avatarStyle(chat.jid)}">${esc(initials(name))}</span>
        <span class="member-name">${esc(name)}</span>
        <span class="muted small">${esc(chat.jid.split('@')[0])}</span>
      </div>`
    })
  $('new-list').innerHTML = rows.join('') || '<p class="muted small">没有匹配的会话</p>'
}

function openNewChat() {
  $('new-sheet').hidden = false
  $('new-search').value = ''
  renderNewList('')
  setTimeout(() => $('new-search').focus(), 120)
}

$('new-close').addEventListener('click', () => {
  $('new-sheet').hidden = true
})
$('new-backdrop').addEventListener('click', () => {
  $('new-sheet').hidden = true
})
$('new-search').addEventListener('input', () => renderNewList($('new-search').value))
$('new-list').addEventListener('click', async (event) => {
  const row = event.target.closest('.new-row')
  if (!row) return
  $('new-sheet').hidden = true
  await openThread(row.dataset.jid)
})
$('new-by-number').addEventListener('click', () => {
  $('new-sheet').hidden = true
  newChatByNumber()
})

/* ---------------------------------------------------------------- groups */

async function openGroupInfo(jid) {
  $('group-sheet').hidden = false
  $('group-title').textContent = '加载中…'
  $('group-desc').textContent = ''
  $('group-members').innerHTML = ''
  try {
    const data = await api(`/api/group?jid=${encodeURIComponent(jid)}`)
    if (!data.ok) {
      $('group-title').textContent = jid.endsWith('@g.us') ? '群信息不可用' : '联系人'
      $('group-desc').textContent = data.error || ''
      return
    }
    $('group-title').textContent = data.subject || '群聊'
    $('group-desc').textContent = data.description || ''
    const rows = (data.participants || []).map((member) => {
      const number = member.phone ? member.phone.split('@')[0] : member.jid.split('@')[0]
      const admin = /Admin/i.test(member.role || '') ? '管理员' : ''
      return `<div class="member-row">
        <span class="avatar small-avatar" style="${avatarStyle(member.jid)}">${esc(initials(number))}</span>
        <span class="member-name">${esc(number)}</span>
        <span class="muted small">${esc(admin)}</span>
      </div>`
    })
    $('group-members').innerHTML = rows.join('') || '<p class="muted small">暂无成员</p>'
  } catch (error) {
    $('group-title').textContent = '加载失败'
    $('group-desc').textContent = error.message
  }
}

$('group-close').addEventListener('click', () => {
  $('group-sheet').hidden = true
})
$('group-backdrop').addEventListener('click', () => {
  $('group-sheet').hidden = true
})
$('chat-head').addEventListener('click', () => {
  if (!state.activeChat) return
  openGroupInfo(state.activeChat)
})

/* ------------------------------------------------------- message actions */

let msgTarget = null
let quoteTarget = null

function openMsgSheet(id) {
  const message = state.messages.find((item) => item.id === id)
  if (!message) return
  msgTarget = message
  $('msg-preview').textContent = (message.text || '[媒体]').slice(0, 80)
  $('msg-sheet').hidden = false
}

function closeMsgSheet() {
  $('msg-sheet').hidden = true
}

$('msg-close').addEventListener('click', closeMsgSheet)
$('msg-backdrop').addEventListener('click', closeMsgSheet)

for (const button of document.querySelectorAll('[data-msg-action="quote"]')) {
  button.addEventListener('click', () => {
    if (!msgTarget) return
    quoteTarget = msgTarget
    $('quote-text').textContent = (msgTarget.text || '').slice(0, 60)
    $('quote-bar').hidden = false
    closeMsgSheet()
    $('input').focus()
  })
}

for (const button of document.querySelectorAll('[data-react]')) {
  button.addEventListener('click', async () => {
    if (!msgTarget) return
    const emoji = button.dataset.react
    closeMsgSheet()
    try {
      await api('/api/react', {
        method: 'POST',
        body: JSON.stringify({
          chat: state.activeChat,
          id: msgTarget.id,
          emoji,
          sender: msgTarget.from,
        }),
      })
      toast(`已回应 ${emoji}`)
    } catch (error) {
      toast(error.message)
    }
  })
}

$('quote-cancel').addEventListener('click', () => {
  quoteTarget = null
  $('quote-bar').hidden = true
})

let pressTimer
$('messages').addEventListener('pointerdown', (event) => {
  const bubble = event.target.closest('.bubble')
  if (!bubble || !bubble.dataset.id) return
  clearTimeout(pressTimer)
  pressTimer = setTimeout(() => openMsgSheet(bubble.dataset.id), 450)
})
for (const type of ['pointerup', 'pointercancel', 'pointerleave', 'scroll']) {
  $('messages').addEventListener(type, () => clearTimeout(pressTimer), true)
}

/* -------------------------------------------------------------------- ai */

const aiSheet = $('ai-sheet')
const aiBody = $('ai-body')
const aiEngine = $('ai-engine')

function aiOpen() {
  aiSheet.hidden = false
  refreshAiStatus()
  aiBody.textContent = '选一个动作，结果会显示在这里。'
}

function aiClose() {
  aiSheet.hidden = true
}

async function refreshAiStatus() {
  try {
    const status = await api('/api/ai/status')
    aiEngine.textContent = status.enabled ? status.model : '本地规则'
  } catch {
    aiEngine.textContent = '—'
  }
}

function aiBusy(label) {
  aiBody.textContent = ''
  const line = document.createElement('p')
  line.className = 'muted small'
  const dot = document.createElement('span')
  dot.className = 'spin'
  line.appendChild(dot)
  line.appendChild(document.createTextNode(label))
  aiBody.appendChild(line)
}

function aiShowText(text) {
  aiBody.textContent = ''
  for (const row of String(text).split('\n')) {
    if (!row.trim()) continue
    const line = document.createElement('div')
    line.className = 'line'
    line.textContent = row.replace(/^[-*\d.\s]+/, '')
    aiBody.appendChild(line)
  }
}

async function aiRun(kind) {
  if (!state.activeChat) {
    toast('先打开一个会话')
    return
  }
  const chat = state.activeChat

  if (kind === 'summary') {
    aiBusy('正在总结这段对话…')
    try {
      const data = await api('/api/ai/summary', {
        method: 'POST',
        body: JSON.stringify({ chat, limit: 40 }),
      })
      aiShowText(data.text)
      aiEngine.textContent = data.engine === 'local' ? '本地规则' : data.engine
    } catch (error) {
      toast(error.message)
      aiBody.textContent = ''
    }
    return
  }

  if (kind === 'replies') {
    aiBusy('正在想怎么回…')
    try {
      const data = await api('/api/ai/replies', {
        method: 'POST',
        body: JSON.stringify({ chat }),
      })
      aiBody.textContent = ''
      const box = document.createElement('div')
      box.className = 'ai-replies'
      for (const reply of data.replies) {
        const button = document.createElement('button')
        button.type = 'button'
        button.className = 'chip reply'
        button.textContent = reply
        button.addEventListener('click', () => {
          const input = $('input')
          input.value = reply
          autoGrow()
          aiClose()
          input.focus()
        })
        box.appendChild(button)
      }
      aiBody.appendChild(box)
      aiEngine.textContent = data.engine === 'local' ? '本地规则' : data.engine
    } catch (error) {
      toast(error.message)
      aiBody.textContent = ''
    }
    return
  }

  if (kind === 'translate') {
    const last = [...state.messages].reverse().find((item) => !item.fromMe && item.text)
    if (!last) {
      toast('这个会话里没有可翻译的对方消息')
      return
    }
    aiBusy('正在翻译…')
    try {
      const data = await api('/api/ai/translate', {
        method: 'POST',
        body: JSON.stringify({ text: last.text, to: '中文' }),
      })
      aiBody.textContent = ''
      const quote = document.createElement('div')
      quote.className = 'quote'
      quote.textContent = last.text
      const out = document.createElement('div')
      out.className = 'line'
      out.textContent = data.text
      aiBody.append(quote, out)
      aiEngine.textContent = data.engine === 'local' ? '本地规则' : data.engine
    } catch (error) {
      toast(error.message)
      aiBody.textContent = ''
    }
  }
}

$('ai-btn').addEventListener('click', aiOpen)
$('ai-close').addEventListener('click', aiClose)
$('ai-backdrop').addEventListener('click', aiClose)
for (const chip of document.querySelectorAll('[data-ai]')) {
  chip.addEventListener('click', () => aiRun(chip.dataset.ai))
}

/* --------------------------------------------------------------- settings */

const SETTINGS_KEY = 'glass.settings'
const settings = Object.assign(
  { ghost: false, hideTicks: false, hideTyping: false, keepDeleted: false, amoled: false },
  JSON.parse(localStorage.getItem(SETTINGS_KEY) || '{}'),
)

function applySettings() {
  document.body.classList.toggle('amoled', Boolean(settings.amoled))
  for (const toggle of document.querySelectorAll('.toggle[data-setting]')) {
    toggle.setAttribute('aria-pressed', settings[toggle.dataset.setting] ? 'true' : 'false')
  }
}

function saveSettings() {
  localStorage.setItem(SETTINGS_KEY, JSON.stringify(settings))
  syncSettings()
}

// Push privacy switches to the bridge (only meaningful in embedded mode).
async function syncSettings() {
  if (!isLocal) return
  try {
    await api('/api/settings', {
      method: 'POST',
      body: JSON.stringify({
        ghost: Boolean(settings.ghost),
        hideTicks: Boolean(settings.hideTicks),
        hideTyping: Boolean(settings.hideTyping),
      }),
    })
  } catch {
    // Bridge may not be up yet; the next toggle or reload retries.
  }
}

let typingTimer
function notifyTyping(chat, hasText) {
  if (!isLocal || !chat || !hasText) return
  clearTimeout(typingTimer)
  typingTimer = setTimeout(() => {
    api('/api/typing', { method: 'POST', body: JSON.stringify({ chat }) }).catch(() => {})
  }, 700)
}

$('diag-copy').addEventListener('click', () => {
  const shell = window.AndroidShell
  const session = state.session || {}
  const text = [
    `app ${shell && shell.appVersion ? shell.appVersion() : 'web'}`,
    `bridge ${shell && shell.bridgeVersion ? shell.bridgeVersion() : '-'}`,
    `status ${session.status || '-'} hasQr=${!!session.hasQr} linked=${!!session.linked}`,
    `store ${session.storeBytes || 0} bytes`,
    `chats ${state.chats.length} messages ${state.messages.length}`,
    `net ${session.net || '-'}`,
  ].join('\n')
  if (shell && shell.copyDiagnostics) {
    shell.copyDiagnostics(text)
    toast('诊断信息已复制')
  } else if (navigator.clipboard) {
    navigator.clipboard.writeText(text).then(() => toast('诊断信息已复制'))
  }
})

function openSettings() {
  applySettings()
  refreshDiagnostics()
  $('settings-sheet').hidden = false
}

function refreshDiagnostics() {
  const shell = window.AndroidShell
  const app = shell && shell.appVersion ? shell.appVersion() : '网页版'
  const bridge = shell && shell.bridgeVersion ? shell.bridgeVersion() : '—'
  const session = state.session || {}
  $('diag-app').textContent = `${app} · ${bridge}`
  $('diag-state').textContent = session.status || '—'
  $('diag-counts').textContent = `${state.chats.length} 会话 / ${state.messages.length} 条`
}

$('update-source-btn').addEventListener('click', () => {
  if (window.AndroidShell && window.AndroidShell.configureUpdate) {
    window.AndroidShell.configureUpdate()
  } else {
    toast('网页版跟随服务端，不需要单独配置')
  }
})

$('settings-btn').addEventListener('click', openSettings)

$('reset-session').addEventListener('click', () => {
  if (!window.AndroidShell || !window.AndroidShell.resetSession) return
  if (!confirm('将删除本机登录记录并重新生成二维码，需要重新扫码。确定吗？')) return
  window.AndroidShell.resetSession()
})

$('empty-new').addEventListener('click', () => $('new-chat-btn').click())
$('empty-refresh').addEventListener('click', async () => {
  await loadChats()
  toast('已刷新')
})
$('empty-diag').addEventListener('click', openSettings)

$('new-chat-btn').addEventListener('click', () => {
  openNewChat()
})

function newChatByNumber() {
  const raw = prompt('输入手机号（含国家码，例如 8613800138000）')
  if (!raw) return
  const number = raw.replace(/[^\d]/g, '')
  if (number.length < 6) {
    toast('号码看起来不对')
    return
  }
  openThread(`${number}@s.whatsapp.net`)
}

$('settings-close').addEventListener('click', () => {
  $('settings-sheet').hidden = true
})
$('settings-backdrop').addEventListener('click', () => {
  $('settings-sheet').hidden = true
})
for (const toggle of document.querySelectorAll('.toggle[data-setting]')) {
  toggle.addEventListener('click', () => {
    const key = toggle.dataset.setting
    settings[key] = !settings[key]
    applySettings()
    saveSettings()
  })
}

applySettings()

/* ----------------------------------------------------------------- drafts */

const DRAFT_PREFIX = 'glass.draft.'

function saveDraft(jid, text) {
  if (!jid) return
  if (text && text.trim()) localStorage.setItem(DRAFT_PREFIX + jid, text)
  else localStorage.removeItem(DRAFT_PREFIX + jid)
}

function restoreDraft(jid) {
  const input = $('input')
  input.value = jid ? localStorage.getItem(DRAFT_PREFIX + jid) || '' : ''
  autoGrow()
}

// Native shell hook: the Android back button asks the page first.
window.__back = () => {
  if (state.screen === 'thread') {
    $('back-btn').click()
    return true
  }
  return false
}

boot()
