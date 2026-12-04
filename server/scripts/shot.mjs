// Render one or more states of the web client through CDP.
// usage: node scripts/shot.mjs <url> <out.png> [w] [h] [scale] [waitMs] [js] [afterJsMs]
import { spawn } from 'node:child_process'
import { readFileSync, writeFileSync } from 'node:fs'
import WebSocket from 'ws'

const [
  url,
  out,
  width = '390',
  height = '844',
  scale = '2',
  wait = '4000',
  preJsArg = '',
  afterJs = '0',
] = process.argv.slice(2)

// Passing JS with quotes through PowerShell mangles them; allow "@path" instead.
const preJs = preJsArg.startsWith('@') ? readFileSync(preJsArg.slice(1), 'utf8') : preJsArg

if (!url || !out) {
  console.error('usage: node scripts/shot.mjs <url> <out.png> [w] [h] [scale] [wait] [js] [afterMs]')
  process.exit(1)
}

const EDGE = 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe'
const PORT = 9300 + Math.floor(Math.random() * 600)
const PROFILE = 'F:/ai-ctomall/.qa/profiles/' + Date.now() + '-' + Math.random().toString(36).slice(2, 8)
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

const child = spawn(
  EDGE,
  [
    '--headless=new',
    '--disable-gpu',
    '--hide-scrollbars',
    `--remote-debugging-port=${PORT}`,
    '--user-data-dir=' + PROFILE,
    '--no-first-run',
    '--no-default-browser-check',
    '--disk-cache-size=1',
    'about:blank',
  ],
  { stdio: 'ignore' },
)

async function targets() {
  for (let i = 0; i < 40; i += 1) {
    try {
      const res = await fetch(`http://127.0.0.1:${PORT}/json`)
      if (res.ok) return res.json()
    } catch {
      // still booting
    }
    await sleep(250)
  }
  throw new Error('devtools endpoint never came up')
}

const list = await targets()
const page = list.find((item) => item.type === 'page')
const ws = new WebSocket(page.webSocketDebuggerUrl)

let seq = 0
const pending = new Map()
ws.on('message', (raw) => {
  const message = JSON.parse(raw)
  if (message.id && pending.has(message.id)) {
    const { resolve, reject } = pending.get(message.id)
    pending.delete(message.id)
    message.error ? reject(new Error(message.error.message)) : resolve(message.result)
  }
})

await new Promise((resolve, reject) => {
  ws.on('open', resolve)
  ws.on('error', reject)
})

function send(method, params = {}) {
  return new Promise((resolve, reject) => {
    const id = ++seq
    pending.set(id, { resolve, reject })
    ws.send(JSON.stringify({ id, method, params }))
  })
}

await send('Page.enable')
await send('Runtime.enable')
await send('Emulation.setDeviceMetricsOverride', {
  width: Number(width),
  height: Number(height),
  deviceScaleFactor: Number(scale),
  mobile: true,
})
await send('Emulation.setTouchEmulationEnabled', { enabled: true, maxTouchPoints: 5 })
await send('Page.navigate', { url })
await sleep(Number(wait))

if (preJs) {
  const result = await send('Runtime.evaluate', {
    expression: preJs,
    awaitPromise: true,
    returnByValue: true,
  })
  if (result.exceptionDetails) console.log('eval error:', result.exceptionDetails.text)
  await sleep(Number(afterJs) || 1200)
}

const metrics = await send('Runtime.evaluate', {
  expression:
    'JSON.stringify({w: innerWidth, h: innerHeight, sw: document.documentElement.scrollWidth})',
  returnByValue: true,
})
console.log('viewport:', metrics.result.value)

const shot = await send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: false })
writeFileSync(out, Buffer.from(shot.data, 'base64'))
console.log('saved:', out)

ws.close()
child.kill()
process.exit(0)
