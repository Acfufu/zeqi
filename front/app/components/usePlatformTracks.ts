'use client'

import { useCallback, useEffect, useRef, useState } from 'react'
import type { JobTrack } from '@/app/preferences/components/job-track-types'
import { API_BASE } from '@/lib/api'

export function usePlatformTracks(platform: string, refreshSeq: number) {
  const [platformTracks, setPlatformTracks] = useState<JobTrack[]>([])
  const [boundTracks, setBoundTracks] = useState<JobTrack[]>([])
  const [inheritedDefaultTracks, setInheritedDefaultTracks] = useState(false)
  const requestSeq = useRef(0)
  const latestBinding = useRef({ requestSeq: 0, savedSeq: 0 })
  const recentQuotaWeights = useRef(new Map<number, { weight: number; requestSeq: number; savedSeq: number }>())
  const beginTrackRequest = useCallback(() => ++requestSeq.current, [])

  const mergeRecentQuotaWeights = useCallback((tracks: JobTrack[], startedAt: number) => {
    return tracks.map((track) => {
      const saved = recentQuotaWeights.current.get(track.id)
      return saved && saved.savedSeq > startedAt ? { ...track, quotaWeight: saved.weight } : track
    })
  }, [])

  const onBindingsUpdated = useCallback((tracks: JobTrack[], bound: JobTrack[], startedAt: number) => {
    if (startedAt < latestBinding.current.requestSeq) return
    latestBinding.current = { requestSeq: startedAt, savedSeq: beginTrackRequest() }
    setPlatformTracks(mergeRecentQuotaWeights(tracks, startedAt))
    setBoundTracks(mergeRecentQuotaWeights(bound, startedAt))
    setInheritedDefaultTracks(false)
  }, [beginTrackRequest, mergeRecentQuotaWeights])

  const onTrackQuotaWeightUpdated = useCallback((trackId: number, quotaWeight: number, startedAt: number) => {
    const previous = recentQuotaWeights.current.get(trackId)
    if (previous && startedAt < previous.requestSeq) return
    recentQuotaWeights.current.set(trackId, {
      weight: quotaWeight, requestSeq: startedAt, savedSeq: beginTrackRequest(),
    })
    const patch = (tracks: JobTrack[]) =>
      tracks.map((track) => track.id === trackId ? { ...track, quotaWeight } : track)
    setPlatformTracks(patch)
    setBoundTracks(patch)
  }, [beginTrackRequest])

  useEffect(() => {
    let cancelled = false
    const startedAt = beginTrackRequest()
    fetch(`${API_BASE}/api/tracks/platform/${platform}`, { cache: 'no-store' })
      .then((response) => response.ok ? response.json() : null)
      .then((data) => {
        if (cancelled || !data?.success || startedAt < latestBinding.current.savedSeq) return
        setPlatformTracks(mergeRecentQuotaWeights(Array.isArray(data.tracks) ? data.tracks : [], startedAt))
        setBoundTracks(mergeRecentQuotaWeights(Array.isArray(data.boundTracks) ? data.boundTracks : [], startedAt))
        setInheritedDefaultTracks(Boolean(data.inheritedDefault))
      })
      .catch(() => {})
    return () => { cancelled = true }
  }, [beginTrackRequest, mergeRecentQuotaWeights, platform, refreshSeq])

  return { platformTracks, boundTracks, inheritedDefaultTracks, beginTrackRequest, onBindingsUpdated, onTrackQuotaWeightUpdated }
}
