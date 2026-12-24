import { useState } from 'react'
import { Button, ErrorText } from '../../../ui/ui.jsx'
import ui from '../../../ui/ui.module.css'
import css from './data.module.css'

const FIRST = 200
const MORE = 500

/** Draws the start of a list and more on demand, so that thousands of entries stay quick. */
export default function LongList({ entries, error, empty, children }) {
  const [shown, setShown] = useState(FIRST)
  if (error) return <ErrorText>{error}</ErrorText>
  if (!entries) return <p className={ui.muted}>Loading…</p>
  if (entries.length === 0) return <p className={ui.muted}>{empty}</p>
  return (
    <>
      <ul className={ui.list}>{entries.slice(0, shown).map(children)}</ul>
      {entries.length > shown && (
        <div className={ui.actions}>
          <Button onClick={() => setShown(shown + MORE)}>Show more</Button>
          <span className={css.count}>
            {shown} of {entries.length}
          </span>
        </div>
      )}
    </>
  )
}
