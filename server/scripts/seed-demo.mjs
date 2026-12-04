// Seed a demo session (data/demo) so the chat UI can be previewed without
// linking a real account. Never writes to a real session directory.
import { mkdirSync, writeFileSync } from 'node:fs'
import path from 'node:path'

const dir = path.resolve('data/demo')
mkdirSync(dir, { recursive: true })

const now = Date.now()
const min = 60_000

const rows = [
  // 阿哲
  ['8613912345678@s.whatsapp.net', '阿哲', false, '周五的票买好了', 62 * min, '8613912345678@s.whatsapp.net'],
  ['8613912345678@s.whatsapp.net', '阿哲', true, '几点场？', 60 * min, '8613800138000@s.whatsapp.net'],
  ['8613912345678@s.whatsapp.net', '阿哲', false, '19:40，万达 6 号厅', 59 * min, '8613912345678@s.whatsapp.net'],
  ['8613912345678@s.whatsapp.net', '阿哲', false, '取票码我发你了', 58 * min, '8613912345678@s.whatsapp.net'],
  ['8613912345678@s.whatsapp.net', '阿哲', true, '行，我提前半小时到', 57 * min, '8613800138000@s.whatsapp.net'],
  // 妈妈
  ['8613700112233@s.whatsapp.net', '妈妈', false, '菜买了没', 3 * 60 * min, '8613700112233@s.whatsapp.net'],
  ['8613700112233@s.whatsapp.net', '妈妈', true, '买了，晚上带回去', 3 * 60 * min - 4 * min, '8613800138000@s.whatsapp.net'],
  ['8613700112233@s.whatsapp.net', '妈妈', false, '别买太多，冰箱放不下', 3 * 60 * min - 5 * min, '8613700112233@s.whatsapp.net'],
  // 设计组
  [
    '120363000000000000@g.us',
    '设计组',
    false,
    '@所有人 明天评审改到下午三点，会议室换到 5 楼',
    26 * 60 * min,
    '8613900001111@s.whatsapp.net',
  ],
  [
    '120363000000000000@g.us',
    '设计组',
    false,
    '收到，我把稿子再顺一遍',
    25 * 60 * min,
    '8613900002222@s.whatsapp.net',
  ],
]

const lines = rows
  .map(([chat, name, fromMe, text, ago, from], index) => {
    const ts = now - ago
    return JSON.stringify({
      id: `DEMO${String(index).padStart(4, '0')}`,
      chat,
      from,
      fromMe,
      ts,
      type: 'conversation',
      text,
      media: null,
      pushName: name,
      name,
    })
  })
  .join('\n')

writeFileSync(path.join(dir, 'messages.jsonl'), `${lines}\n`)
console.log(`seeded ${rows.length} messages into ${dir}`)
