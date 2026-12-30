/** @file Errors that the operator gets as the answer to a request. */

/** A request that cannot be done. The message is shown to the operator. */
export class Refusal extends Error {
  /**
   * @param {number} code a proto `ErrorCode`
   * @param {string} message a plain sentence
   */
  constructor(code, message) {
    super(message)
    this.code = code
  }

  /** The same as fields of the proto message `Error`. */
  toProto() {
    return { code: this.code, message: this.message }
  }
}
