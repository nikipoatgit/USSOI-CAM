import { Button } from '../../ui/ui.jsx'

// The whole page, so that Stop, the recording and the connection stay in view.
const toggle = () => (document.fullscreenElement ? document.exitFullscreen() : document.documentElement.requestFullscreen())

/** Opens and closes the full screen. Nothing in a browser that cannot do it. */
export default function FullScreenButton() {
  return document.fullscreenEnabled ? <Button onClick={toggle}>Full screen</Button> : null
}
