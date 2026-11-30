import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { execFileSync } from 'node:child_process'
import { fileURLToPath, pathToFileURL } from 'node:url'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const frontRoot = path.resolve(__dirname, '..')
const svgPath = path.join(frontRoot, 'public', 'brand-icon.svg')
const iconsDir = path.join(frontRoot, 'public', 'icons')
const appFaviconPath = path.join(frontRoot, 'app', 'favicon.ico')
const publicFaviconPath = path.join(frontRoot, 'public', 'favicon.ico')

// 覆盖 Windows 100%/125%/150%/175%/200%/250% 全部任务栏与标题栏原生 DPI 尺寸，避免系统拉伸模糊
const PNG_SIZES = [16, 20, 24, 32, 40, 48, 64, 96, 128, 192, 256, 512]
const ICO_SIZES = [16, 20, 24, 32, 40, 48, 64, 96, 128, 256]

function findChromiumExecutable() {
  const candidates = [
    process.env.ZEQI_BROWSER_EXECUTABLE,
    path.join(process.env.ProgramFiles || 'C:\\Program Files', 'Google\\Chrome\\Application\\chrome.exe'),
    path.join(process.env['ProgramFiles(x86)'] || 'C:\\Program Files (x86)', 'Google\\Chrome\\Application\\chrome.exe'),
    path.join(process.env['ProgramFiles(x86)'] || 'C:\\Program Files (x86)', 'Microsoft\\Edge\\Application\\msedge.exe'),
    path.join(process.env.ProgramFiles || 'C:\\Program Files', 'Microsoft\\Edge\\Application\\msedge.exe'),
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
    '/usr/bin/google-chrome',
    '/usr/bin/chromium',
  ].filter(Boolean)

  for (const candidate of candidates) {
    if (fs.existsSync(candidate)) return candidate
  }
  throw new Error('未找到 Chrome/Edge 可执行文件用于光栅化图标')
}

/**
 * 按微软 Win32 标准编码 32bpp BGRA DIB 位图帧（用于 < 256px 尺寸，兼容所有 Windows Shell / LoadImageW / 托盘 API）。
 */
function encodeBmpDibEntry(size, rgbaBuffer) {
  const headerSize = 40
  const xorSize = size * size * 4
  const andRowStride = Math.ceil(size / 32) * 4
  const andSize = andRowStride * size

  const header = Buffer.alloc(headerSize)
  header.writeUInt32LE(headerSize, 0)         // biSize
  header.writeInt32LE(size, 4)                // biWidth
  header.writeInt32LE(size * 2, 8)            // biHeight (XOR + AND)
  header.writeUInt16LE(1, 12)                 // biPlanes
  header.writeUInt16LE(32, 14)                // biBitCount
  header.writeUInt32LE(0, 16)                 // biCompression = BI_RGB
  header.writeUInt32LE(xorSize + andSize, 20) // biSizeImage

  const xorBuf = Buffer.alloc(xorSize)
  const andBuf = Buffer.alloc(andSize)

  for (let y = 0; y < size; y++) {
    const dstY = size - 1 - y // BMP DIB 为自底向上存储
    for (let x = 0; x < size; x++) {
      const srcIdx = (y * size + x) * 4
      const dstIdx = (dstY * size + x) * 4
      const r = rgbaBuffer[srcIdx]
      const g = rgbaBuffer[srcIdx + 1]
      const b = rgbaBuffer[srcIdx + 2]
      const a = rgbaBuffer[srcIdx + 3]

      xorBuf[dstIdx] = b
      xorBuf[dstIdx + 1] = g
      xorBuf[dstIdx + 2] = r
      xorBuf[dstIdx + 3] = a

      if (a === 0) {
        const byteIdx = dstY * andRowStride + (x >> 3)
        andBuf[byteIdx] |= 0x80 >> (x & 7)
      }
    }
  }

  return Buffer.concat([header, xorBuf, andBuf])
}

function buildIcoBuffer(entries) {
  const count = entries.length
  const headerSize = 6
  const dirEntrySize = 16
  let offset = headerSize + count * dirEntrySize

  const header = Buffer.alloc(headerSize)
  header.writeUInt16LE(0, 0)
  header.writeUInt16LE(1, 2)
  header.writeUInt16LE(count, 4)

  const dirBuffers = []
  const dataBuffers = []

  for (const { size, payload } of entries) {
    const dir = Buffer.alloc(dirEntrySize)
    dir.writeUInt8(size >= 256 ? 0 : size, 0)
    dir.writeUInt8(size >= 256 ? 0 : size, 1)
    dir.writeUInt8(0, 2)
    dir.writeUInt8(0, 3)
    dir.writeUInt16LE(1, 4)
    dir.writeUInt16LE(32, 6)
    dir.writeUInt32LE(payload.length, 8)
    dir.writeUInt32LE(offset, 12)
    dirBuffers.push(dir)
    dataBuffers.push(payload)
    offset += payload.length
  }

  return Buffer.concat([header, ...dirBuffers, ...dataBuffers])
}

function main() {
  const browserExe = findChromiumExecutable()
  const svgContent = fs.readFileSync(svgPath, 'utf8')
  const svgBase64 = Buffer.from(svgContent, 'utf8').toString('base64')
  fs.mkdirSync(iconsDir, { recursive: true })

  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'zeqi-icon-gen-'))
  try {
    const htmlPath = path.join(tmpDir, 'render.html')
    const html = `<!doctype html>
<html>
<head><meta charset="utf-8"></head>
<body>
<pre id="out"></pre>
<script>
const sizes = ${JSON.stringify(PNG_SIZES)};
const icoSizes = new Set(${JSON.stringify(ICO_SIZES)});
const svgB64 = ${JSON.stringify(svgBase64)};
const svgRaw = atob(svgB64);

function renderSvgAt(px) {
  return new Promise((resolve, reject) => {
    const sizedSvg = svgRaw.replace('<svg ', '<svg width="' + px + '" height="' + px + '" ');
    const img = new Image();
    img.onload = () => resolve(img);
    img.onerror = (e) => reject(e);
    img.src = 'data:image/svg+xml;base64,' + btoa(sizedSvg);
  });
}

function bytesToBase64(bytes) {
  let bin = '';
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    bin += String.fromCharCode.apply(null, bytes.subarray(i, i + chunk));
  }
  return btoa(bin);
}

(async () => {
  const result = {};
  for (const size of sizes) {
    // 4x 超采样再高质量下采样，确保 16~64px 小图标边缘极度锐利
    const renderSize = size <= 128 ? size * 4 : size;
    const img = await renderSvgAt(renderSize);
    const canvas = document.createElement('canvas');
    canvas.width = size;
    canvas.height = size;
    const ctx = canvas.getContext('2d');
    ctx.clearRect(0, 0, size, size);
    ctx.imageSmoothingEnabled = true;
    ctx.imageSmoothingQuality = 'high';
    ctx.drawImage(img, 0, 0, size, size);

    const item = { png: canvas.toDataURL('image/png') };
    if (icoSizes.has(size) && size < 256) {
      item.rgba = bytesToBase64(ctx.getImageData(0, 0, size, size).data);
    }
    result[String(size)] = item;
  }
  document.getElementById('out').textContent = JSON.stringify(result);
})();
</script>
</body>
</html>`
    fs.writeFileSync(htmlPath, html, 'utf8')
    const htmlUrl = pathToFileURL(htmlPath).href
    const userDataDir = path.join(tmpDir, 'profile')

    const dom = execFileSync(
      browserExe,
      [
        '--headless=new',
        '--disable-gpu',
        '--no-sandbox',
        '--no-first-run',
        '--no-default-browser-check',
        '--virtual-time-budget=8000',
        `--user-data-dir=${userDataDir}`,
        '--dump-dom',
        htmlUrl,
      ],
      { encoding: 'utf8', maxBuffer: 40 * 1024 * 1024, timeout: 45000 }
    )

    const match = dom.match(/<pre id="out">([\s\S]*?)<\/pre>/)
    if (!match || !match[1].trim()) {
      throw new Error('未能从无头浏览器提取 Canvas PNG 数据')
    }
    const dataMap = JSON.parse(match[1])

    const pngMap = new Map()
    const rgbaMap = new Map()
    for (const size of PNG_SIZES) {
      const item = dataMap[String(size)]
      if (!item || !item.png || !item.png.startsWith('data:image/png;base64,')) {
        throw new Error(`尺寸 ${size} 生成失败`)
      }
      const buf = Buffer.from(item.png.slice('data:image/png;base64,'.length), 'base64')
      const w = buf.readUInt32BE(16)
      const h = buf.readUInt32BE(20)
      if (w !== size || h !== size || buf.length < 400) {
        throw new Error(`图标校验失败: 期望 ${size}x${size}，实际 ${w}x${h} (${buf.length} bytes)`)
      }
      const outPath = path.join(iconsDir, `icon-${size}.png`)
      fs.writeFileSync(outPath, buf)
      pngMap.set(size, buf)
      if (item.rgba) {
        rgbaMap.set(size, Buffer.from(item.rgba, 'base64'))
      }
      console.log(`✓ 生成 ${path.relative(frontRoot, outPath)} (${w}x${h}, ${buf.length} bytes)`)
    }

    const icoEntries = ICO_SIZES.map((size) => ({
      size,
      payload: size < 256 ? encodeBmpDibEntry(size, rgbaMap.get(size)) : pngMap.get(size),
    }))
    const icoBuffer = buildIcoBuffer(icoEntries)
    fs.writeFileSync(appFaviconPath, icoBuffer)
    fs.writeFileSync(publicFaviconPath, icoBuffer)
    console.log(`✓ 生成 10 尺寸 Win32 标准 favicon.ico (${ICO_SIZES.join('/')}, ${icoBuffer.length} bytes)`)
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true })
  }
}

main()
