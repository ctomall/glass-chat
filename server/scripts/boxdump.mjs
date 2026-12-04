import puppeteer from 'puppeteer'

const [, , url, token] = process.argv
const browser = await puppeteer.launch({ args: ['--no-sandbox'] })
try {
  const page = await browser.newPage()
  await page.setViewport({ width: 390, height: 844, deviceScaleFactor: 2 })
  await page.goto(`${url}?token=${token}`, { waitUntil: 'domcontentloaded' })
  await page.waitForSelector('#screen-pair', { visible: true, timeout: 15000 })
  await new Promise((resolve) => setTimeout(resolve, 800))
  const boxes = await page.evaluate(() => {
    const out = []
    for (const id of ['screen-pair', 'pair-code-card', 'diag-card', 'qr-card']) {
      const el = document.getElementById(id)
      if (!el) { out.push(`${id}: missing`); continue }
      const rect = el.getBoundingClientRect()
      const style = getComputedStyle(el)
      out.push(`${id}: ${Math.round(rect.width)}x${Math.round(rect.height)} display=${style.display} vis=${style.visibility} opacity=${style.opacity} overflow=${style.overflow}`)
    }
    const details = [...document.querySelectorAll('details')]
    details.forEach((el, i) => {
      const rect = el.getBoundingClientRect()
      const summary = el.querySelector('summary')
      const srect = summary ? summary.getBoundingClientRect() : null
      out.push(`details[${i}] id=${el.id}: ${Math.round(rect.width)}x${Math.round(rect.height)} summary=${srect ? `${Math.round(srect.width)}x${Math.round(srect.height)}` : 'none'}`)
    })
    return out
  })
  console.log(boxes.join('\n'))
} finally {
  await browser.close()
}
