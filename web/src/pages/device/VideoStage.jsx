import { useEffect, useRef, useState } from 'react'
import { StreamMode, StreamState_Phase as Phase } from '../../gen/ussoi/v1/ussoi_pb.js'
import { megabits } from '../../core/format.js'
import { Session } from '../../core/StreamSession.js'
import { summarise } from '../../core/streamStats.js'
import { Button } from '../../ui/ui.jsx'
import css from './VideoStage.module.css'

const STATE_TEXT = {
  [Session.IDLE]: 'No video. Press Start in the Stream panel.',
  [Session.REQUESTING]: 'Asking the phone to open its camera…',
  [Session.NEGOTIATING]: 'Looking for a direct UDP path to the phone…',
  [Session.RECOVERING]: 'Connection interrupted, trying to recover…',
  [Session.STOPPING]: 'Stopping…',
}

export default function VideoStage({ model, view, reasons }) {
  const stage = useRef(null)
  const { session } = view
  const stream = view.state?.stream
  const running = session.state === Session.LIVE || session.state === Session.RECOVERING
  const stats = useStats(model, running)

  let message = session.state === Session.FAILED ? session.error?.message : STATE_TEXT[session.state]
  if (session.state === Session.IDLE && reasons.foreign) message = 'Another operator is streaming from this phone.'
  if (session.state === Session.IDLE && stream?.phase === Phase.FAILED && stream.error) message = stream.error.message
  if (session.state === Session.LIVE) {
    if (stream?.paused) message = 'Paused'
    else if (stats?.waiting) message = 'Waiting for a key frame…'
  }

  return (
    <section className={css.stage} ref={stage}>
      {session.mode === StreamMode.H264_UDP && session.player && <Canvas player={session.player} />}
      {session.mode === StreamMode.WEBRTC && session.mediaStream && <Video mediaStream={session.mediaStream} />}
      {message && (
        <p className={`${css.message} ${session.state === Session.FAILED ? css.failed : ''}`} role="status">
          {message}
        </p>
      )}
      {running && stats && <Stats stats={stats} mode={session.mode} />}
      <div className={css.fullscreen}>
        <Button onClick={() => (document.fullscreenElement ? document.exitFullscreen() : stage.current.requestFullscreen())}>Full screen</Button>
      </div>
    </section>
  )
}

function Canvas({ player }) {
  const canvas = useRef(null)
  useEffect(() => {
    player.attach(canvas.current)
    return () => player.attach(null)
  }, [player])
  return <canvas ref={canvas} className={css.picture} />
}

function Video({ mediaStream }) {
  const video = useRef(null)
  const [muted, setMuted] = useState(true)
  const [hasAudio, setHasAudio] = useState(false)
  useEffect(() => {
    const element = video.current
    element.srcObject = mediaStream
    return () => {
      element.srcObject = null
    }
  }, [mediaStream])
  return (
    <>
      {/* Browsers only autoplay muted video, so sound starts with a click. */}
      <video
        ref={video}
        className={css.picture}
        autoPlay
        playsInline
        muted={muted}
        onLoadedMetadata={() => setHasAudio(mediaStream.getAudioTracks().length > 0)}
      />
      {hasAudio && (
        <div className={css.sound}>
          <Button onClick={() => setMuted(!muted)}>{muted ? 'Unmute' : 'Mute here'}</Button>
        </div>
      )}
    </>
  )
}

function Stats({ stats, mode }) {
  return (
    <dl className={css.stats}>
      <dt>{mode === StreamMode.H264_UDP ? 'H.264 UDP' : 'WebRTC'}</dt>
      <dd>{stats.fps} fps</dd>
      <dd>{megabits(stats.bitrateBps)}</dd>
      <dd>{stats.framesLost} lost</dd>
      <dd>{stats.path ?? 'path unknown'}</dd>
      {stats.rttMs !== null && <dd>{stats.rttMs} ms RTT</dd>}
    </dl>
  )
}

function useStats(model, running) {
  const [stats, setStats] = useState(null)
  useEffect(() => {
    if (!running) return undefined
    let previous = null
    const timer = setInterval(async () => {
      const totals = await model.session.readTotals(performance.now())
      if (!totals) return
      setStats(summarise(previous, totals))
      previous = totals
    }, 1000)
    return () => {
      clearInterval(timer)
      setStats(null)
    }
  }, [model, running])
  return stats
}
