import { useEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react'
import { useParams } from 'react-router-dom'
import { socketUrl } from '../../api.js'
import { CloseCode, Link, PROTOCOL_VERSION } from '../../core/ControlClient.js'
import { DeviceModel } from '../../core/DeviceModel.js'
import { soundAlert } from '../../core/alarmSound.js'
import { controlReasons } from '../../core/controlReasons.js'
import { Session } from '../../core/StreamSession.js'
import { useApi, useUser } from '../../hooks.js'
import { State, TopBar } from '../../ui/ui.jsx'
import Controls from './Controls.jsx'
import css from './DevicePage.module.css'
import Events from './Events.jsx'
import KeyValues from './KeyValues.jsx'
import Notices from './Notices.jsx'
import { Panel, PanelTabs } from './Panel.jsx'
import useStreamStats from './useStreamStats.js'
import useVideoChoices from './useVideoChoices.js'
import VideoStage from './VideoStage.jsx'

/**
 * Tone and text of the top line for each state of the link. READY is missing, because then the phone's state counts.
 */
const LINK_TEXT = {
  [Link.STOPPED]: ['muted', 'Not connected'],
  [Link.CONNECTING]: ['warn', 'Connecting'],
  [Link.WAITING_RETRY]: ['warn', 'Reconnecting'],
  [Link.ENDED]: ['bad', 'Disconnected'],
}

/**
 * The page of one phone, from the address `/device/:deviceId`. The key makes a fresh page for each phone, so that
 * nothing of one phone is kept for another.
 */
export default function DevicePage() {
  const { deviceId } = useParams()
  return <Device key={deviceId} deviceId={deviceId} />
}

/**
 * Owns the DeviceModel of the page: connects it when the page opens and stops it when the page closes. All parts of the
 * page draw from its snapshot.
 */
function Device({ deviceId }) {
  const { recheck } = useUser()
  const [model] = useState(() => new DeviceModel({ url: socketUrl('/ws/browser/control', { deviceId, protocol: PROTOCOL_VERSION }), onAlertSound: soundAlert }))
  const view = useSyncExternalStore(model.subscribe, model.getView)
  const { data: rooms } = useApi('/api/rooms/list')
  const [tab, setTab] = useState(null)
  const [listening, setListening] = useState(false)
  const [showsEvents, setShowsEvents] = useState(false)
  const pausedForEvents = useRef(false)

  useEffect(() => {
    model.start()
    return () => model.stop()
  }, [model])

  // A refused socket looks like any other drop, so ask whether the session is still valid.
  useEffect(() => {
    if (view.link === Link.WAITING_RETRY || view.linkEndCode === CloseCode.SIGNED_OUT) recheck()
  }, [view.link, view.linkEndCode, recheck])

  const { link, online, role, peerId, state } = view
  const session = view.session.state
  const reasons = useMemo(
    () => controlReasons({ link, online, role, peerId, state, session }),
    [link, online, role, peerId, state, session],
  )
  const choices = useVideoChoices({ deviceId, model, view, reasons })
  const stats = useStreamStats(model, session === Session.LIVE || session === Session.RECOVERING)

  const listed = rooms?.flatMap((room) => room.devices).find((device) => device.deviceId === deviceId)
  const identity = view.deviceHello?.identity
  const name = listed?.name || (identity ? `${identity.manufacturer} ${identity.model}` : 'Phone')
  const [tone, text] = LINK_TEXT[link] ?? (online ? ['good', 'Online'] : ['bad', 'Phone offline'])
  const parts = { deviceId, model, view, reasons, choices, stats }

  // While the events are in place of the video, this browser's own video is paused, and it goes on afterwards. A video that the
  // operator paused stays so.
  const openEvents = () => {
    setShowsEvents(true)
    if (!choices.mine || reasons.updateStream !== null || state.stream.paused) return
    pausedForEvents.current = true
    model.command('Pausing', 'updateStream', { paused: true })
  }
  const closeEvents = () => {
    setShowsEvents(false)
    if (pausedForEvents.current && choices.mine && reasons.updateStream === null) model.command('Resuming', 'updateStream', { paused: false })
    pausedForEvents.current = false
  }

  return (
    <div className={css.layout}>
      <TopBar>
        <h1>{name}</h1>
        <span role="status" aria-label="Connection">
          <State tone={tone}>{text}</State>
        </span>
      </TopBar>
      <main className={css.main}>
        {showsEvents && <Events {...parts} />}
        <div className={css.video} hidden={showsEvents}>
          <VideoStage {...parts} muted={!listening} />
        </div>
        <Notices model={model} view={view} />
        <div className={css.video} hidden={showsEvents}>
          <Controls {...parts} listening={listening} setListening={setListening} onShow={closeEvents} />
        </div>
        <div className={css.status}>
          {showsEvents && reasons.recording && <State tone="bad">Recording</State>}
          <KeyValues telemetry={view.telemetry} atMs={view.telemetryAtMs} online={online} />
          <PanelTabs open={tab} onOpen={setTab} tunnels={state?.tunnels ?? []} several={Boolean(choices.several)} alarm={Boolean(state?.alarm?.sound || state?.alarm?.light)} showsEvents={showsEvents} onEvents={showsEvents ? closeEvents : openEvents} />
        </div>
        {tab && <Panel tab={tab} {...parts} />}
      </main>
    </div>
  )
}
