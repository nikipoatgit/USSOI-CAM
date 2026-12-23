import { useState } from 'react'
import { TopBar } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './AdminPage.module.css'
import Connections from './Connections.jsx'
import Devices from './Devices.jsx'
import Users from './Users.jsx'

const TABS = { Users, Devices, Connections }

export default function AdminPage() {
  const [tab, setTab] = useState('Users')
  const Tab = TABS[tab]
  return (
    <>
      <TopBar />
      <main className={ui.page}>
        <nav className={css.tabs}>
          {Object.keys(TABS).map((name) => (
            <button key={name} type="button" className={css.tab} aria-pressed={name === tab} onClick={() => setTab(name)}>
              {name}
            </button>
          ))}
        </nav>
        <Tab />
      </main>
    </>
  )
}
