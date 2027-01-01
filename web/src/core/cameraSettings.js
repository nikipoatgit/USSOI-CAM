/** @file Light and zoom of the camera that fills the picture. */

/** Steps that are offered, as far as the camera can go. */
const ZOOMS = [1, 1.5, 2, 3, 4, 6, 8, 10]

/**
 * What can be changed on the camera in the picture now.
 * @param {object[]} cameras of the phone
 * @param {object} state the last `DeviceState`
 * @returns {{cameraId: string, hasLight: boolean, light: boolean, zooms: number[], zoom: number} | null} `zooms` is
 *   empty when it cannot zoom. Null with several cameras in the picture, or when it can do neither
 */
export function adjustableCamera(cameras, state) {
  const { view, video } = state?.stream ?? {}
  const ids = view?.cameraIds.length ? view.cameraIds : [video?.cameraId]
  const camera = ids.length === 1 && cameras.find((one) => one.cameraId === ids[0])
  if (!camera) return null
  const now = state.cameraSettings?.find((one) => one.cameraId === camera.cameraId)
  const zoom = now?.zoom ?? 1
  const steps = ZOOMS.filter((step) => step <= camera.maxZoom)
  // The phone may be at a step of another page.
  const zooms = steps.length > 1 ? [...new Set([...steps, zoom])].sort((a, b) => a - b) : []
  if (!camera.hasLight && !zooms.length) return null
  return { cameraId: camera.cameraId, hasLight: camera.hasLight, light: now?.light ?? false, zooms, zoom }
}
