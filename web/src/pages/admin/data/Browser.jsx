import { useEffect, useState, useSyncExternalStore } from 'react'
import { socketUrl } from '../../../api.js'
import { BrowseClient } from '../../../core/BrowseClient.js'
import { accessProblem } from '../../../core/browse.js'
import { Button, ErrorText } from '../../../ui/ui.jsx'
import ui from '../../../ui/ui.module.css'
import Contacts from './Contacts.jsx'
import Files from './Files.jsx'
import Messages from './Messages.jsx'
import Notifications from './Notifications.jsx'

const TABS = { Files, Messages, Notifications, Contacts }

export default function Browser({ browseId, onAgain }) {
  const [client, setClient] = useState(null)
  const [ended, setEnded] = useState(null)

  useEffect(() => {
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
  }, [browseId])

  if (ended) {
    return (
      <>
        <ErrorText>{ended}</ErrorText>
        <div>
          <Button onClick={onAgain}>Open again</Button>
        </div>
      </>
    )
  }
  return client ? <Tabs client={client} browseId={browseId} /> : <p className={ui.muted}>Connecting…</p>
}

/** A tab that was opened stays, so that nobody loses the place when changing tabs. */
function Tabs({ client, browseId }) {
  const { access, notifications } = useSyncExternalStore(client.subscribe, client.getSnapshot)
  const [tab, setTab] = useState('Files')
  const [opened, setOpened] = useState(['Files'])
  if (!access) return <p className={ui.muted}>Connecting…</p>

  const open = (name) => {
    setTab(name)
    if (!opened.includes(name)) setOpened([...opened, name])
  }
  return (
    <>
      <nav className={ui.tabs} aria-label="Data">
        {Object.keys(TABS).map((name) => (
          <button key={name} type="button" className={ui.tab} aria-pressed={name === tab} onClick={() => open(name)}>
            {name}
          </button>
        ))}
      </nav>
      {opened.map((name) => {
        const Tab = TABS[name]
        const problem = accessProblem(name, access[name.toLowerCase()])
        return (
          <section key={name} className={ui.section} aria-label={name} hidden={name !== tab}>
            {problem ? <p>{problem}</p> : <Tab client={client} browseId={browseId} notifications={notifications} />}
          </section>
        )
      })}
    </>
  )
}
