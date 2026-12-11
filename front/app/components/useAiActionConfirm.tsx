'use client'

import { useCallback, useState, type ReactNode } from 'react'
import { Sparkles } from 'lucide-react'
import { ConfirmDialog } from '@/components/ui/confirm-dialog'

export interface AiActionConfirmOptions {
  title: string
  description: ReactNode
  note?: ReactNode
  confirmLabel?: string
  onConfirm: () => void | Promise<void>
}

const DEFAULT_NOTE = '将调用已配置的外部大模型（个人敏感信息已先在本地脱敏），请确认后继续。'

/**
 * 统一的 AI 调用轻量二次确认 Hook，避免一键直连外部大模型误触消耗 Token。
 */
export function useAiActionConfirm() {
  const [pending, setPending] = useState<AiActionConfirmOptions | null>(null)

  const confirmAiAction = useCallback((options: AiActionConfirmOptions) => {
    setPending(options)
  }, [])

  const closeConfirm = useCallback(() => {
    setPending(null)
  }, [])

  const aiConfirmDialog = (
    <ConfirmDialog
      open={Boolean(pending)}
      onClose={closeConfirm}
      onConfirm={() => {
        const action = pending?.onConfirm
        setPending(null)
        if (action) void action()
      }}
      tone="info"
      defaultFocus="cancel"
      icon={<Sparkles className="h-[18px] w-[18px]" />}
      title={pending?.title ?? ''}
      description={pending?.description}
      note={pending?.note ?? DEFAULT_NOTE}
      confirmLabel={pending?.confirmLabel ?? '确认调用 AI'}
      cancelLabel="取消"
    />
  )

  return {
    confirmAiAction,
    aiConfirmDialog,
  }
}
