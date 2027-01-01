import { useState } from 'react'
import { TopBar } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import Activity from './Activity.jsx'
import Connections from './Connections.jsx'
import Mcp from './Mcp.jsx'
import Notifications from './Notifications.jsx'
import Phones from './Phones.jsx'
import Settings from './Settings.jsx'
import Users from './Users.jsx'

const TABS = { Users, Phones, Connections, Activity, MCP: Mcp, Settings }

/** The admin page with its tabs. Only admins reach it. A tab starts fresh each time it is opened. */
export default function AdminPage() {
  const [tab, setTab] = useState('Users')
  const Tab = TABS[tab]
  return (
    <>
      <TopBar actions={<Notifications />}>
        <h1>Admin</h1>
      </TopBar>
      <main className={ui.page}>
        <nav className={ui.tabs} aria-label="Admin">
          {Object.keys(TABS).map((name) => (
            <button key={name} type="button" className={ui.tab} aria-pressed={name === tab} onClick={() => setTab(name)}>
              {name}
            </button>
          ))}
        </nav>
        <Tab />
      </main>
    </>
  )
}
