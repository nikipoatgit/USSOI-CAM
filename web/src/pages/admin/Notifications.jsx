import { useApi } from '../../hooks.js'
import ui from '../../ui/ui.module.css'
import css from './Notifications.module.css'

const RELEASE_PAGE = 'https://github.com/nikipoatgit/USSOI-CAM/releases/tag/server-'
const HOUR_MS = 3_600_000

/**
 * The bell in the top line of the admin page. It is bright and has a dot when there is something to read, now only a
 * newer server. It never opens by itself, and an error is not shown, because nothing here is urgent.
 */
export default function Notifications() {
  const { data } = useApi('/api/admin/updates/get', { everyMs: HOUR_MS })
  const newer = data?.newerVersion
  return (
    <>
      <button
        type="button"
        className={`${ui.button} ${ui.plain} ${css.bell} ${newer ? css.unread : ''}`}
        aria-label={newer ? 'Notifications, 1 new' : 'Notifications'}
        popoverTarget="notifications"
      >
        <svg viewBox="0 0 24 24" aria-hidden="true">
          <path d="M6 10a6 6 0 0 1 12 0c0 5 2 6 2 7H4c0-1 2-2 2-7M10 20h4" />
        </svg>
      </button>
      <div id="notifications" popover="auto" className={ui.menu}>
        {newer ? (
          <>
            <p>
              Server update available
              <br />
              <span className={ui.muted}>
                {data.version} → {newer}
              </span>
            </p>
            <a href={RELEASE_PAGE + newer} target="_blank" rel="noreferrer">
              Open release page
            </a>
          </>
        ) : (
          <p className={ui.muted}>No notifications</p>
        )}
      </div>
    </>
  )
}
