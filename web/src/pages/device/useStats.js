import { useEffect, useState } from 'react'
import { summarise } from '../../core/streamStats.js'

/** Stream statistics once a second while `running`, otherwise null. */
export default function useStats(model, running) {
  const [stats, setStats] = useState(null)
  useEffect(() => {
    if (!running) return undefined
    let previous = null
    const timer = setInterval(async () => {
      const totals = await model.session.readTotals(performance.now())
      if (!totals) return
      setStats(summarise(previous, totals))
      previous = totals
    }, 1000)
    return () => {
      clearInterval(timer)
      setStats(null)
    }
  }, [model, running])
  return stats
}
