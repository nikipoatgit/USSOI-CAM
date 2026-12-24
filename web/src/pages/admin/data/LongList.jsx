import { useState } from 'react'
import { dateTime } from '../../../core/format.js'
import { Button, ErrorText } from '../../../ui/ui.jsx'
import ui from '../../../ui/ui.module.css'
import css from './data.module.css'

const FIRST = 200
const MORE = 500

/** For a list that does not come from the phone now. */
export const SavedAt = ({ at }) => (at ? <p className={ui.muted}>Saved {dateTime(at)}</p> : null)

/** Draws the start of a list and more on demand, so that thousands of entries stay quick. */
export default function LongList({ entries, error, empty, children }) {
  const [shown, setShown] = useState(FIRST)
  if (!entries) return error ? <ErrorText>{error}</ErrorText> : <p className={ui.muted}>Loading…</p>
  return (
    <>
      <ErrorText>{error}</ErrorText>
      {entries.length === 0 && !error && <p className={ui.muted}>{empty}</p>}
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
