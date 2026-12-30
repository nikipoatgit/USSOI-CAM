import { useEffect, useRef, useState } from 'react'
import { TunnelPath as Path, TunnelState_Kind as Kind, TunnelState_Phase as Phase, TunnelTransport as Transport } from '../../gen/ussoi/v1/ussoi_pb.js'
import { api, socketUrl } from '../../api.js'
import { fromProtoError } from '../../core/errors.js'
import { useApi, useUser } from '../../hooks.js'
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
/** The way the bytes take now, in words. An open tunnel without one is looking for a way. */
const PATHS = { [Path.WEBSOCKET]: 'over WebSocket', [Path.UDP]: 'over UDP', [Path.UDP_TURN]: 'over UDP/TCP (TURN)' }
const KINDS = { [Kind.USB]: 'USB', [Kind.BLUETOOTH]: 'Bluetooth' }

/** The Tunnels tab: the serial devices at the phone and the state of their tunnels. Viewers see only the state. */
export default function Tunnels({ model, view, reasons, deviceId }) {
  const tunnels = view.state?.tunnels ?? []
  if (!tunnels.length) return <p className={ui.muted}>No USB or Bluetooth serial device is attached to the phone.</p>
  if (reasons.viewer) return tunnels.map((tunnel) => <Tunnel key={tunnel.tunnelId} tunnel={tunnel} />)
  return <TunnelsWithTools tunnels={tunnels} model={model} view={view} general={reasons.general} deviceId={deviceId} />
}

/**
 * Adds the controls and the tool addresses, which only operators and admins may use. The addresses are read again every
 * 5 seconds, and at once when the phase of a tunnel changes.
 */
function TunnelsWithTools({ tunnels, model, view, general, deviceId }) {
  const { user } = useUser()
  const [chosen, setChosen] = useState({}) // by tunnel id, until the tunnel is opened with it
  const { data: routes, error, reload } = useApi('/api/tunnels/list', { body: { deviceId }, everyMs: 5000 })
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
        const { tunnelId } = tunnel
        const transport = (!running && chosen[tunnelId]) || tunnel.transport
        const open = (transport) => model.command('Opening the tunnel', 'startTunnel', { tunnelId, transport })
        const command = () => (running ? model.command('Closing the tunnel', 'stopTunnel', { tunnelId }) : open(transport))
        const choose = (next) => {
          setChosen({ ...chosen, [tunnelId]: next })
          return running && open(next)
        }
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
            {view.supportsUdpTunnels && tunnel.transport !== Transport.UNSPECIFIED && (
              <TransportChoice value={transport} hasTurn={view.turnServers.length > 0} disabled={Boolean(general)} onChange={choose} />
            )}
            {route && running && <Tools route={route} />}
            {route && user.role === 'admin' && <PortChoice deviceId={deviceId} route={route} onDone={reload} />}
            {route && <PortText route={route} />}
          </Tunnel>
        )
      })}
    </>
  )
}

/**
 * How the serial data travels between phone and server. An open tunnel connects again after a change.
 *
 * @param {object} props
 * @param {number} props.value a `TunnelTransport`
 * @param {boolean} props.hasTurn whether there is a TURN server
 * @param {boolean} props.disabled
 * @param {function(number): void} props.onChange
 */
export function TransportChoice({ value, hasTurn, disabled, onChange }) {
  return (
    <Field label="Path">
      <select value={value} disabled={disabled} onChange={(event) => onChange(Number(event.target.value))}>
        <option value={Transport.AUTO}>Automatic</option>
        <option value={Transport.WEBSOCKET}>WebSocket</option>
        <option value={Transport.UDP}>UDP</option>
        <option value={Transport.UDP_TURN} disabled={!hasTurn && value !== Transport.UDP_TURN}>
          {hasTurn ? 'UDP/TCP (TURN)' : 'UDP/TCP (TURN), no server added'}
        </option>
      </select>
    </Field>
  )
}

/** Name, state and error of one tunnel. `button` stands beside the name and `children` below. */
export function Tunnel({ tunnel, button, children }) {
  let [tone, text] = PHASES[tunnel.phase] ?? ['muted', 'Closed']
  // Phones that cannot choose do not report a path.
  if (tunnel.phase === Phase.OPEN && tunnel.transport !== Transport.UNSPECIFIED) {
    if (PATHS[tunnel.activePath]) text = `Open ${PATHS[tunnel.activePath]}`
    else [tone, text] = ['warn', 'Reconnecting']
  }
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

/**
 * Opens a plain TCP and UDP port on the server for programs without WebSocket. For admins. The server chooses the
 * number.
 *
 * @param {object} props
 * @param {string} props.deviceId
 * @param {object} props.route the tunnel from `/api/tunnels/list`
 * @param {function(): Promise<void>} props.onDone reads the list again
 */
function PortChoice({ deviceId, route, onDone }) {
  const [wanted, setWanted] = useState(null) // while the server is asked
  const [error, setError] = useState(null)
  const choose = async (openTo) => {
    const question = 'Open this port to the network? Everyone who can reach it controls the serial device, without a password.'
    if (openTo === 'network' && !window.confirm(question)) return
    setWanted(openTo)
    try {
      await api('/api/tunnels/set-port', { deviceId, tunnelId: route.tunnelId, openTo })
      setError(null)
    } catch (failure) {
      setError(failure.message)
    }
    await onDone()
    setWanted(null)
  }
  return (
    <>
      <Field label="TCP and UDP port">
        <select value={wanted ?? route.portOpenTo} disabled={wanted !== null} onChange={(event) => choose(event.target.value)}>
          <option value="off">Off</option>
          <option value="server">This server only</option>
          <option value="network">Network</option>
        </select>
      </Field>
      <ErrorText>{error}</ErrorText>
    </>
  )
}

/** Says which port programs can use, or why it is not open. Nothing while it is off. */
export function PortText({ route }) {
  if (route.portError) return <ErrorText>{route.portError}</ErrorText>
  if (route.portOpenTo === 'server') return <p>Port {route.port} at 127.0.0.1, on the server only</p>
  if (route.portOpenTo === 'network') return <p>Port {route.port} at the address of the server, without a password</p>
  return null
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
  const url = socketUrl('/ws/tunnel', { token, mode })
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
