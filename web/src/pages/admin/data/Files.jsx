import { useMemo, useState } from 'react'
import { api } from '../../../api.js'
import { enterFolder, sortEntries } from '../../../core/browseUtils.js'
import { bytes, dateTime } from '../../../core/format.js'
import { Button, ErrorText } from '../../../ui/ui.jsx'
import ui from '../../../ui/ui.module.css'
import css from './data.module.css'
import LongList, { SavedAt } from './LongList.jsx'
import RowMenu from './RowMenu.jsx'
import { useBrowseList } from './useBrowseList.js'

/** The first step of every way: the list of the phone's storages, which has no path of its own. */
const STORAGES = { name: 'Storages', path: '' }

/**
 * Starts a download. The browser saves it like any download, so nothing is held in this page. An error does not leave
 * the page.
 *
 * @param {string} downloadId from `/api/admin/browse/start-download`
 */
function save(downloadId) {
  const link = document.createElement('a')
  link.href = `/api/admin/browse/download-file?downloadId=${encodeURIComponent(downloadId)}`
  link.download = ''
  document.body.append(link)
  link.click()
  link.remove()
}

/**
 * The folders of the phone. Files and folders can be downloaded while the phone is there, a folder as a ZIP file. The
 * list of storages offers no download.
 *
 * @param {object} props
 * @param {{visit: object, live: ?object}} props.data the visit, and the connection to the phone if there is
 *   one
 */
export default function Files({ data }) {
  const [trail, setTrail] = useState([STORAGES])
  const { path } = trail.at(-1)
  const { visit, live } = data
  const { entries, error, savedAt, reload } = useBrowseList(data, 'folder', 'listFolder', path)
  const sorted = useMemo(() => entries && sortEntries(entries), [entries])
  const [menu, setMenu] = useState(null)
  const [asking, setAsking] = useState(null)
  const [failed, setFailed] = useState(null)

  /** Opens a folder, or goes back to one that is already on the way. */
  const go = (step) => {
    setMenu(null)
    setFailed(null)
    setTrail(enterFolder(trail, step))
  }
  const download = async (entry) => {
    setFailed(null)
    setAsking(entry.name)
    try {
      save((await api('/api/admin/browse/start-download', { browseSessionId: visit.browseSessionId, path: entry.path })).downloadId)
    } catch (failure) {
      setFailed(`"${entry.name}" was not downloaded. ${failure.message}`)
    } finally {
      setAsking(null)
    }
  }
  /** Opens the menu at the mouse, or below the first button of the row for the menu key. */
  const openMenu = (event, entry) => {
    event.preventDefault()
    const returnTo = event.currentTarget.querySelector('button')
    const at = returnTo.getBoundingClientRect()
    // The menu key gives no useful place.
    const byMouse = event.clientX > 0 || event.clientY > 0
    setMenu({ entry, returnTo, x: byMouse ? event.clientX : at.left, y: byMouse ? event.clientY : at.bottom })
  }

  return (
    <>
      <div className={ui.pageHead}>
        <nav className={css.trail} aria-label="Folder">
          {trail.map((step, i) =>
            i === trail.length - 1 ? (
              <strong key={step.path} aria-current="location">
                {step.name}
              </strong>
            ) : (
              <span key={step.path}>
                <button type="button" onClick={() => go(step)}>
                  {step.name}
                </button>
                ›
              </span>
            ),
          )}
        </nav>
        {live && (
          <Button kind="plain" onClick={reload}>
            Reload
          </Button>
        )}
      </div>
      <ErrorText>{failed}</ErrorText>
      <p role="status" className={ui.muted} hidden={!asking}>
        {asking && `Asking the phone for "${asking}"…`}
      </p>
      {!live && <SavedAt at={savedAt} />}
      <LongList key={path} entries={sorted} error={error} empty={live || savedAt ? 'This folder is empty.' : 'This folder was not saved yet.'}>
        {(entry) => (
          <li key={entry.path} className={ui.row} onContextMenu={live && path ? (event) => openMenu(event, entry) : undefined}>
            {entry.isFolder ? (
              <button type="button" className={`${ui.rowMain} ${css.open}`} onClick={() => go(entry)}>
                <strong>{entry.name}</strong>
                <small>Folder{entry.modifiedAtMs > 0 && `, ${dateTime(entry.modifiedAtMs)}`}</small>
              </button>
            ) : (
              <span className={ui.rowMain}>
                <strong>{entry.name}</strong>
                <small>
                  {bytes(entry.sizeBytes)}, {dateTime(entry.modifiedAtMs)}
                </small>
              </span>
            )}
            {live && path && (
              <Button kind="plain" aria-label={`Download ${entry.name}`} onClick={() => download(entry)}>
                Download
              </Button>
            )}
          </li>
        )}
      </LongList>
      {live && menu && (
        <RowMenu
          key={`${menu.entry.path} ${menu.x} ${menu.y}`}
          {...menu}
          label={menu.entry.name}
          items={{ Download: () => download(menu.entry) }}
          onClose={() => setMenu(null)}
        />
      )}
    </>
  )
}
