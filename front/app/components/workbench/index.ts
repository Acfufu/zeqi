/**
 * Phase 5：多平台统一决策工作台共享组件库（front/app/components/workbench）。
 *
 * Boss直聘 / 智联招聘 / 猎聘 / 51job 全部由此统一入口装配，
 * 通过 platform + PlatformDescriptor 能力声明驱动自适应渲染，零重复拷贝。
 */

export {
  default as PlatformAnalysisWorkbench,
  DEFAULT_BOSS_FILTER as DEFAULT_PLATFORM_FILTER,
  type BossFilterState as PlatformFilterState,
} from '@/app/boss/analysis/AnalysisContent'

export { default as PlatformAiAdvisorPanel } from '@/app/boss/analysis/AiAdvisorPanel'
export { default as PlatformMarketInsightsPanel } from '@/app/boss/analysis/MarketInsightsPanel'
export {
  default as PlatformJobDetailDrawer,
  type BossJob as PlatformJob,
  type DrawerTab,
  type UserPreferenceHint,
} from '@/app/boss/analysis/BossJobDetailDrawer'
export { default as PlatformJobMapCard, type GeoMapData } from '@/app/boss/analysis/BossJobMapCard'
export {
  default as PlatformApplicationTrackerBar,
  trackerStageMeta,
  type ApplicationTracker,
} from '@/app/boss/analysis/ApplicationTrackerBar'
export { default as PlatformAiDeepReportPanel } from '@/app/boss/analysis/AiDeepReportPanel'
export { default as PlatformCompanyResearchSection } from '@/app/boss/analysis/CompanyResearchSection'
export { default as PlatformRadar10DimChart } from '@/app/boss/analysis/Radar10DimChart'
export { default as PlatformMissionControlBar, type MonitorStatus } from '@/app/boss/components/BossMissionControlBar'
export {
  default as PlatformWorkbenchShell,
  type WorkbenchView,
  type PlatformWorkbenchShellProps,
} from './PlatformWorkbenchShell'
export {
  default as PlatformSingleDeliverModal,
  type SingleDeliverTargetJob,
} from './PlatformSingleDeliverModal'

export {
  PLATFORM_DESCRIPTORS,
  getPlatformDescriptor,
  scoringPlatformPath,
  type PlatformCapabilities,
  type PlatformDeliveryMode,
  type PlatformDescriptor,
  type PlatformId,
} from '@/lib/platforms'
