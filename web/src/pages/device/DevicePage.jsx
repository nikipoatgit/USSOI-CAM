import { useEffect, useMemo, useState, useSyncExternalStore } from 'react'
import { useParams } from 'react-router-dom'
import { Link } from '../../core/ControlClient.js'
import { DeviceModel } from '../../core/DeviceModel.js'
import { controlReasons } from '../../core/gating.js'
import { Session } from '../../core/StreamSession.js'
import { useApi, useUser } from '../../hooks.js'
import { State, TopBar } from '../../ui/ui.jsx'
import Controls from './Controls.jsx'
import css from './DevicePage.module.css'
import KeyValues from './KeyValues.jsx'
import Notices from './Notices.jsx'
import { Panel, PanelTabs } from './Panel.jsx'
import useStats from './useStats.js'
import useVideoChoices from './useVideoChoices.js'
import VideoStage from './VideoStage.jsx'

const LINK_TEXT = {
  [Link.STOPPED]: ['muted', 'Not connected'],
  [Link.CONNECTING]: ['warn', 'Connecting'],
  [Link.WAITING_RETRY]: ['warn', 'Reconnecting'],
  [Link.ENDED]: ['bad', 'Disconnected'],
}

const socketUrl = (deviceId) =>
  `${window.location.protocol === 'https:' ? 'wss' : 'ws'}://${window.location.host}/ws/user?deviceId=${encodeURIComponent(deviceId)}`

export default function DevicePage() {
  const { deviceId } = useParams()
  return <Device key={deviceId} deviceId={deviceId} />
}

function Device({ deviceId }) {
  const { recheck } = useUser()
  const [model] = useState(() => new DeviceModel({ url: socketUrl(deviceId) }))
  const view = useSyncExternalStore(model.subscribe, model.getView)
  const { data: rooms } = useApi('/api/user/devices')
  const [tab, setTab] = useState(null)
  const [listening, setListening] = useState(false)

  useEffect(() => {
    model.start()
    return () => model.stop()
  }, [model])

  // A refused socket looks like any other drop, so ask whether the session is still valid.
  useEffect(() => {
    if (view.link === Link.WAITING_RETRY || view.linkEndCode === 4401) recheck()
  }, [view.link, view.linkEndCode, recheck])

  const { link, online, role, peerId, state } = view
  const session = view.session.state
  const reasons = useMemo(
    () => controlReasons({ link, online, role, peerId, state, session }),
    [link, online, role, peerId, state, session],
  )
  const choices = useVideoChoices({ deviceId, model, view, reasons })
  const stats = useStats(model, session === Session.LIVE || session === Session.RECOVERING)

  const listed = rooms?.flatMap((room) => room.devices).find((device) => device.deviceId === deviceId)
  const identity = view.device?.identity
  const name = listed?.name || (identity ? `${identity.manufacturer} ${identity.model}` : 'Phone')
  const [tone, text] = LINK_TEXT[link] ?? (online ? ['good', 'Online'] : ['bad', 'Phone offline'])
  const parts = { deviceId, model, view, reasons, choices, stats }

  return (
    <div className={css.layout}>
      <TopBar>
        <h1>{name}</h1>
        <span role="status" aria-label="Connection">
          <State tone={tone}>{text}</State>
        </span>
      </TopBar>
      <main className={css.main}>
        <VideoStage {...parts} muted={!listening} />
        <Notices model={model} view={view} />
        <Controls {...parts} listening={listening} setListening={setListening} />
        <div className={css.status}>
          <KeyValues telemetry={view.telemetry} atMs={view.telemetryAtMs} online={online} />
          <PanelTabs open={tab} onOpen={setTab} tunnels={state?.tunnels ?? []} />
        </div>
        {tab && <Panel tab={tab} {...parts} />}
      </main>
    </div>
  )
}
