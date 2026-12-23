import { useState } from 'react'
import { loadChoices, saveChoices } from '../../core/videoSettings.js'

/** What the operator last picked for this phone: { mode, audio, stream, record, recordAudio, set }. */
export default function useChoices(deviceId) {
  const [choices, setChoices] = useState(() => loadChoices(deviceId))
  const set = (changes) => {
    const next = { ...choices, ...changes }
    setChoices(next)
    saveChoices(deviceId, next)
  }
  return { ...choices, set }
}
