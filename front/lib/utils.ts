import { clsx, type ClassValue } from "clsx"
import { twMerge } from "tailwind-merge"
import type { KeyboardEvent as ReactKeyboardEvent } from "react"

export function cn(...inputs: ClassValue[]) {
  return twMerge(clsx(inputs))
}

/**
 * 判断键盘事件是否为“非输入法组合态”的 Enter 确认键：
 * 同时检查 nativeEvent.isComposing 与 Safari 兼容的 keyCode === 229（VK_PROCESSKEY），
 * 防止中文/日文/韩文输入法按回车确认候选词或英文字母时误触发提交、搜索或保存。
 */
export function isImeSafeEnter(
  event: Pick<ReactKeyboardEvent, "key" | "keyCode" | "nativeEvent"> | KeyboardEvent
): boolean {
  if (event.key !== "Enter") return false
  const nativeEvent = "nativeEvent" in event ? event.nativeEvent : event
  return !(nativeEvent.isComposing || event.keyCode === 229 || nativeEvent.keyCode === 229)
}

/**
 * 组合“外部取消信号 + 超时截止”：
 * - 浏览器支持 AbortSignal.any / AbortSignal.timeout 时直接走原生零定时器方案；
 * - 旧版 Safari (<17.4) 或 Firefox (<124) 自动回退为 AbortController + setTimeout，
 *   调用方在 finally / 卸载清理中执行 cleanup() 即可释放定时器与监听。
 */
export function createTimeoutSignal(
  parentSignal: AbortSignal,
  timeoutMs: number
): { signal: AbortSignal; cleanup: () => void } {
  if (
    typeof AbortSignal !== "undefined" &&
    typeof AbortSignal.any === "function" &&
    typeof AbortSignal.timeout === "function"
  ) {
    return {
      signal: AbortSignal.any([parentSignal, AbortSignal.timeout(timeoutMs)]),
      cleanup: () => {},
    }
  }

  const controller = new AbortController()
  if (parentSignal.aborted) {
    controller.abort(parentSignal.reason)
    return { signal: controller.signal, cleanup: () => {} }
  }

  const onParentAbort = () => controller.abort(parentSignal.reason)
  parentSignal.addEventListener("abort", onParentAbort, { once: true })
  const timer = globalThis.setTimeout(() => controller.abort(), timeoutMs)

  return {
    signal: controller.signal,
    cleanup: () => {
      globalThis.clearTimeout(timer)
      parentSignal.removeEventListener("abort", onParentAbort)
    },
  }
}
