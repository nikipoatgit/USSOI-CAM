import { useDeferredValue, useMemo, useState } from 'react'
import { findContacts } from '../../../core/browseUtils.js'
import { Field } from '../../../ui/ui.jsx'
import ui from '../../../ui/ui.module.css'
import LongList, { SavedAt } from './LongList.jsx'
import { useBrowseList } from './useBrowseList.js'

/**
 * The contacts of the phone, with a search by name, e-mail address or number.
 *
 * @param {object} props
 * @param {{browseSessionId: string, live: ?object}} props.data the visit, and the connection to the phone if there is
 *   one
 */
export default function Contacts({ data }) {
  const { entries, error, savedAt } = useBrowseList(data, 'contacts', 'listContacts')
  const [typed, setTyped] = useState('')
  const text = useDeferredValue(typed)
  const found = useMemo(() => entries && findContacts(entries, text), [entries, text])
  return (
    <>
      <Field label="Search">
        <input type="search" value={typed} onChange={(event) => setTyped(event.target.value)} />
      </Field>
      {!data.live && <SavedAt at={savedAt} />}
      <LongList key={text} entries={found} error={error} empty={text ? 'Nothing found.' : data.live ? 'No contacts.' : 'Nothing saved yet.'}>
        {({ id, name, phoneNumbers, emails }) => (
          <li key={id} className={ui.row}>
            <span className={ui.rowMain}>
              <strong>{name || 'No name'}</strong>
              {[...phoneNumbers, ...emails].map((way, i) => (
                <small key={i}>{way}</small>
              ))}
            </span>
          </li>
        )}
      </LongList>
    </>
  )
}
