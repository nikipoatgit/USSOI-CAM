/** @file Lets the browser save files that the page has made. */

/**
 * @param {string} name of the file
 * @param {Blob} blob its content
 */
export function saveBlob(name, blob) {
  const url = URL.createObjectURL(blob)
  Object.assign(document.createElement('a'), { href: url, download: name }).click()
  setTimeout(() => URL.revokeObjectURL(url), 10_000)
}

/**
 * @param {string} name of the file
 * @param {string} type its MIME type
 * @param {string[]} pieces its text, in parts
 */
export const saveFile = (name, type, pieces) => saveBlob(name, new Blob(pieces, { type }))
