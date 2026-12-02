export function gatewayOrigin(url: string) {
  try {
    const parsed = new URL(url.trim())
    return (parsed.protocol === 'http:' || parsed.protocol === 'https:') &&
      !parsed.username && !parsed.password && !parsed.search && !parsed.hash ? parsed.origin : null
  } catch {
    return null
  }
}
