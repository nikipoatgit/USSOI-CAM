import { useEffect, useState } from 'react'
import { summarise } from '../../core/streamStats.js'

/**
 * Stream statistics once a second while `running`, otherwise null. Rates come from the difference of two readings, so
 * they are 0 in the first one.
 *
 * @param {import('../../core/DeviceModel.js').DeviceModel} model
 * @param {boolean} running whether this browser's stream is live or recovering
 * @returns {?{fps: number, bitrateBps: number, framesLost: number, waiting: boolean, path: ?string, rttMs: ?number}}
 */
export default function useStreamStats(model, running) {
  const [stats, setStats] = useState(null)
  useEffect(() => {
    if (!running) return undefined
    let stopped = false
    let previous = null
    const timer = setInterval(async () => {
      const totals = await model.session.readTotals(performance.now())
      if (stopped || !totals) return // the answer may come after the stream ended
      setStats(summarise(previous, totals))
      previous = totals
    }, 1000)
    return () => {
      stopped = true
      clearInterval(timer)
      setStats(null)
    }
  }, [model, running])
  return stats
}
