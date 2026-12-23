/** Raw totals from an RTCStatsReport, plus the player's counters in H264_UDP mode. */
export function readTotals(report, player, nowMs) {
  let video = null
  let transport = null
  for (const entry of report.values()) {
    if (entry.type === 'inbound-rtp' && entry.kind === 'video') video = entry
    if (entry.type === 'transport' && entry.selectedCandidatePairId) transport = entry
  }
  const pair = transport ? report.get(transport.selectedCandidatePairId) : findSelectedPair(report)
  const candidates = pair ? [report.get(pair.localCandidateId), report.get(pair.remoteCandidateId)] : []
  return {
    atMs: nowMs,
    frames: player ? player.framesDecoded : video?.framesDecoded ?? 0,
    bytes: player ? player.bytesReceived : video?.bytesReceived ?? 0,
    lost: player ? player.framesLost : video?.framesDropped ?? 0,
    waiting: player?.waiting ?? false,
    path: pair ? (candidates.some((c) => c?.candidateType === 'relay') ? 'relayed' : 'direct') : null,
    rttMs: pair?.currentRoundTripTime === undefined ? null : Math.round(pair.currentRoundTripTime * 1000),
  }
}

// Firefox has no transport entry and marks the pair instead.
function findSelectedPair(report) {
  for (const entry of report.values()) {
    if (entry.type === 'candidate-pair' && (entry.selected || (entry.nominated && entry.state === 'succeeded'))) return entry
  }
  return null
}

/** What the operator sees, from two readings. */
export function summarise(previous, current) {
  const seconds = previous ? (current.atMs - previous.atMs) / 1000 : 0
  const rate = (key) => (seconds > 0 ? Math.max(0, current[key] - previous[key]) / seconds : 0)
  return {
    fps: Math.round(rate('frames')),
    bitrateBps: Math.round(rate('bytes') * 8),
    framesLost: current.lost,
    waiting: current.waiting,
    path: current.path,
    rttMs: current.rttMs,
  }
}
