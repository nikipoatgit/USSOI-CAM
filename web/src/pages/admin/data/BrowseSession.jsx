import { useEffect, useMemo, useState, useSyncExternalStore } from 'react'
import { socketUrl } from '../../../api.js'
import { BrowseClient } from '../../../core/BrowseClient.js'
import { accessProblem, isReady } from '../../../core/browseUtils.js'
import { PERSONAL_DATA } from '../../../core/features.js'
import { Button, ErrorText } from '../../../ui/ui.jsx'
import ui from '../../../ui/ui.module.css'
import Contacts from './Contacts.jsx'
import Files from './Files.jsx'
import Messages from './Messages.jsx'
import Notifications from './Notifications.jsx'

/** The tabs, which are also the names of the switches in the phone app. Only files without PERSONAL_DATA. */
const TABS = PERSONAL_DATA ? { Files, Messages, Notifications, Contacts } : { Files }

/**
 * Owns the connection to the phone for one visit. When it ends, what the server saved stays readable.
 *
 * @param {object} props
 * @param {string} props.browseSessionId id of the visit from `/api/admin/browse/open`; its socket can be opened once
 * @param {?string} props.unavailableReason why the phone did not open it, or null
 * @param {function(): void} props.onAgain asks for the password again
 */
export default function BrowseSession({ browseSessionId, unavailableReason, onAgain }) {
  const [client, setClient] = useState(null)
  const [ended, setEnded] = useState(unavailableReason)

  useEffect(() => {
    if (unavailableReason) return undefined
    let made
    // A moment later, because an id works once and React may mount twice while developing.
    const timer = setTimeout(() => {
      made = new BrowseClient({ url: socketUrl('/ws/admin/browse', { browseSessionId }), onEnd: setEnded })
      setClient(made)
    })
    return () => {
      clearTimeout(timer)
      made?.close()
    }
  }, [browseSessionId, unavailableReason])

  return (
    <>
      {ended && (
        <>
          <ErrorText>{ended} Below is what was saved before.</ErrorText>
          <div>
            <Button onClick={onAgain}>Open again</Button>
          </div>
        </>
      )}
      <Tabs client={ended ? null : client} browseSessionId={browseSessionId} ended={Boolean(ended)} />
    </>
  )
}

/** Stands in for the client while there is none. */
const NOTHING = { subscribe: () => () => {}, getSnapshot: () => null }

/**
 * The tabs of the visit. A tab that was opened stays, so that nobody loses the place when changing tabs. Each tab gets
 * `data`: `{ browseSessionId, live }`, where `live` is null when the phone or its switch does not allow access.
 */
function Tabs({ client, browseSessionId, ended }) {
  const { subscribe, getSnapshot } = client ?? NOTHING
  const access = useSyncExternalStore(subscribe, getSnapshot)
  const [tab, setTab] = useState('Files')
  const [opened, setOpened] = useState(['Files'])
  const saved = useMemo(() => ({ browseSessionId, live: null }), [browseSessionId])
  const live = useMemo(() => ({ browseSessionId, live: client }), [browseSessionId, client])
  if (!access && !ended) return <p className={ui.muted}>Connecting…</p>

  const open = (name) => {
    setTab(name)
    if (!opened.includes(name)) setOpened([...opened, name])
  }
  return (
    <>
      {PERSONAL_DATA && (
        <nav className={ui.tabs} aria-label="Data">
          {Object.keys(TABS).map((name) => (
            <button key={name} type="button" className={ui.tab} aria-pressed={name === tab} onClick={() => open(name)}>
              {name}
            </button>
          ))}
        </nav>
      )}
      {opened.map((name) => {
        const Tab = TABS[name]
        const state = access?.[name.toLowerCase()]
        return (
          <section key={name} className={ui.section} aria-label={name} hidden={name !== tab}>
            {access && !isReady(state) && <p>{accessProblem(name, state)}</p>}
            <Tab data={isReady(state) ? live : saved} />
          </section>
        )
      })}
    </>
  )
}
