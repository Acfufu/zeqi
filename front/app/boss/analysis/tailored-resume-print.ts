/**
 * R3：将岗位定制版简历 Markdown 安全渲染为纯净 A4 打印页并拉起浏览器打印 / 另存为 PDF。
 * 零第三方依赖，所有文本严格 HTML 转义，防止 XSS 注入。
 */

function escapeHtml(raw: string): string {
  return raw
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;")
}

function renderInlineMarkdown(raw: string): string {
  let s = escapeHtml(raw)
  s = s.replace(/`([^`]+)`/g, "<code>$1</code>")
  s = s.replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>")
  s = s.replace(/\[待补充真实数据([^\]]*)\]/g, '<span class="placeholder">[待补充真实数据$1]</span>')
  return s
}

function markdownToCleanPrintHtml(markdown: string): string {
  const lines = markdown.replace(/\r\n/g, "\n").split("\n")
  const out: string[] = []
  let inList = false

  const closeList = () => {
    if (inList) {
      out.push("</ul>")
      inList = false
    }
  }

  for (const rawLine of lines) {
    const trimmed = rawLine.trim()
    if (!trimmed) {
      closeList()
      continue
    }
    if (/^---+$/.test(trimmed)) {
      closeList()
      out.push("<hr />")
      continue
    }
    if (trimmed.startsWith("# ")) {
      closeList()
      out.push(`<h1>${renderInlineMarkdown(trimmed.slice(2).trim())}</h1>`)
      continue
    }
    if (trimmed.startsWith("## ")) {
      closeList()
      out.push(`<h2>${renderInlineMarkdown(trimmed.slice(3).trim())}</h2>`)
      continue
    }
    if (trimmed.startsWith("### ")) {
      closeList()
      out.push(`<h3>${renderInlineMarkdown(trimmed.slice(4).trim())}</h3>`)
      continue
    }
    if (trimmed.startsWith("> ")) {
      closeList()
      out.push(`<blockquote>${renderInlineMarkdown(trimmed.slice(2).trim())}</blockquote>`)
      continue
    }
    if (/^[-*•]\s+/.test(trimmed)) {
      if (!inList) {
        out.push("<ul>")
        inList = true
      }
      out.push(`<li>${renderInlineMarkdown(trimmed.replace(/^[-*•]\s+/, ""))}</li>`)
      continue
    }
    closeList()
    out.push(`<p>${renderInlineMarkdown(trimmed)}</p>`)
  }
  closeList()
  return out.join("\n")
}

function buildPrintHtml(docTitle: string, markdown: string): string {
  const safeTitle = escapeHtml(docTitle || "岗位定制版简历")
  const bodyHtml = markdownToCleanPrintHtml(markdown)

  return `<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="UTF-8" />
  <title>${safeTitle}</title>
  <style>
    @page { size: A4; margin: 14mm 15mm; }
    * { box-sizing: border-box; }
    body {
      margin: 0;
      padding: 24px 32px;
      font-family: "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", "Noto Sans CJK SC", system-ui, -apple-system, sans-serif;
      color: #182230;
      background: #ffffff;
      font-size: 13px;
      line-height: 1.68;
    }
    .page { max-width: 780px; margin: 0 auto; }
    h1 {
      font-size: 20px;
      margin: 0 0 8px 0;
      color: #0f172a;
      letter-spacing: 0.02em;
    }
    h2 {
      font-size: 14.5px;
      margin: 18px 0 8px 0;
      padding-bottom: 4px;
      border-bottom: 1.5px solid #2b6f66;
      color: #164e47;
      page-break-after: avoid;
    }
    h3 {
      font-size: 13.5px;
      margin: 12px 0 4px 0;
      color: #0f172a;
      page-break-after: avoid;
    }
    blockquote {
      margin: 0 0 12px 0;
      padding: 8px 12px;
      border-left: 3px solid #2b6f66;
      background: #f8fafc;
      color: #475569;
      font-size: 12px;
    }
    p { margin: 6px 0; }
    ul { margin: 4px 0 8px 0; padding-left: 18px; }
    li { margin: 3px 0; }
    hr { border: none; border-top: 1px dashed #cbd5e1; margin: 18px 0; }
    code {
      font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
      background: #f1f5f9;
      padding: 1px 4px;
      border-radius: 3px;
      font-size: 12px;
    }
    .placeholder {
      background: #fef3c7;
      color: #92400e;
      padding: 0 4px;
      border-radius: 3px;
      font-weight: 600;
    }
    @media print {
      body { padding: 0; }
    }
  </style>
</head>
<body>
  <div class="page">
    ${bodyHtml}
  </div>
</body>
</html>`
}

export function printTailoredResumeMarkdown(docTitle: string, markdown: string): string | null {
  if (!markdown.trim()) return "没有可打印的简历正文"
  if (typeof document === "undefined") return "当前环境无法打印，请复制正文后在文档工具中导出"

  const frame = document.createElement("iframe")
  frame.title = "简历打印"
  frame.tabIndex = -1
  frame.setAttribute("aria-hidden", "true")
  frame.style.cssText = "position:fixed;width:0;height:0;border:0;opacity:0;pointer-events:none"
  try {
    document.body.appendChild(frame)
    const printWindow = frame.contentWindow
    if (!printWindow || typeof printWindow.print !== "function") {
      frame.remove()
      return "当前环境无法打开打印窗口，请复制正文后在文档工具中导出"
    }
    const printDocument = printWindow.document
    printDocument.open()
    printDocument.write(buildPrintHtml(docTitle, markdown))
    printDocument.close()
    printWindow.addEventListener("afterprint", () => frame.remove(), { once: true })
    printWindow.print()
    window.setTimeout(() => frame.remove(), 120_000)
    return null
  } catch {
    frame.remove()
    return "打开打印窗口失败，请重试或复制正文后在文档工具中导出"
  }
}
