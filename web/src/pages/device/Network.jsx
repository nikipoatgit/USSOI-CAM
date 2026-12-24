import { turnIds, withTurn } from '../../core/videoSettings.js'
import { Check, ErrorText, Field } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'

/**
 * The Network tab: which TURN servers the video may use. A chosen server that was removed stays ticked, and Start then
 * says so. The choice cannot change while this browser's stream runs.
 *
 * `choices.turnSelection` is `auto` for all servers, `none` for a direct path only, or the ids of the ticked servers
 * with commas between them.
 */
export default function Network({ reasons, choices }) {
  const { turnSelection: value, turnServers: servers, mine, set } = choices
  if (reasons.viewer) return <p className={ui.muted}>{reasons.general}</p>
  if (!servers.length && value === 'auto') return <p className={ui.muted}>There are no TURN servers. An admin can add them.</p>
  const selecting = value !== 'auto' && value !== 'none'
  const ticked = selecting ? turnIds(value) : []
  const removed = ticked.filter((id) => !servers.some((server) => server.id === id)).map((id) => ({ id, name: 'Removed server' }))
  const all = servers.map((server) => server.id).join()
  const choose = (turnSelection) => set({ turnSelection })
  return (
    <>
      {mine && <p className={ui.muted}>{reasons.editStream}</p>}
      <Field label="TURN servers">
        <select value={selecting ? 'selected' : value} disabled={mine} onChange={(e) => choose(e.target.value === 'selected' ? all : e.target.value)}>
          <option value="auto">All servers</option>
          {(servers.length > 0 || selecting) && <option value="selected">Selected servers</option>}
          <option value="none">None (direct only)</option>
        </select>
      </Field>
      {selecting && (
        <div role="group" aria-label="Selected servers">
          {[...servers, ...removed].map(({ id, name }) => (
            <Check key={id} label={name} checked={ticked.includes(id)} disabled={mine} onChange={(on) => choose(withTurn(value, id, on))} />
          ))}
          {!ticked.length && <ErrorText>Select at least one server.</ErrorText>}
        </div>
      )}
    </>
  )
}
