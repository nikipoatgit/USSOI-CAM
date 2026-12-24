import { useEffect, useRef, useState } from 'react'
import { TunnelState_Kind as Kind, TunnelState_Phase as Phase } from '../../gen/ussoi/v1/ussoi_pb.js'
import { socketUrl } from '../../api.js'
import { fromProtoError } from '../../core/errors.js'
import { useApi } from '../../hooks.js'
import { Button, ErrorText, Field, State } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './Panel.module.css'

/** Tone and word of each phase. Any other phase shows as closed. */
const PHASES = {
  [Phase.OPENING]: ['warn', 'Opening'],
  [Phase.OPEN]: ['good', 'Open'],
  [Phase.RETRYING]: ['warn', 'Retrying'],
  [Phase.FAILED]: ['bad', 'Failed'],
}
const KINDS = { [Kind.USB]: 'USB', [Kind.BLUETOOTH]: 'Bluetooth' }

/** The Tunnels tab: the serial devices at the phone and the state of their tunnels. Viewers see only the state. */
export default function Tunnels({ model, view, reasons, deviceId }) {
  const tunnels = view.state?.tunnels ?? []
  if (!tunnels.length) return <p className={ui.muted}>No USB or Bluetooth serial device is attached to the phone.</p>
  if (reasons.viewer) return tunnels.map((tunnel) => <Tunnel key={tunnel.tunnelId} tunnel={tunnel} />)
  return <TunnelsWithTools tunnels={tunnels} model={model} general={reasons.general} deviceId={deviceId} />
}

/**
 * Adds the controls and the tool addresses, which only operators and admins may use. The addresses are read again every
 * 5 seconds, and at once when the phase of a tunnel changes.
 */
function TunnelsWithTools({ tunnels, model, general, deviceId }) {
  const { data: routes, error, reload } = useApi('/api/device/tunnels', { body: { deviceId }, everyMs: 5000 })
  const phases = tunnels.map((tunnel) => `${tunnel.tunnelId}:${tunnel.phase}`).join()
  const asked = useRef(phases) // useApi asks for the first ones
  useEffect(() => {
    if (asked.current === phases) return
    asked.current = phases
    reload()
  }, [phases, reload])
  return (
    <>
      <ErrorText>{error}</ErrorText>
      {tunnels.map((tunnel) => {
        const running = [Phase.OPENING, Phase.OPEN, Phase.RETRYING].includes(tunnel.phase)
        const route = routes?.find(({ tunnelId }) => tunnelId === tunnel.tunnelId)
        const command = () =>
          model.command(running ? 'Closing the tunnel' : 'Opening the tunnel', running ? 'stopTunnel' : 'startTunnel', { tunnelId: tunnel.tunnelId })
        return (
          <Tunnel
            key={tunnel.tunnelId}
            tunnel={tunnel}
            button={
              <Button reason={general} onClick={command}>
                {running ? 'Close' : 'Open'}
              </Button>
            }
          >
            {route && running && <Tools route={route} />}
          </Tunnel>
        )
      })}
    </>
  )
}

/** Name, state and error of one tunnel. `button` stands beside the name and `children` below. */
function Tunnel({ tunnel, button, children }) {
  const [tone, text] = PHASES[tunnel.phase] ?? ['muted', 'Closed']
  return (
    <section className={css.group}>
      <div className={css.head}>
        <div>
          <h2>{tunnel.name || tunnel.tunnelId}</h2>
          <span className={ui.muted}>{KINDS[tunnel.kind]} </span>
          {tone === 'muted' ? <span className={ui.muted}>closed</span> : <State tone={tone}>{text}</State>}
        </div>
        {button}
      </div>
      {tunnel.error && <ErrorText>{fromProtoError(tunnel.error).message}</ErrorText>}
      {children}
    </section>
  )
}

/** The addresses for serial tools and how many are connected. */
function Tools({ route }) {
  return (
    <>
      <Address label="Control address" token={route.token} mode="control" />
      <Address label="Listen-only address" token={route.token} mode="listen" />
      <p className={`${ui.muted} ${ui.small}`}>
        {!route.phoneConnected && 'Phone not connected yet, '}
        {route.controllers} controlling, {route.listeners} listening
      </p>
    </>
  )
}

/**
 * A WebSocket address to copy into a serial tool. The token in it gives access, so it must not be logged.
 *
 * @param {object} props
 * @param {string} props.label
 * @param {string} props.token token of the tunnel
 * @param {('control'|'listen')} props.mode whether the tool may also send
 */
function Address({ label, token, mode }) {
  const input = useRef(null)
  const [copied, setCopied] = useState(false)
  const url = socketUrl('/ws/data', { token, mode })
  const copy = () => {
    // navigator.clipboard is missing on plain-HTTP pages, so use the older way everywhere.
    input.current.select()
    setCopied(document.execCommand('copy'))
  }
  return (
    <div className={css.address}>
      <Field label={label}>
        <input ref={input} readOnly value={url} onFocus={(e) => e.target.select()} />
      </Field>
      <Button aria-label={copied ? 'Copied' : `Copy ${label.toLowerCase()}`} onClick={copy}>
        {copied ? 'Copied' : 'Copy'}
      </Button>
    </div>
  )
}
