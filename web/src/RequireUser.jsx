import { useCallback, useEffect, useMemo, useState } from 'react'
import { Navigate, Outlet } from 'react-router-dom'
import { fetchUser } from './api.js'
import { UserContext } from './hooks.js'
import { Button, ErrorText } from './ui/ui.jsx'
import ui from './ui/ui.module.css'

/**
 * Loads the signed-in user for the pages inside it, and sends everyone else to the login page. It gives those pages the
 * UserContext. The server checks every call itself, so this guard only decides what to show.
 *
 * @param {object} props
 * @param {string} [props.role] the only role that may see the pages; others go to the home page
 */
export default function RequireUser({ role }) {
  const [{ user, signedOut, error }, setState] = useState({ user: null, signedOut: false, error: null })

  const recheck = useCallback(async () => {
    try {
      const found = await fetchUser()
      setState({ user: found, signedOut: false, error: null })
    } catch (failure) {
      if (failure.status === 401) setState({ user: null, signedOut: true, error: null })
      else setState((last) => ({ ...last, error: failure.message }))
    }
  }, [])

  useEffect(() => {
    const first = setTimeout(recheck)
    return () => clearTimeout(first)
  }, [recheck])

  const context = useMemo(() => ({ user, recheck }), [user, recheck])

  if (signedOut) return <Navigate to="/login" replace />
  if (!user) {
    return (
      <div className={ui.centered}>
        {error ? (
          <>
            <ErrorText>{error}</ErrorText>
            <Button onClick={recheck}>Try again</Button>
          </>
        ) : (
          'Loading…'
        )}
      </div>
    )
  }
  if (role && user.role !== role) return <Navigate to="/home" replace />
  return (
    <UserContext value={context}>
      <Outlet />
    </UserContext>
  )
}
