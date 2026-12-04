import net from 'node:net'
import { makeWASocket, useMultiFileAuthState, fetchLatestWaWebVersion, DisconnectReason } from 'baileys'

const target = process.argv[2] || 'baileys'
const timeout = Number(process.argv[3] || 25_000)

const logger = {
  level: 'debug',
  child: () => logger,
  trace: (...args) => console.log('[trace]', ...args),
  debug: (...args) => console.log('[debug]', ...args),
  info: (...args) => console.log('[info]', ...args),
  warn: (...args) => console.log('[warn]', ...args),
  error: (...args) => console.log('[error]', ...args),
  fatal: (...args) => console.log('[fatal]', ...args),
}

function tcpProbe(host, port) {
  return new Promise((resolve) => {
    const socket = net.connect({ host, port })
    const timer = setTimeout(() => {
      socket.destroy()
      resolve(`timeout after 5s`)
    }, 5000)
    socket.on('connect', () => {
      clearTimeout(timer)
      socket.destroy()
      resolve('tcp ok')
    })
    socket.on('error', (error) => {
      clearTimeout(timer)
      resolve(`tcp error: ${error.code}`)
    })
  })
}

console.log('tcp web.whatsapp.com:443 ->', await tcpProbe('web.whatsapp.com', 443))
console.log('tcp g.whatsapp.net:443  ->', await tcpProbe('g.whatsapp.net', 443))

if (target === 'tcp') process.exit(0)

let version
try {
  ;({ version } = await fetchLatestWaWebVersion({}))
  console.log('wa version:', version)
} catch (error) {
  console.log('version fetch failed:', error.message)
}

const { state, saveCreds } = await useMultiFileAuthState('./data/probe-auth')
const sock = makeWASocket({
  ...(version ? { version } : {}),
  auth: { creds: state.creds, keys: state.keys },
  logger,
  printQRInTerminal: false,
})
sock.ev.on('creds.update', saveCreds)

const done = (reason) => {
  console.log('RESULT:', reason)
  try {
    sock.end(undefined)
  } catch {}
  process.exit(0)
}

sock.ev.on('connection.update', (update) => {
  console.log('update:', JSON.stringify({ ...update, qr: update.qr ? '<qr>' : undefined }))
  if (update.qr) done('qr received')
  if (update.connection === 'close') {
    done(`closed: ${update.lastDisconnect?.error?.message || update.lastDisconnect?.error}`)
  }
})

setTimeout(() => done('timeout'), timeout)
