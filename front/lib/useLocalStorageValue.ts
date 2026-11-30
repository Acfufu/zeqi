import { useCallback, useSyncExternalStore } from 'react'

const CHANGE_EVENT = 'zeqi-local-storage-change'
const unsavedValues = new Map<string, string>()
const getServerSnapshot = () => null

function subscribe(onChange: () => void) {
  window.addEventListener(CHANGE_EVENT, onChange)
  window.addEventListener('storage', onChange)
  return () => {
    window.removeEventListener(CHANGE_EVENT, onChange)
    window.removeEventListener('storage', onChange)
  }
}

function read(key: string) {
  try {
    return unsavedValues.get(key) ?? window.localStorage.getItem(key)
  } catch {
    return null
  }
}

export function useLocalStorageValue(key: string, legacyKey?: string) {
  const getSnapshot = useCallback(
    () => read(key) ?? (legacyKey ? read(legacyKey) : null),
    [key, legacyKey],
  )
  const value = useSyncExternalStore(subscribe, getSnapshot, getServerSnapshot)
  const setValue = useCallback((update: string | ((current: string | null) => string)) => {
    const next = typeof update === 'function' ? update(getSnapshot()) : update
    try {
      window.localStorage.setItem(key, next)
      unsavedValues.delete(key)
    } catch {
      unsavedValues.set(key, next)
    }
    window.dispatchEvent(new Event(CHANGE_EVENT))
  }, [getSnapshot, key])
  return [value, setValue] as const
}
