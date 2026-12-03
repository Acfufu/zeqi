const path = require('node:path')

async function main() {
  const [driverPath, executablePath] = process.argv.slice(2)
  const { chromium } = require(path.resolve(driverPath))
  const browser = await chromium.launch({
    executablePath: path.resolve(executablePath),
    headless: true,
    timeout: 20_000,
    args: ['--disable-background-networking'],
  })
  try {
    const page = await browser.newPage()
    await page.goto('data:text/html,<title>ZeQi</title>')
    if (await page.evaluate(() => navigator.webdriver) !== false) {
      throw new Error('内置 Chromium 与 Patchright 的兼容性验证失败')
    }
    await page.goto('chrome://credits/', { timeout: 10_000 })
    if (!(await page.locator('body').innerText({ timeout: 5_000 })).trim()) {
      throw new Error('内置 Chromium 缺少第三方组件许可页')
    }
    try {
      await page.goto('chrome://terms/', { timeout: 10_000 })
      const terms = await page.locator('body').innerText({ timeout: 5_000 })
      // Chromium 的开源构建会在同一内部地址显示上游的空白占位文本。
      if (terms.replace(/\s+/g, ' ').trim() !==
          'This Space Intentionally Blank In official builds this space will show the terms of service.' ||
          await page.locator('a, iframe, script').count() > 0) {
        throw new Error('浏览器包含 chrome://terms 附加内容，禁止打包')
      }
    } catch (error) {
      if (!String(error).includes('net::ERR_INVALID_URL')) throw error
    }
    console.log(`Chromium ${browser.version()} · 许可页面与 Patchright 校验通过`)
  } finally {
    await browser.close()
  }
}

main().catch((error) => {
  console.error(error.message)
  process.exitCode = 1
})
