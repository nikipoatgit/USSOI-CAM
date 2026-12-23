import { Suspense, lazy } from 'react'
import { TunnelState_Phase as Phase } from '../../gen/ussoi/v1/ussoi_pb.js'
import ui from '../../ui/ui.module.css'
import Details from './Details.jsx'
import EventLog from './EventLog.jsx'
import css from './Panel.module.css'
import Network from './Network.jsx'
import Settings from './Settings.jsx'
import Tunnels from './Tunnels.jsx'

const MapView = lazy(() => import('./MapView.jsx'))

const TABS = { Settings, Network, Details, Tunnels, Log: EventLog, Map: Location }

/** Opens one tab of the panel; pressing it again closes the panel. */
export function PanelTabs({ open, onOpen, tunnels }) {
  const count = (phase) => tunnels.filter((tunnel) => tunnel.phase === phase).length
  const failed = count(Phase.FAILED)
  const running = count(Phase.OPEN)
  return (
    <nav className={ui.tabs} aria-label="More">
      {Object.keys(TABS).map((name) => (
        <button
          key={name}
          type="button"
          className={ui.tab}
          aria-expanded={name === open}
          aria-controls="panel"
          onClick={() => onOpen(name === open ? null : name)}
        >
          {name}
          {name === 'Tunnels' && failed > 0 && <span className={ui.bad}> {failed} failed</span>}
          {name === 'Tunnels' && !failed && running > 0 && <span className={ui.good}> {running} open</span>}
        </button>
      ))}
    </nav>
  )
}

export function Panel({ tab, ...parts }) {
  const Tab = TABS[tab]
  return (
    <aside id="panel" className={tab === 'Map' ? `${css.panel} ${css.wide}` : css.panel} aria-label={tab}>
      <Tab {...parts} />
    </aside>
  )
}

function Location({ view }) {
  const location = view.telemetry?.location
  if (!location) return <p className={ui.muted}>The phone has not reported a location.</p>
  const { latitude, longitude, accuracyM } = location
  return (
    <>
      <Suspense fallback={<p className={ui.muted}>Loading map…</p>}>
        <MapView latitude={latitude} longitude={longitude} accuracyM={accuracyM} />
      </Suspense>
      <p>
        {latitude.toFixed(6)}, {longitude.toFixed(6)}
        {accuracyM !== undefined && <span className={ui.muted}> within {Math.round(accuracyM)} m</span>}
      </p>
    </>
  )
}
