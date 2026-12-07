'use client'

import { useMemo } from 'react'
import { Compass, Sparkles } from 'lucide-react'
import SpotlightTour, { type SpotlightStep } from '@/app/components/SpotlightTour'

export const SOE_WELCOME_STORAGE_KEY = 'zeqi:soe-welcome-seen:v2'

interface Props {
  open: boolean
  locationLabel: string
  recommendedSourceNames?: string[]
  onClose: () => void
  onStartFetch: () => void
  onOpenConfig: () => void
}

/**
 * 首次进入「央国企招聘」时的两步局部聚光灯气泡指引（基于通用 SpotlightTour）。
 */
export default function SoeWelcomeDialog({
  open,
  locationLabel,
  recommendedSourceNames = [],
  onClose,
  onStartFetch,
  onOpenConfig,
}: Props) {
  const effectiveCity = locationLabel && locationLabel !== '未设地点' ? locationLabel : '全国'
  const recShort = recommendedSourceNames.slice(0, 2).join('、')

  const steps = useMemo<SpotlightStep[]>(
    () => [
      {
        key: 'identity',
        anchor: 'platform-identity',
        badge: '免登录公开源',
        icon: <Compass className="h-3.5 w-3.5" />,
        title: `已为你对齐「${effectiveCity}」与求职方向`,
        description: `纯 HTTP 抓取公开官方平台、零风控不自动投递，看中直达官网网申${
          recShort ? `；已按定位自动开启「${recShort}」` : ''
        }。`,
        cutoutTitle: '点击进入下一步指引',
      },
      {
        key: 'fetch',
        anchor: 'platform-fetch',
        badge: '首次建库',
        icon: <Sparkles className="h-3.5 w-3.5" />,
        title: '点这里，拉取首批央国企岗位',
        description:
          '宽拉国聘网、24365 与国资委公告并自动排雷打分，支持公告附件表按简历直筛；首次拉取后顺便开启每 6 小时低频巡检。',
        primaryLabel: '立即拉取',
        dismissLabel: '知道了',
        secondaryLink: {
          label: '先调城市与源',
          onClick: onOpenConfig,
        },
        onPrimaryClick: onStartFetch,
        onCutoutClick: onStartFetch,
        cutoutTitle: '点击立即拉取首批央国企岗位',
      },
    ],
    [effectiveCity, recShort, onOpenConfig, onStartFetch]
  )

  return <SpotlightTour open={open} steps={steps} onClose={onClose} />
}
