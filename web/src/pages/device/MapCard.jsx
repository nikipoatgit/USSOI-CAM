import { Suspense, lazy } from 'react'
import { Card } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'

const Map = lazy(() => import('./Map.jsx'))

export default function MapCard({ location }) {
  const { latitude, longitude, accuracyM } = location
  return (
    <Card title="Location">
      <Suspense fallback={<p className={ui.muted}>Loading map…</p>}>
        <Map latitude={latitude} longitude={longitude} accuracyM={accuracyM} />
      </Suspense>
      <p className={ui.muted}>
        {latitude.toFixed(6)}, {longitude.toFixed(6)}
        {accuracyM !== undefined && ` (within ${Math.round(accuracyM)} m)`}
      </p>
    </Card>
  )
}
