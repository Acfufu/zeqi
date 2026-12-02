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
