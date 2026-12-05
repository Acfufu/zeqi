export function gatewayOrigin(url: string) {
  try {
    const parsed = new URL(url.trim())
    return (parsed.protocol === 'http:' || parsed.protocol === 'https:') &&
      !parsed.username && !parsed.password && !parsed.search && !parsed.hash ? parsed.origin : null
  } catch {
    return null
  }
}

export function resolveDraftKeySourceOrigin(
  baseUrl: string,
  previousApiKey: string,
  apiKey: string,
  keySourceOrigin: string | null,
): string | null {
  const key = apiKey.trim()
  if (!key) return null
  if (key === previousApiKey.trim()) return keySourceOrigin
  return gatewayOrigin(baseUrl)
}

export function needsGatewayKeyConfirmation(params: {
  draftBaseUrl: string
  draftApiKey: string
  savedBaseUrl: string
  savedApiKey: string
  keySourceOrigin: string | null
  confirmedKeyOrigin: string | null
}): boolean {
  const draftOrigin = gatewayOrigin(params.draftBaseUrl)
  const savedOrigin = gatewayOrigin(params.savedBaseUrl)
  const draftKey = params.draftApiKey.trim()
  const savedKey = params.savedApiKey.trim()
  const originOfKey = params.keySourceOrigin ?? (draftKey === savedKey ? savedOrigin : null)
  return Boolean(
    draftOrigin &&
    draftKey &&
    originOfKey &&
    draftOrigin !== originOfKey &&
    params.confirmedKeyOrigin !== draftOrigin
  )
}
