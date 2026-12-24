import { useDeferredValue, useMemo, useState } from 'react'
import { findContacts } from '../../../core/browse.js'
import { Field } from '../../../ui/ui.jsx'
import ui from '../../../ui/ui.module.css'
import LongList from './LongList.jsx'
import { useList } from './useList.js'

export default function Contacts({ client }) {
  const { entries, error } = useList(client, 'listContacts')
  const [typed, setTyped] = useState('')
  const text = useDeferredValue(typed)
  const found = useMemo(() => entries && findContacts(entries, text), [entries, text])
  return (
    <>
      <Field label="Search">
        <input type="search" value={typed} onChange={(event) => setTyped(event.target.value)} />
      </Field>
      <LongList key={text} entries={found} error={error} empty={text ? 'Nothing found.' : 'No contacts.'}>
        {({ id, name, numbers, emails }) => (
          <li key={id} className={ui.row}>
            <span className={ui.rowMain}>
              <strong>{name || 'No name'}</strong>
              {[...numbers, ...emails].map((way, i) => (
                <small key={i}>{way}</small>
              ))}
            </span>
          </li>
        )}
      </LongList>
    </>
  )
}
