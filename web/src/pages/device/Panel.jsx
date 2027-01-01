import { Suspense } from 'react'
import { TunnelState_Phase as Phase } from '../../gen/ussoi/v1/ussoi_pb.js'
import { RADII, distanceText } from '../../core/area.js'
import { lazyPart } from '../../ui/lazyPart.js'
import { Field } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import Details from './Details.jsx'
import EventLog from './EventLog.jsx'
import css from './Panel.module.css'
import Network from './Network.jsx'
import Recordings from './Recordings.jsx'
import Settings from './Settings.jsx'
import Tunnels from './Tunnels.jsx'

const MapView = lazyPart(() => import('./MapView.jsx'))

/** The tabs in their order, each with its component. Recording is only for a phone with several cameras. */
const TABS = { Settings, Recording: Recordings, Network, Details, Tunnels, Log: EventLog, Map: Location }

/**
 * The buttons that open a tab of the panel; pressing one again closes the panel. Tunnels also shows how many failed or
 * are open.
 *
 * @param {object} props
 * @param {?string} props.open name of the open tab, or null when the panel is closed
 * @param {function(?string): void} props.onOpen
 * @param {object[]} props.tunnels the tunnels in the phone's state
 * @param {boolean} props.several whether the phone uses several cameras at once
 */
export function PanelTabs({ open, onOpen, tunnels, several }) {
  const count = (phase) => tunnels.filter((tunnel) => tunnel.phase === phase).length
  const failed = count(Phase.FAILED)
  const running = count(Phase.OPEN)
  return (
    <nav className={several ? `${ui.tabs} ${css.tabs}` : ui.tabs} aria-label="More">
      {Object.keys(TABS).filter((name) => several || name !== 'Recording').map((name) => (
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

/** The tabs that need more than the usual width. */
const WIDTHS = { Map: css.wide, Recording: css.recording }

/**
 * The side panel with one tab.
 *
 * @param {object} props all other props go to the tab
 * @param {string} props.tab a name that PanelTabs gave to `onOpen`
 */
export function Panel({ tab, ...parts }) {
  if (tab === 'Recording' && !parts.choices.several) return null
  const Tab = TABS[tab]
  // Each tab opens at its top. Phones with one camera keep the place, as in 3.0.0.
  return (
    <aside key={parts.choices.several ? tab : 'panel'} id="panel" className={WIDTHS[tab] ? `${css.panel} ${WIDTHS[tab]}` : css.panel} aria-label={tab}>
      <Tab {...parts} />
    </aside>
  )
}

/**
 * The Map tab, with the area that the phone should not leave: a circle around where it is when the size is chosen. The map
 * loads only when the tab is open and there is a location.
 */
function Location({ view, area, changeArea }) {
  const location = view.telemetry?.location
  if (!location) return <p className={ui.muted}>The phone has not reported a location.</p>
  const { latitude, longitude, accuracyM } = location
  return (
    <>
      <Suspense fallback={<p className={ui.muted}>Loading map…</p>}>
        <MapView latitude={latitude} longitude={longitude} accuracyM={accuracyM} area={area} />
      </Suspense>
      <p>
        {latitude.toFixed(6)}, {longitude.toFixed(6)}
        {accuracyM !== undefined && <span className={ui.muted}> within {Math.round(accuracyM)} m</span>}
      </p>
      <Field label="Warn when it leaves this area">
        <select
          value={area?.radiusM ?? ''}
          onChange={(event) => changeArea(event.target.value ? { latitude, longitude, radiusM: Number(event.target.value) } : null)}
        >
          <option value="">Off</option>
          {RADII.map((radius) => (
            <option key={radius} value={radius}>
              {distanceText(radius)}
            </option>
          ))}
        </select>
      </Field>
    </>
  )
}
