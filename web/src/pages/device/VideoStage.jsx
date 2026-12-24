import { useEffect, useRef } from 'react'
import { StreamMode, StreamState_Phase as Phase } from '../../gen/ussoi/v1/ussoi_pb.js'
import { megabits } from '../../core/format.js'
import { Session, isIdle } from '../../core/StreamSession.js'
import { Button, State } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './VideoStage.module.css'

/** What the video area says while there is no steady picture. */
const STATE_TEXT = {
  [Session.REQUESTING]: 'Opening the camera on the phone…',
  [Session.NEGOTIATING]: 'Connecting to the phone…',
  [Session.RECOVERING]: 'Connection interrupted, trying to recover…',
  [Session.STOPPING]: 'Stopping…',
}

// The whole page, so that Stop, the recording and the connection stay in view.
const toggleFullScreen = () => (document.fullscreenElement ? document.exitFullscreen() : document.documentElement.requestFullscreen())

/**
 * The video, or in words why there is none. An error of this browser's stream goes before the last one of the phone.
 *
 * @param {object} props
 * @param {object} props.view snapshot of the DeviceModel
 * @param {object} props.reasons from `controlReasons`
 * @param {object} props.choices from `useVideoChoices`
 * @param {?object} props.stats from `useStreamStats`
 * @param {boolean} props.muted whether the sound is off
 */
export default function VideoStage({ view, reasons, choices, stats, muted }) {
  const { session, online } = view
  const stream = view.state?.stream
  const idle = isIdle(session.state)

  let error = session.state === Session.FAILED ? session.error?.message : null
  if (session.state === Session.IDLE && stream?.phase === Phase.FAILED) error = stream.error?.message
  let message = STATE_TEXT[session.state]
  if (idle && reasons.viewer) message = `${online && reasons.foreign ? 'An operator is streaming. ' : ''}${reasons.general}`
  else if (idle) message = reasons.startStream || choices.missing || (error ? null : 'Press Start for video.')
  if (session.state === Session.LIVE) {
    if (stream?.paused) message = 'Paused'
    else if (stream?.pausedByLink) message = 'Video paused: weak connection. It comes back by itself.'
    else if (stats?.waiting) message = 'Waiting for a complete picture…'
  }
  if (message && error?.includes(message)) message = null

  return (
    <section className={css.stage} aria-label="Video">
      {session.mode === StreamMode.H264_UDP && session.player && <Canvas player={session.player} />}
      {session.mode === StreamMode.WEBRTC && session.mediaStream && <Video mediaStream={session.mediaStream} muted={muted} />}
      {(error || message) && (
        <div className={css.message} role="status" aria-label="Video state">
          {error && <p className={ui.bad}>{error}</p>}
          {message && <p>{message}</p>}
        </div>
      )}
      {!idle && document.fullscreenEnabled && (
        <div className={css.fullScreen}>
          <Button onClick={toggleFullScreen}>Full screen</Button>
        </div>
      )}
      {session.state === Session.LIVE && (
        <div className={css.stats} aria-label="Stream">
          <State tone="good">Live</State>
          {stats && (
            <>
              <span>{stats.fps} fps</span>
              <span>{megabits(stats.bitrateBps)}</span>
              {stats.rttMs !== null && <span>{stats.rttMs} ms</span>}
            </>
          )}
          {stream?.linkBitrateLimitBps > 0 && !stream.pausedByLink && <State tone="warn">Weak connection, video reduced</State>}
        </div>
      )}
    </section>
  )
}

/** The picture in H264_UDP mode. The H264Player draws into this canvas while it is mounted. */
function Canvas({ player }) {
  const canvas = useRef(null)
  useEffect(() => {
    player.attach(canvas.current)
    return () => player.attach(null)
  }, [player])
  return <canvas ref={canvas} className={css.picture} />
}

/** The picture and sound in WebRTC mode. */
function Video({ mediaStream, muted }) {
  const video = useRef(null)
  useEffect(() => {
    const element = video.current
    element.srcObject = mediaStream
    return () => {
      element.srcObject = null
    }
  }, [mediaStream])
  // Browsers only autoplay muted video, so sound starts with a click.
  return <video ref={video} className={css.picture} autoPlay playsInline muted={muted} />
}
