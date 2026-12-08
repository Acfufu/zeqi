export const CHART_MOTION_STORAGE_KEY = 'zeqi:reduce-chart-motion'
export const CHART_MOTION_CHANGED_EVENT = 'zeqi:chart-motion-changed'

/**
 * 读取择栖应用内「减弱图表与数据过渡动效」偏好。
 * 默认 false（温和启用图表原地变形与 KPI 数字滚动），不受 Windows 系统级窗口动画关闭影响，
 * 避免用户在系统「最佳性能」模式下看不到数据变化过渡；如需完全关闭可在「外观与隐私」一键切换。
 */
export function isChartMotionReduced(): boolean {
  if (typeof window === 'undefined') return false
  try {
    return window.localStorage.getItem(CHART_MOTION_STORAGE_KEY) === '1'
  } catch {
    return false
  }
}

export function syncChartMotionAttribute(): void {
  if (typeof document === 'undefined') return
  const reduced = isChartMotionReduced()
  if (reduced) {
    document.documentElement.dataset.reduceChartMotion = 'true'
  } else {
    delete document.documentElement.dataset.reduceChartMotion
  }
}

export function setChartMotionReduced(reduced: boolean): void {
  if (typeof window === 'undefined') return
  try {
    if (reduced) {
      window.localStorage.setItem(CHART_MOTION_STORAGE_KEY, '1')
    } else {
      window.localStorage.removeItem(CHART_MOTION_STORAGE_KEY)
    }
  } catch {
    // 忽略受限存储异常
  }
  syncChartMotionAttribute()
  window.dispatchEvent(new CustomEvent(CHART_MOTION_CHANGED_EVENT, { detail: reduced }))
}
