import { appendFileSync, existsSync, mkdirSync, readFileSync } from 'node:fs'
import path from 'node:path'

const MAX_MESSAGES = 20_000

/**
 * Append-only JSONL message log + in-memory chat index.
 * Personal use: one process, synchronous writes, no database.
 */
export class Store {
  constructor(dir) {
    this.dir = dir
    this.file = path.join(dir, 'messages.jsonl')
    this.messages = []
    this.ids = new Set()
    this.chats = new Map()
    this.names = new Map()
    mkdirSync(dir, { recursive: true })
  }

  load() {
    if (!existsSync(this.file)) return
    const lines = readFileSync(this.file, 'utf8').split('\n')
    for (const line of lines) {
      if (!line.trim()) continue
      try {
        this.index(JSON.parse(line))
      } catch {
        // A truncated last line after a crash: ignore it.
      }
    }
  }

  index(record) {
    if (!record?.id || this.ids.has(record.id)) return false
    this.ids.add(record.id)
    this.messages.push(record)
    const chat = this.chats.get(record.chat) || {
      jid: record.chat,
      name: null,
      lastAt: 0,
      lastText: '',
      count: 0,
    }
    chat.lastAt = Math.max(chat.lastAt, record.ts)
    chat.lastText = record.text || (record.media ? `[${record.type}]` : '')
    chat.count += 1
    if (!record.fromMe && record.pushName) this.names.set(record.chat, record.pushName)
    if (this.names.has(record.chat)) chat.name = this.names.get(record.chat)
    this.chats.set(record.chat, chat)
    return true
  }

  append(record) {
    if (!record?.id || this.ids.has(record.id)) return false
    this.index(record)
    appendFileSync(this.file, `${JSON.stringify(record)}\n`)
    if (this.messages.length > MAX_MESSAGES) {
      const overflow = this.messages.length - MAX_MESSAGES
      for (const dropped of this.messages.splice(0, overflow)) this.ids.delete(dropped.id)
    }
    return true
  }

  setName(jid, name) {
    if (!jid || !name) return
    this.names.set(jid, name)
    const chat = this.chats.get(jid)
    if (chat) chat.name = name
  }

  name(jid) {
    return this.names.get(jid) || null
  }

  chatList() {
    return [...this.chats.values()].sort((a, b) => b.lastAt - a.lastAt)
  }

  messageList(chat, limit = 200) {
    const out = []
    for (let i = this.messages.length - 1; i >= 0 && out.length < limit; i -= 1) {
      if (this.messages[i].chat === chat) out.push(this.messages[i])
    }
    return out.reverse()
  }

  recent(limit = 100) {
    return this.messages.slice(-limit)
  }
}
