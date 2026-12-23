import { useEffect, useRef, useState } from 'react'
import { TunnelState_Kind as Kind, TunnelState_Phase as Phase } from '../../gen/ussoi/v1/ussoi_pb.js'
import { fromProtoError } from '../../core/errors.js'
import { tunnelReason } from '../../core/gating.js'
import { useApi, useUser } from '../../hooks.js'
import { Badge, Button, Card, ErrorText } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './TunnelsCard.module.css'

const PHASES = {
  [Phase.OPENING]: ['warn', 'Opening'],
  [Phase.OPEN]: ['good', 'Open'],
  [Phase.RETRYING]: ['warn', 'Retrying'],
  [Phase.FAILED]: ['bad', 'Failed'],
}
const KINDS = { [Kind.USB]: 'USB', [Kind.BLUETOOTH]: 'Bluetooth' }

export default function TunnelsCard({ model, view, reasons, deviceId }) {
  const tunnels = view.state?.tunnels ?? []
  const viewer = useUser().user.role === 'viewer'
  return (
    <Card title="Serial tunnels">
      {tunnels.length === 0 && <p className={ui.muted}>No USB or Bluetooth serial device is attached to the phone.</p>}
      {tunnels.length > 0 && viewer && tunnels.map((tunnel) => <Tunnel key={tunnel.tunnelId} tunnel={tunnel} model={model} general={reasons.general} />)}
      {tunnels.length > 0 && !viewer && <TunnelsWithTools tunnels={tunnels} model={model} general={reasons.general} deviceId={deviceId} />}
    </Card>
  )
}

/** Adds the tool addresses, which only operators and admins may ask for. */
function TunnelsWithTools({ tunnels, model, general, deviceId }) {
  const { data: routes, error, reload } = useApi('/api/device/tunnels', { body: { deviceId }, everyMs: 5000 })
  const phases = tunnels.map((tunnel) => `${tunnel.tunnelId}:${tunnel.phase}`).join()
  useEffect(() => {
    reload()
  }, [phases, reload])
  return (
    <>
      <ErrorText>{error}</ErrorText>
      {tunnels.map((tunnel) => (
        <Tunnel
          key={tunnel.tunnelId}
          tunnel={tunnel}
          model={model}
          general={general}
          route={routes?.find((route) => route.tunnelId === tunnel.tunnelId)}
        />
      ))}
    </>
  )
}

function Tunnel({ tunnel, model, general, route }) {
  const [tone, text] = PHASES[tunnel.phase] ?? ['neutral', 'Closed']
  const running = [Phase.OPENING, Phase.OPEN, Phase.RETRYING].includes(tunnel.phase)
  const command = running ? 'stopTunnel' : 'startTunnel'
  const label = running ? 'Close' : 'Open'
  return (
    <div className={css.tunnel}>
      <div className={css.head}>
        <span>
          {tunnel.name || tunnel.tunnelId} <span className={ui.muted}>{KINDS[tunnel.kind]}</span>
        </span>
        <Badge tone={tone}>{text}</Badge>
        <Button reason={tunnelReason(general, tunnel)} onClick={() => model.command(`${label} tunnel`, command, { tunnelId: tunnel.tunnelId })}>
          {label}
        </Button>
      </div>
      {tunnel.error && <ErrorText>{fromProtoError(tunnel.error).message}</ErrorText>}
      {route && running && (
        <>
          <CopyUrl label="Control" token={route.token} mode="control" />
          <CopyUrl label="Listen" token={route.token} mode="listen" />
          <p className={ui.muted}>
            {route.phoneConnected ? 'Phone connected' : 'Phone not connected yet'}, {route.controllers} controlling, {route.listeners} listening
          </p>
        </>
      )}
    </div>
  )
}

function CopyUrl({ label, token, mode }) {
  const input = useRef(null)
  const [copied, setCopied] = useState(false)
  const scheme = window.location.protocol === 'https:' ? 'wss' : 'ws'
  const url = `${scheme}://${window.location.host}/ws/data?token=${encodeURIComponent(token)}&mode=${mode}`
  const copy = () => {
    // navigator.clipboard is missing on plain-HTTP pages, so use the older way everywhere.
    input.current.select()
    setCopied(document.execCommand('copy'))
  }
  return (
    <div className={css.url}>
      <span className={ui.muted}>{label}</span>
      <input ref={input} readOnly value={url} aria-label={`${label} address`} onFocus={(e) => e.target.select()} />
      <Button onClick={copy}>{copied ? 'Copied' : 'Copy'}</Button>
    </div>
  )
}
