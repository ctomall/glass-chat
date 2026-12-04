import './env.mjs'
import http from 'node:http'
import os from 'node:os'
import path from 'node:path'
import crypto from 'node:crypto'
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { WebSocketServer } from 'ws'
import QRCode from 'qrcode'
import { Store } from './store.mjs'
import { WaSession } from './wa.mjs'
import { aiStatus, summarize, suggestReplies, translate } from './ai.mjs'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const ROOT = path.resolve(__dirname, '..')
const DATA = path.join(ROOT, 'data')
const PUBLIC = path.join(ROOT, 'public')

// ---------------------------------------------------------------- config
const PORT = Number(process.env.PORT || 8787)
const HOST = process.env.HOST || '0.0.0.0'
const SESSION_ID = process.env.SESSION_ID || 'me'

mkdirSync(DATA, { recursive: true })

function resolveToken() {
  if (process.env.API_TOKEN) return process.env.API_TOKEN
  const file = path.join(DATA, 'token.txt')
  if (existsSync(file)) return readFileSync(file, 'utf8').trim()
  const token = crypto.randomBytes(16).toString('hex')
  writeFileSync(file, `${token}\n`, { mode: 0o600 })
  return token
}

const TOKEN = resolveToken()

// ---------------------------------------------------------------- data
const store = new Store(path.join(DATA, SESSION_ID))
store.load()

const session = new WaSession({
  id: SESSION_ID,
  dir: path.join(DATA, SESSION_ID, 'auth'),
  store,
})

// ---------------------------------------------------------------- transport
const clients = new Set()

function broadcast(payload) {
  const frame = JSON.stringify(payload)
  for (const client of clients) {
    if (client.readyState === 1) client.send(frame)
  }
}

session.on('event', (event) => broadcast(event))

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.webmanifest': 'application/manifest+json; charset=utf-8',
  '.png': 'image/png',
  '.ico': 'image/x-icon',
  '.apk': 'application/vnd.android.package-archive',
}

function json(res, status, body) {
  const data = JSON.stringify(body)
  res.writeHead(status, {
    'content-type': 'application/json; charset=utf-8',
    'content-length': Buffer.byteLength(data),
    'cache-control': 'no-store',
  })
  res.end(data)
}

function readBody(req, limit = 1_000_000) {
  return new Promise((resolve, reject) => {
    let size = 0
    const chunks = []
    req.on('data', (chunk) => {
      size += chunk.length
      if (size > limit) {
        reject(new Error('payload too large'))
        req.destroy()
        return
      }
      chunks.push(chunk)
    })
    req.on('end', () => {
      if (!chunks.length) return resolve({})
      try {
        resolve(JSON.parse(Buffer.concat(chunks).toString('utf8')))
      } catch (error) {
        reject(error)
      }
    })
    req.on('error', reject)
  })
}

function safeEqual(a, b) {
  const left = Buffer.from(String(a))
  const right = Buffer.from(String(b))
  return left.length === right.length && crypto.timingSafeEqual(left, right)
}

function authorized(req, url) {
  const bearer = (req.headers.authorization || '').replace(/^Bearer\s+/i, '')
  const query = url.searchParams.get('token') || ''
  return safeEqual(bearer, TOKEN) || safeEqual(query, TOKEN)
}

function serveStatic(res, pathname) {
  const file = pathname === '/' ? 'index.html' : pathname.replace(/^\/+/, '')
  if (file.includes('..') || file.includes('\\')) return json(res, 400, { error: 'bad path' })
  const full = path.join(PUBLIC, file)
  if (!full.startsWith(PUBLIC) || !existsSync(full)) return json(res, 404, { error: 'not found' })
  const body = readFileSync(full)
  res.writeHead(200, {
    'content-type': MIME[path.extname(full)] || 'application/octet-stream',
    'content-length': body.length,
    'cache-control': 'no-cache',
  })
  res.end(body)
}

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url, `http://${req.headers.host || 'localhost'}`)
  const { pathname } = url

  if (req.method === 'OPTIONS') {
    res.writeHead(204, {
      'access-control-allow-origin': '*',
      'access-control-allow-headers': 'content-type, authorization',
      'access-control-allow-methods': 'GET, POST, OPTIONS',
    })
    return res.end()
  }

  if (!pathname.startsWith('/api/')) {
    if (req.method !== 'GET') return json(res, 405, { error: 'method not allowed' })
    return serveStatic(res, pathname)
  }

  if (pathname === '/api/health') {
    return json(res, 200, { ok: true, uptime: process.uptime() })
  }

  if (!authorized(req, url)) return json(res, 401, { error: 'unauthorized' })

  try {
    if (pathname === '/api/session' && req.method === 'GET') {
      return json(res, 200, {
        session: session.snapshot(),
        chats: store.chatList().length,
        messages: store.messages.length,
      })
    }

    if (pathname === '/api/session/start' && req.method === 'POST') {
      await session.start()
      return json(res, 200, { session: session.snapshot() })
    }

    if (pathname === '/api/session/pair' && req.method === 'POST') {
      const body = await readBody(req)
      if (!body.phone) return json(res, 400, { error: 'phone required' })
      const code = await session.pair(body.phone)
      return json(res, 200, { code, session: session.snapshot() })
    }

    if (pathname === '/api/session/send' && req.method === 'POST') {
      const body = await readBody(req)
      if (!body.to || !body.text) return json(res, 400, { error: 'to and text required' })
      const record = await session.send(body.to, body.text)
      return json(res, 200, { message: record })
    }

    if (pathname === '/api/session/logout' && req.method === 'POST') {
      await session.logout()
      return json(res, 200, { session: session.snapshot() })
    }

    if (pathname === '/api/chats' && req.method === 'GET') {
      return json(res, 200, { chats: store.chatList() })
    }

    if (pathname === '/api/messages' && req.method === 'GET') {
      const chat = url.searchParams.get('chat')
      const limit = Math.min(500, Number(url.searchParams.get('limit') || 200))
      if (!chat) return json(res, 200, { messages: store.recent(limit) })
      return json(res, 200, { chat, messages: store.messageList(chat, limit) })
    }

    if (pathname === '/api/qr' && req.method === 'GET') {
      if (!session.qr) return json(res, 409, { error: 'no qr', session: session.snapshot() })
      return json(res, 200, { qr: session.qr })
    }

    if (pathname === '/api/qr.png' && req.method === 'GET') {
      if (!session.qr) return json(res, 409, { error: 'no qr', session: session.snapshot() })
      const png = await QRCode.toBuffer(session.qr, {
        width: 640,
        margin: 1,
        errorCorrectionLevel: 'M',
        color: { dark: '#0b0b10ff', light: '#00000000' },
      })
      res.writeHead(200, {
        'content-type': 'image/png',
        'content-length': png.length,
        'cache-control': 'no-store',
      })
      return res.end(png)
    }

    if (pathname === '/api/ai/status' && req.method === 'GET') {
      return json(res, 200, aiStatus())
    }

    if (pathname === '/api/ai/summary' && req.method === 'POST') {
      const body = await readBody(req)
      if (!body.chat) return json(res, 400, { error: 'chat required' })
      const messages = store.messageList(body.chat, Number(body.limit || 40))
      if (!messages.length) return json(res, 400, { error: '这个会话还没有消息' })
      const result = await summarize(messages)
      return json(res, 200, result)
    }

    if (pathname === '/api/ai/replies' && req.method === 'POST') {
      const body = await readBody(req)
      if (!body.chat) return json(res, 400, { error: 'chat required' })
      const messages = store.messageList(body.chat, 20)
      if (!messages.length) return json(res, 400, { error: '这个会话还没有消息' })
      const result = await suggestReplies(messages)
      return json(res, 200, result)
    }

    if (pathname === '/api/ai/translate' && req.method === 'POST') {
      const body = await readBody(req)
      const result = await translate(body.text, body.to || '中文')
      return json(res, 200, result)
    }

    return json(res, 404, { error: 'not found' })
  } catch (error) {
    console.error('[api]', error)
    return json(res, 500, { error: String(error?.message || error) })
  }
})

const wss = new WebSocketServer({ noServer: true })

server.on('upgrade', (req, socket, head) => {
  const url = new URL(req.url, `http://${req.headers.host || 'localhost'}`)
  if (url.pathname !== '/ws') {
    socket.destroy()
    return
  }
  if (!authorized(req, url)) {
    socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n')
    socket.destroy()
    return
  }
  wss.handleUpgrade(req, socket, head, (ws) => wss.emit('connection', ws, req))
})

wss.on('connection', (ws) => {
  clients.add(ws)
  ws.send(
    JSON.stringify({
      type: 'hello',
      session: session.snapshot(),
      chats: store.chatList(),
    }),
  )
  ws.on('close', () => clients.delete(ws))
  ws.on('error', () => clients.delete(ws))
})

const heartbeat = setInterval(() => {
  for (const client of clients) {
    if (client.readyState === 1) client.ping()
  }
}, 30_000)
heartbeat.unref()

// ---------------------------------------------------------------- boot
function lanAddress() {
  for (const list of Object.values(os.networkInterfaces())) {
    for (const item of list || []) {
      if (item.family === 'IPv4' && !item.internal) return item.address
    }
  }
  return '127.0.0.1'
}

server.listen(PORT, HOST, () => {
  const lan = lanAddress()
  console.log('')
  console.log('  WhatsApp glass bridge')
  console.log(`  local : http://127.0.0.1:${PORT}/?token=${TOKEN}`)
  console.log(`  phone : http://${lan}:${PORT}/?token=${TOKEN}`)
  console.log(`  token : ${TOKEN}`)
  console.log('')
  console.log('  打开手机浏览器里的 phone 地址，扫码或输入配对码。')
  console.log('')

  // Keep the link alive across restarts without needing the UI open first.
  session.start().catch((error) => console.error('[session]', error))
})

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, async () => {
    clearInterval(heartbeat)
    await session.stop()
    server.close(() => process.exit(0))
  })
}
