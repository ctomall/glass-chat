// AI helpers for the chat UI. Talks to any OpenAI-compatible endpoint; when
// no key is configured it degrades to local, deterministic heuristics so the
// buttons still do something useful offline.

const BASE = (process.env.AI_BASE_URL || '').replace(/\/+$/, '')
const KEY = process.env.AI_API_KEY || ''
const MODEL = process.env.AI_MODEL || 'deepseek-chat'

export const aiEnabled = Boolean(BASE && KEY)

export function aiStatus() {
  return { enabled: aiEnabled, model: aiEnabled ? MODEL : null }
}

function transcript(messages, limit = 30) {
  return messages
    .slice(-limit)
    .map((m) => `${m.fromMe ? '我' : m.name || m.from.split('@')[0]}：${m.text || `[${m.type}]`}`)
    .join('\n')
}

async function complete(messages, { maxTokens = 500, temperature = 0.4 } = {}) {
  const res = await fetch(`${BASE}/chat/completions`, {
    method: 'POST',
    headers: {
      'content-type': 'application/json',
      authorization: `Bearer ${KEY}`,
    },
    body: JSON.stringify({ model: MODEL, messages, max_tokens: maxTokens, temperature }),
  })
  if (!res.ok) {
    const body = await res.text().catch(() => '')
    throw new Error(`AI ${res.status}: ${body.slice(0, 200)}`)
  }
  const data = await res.json()
  const text = data?.choices?.[0]?.message?.content
  if (!text) throw new Error('AI 返回为空')
  return text.trim()
}

function localSummary(messages) {
  const recent = messages.slice(-8)
  const people = new Set(recent.filter((m) => !m.fromMe).map((m) => m.name || m.from.split('@')[0]))
  const last = recent[recent.length - 1]
  const lines = [
    `最近 ${recent.length} 条消息${people.size ? `，对方是 ${[...people].join('、')}` : ''}。`,
    last ? `最后一条：${(last.text || `[${last.type}]`).slice(0, 60)}` : '',
    '（本地摘要：配置 AI_API_KEY 后可用模型生成要点）',
  ]
  return lines.filter(Boolean).join('\n')
}

function localReplies(messages) {
  const last = messages[messages.length - 1]
  const text = last?.text || ''
  if (/[?？吗呢]/.test(text)) return ['我看下，稍等', '好的，没问题', '现在方便细说吗']
  if (/谢谢|感谢/.test(text)) return ['客气啦', '小事', '随时找我']
  return ['收到', '好，我安排一下', '晚点细聊']
}

export async function summarize(messages) {
  if (!aiEnabled) return { text: localSummary(messages), engine: 'local' }
  const text = await complete(
    [
      { role: 'system', content: '你是聊天助手。用简体中文总结这段对话，输出 3-5 条要点，每条一行，不加标题，不要编造未出现的信息。' },
      { role: 'user', content: transcript(messages) },
    ],
    { maxTokens: 400, temperature: 0.3 },
  )
  return { text, engine: MODEL }
}

export async function suggestReplies(messages) {
  if (!aiEnabled) return { replies: localReplies(messages), engine: 'local' }
  const text = await complete(
    [
      {
        role: 'system',
        content:
          '你是聊天助手。根据对话给出 3 条以“我”的身份发送的简体中文回复，每条不超过 14 个字，语气自然。只输出 JSON 字符串数组，例如 ["好的","稍等","我看下"]，不要其他文字。',
      },
      { role: 'user', content: transcript(messages) },
    ],
    { maxTokens: 200, temperature: 0.7 },
  )
  let replies = []
  try {
    const start = text.indexOf('[')
    const end = text.lastIndexOf(']')
    replies = JSON.parse(text.slice(start, end + 1))
  } catch {
    replies = text.split('\n').map((line) => line.replace(/^[-*\d.\s"]+|["]+$/g, '').trim()).filter(Boolean)
  }
  replies = replies.filter((item) => typeof item === 'string' && item.length > 0).slice(0, 3)
  if (!replies.length) replies = localReplies(messages)
  return { replies, engine: MODEL }
}

export async function translate(text, to = '中文') {
  if (!text) throw new Error('没有可翻译的内容')
  if (!aiEnabled) throw new Error('未配置 AI，无法翻译')
  const out = await complete(
    [
      { role: 'system', content: `把用户发来的消息翻译成${to}，只输出译文，不要解释。` },
      { role: 'user', content: text },
    ],
    { maxTokens: 400, temperature: 0.2 },
  )
  return { text: out, engine: MODEL }
}
