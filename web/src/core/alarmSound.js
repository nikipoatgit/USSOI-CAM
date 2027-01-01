/** @file The sound of an alert in this browser. */

const BEEPS = 9
const EVERY_S = 0.5
const LENGTH_S = 0.3

/** Made at the first alert. The browser lets it sound once the user has pressed anything on the page. */
let audio

/** Beeps for about 4 seconds. Without permission to make sounds it does nothing. */
export async function soundAlert() {
  try {
    audio ??= new AudioContext()
    if (audio.state !== 'running') await audio.resume()
  } catch {
    return
  }
  for (let beep = 0; beep < BEEPS; beep++) {
    const at = audio.currentTime + beep * EVERY_S
    const tone = audio.createOscillator()
    const volume = audio.createGain()
    tone.frequency.value = beep % 2 ? 660 : 880
    volume.gain.setValueAtTime(0, at)
    volume.gain.linearRampToValueAtTime(0.4, at + 0.02)
    volume.gain.setValueAtTime(0.4, at + LENGTH_S - 0.05)
    volume.gain.linearRampToValueAtTime(0, at + LENGTH_S)
    tone.connect(volume).connect(audio.destination)
    tone.start(at)
    tone.stop(at + LENGTH_S)
  }
}
