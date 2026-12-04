import { EventEmitter } from 'node:events'
import { mkdir } from 'node:fs/promises'
import { HttpsProxyAgent } from 'https-proxy-agent'
import {
  makeWASocket,
  useMultiFileAuthState,
  makeCacheableSignalKeyStore,
  fetchLatestWaWebVersion,
  DisconnectReason,
  Browsers,
  jidNormalizedUser,
  normalizeMessageContent,
  getContentType,
} from 'baileys'

const noop = () => {}
export const silentLogger = {
  level: 'silent',
  child: () => silentLogger,
  trace: noop,
  debug: noop,
  info: noop,
  warn: noop,
  error: noop,
  fatal: noop,
}

// Behind a local proxy (Clash/Surge and friends) the raw WebSocket must be
// tunnelled explicitly: ws does not read HTTP_PROXY, unlike Node's fetch.
// Resolved lazily so .env loading order never matters.
let cachedAgent
function proxyAgent() {
  const url = process.env.WA_PROXY || process.env.HTTPS_PROXY || process.env.HTTP_PROXY
  if (!url) return undefined
  if (!cachedAgent) cachedAgent = new HttpsProxyAgent(url)
  return cachedAgent
}

const MEDIA_TYPES = new Set([
  'imageMessage',
  'videoMessage',
  'audioMessage',
  'documentMessage',
  'stickerMessage',
])

function numberFromJid(jid) {
  return jidNormalizedUser(jid || '').split('@')[0]
}

/**
 * One WhatsApp multi-device link.
 * Emits "event" with plain objects so the transport layer stays dumb.
 */
export class WaSession extends EventEmitter {
  constructor({ id, dir, store }) {
    super()
    this.id = id
    this.dir = dir
    this.store = store
    this.status = 'idle'
    this.qr = null
    this.pairingCode = null
    this.me = null
    this.sock = null
    this.retries = 0
    this.stopped = false
  }

  snapshot() {
    return {
      id: this.id,
      status: this.status,
      me: this.me,
      hasQr: Boolean(this.qr),
      pairingCode: this.pairingCode,
    }
  }

  async start() {
    if (this.sock) return this
    this.stopped = false
    this.status = 'connecting'
    await mkdir(this.dir, { recursive: true })

    const { state, saveCreds } = await useMultiFileAuthState(this.dir)
    let version
    try {
      ;({ version } = await fetchLatestWaWebVersion({}))
    } catch {
      // Offline or endpoint changed: let Baileys use its bundled version.
    }

    const sock = makeWASocket({
      ...(version ? { version } : {}),
      auth: {
        creds: state.creds,
        keys: makeCacheableSignalKeyStore(state.keys, silentLogger),
      },
      logger: silentLogger,
      ...(proxyAgent() ? { agent: proxyAgent(), fetchAgent: proxyAgent() } : {}),
      browser: Browsers.ubuntu('Chrome'),
      syncFullHistory: true,
      markOnlineOnConnect: false,
      printQRInTerminal: false,
      generateHighQualityLinkPreview: false,
      getMessage: async () => undefined,
    })

    this.sock = sock

    sock.ev.on('creds.update', saveCreds)

    sock.ev.on('connection.update', (update) => {
      const { connection, lastDisconnect, qr } = update

      if (qr) {
        this.qr = qr
        this.status = 'qr'
        this.emit('event', { type: 'qr', qr })
      }

      if (connection === 'open') {
        this.qr = null
        this.pairingCode = null
        this.retries = 0
        this.status = 'open'
        const user = sock.user
        this.me = user
          ? {
              id: user.id,
              name: user.name || user.verifiedName || numberFromJid(user.id),
              number: numberFromJid(user.id),
            }
          : null
        this.emit('event', { type: 'status', status: this.status, me: this.me })
      }

      if (connection === 'close') {
        const code = lastDisconnect?.error?.output?.statusCode
        this.qr = null
        this.sock = null

        if (code === DisconnectReason.loggedOut || this.stopped) {
          this.status = code === DisconnectReason.loggedOut ? 'logged_out' : 'stopped'
          this.me = null
          this.emit('event', { type: 'status', status: this.status, me: null })
          return
        }

        this.status = 'reconnecting'
        this.retries += 1
        this.emit('event', { type: 'status', status: this.status, me: this.me })
        const delay = Math.min(30_000, 2_000 * this.retries)
        setTimeout(() => {
          if (!this.stopped) this.start().catch((error) => this.fail(error))
        }, delay)
      }
    })

    sock.ev.on('messages.upsert', ({ messages, type }) => {
      for (const message of messages) {
        const record = this.toRecord(message)
        if (!record) continue
        if (this.store.append(record)) {
          this.emit('event', { type: 'message', message: record })
        }
      }
      if (type !== 'notify') this.emit('event', { type: 'sync', count: messages.length })
    })

    sock.ev.on('messaging-history.set', ({ chats, contacts, messages }) => {
      for (const contact of contacts || []) {
        const jid = jidNormalizedUser(contact.id)
        const name = contact.name || contact.verifiedName || contact.notify
        if (jid && name) this.store.setName(jid, name)
      }
      for (const chat of chats || []) {
        const jid = jidNormalizedUser(chat.id)
        if (jid && chat.name) this.store.setName(jid, chat.name)
      }
      let added = 0
      for (const message of messages || []) {
        const record = this.toRecord(message)
        if (record && this.store.append(record)) added += 1
      }
      if (added) this.emit('event', { type: 'history', count: added })
    })

    return this
  }

  fail(error) {
    this.status = 'error'
    this.emit('event', {
      type: 'status',
      status: 'error',
      message: String(error?.message || error),
    })
  }

  toRecord(message) {
    if (!message?.message) return null
    const content = normalizeMessageContent(message.message)
    if (!content) return null
    const type = getContentType(content)
    const chat = jidNormalizedUser(message.key?.remoteJid || '')
    if (!chat || !type) return null
    if (type === 'protocolMessage' || type === 'senderKeyDistributionMessage') return null

    const body =
      content.conversation ||
      content.extendedTextMessage?.text ||
      content.imageMessage?.caption ||
      content.videoMessage?.caption ||
      content.documentMessage?.caption ||
      ''

    const record = {
      id: message.key.id,
      chat,
      from: jidNormalizedUser(message.key.participant || message.key.remoteJid || ''),
      fromMe: Boolean(message.key.fromMe),
      ts: Number(message.messageTimestamp) * 1000 || Date.now(),
      type,
      text: body,
      media: MEDIA_TYPES.has(type) ? (content[type]?.mimetype || type) : null,
      pushName: message.pushName || null,
    }

    const name = this.store.name(chat) || record.pushName
    if (!record.fromMe && record.pushName) this.store.setName(chat, record.pushName)
    record.name = name || null
    return record
  }

  async pair(phone) {
    if (!this.sock) await this.start()
    const digits = String(phone).replace(/[^\d]/g, '')
    if (digits.length < 8) throw new Error('phone number looks too short')

    // requestPairingCode only works once the socket has started negotiating.
    const deadline = Date.now() + 20_000
    while (!this.qr && this.status !== 'open' && Date.now() < deadline) {
      await new Promise((resolve) => setTimeout(resolve, 250))
    }
    if (this.status === 'open') throw new Error('already linked')

    const code = await this.sock.requestPairingCode(digits)
    this.pairingCode = code
    this.emit('event', { type: 'pairing-code', code })
    return code
  }

  async send(to, text) {
    if (!this.sock || this.status !== 'open') throw new Error('not connected')
    const jid = String(to).includes('@')
      ? jidNormalizedUser(to)
      : `${String(to).replace(/[^\d]/g, '')}@s.whatsapp.net`
    const sent = await this.sock.sendMessage(jid, { text })
    const record = this.toRecord(sent)
    if (record && this.store.append(record)) {
      this.emit('event', { type: 'message', message: record })
    }
    return record
  }

  async logout() {
    this.stopped = true
    try {
      await this.sock?.logout()
    } finally {
      this.sock = null
      this.status = 'logged_out'
      this.me = null
      this.qr = null
      this.emit('event', { type: 'status', status: this.status, me: null })
    }
  }

  async stop() {
    this.stopped = true
    this.status = 'stopped'
    this.sock?.end(undefined)
    this.sock = null
  }
}
