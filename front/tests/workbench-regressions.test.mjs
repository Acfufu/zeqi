import assert from 'node:assert/strict'
import { stat } from 'node:fs/promises'
import { createRequire } from 'node:module'
import path from 'node:path'
import { after, before, describe, test } from 'node:test'
import { fileURLToPath } from 'node:url'

const chromiumPath = process.env.ZEQI_TEST_CHROMIUM
const staticRoot = fileURLToPath(new URL('../../src/main/resources/dist', import.meta.url))
const origin = 'http://zeqi.test'

// Requires a copied frontend build and the existing Gradle Patchright driver.
describe('Workbench regressions in the embedded frontend', {
  skip: !chromiumPath && 'Set ZEQI_TEST_CHROMIUM to a local Chromium executable',
}, () => {
  let browser

  before(async () => {
    await stat(path.join(staticRoot, 'index.html'))
    const require = createRequire(import.meta.url)
    const { chromium } = require('../../build/patchright-driver/package')
    browser = await chromium.launch({ executablePath: chromiumPath, headless: true })
  })

  after(async () => {
    await browser?.close()
  })

  async function openPage(t, routePath, api) {
    const context = await browser.newContext()
    t.after(() => context.close())
    await context.route('**/*', async (route) => {
      const request = route.request()
      const url = new URL(request.url())
      if (url.origin !== origin) return route.abort()
      if (url.pathname.startsWith('/api/')) {
        if (url.pathname.endsWith('/stream')) return route.fulfill({ status: 204 })
        if (url.pathname === '/api/config/disclaimer') {
          return route.fulfill({ json: { success: true, data: { accepted: true } } })
        }
        return route.fulfill({ json: await api(url.pathname, request) ?? { success: true, items: [], tasks: [] } })
      }

      const name = url.pathname === '/' ? '/index.html'
        : path.extname(url.pathname) ? url.pathname : `${url.pathname}.html`
      const filename = path.resolve(staticRoot, `.${name}`)
      if (!filename.startsWith(staticRoot + path.sep)) return route.abort()
      const file = await stat(filename).catch(() => null)
      return file?.isFile() ? route.fulfill({ path: filename }) : route.fulfill({ status: 404 })
    })
    const page = await context.newPage()
    page.setDefaultTimeout(10_000)
    await page.goto(origin + routePath)
    return page
  }

  function resumeApi(aiConfigured) {
    const local = {
      id: 1, title: '本地测试母版', active: true, resumeKind: 'MASTER',
      fileExt: 'md', fileSize: 1024, maskedCount: 0, structuredMarkdownLength: 12,
    }
    const online = { id: 2, title: '平台测试简历', resumeKind: 'MASTER', fileExt: 'md', platformSyncSource: 'boss' }
    return (endpoint) => {
      if (endpoint === '/api/resumes') {
        return { success: true, resumes: [local, online], activeResumeId: 1, aiConfigured }
      }
      if (endpoint === '/api/resumes/1') {
        return { success: true, resume: local, sanitizedText: '用于回归测试的简历正文' }
      }
      return { success: false }
    }
  }

  test('both 0-Key resume actions explicitly disable AI', async (t) => {
    const page = await openPage(t, '/resumes', resumeApi(false))
    const [compare] = await Promise.all([
      page.waitForRequest((request) => request.url().endsWith('/api/resumes/compare-online')),
      page.getByRole('button', { name: '开始一致性体检（0-Key）', exact: true }).click(),
    ])
    assert.equal(compare.postDataJSON().useAi, false)

    await page.getByRole('tab', { name: 'HR 首屏「个人优势」' }).click()
    const [advantage] = await Promise.all([
      page.waitForRequest((request) => request.url().endsWith('/api/resumes/1/optimize-advantage')),
      page.getByRole('button', { name: '诊断并生成个人优势（0-Key）', exact: true }).click(),
    ])
    assert.equal(advantage.postDataJSON().useAi, false)
  })

  test('holding Enter only opens the AI confirmation', async (t) => {
    const page = await openPage(t, '/resumes', resumeApi(true))
    await page.getByRole('button', { name: '开始一致性体检（AI 增强）', exact: true }).focus()
    await page.keyboard.down('Enter')
    const dialog = page.getByRole('dialog', { name: '确认发起 AI 简历一致性体检？' })
    await dialog.waitFor()
    assert.equal(await dialog.getByRole('button', { name: '取消', exact: true })
      .evaluate((button) => document.activeElement === button), true)
    await page.keyboard.down('Enter')
    await page.keyboard.up('Enter')
    assert.equal(await dialog.isVisible(), true)

    const [request] = await Promise.all([
      page.waitForRequest((incoming) => incoming.url().endsWith('/api/resumes/compare-online')),
      dialog.getByRole('button', { name: '确认体检', exact: true }).click(),
    ])
    assert.equal(request.postDataJSON().useAi, true)
  })

  function collectionApi({ platform = 'boss', removed = false, beforeWeightSave, beforeBindingsResponse } = {}) {
    const tracks = ['数据方向', '运营方向', '研究方向'].map((name, index) => ({
      id: index + 1, name, enabled: true, isDefault: index === 0, colorTag: 'celadon',
      priority: 100, quotaWeight: 1, platforms: index < 2 ? [platform] : [], searchKeywords: [name],
      matchedJobCount: 0, sGradeCount: 0, aGradeCount: 0,
    }))
    let bound = tracks.slice(0, 2)
    const expectations = removed ? [{
      id: 1, platform, expectId: 'removed-test', expectLabel: '数据方向',
      enabled: false, removedOnPlatform: true, trackId: 1,
    }] : []
    return async (endpoint, request) => {
      if (endpoint === `/api/${platform}/config`) return { success: true, config: { enableKeywordSearch: 1 }, options: {} }
      if (endpoint === `/api/tracks/platform/${platform}`) return { success: true, tracks, boundTracks: bound }
      if (endpoint === `/api/platforms/${platform}/expectations`) {
        return { success: true, supported: true, expectations }
      }
      if (endpoint === `/api/tracks/platform/${platform}/bindings`) {
        const { trackIds } = request.postDataJSON()
        bound = tracks.filter((track) => trackIds.includes(track.id))
        const snapshot = structuredClone({ success: true, tracks, boundTracks: bound })
        await beforeBindingsResponse?.()
        return snapshot
      }
      if (endpoint === '/api/tracks/1' && request.method() === 'PUT') {
        await beforeWeightSave?.()
        tracks[0].quotaWeight = request.postDataJSON().quotaWeight
        return { success: true, track: tracks[0] }
      }
    }
  }

  const openQuota = (page) => page.getByRole('button', { name: '分配比重', exact: true }).click()
  const weight = (page, pressed) => page.getByRole('button', { name: '设置 数据方向 的采集比重为 3 倍', pressed })

  async function saveWeight(page) {
    const [response] = await Promise.all([
      page.waitForResponse((result) => result.url().endsWith('/api/tracks/1') && result.request().method() === 'PUT'),
      weight(page, false).click(),
    ])
    assert.equal((await response.json()).track.quotaWeight, 3)
  }

  test('the BOSS quota selection survives leaving and reopening configuration', async (t) => {
    const page = await openPage(t, '/boss?tab=config', collectionApi())
    await openQuota(page)
    await saveWeight(page)
    await page.getByRole('tab', { name: '岗位列表', exact: true }).click()
    await page.getByRole('tab', { name: '平台配置', exact: true }).click()
    await openQuota(page)
    await weight(page, true).waitFor()
  })

  test('a removed platform expectation keeps editable keyword collection controls', async (t) => {
    const page = await openPage(t, '/boss?tab=config', collectionApi({ removed: true }))
    await page.getByText(/已在Boss直聘删除/).waitFor()
    await page.getByRole('switch', { name: '启用或停用 数据方向 采集', checked: true }).waitFor()
    await openQuota(page)
    await saveWeight(page)
    await weight(page, true).waitFor()
  })

  test('a late bindings response cannot roll back a confirmed quota weight', async (t) => {
    let finishWeight
    let finishBindings
    let reportBindingsRead
    const weightCanFinish = new Promise((resolve) => { finishWeight = resolve })
    const bindingsCanFinish = new Promise((resolve) => { finishBindings = resolve })
    const bindingsRead = new Promise((resolve) => { reportBindingsRead = resolve })
    t.after(() => { finishWeight(); finishBindings() })

    const page = await openPage(t, '/liepin?tab=config', collectionApi({
      platform: 'liepin',
      beforeWeightSave: () => weightCanFinish,
      beforeBindingsResponse: () => {
        reportBindingsRead()
        return bindingsCanFinish
      },
    }))
    await openQuota(page)
    await Promise.all([
      page.waitForRequest((request) => request.url().endsWith('/api/tracks/1')),
      weight(page, false).click(),
    ])
    await page.getByRole('tab', { name: '岗位列表', exact: true }).click()
    await page.getByRole('tab', { name: '平台配置', exact: true }).click()
    await page.getByRole('button', { name: /1 个未启用方向/ }).click()
    await page.getByRole('switch', { name: '启用或停用 研究方向 采集', checked: false }).click()
    await bindingsRead

    const weightSaved = page.waitForResponse((response) => response.url().endsWith('/api/tracks/1'))
    finishWeight()
    await weightSaved
    await openQuota(page)
    await weight(page, true).waitFor()
    finishBindings()
    await page.getByRole('switch', { name: '启用或停用 研究方向 采集', checked: true }).waitFor()
    await weight(page, true).waitFor()
  })
})
