import { Suspense, useMemo } from 'react'
import { TunnelState_Phase as Phase } from '../../gen/ussoi/v1/ussoi_pb.js'
import { watchedAreas } from '../../core/events.js'
import { lazyPart } from '../../ui/lazyPart.js'
import ui from '../../ui/ui.module.css'
import Details from './Details.jsx'
import EventLog from './EventLog.jsx'
import css from './Panel.module.css'
import Network from './Network.jsx'
import Recordings from './Recordings.jsx'
import Settings from './Settings.jsx'
import Tunnels from './Tunnels.jsx'

const MapView = lazyPart(() => import('./MapView.jsx'))

/** The tabs in their order after Events, each with its component: first what is used most, last what is only looked up. Recording is only for a phone with several cameras. */
const TABS = { Settings, Recording: Recordings, Map: Location, Tunnels, Network, Details, Log: EventLog }

/**
 * The buttons that open a tab of the panel; pressing one again closes the panel. Tunnels also shows how many failed or
 * are open.
 *
 * @param {object} props
 * @param {?string} props.open name of the open tab, or null when the panel is closed
 * @param {function(?string): void} props.onOpen
 * @param {object[]} props.tunnels the tunnels in the phone's state
 * @param {boolean} props.several whether the phone uses several cameras at once
 * @param {boolean} props.alarm whether the phone gives an SOS alarm
 * @param {function(): void} props.onEvents shows the events in place of the video, or the video again
 * @param {boolean} props.showsEvents
 */
export function PanelTabs({ open, onOpen, tunnels, several, alarm, showsEvents, onEvents }) {
  const count = (phase) => tunnels.filter((tunnel) => tunnel.phase === phase).length
  const failed = count(Phase.FAILED)
  const running = count(Phase.OPEN)
  return (
    <nav className={several ? `${ui.tabs} ${css.tabs}` : ui.tabs} aria-label="More">
      <button type="button" className={ui.tab} aria-expanded={showsEvents} onClick={onEvents}>
        Events
        {alarm && <span className={ui.bad}> SOS is on</span>}
      </button>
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

/**
 * The side panel with one tab. All tabs have the same width, only the map is wider.
 *
 * @param {object} props all other props go to the tab
 * @param {string} props.tab a name that PanelTabs gave to `onOpen`
 */
export function Panel({ tab, ...parts }) {
  if (tab === 'Recording' && !parts.choices.several) return null
  const Tab = TABS[tab]
  // Each tab opens at its top. Phones with one camera keep the place, as in 3.0.0.
  return (
    <aside key={parts.choices.several ? tab : 'panel'} id="panel" className={tab === 'Map' ? `${css.panel} ${css.wide}` : css.panel} aria-label={tab}>
      <Tab {...parts} />
    </aside>
  )
}

/** The Map tab, with the areas that events watch. The map loads only when the tab is open and there is a location. */
function Location({ view }) {
  const rules = view.state?.eventRules?.rules
  const areas = useMemo(() => watchedAreas(rules), [rules])
  const location = view.telemetry?.location
  if (!location) return <p className={ui.muted}>The phone has not reported a location.</p>
  const { latitude, longitude, accuracyM } = location
  return (
    <>
      <Suspense fallback={<p className={ui.muted}>Loading map…</p>}>
        <MapView latitude={latitude} longitude={longitude} accuracyM={accuracyM} areas={areas} />
      </Suspense>
      <p>
        {latitude.toFixed(6)}, {longitude.toFixed(6)}
        {accuracyM !== undefined && <span className={ui.muted}> within {Math.round(accuracyM)} m</span>}
      </p>
    </>
  )
}
