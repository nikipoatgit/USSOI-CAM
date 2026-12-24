import { useEffect, useMemo, useState, useSyncExternalStore } from 'react'
import { socketUrl } from '../../../api.js'
import { BrowseClient } from '../../../core/BrowseClient.js'
import { accessProblem, isReady } from '../../../core/browse.js'
import { PERSONAL_DATA } from '../../../core/features.js'
import { Button, ErrorText } from '../../../ui/ui.jsx'
import ui from '../../../ui/ui.module.css'
import Contacts from './Contacts.jsx'
import Files from './Files.jsx'
import Messages from './Messages.jsx'
import Notifications from './Notifications.jsx'

const TABS = PERSONAL_DATA ? { Files, Messages, Notifications, Contacts } : { Files }

export default function Browser({ browseId, problem, onAgain }) {
  const [client, setClient] = useState(null)
  const [ended, setEnded] = useState(problem)

  useEffect(() => {
    if (problem) return undefined
    let made
    // A moment later, because an id works once and React may mount twice while developing.
    const timer = setTimeout(() => {
      made = new BrowseClient({ url: socketUrl('/ws/admin/browse', { browseId }), onEnd: setEnded })
      setClient(made)
    })
    return () => {
      clearTimeout(timer)
      made?.close()
    }
  }, [browseId, problem])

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
      <Tabs client={ended ? null : client} browseId={browseId} ended={Boolean(ended)} />
    </>
  )
}

const NOTHING = { subscribe: () => () => {}, getSnapshot: () => null }

/** A tab that was opened stays, so that nobody loses the place when changing tabs. */
function Tabs({ client, browseId, ended }) {
  const { subscribe, getSnapshot } = client ?? NOTHING
  const access = useSyncExternalStore(subscribe, getSnapshot)
  const [tab, setTab] = useState('Files')
  const [opened, setOpened] = useState(['Files'])
  const saved = useMemo(() => ({ browseId, live: null }), [browseId])
  const live = useMemo(() => ({ browseId, live: client }), [browseId, client])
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
