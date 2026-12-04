export function gatewayOrigin(url: string) {
  try {
    const parsed = new URL(url.trim())
    return (parsed.protocol === 'http:' || parsed.protocol === 'https:') &&
      !parsed.username && !parsed.password && !parsed.search && !parsed.hash ? parsed.origin : null
  } catch {
    return null
  }
}

export function needsGatewayKeyConfirmation(params: {
  draftBaseUrl: string
  draftApiKey: string
  savedBaseUrl: string
  savedApiKey: string
  confirmedKeyOrigin: string | null
}): boolean {
  const draftOrigin = gatewayOrigin(params.draftBaseUrl)
  const savedOrigin = gatewayOrigin(params.savedBaseUrl)
  const draftKey = params.draftApiKey.trim()
  const savedKey = params.savedApiKey.trim()
  return Boolean(
    draftOrigin &&
    draftOrigin !== savedOrigin &&
    draftKey &&
    draftKey === savedKey &&
    params.confirmedKeyOrigin !== draftOrigin
  )
}
