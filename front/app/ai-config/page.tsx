'use client'

import { useEffect } from 'react'
import { useRouter } from 'next/navigation'
import Link from 'next/link'

/**
 * 兼容路由：原独立「AI配置」页已合并至「环境与 AI」的 AI 与背调页签。
 */
export default function AiConfigRedirectPage() {
  const router = useRouter()

  useEffect(() => {
    router.replace('/env-config?tab=ai')
  }, [router])

  return (
    <div className="py-16 text-center space-y-2 text-sm text-muted-foreground">
      <p>AI 配置已合并至「设置」页面，正在自动跳转…</p>
      <Link href="/env-config?tab=ai" className="text-primary hover:underline font-medium">
        立即前往设置 →
      </Link>
    </div>
  )
}
