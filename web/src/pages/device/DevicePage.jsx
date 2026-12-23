import { useEffect, useMemo, useState, useSyncExternalStore } from 'react'
import { useParams } from 'react-router-dom'
import { Link } from '../../core/ControlClient.js'
import { DeviceModel } from '../../core/DeviceModel.js'
import { controlReasons } from '../../core/gating.js'
import { useApi, useUser } from '../../hooks.js'
import { Badge, Button, ErrorText, TopBar } from '../../ui/ui.jsx'
import css from './DevicePage.module.css'
import EventLog from './EventLog.jsx'
import InfoCard from './InfoCard.jsx'
import MapCard from './MapCard.jsx'
import RecordingCard from './RecordingCard.jsx'
import StreamCard from './StreamCard.jsx'
import TelemetryBar from './TelemetryBar.jsx'
import TunnelsCard from './TunnelsCard.jsx'
import useChoices from './useChoices.js'
import VideoStage from './VideoStage.jsx'

const LINK_TEXT = {
  [Link.STOPPED]: ['neutral', 'Not connected'],
  [Link.CONNECTING]: ['warn', 'Connecting'],
  [Link.READY]: ['good', 'Ground station connected'],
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
  const choices = useChoices(deviceId)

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
  const listed = rooms?.flatMap((room) => room.devices).find((device) => device.deviceId === deviceId)
  const identity = view.device?.identity
  const name = listed?.name || (identity ? `${identity.manufacturer} ${identity.model}` : 'Phone')
  const [linkTone, linkText] = LINK_TEXT[link]
  const parts = { model, view, reasons, choices }

  return (
    <div className={css.layout}>
      <TopBar>
        <h1>{name}</h1>
        <Badge tone={linkTone}>{linkText}</Badge>
        {link === Link.READY && <Badge tone={online ? 'good' : 'bad'}>{online ? 'Phone online' : 'Phone offline'}</Badge>}
      </TopBar>
      {link === Link.ENDED && (
        <div className={css.notice}>
          <ErrorText>{view.linkEndReason}</ErrorText>
          <Button onClick={() => model.start()}>Connect again</Button>
        </div>
      )}
      <main className={css.main}>
        <div className={css.primary}>
          <VideoStage {...parts} />
          <TelemetryBar telemetry={view.telemetry} atMs={view.telemetryAtMs} online={online} />
          <EventLog events={view.events} />
        </div>
        <aside className={css.side}>
          {link === Link.READY && reasons.general && <p className={css.hint}>{reasons.general}</p>}
          <StreamCard {...parts} />
          <RecordingCard {...parts} />
          <TunnelsCard {...parts} deviceId={deviceId} />
          {view.telemetry?.location && <MapCard location={view.telemetry.location} />}
          <InfoCard model={model} view={view} />
        </aside>
      </main>
    </div>
  )
}
