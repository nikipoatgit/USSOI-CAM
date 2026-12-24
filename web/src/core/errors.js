/** @file Failures in plain language for the operator. */

import { ErrorCode } from '../gen/ussoi/v1/ussoi_pb.js'

/** A failure to show to the operator. The message is plain text for people. */
export class OperatorError extends Error {
  /**
   * @param {number} code a proto `ErrorCode`
   * @param {string} message
   * @param {string} [requestId] finds the request in the logs of all three sides. Empty when there was none
   */
  constructor(code, message, requestId = '') {
    super(message)
    this.code = code
    this.requestId = requestId
  }
}

/** Used when an error comes without a message. */
const FALLBACK_TEXT = {
  [ErrorCode.INVALID_ARGUMENT]: 'The phone did not accept these settings.',
  [ErrorCode.FORBIDDEN]: 'Your account is not allowed to do this.',
  [ErrorCode.DEVICE_OFFLINE]: 'The phone is offline.',
  [ErrorCode.TIMEOUT]: 'The phone did not answer in time.',
  [ErrorCode.BUSY]: 'The phone is busy, or another operator holds the stream.',
  [ErrorCode.INVALID_STATE]: 'This is not possible right now.',
  [ErrorCode.UNSUPPORTED]: 'The phone does not support this.',
  [ErrorCode.NOT_FOUND]: 'Not found on the phone.',
  [ErrorCode.ANDROID_PERMISSION]: 'The app is missing an Android permission. Grant it on the phone.',
  [ErrorCode.CAMERA_ERROR]: 'The camera could not be used.',
  [ErrorCode.ENCODER_ERROR]: 'The phone could not encode video with these settings.',
  [ErrorCode.STORAGE_ERROR]: 'The phone could not write to its storage.',
  [ErrorCode.NO_UDP_PATH]: 'No UDP path between this browser and the phone.',
}

/**
 * Makes an OperatorError from a proto `Error`, keeping the sender's words when there are any.
 * @param {{code: number, message: string}} error
 * @param {string} [requestId]
 * @returns {OperatorError}
 */
export function fromProtoError(error, requestId = '') {
  const text = error.message || FALLBACK_TEXT[error.code] || 'The phone reported an unknown error.'
  return new OperatorError(error.code, text, requestId)
}

/**
 * Says why ICE found no path, as far as this browser can tell.
 * @param {object} path
 * @param {string} path.turnSelection the operator's TURN choice, for example `none`
 * @param {boolean} path.hasIceServers whether the stream got any STUN or TURN server
 * @param {boolean} path.hasTurn whether a TURN server is among them
 * @param {Set<string>} path.localTypes ICE candidate types this browser found, for example `srflx` or `relay`
 * @param {Set<string>} path.remoteTypes candidate types the phone sent
 * @returns {OperatorError} with the code `NO_UDP_PATH`
 */
export function explainNoUdpPath({ turnSelection, hasIceServers, hasTurn, localTypes, remoteTypes }) {
  let why
  if (turnSelection === 'none') {
    why = 'You chose no TURN server, so video needs a direct path. Set "TURN servers" to All servers under Network.'
  } else if (!hasIceServers) {
    why = 'The ground station has no STUN or TURN server configured, so video only works when both are on the same network.'
  } else if (remoteTypes.size === 0) {
    why = 'The phone offered no network address. Its network may be down.'
  } else if (!localTypes.has('srflx') && !localTypes.has('relay')) {
    why = 'This browser could not reach the STUN or TURN server. Its network probably blocks UDP.'
  } else if (hasTurn && !localTypes.has('relay')) {
    why = 'No TURN server answered and accepted the login. Choose others under Network, or ask an admin to check it.'
  } else if (hasTurn) {
    why = 'A TURN server answered, but the phone could not be reached through it. Choose others, or ask an admin to check it.'
  } else {
    why = 'One of the two networks blocks direct UDP. Use another network, or let an admin add a TURN server in the settings.'
  }
  return new OperatorError(ErrorCode.NO_UDP_PATH, `No UDP path to the phone, so there is no video. ${why}`)
}

/**
 * Why H264_UDP cannot run in this browser.
 * @param {object} [scope] replaces the global object in tests
 * @returns {string | null} text for the operator, or null when it can run
 */
export function h264Unavailable(scope = globalThis) {
  if (!scope.isSecureContext) return 'H.264 over UDP needs HTTPS or localhost. Open the ground station over HTTPS, or use WebRTC mode.'
  if (!scope.VideoDecoder) return 'This browser has no video decoder API (WebCodecs). Use a current Chrome or Edge, or WebRTC mode.'
  return null
}
