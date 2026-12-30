import { State } from '../../ui/ui.jsx'

/**
 * What an operator must know about a camera in the picture, in words. Nothing while all is normal.
 *
 * @param {object} props
 * @param {object} props.row from `recordingRows`
 */
export default function CameraStates({ row }) {
  return (
    <>
      {row.recording && <State tone="bad">Recording</State>}
      {row.disconnected && <State tone="warn">Unplugged</State>}
    </>
  )
}
