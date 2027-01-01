/**
 * Lets the browser save a file that the page has made.
 * @param {string} name of the file
 * @param {string} type its MIME type
 * @param {string[]} pieces its text, in parts
 */
export function saveFile(name, type, pieces) {
  const url = URL.createObjectURL(new Blob(pieces, { type }))
  Object.assign(document.createElement('a'), { href: url, download: name }).click()
  setTimeout(() => URL.revokeObjectURL(url), 10_000)
}
