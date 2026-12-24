import { useEffect, useState } from 'react'
import { newestFirst, personName, syncMessages } from '../../../core/browse.js'
import { dateTime } from '../../../core/format.js'
import { Button, ErrorText } from '../../../ui/ui.jsx'
import ui from '../../../ui/ui.module.css'
import css from './data.module.css'
import LongList, { SavedAt } from './LongList.jsx'
import { Older } from './Notifications.jsx'
import { loadSaved, olderThan } from './saved.js'
import { useList } from './useList.js'

/** The people of a conversation as its title. */
const titleOf = ({ people }) => people.map(personName).join(', ') || 'Unknown'

/**
 * The conversations of the phone, or the messages of a chosen one. While it is open, the server saves what is new on
 * the phone. The tab exists only with PERSONAL_DATA.
 *
 * @param {object} props
 * @param {{browseId: string, live: ?object}} props.data the visit, and the connection to the phone if there is one
 */
export default function Messages({ data }) {
  const { entries, error, savedAt, reload, round } = useList(data, 'conversations', 'listConversations')
  const sync = useSync(data, round)
  const [chosen, setChosen] = useState(null)
  return (
    <>
      <ErrorText>{sync.error}</ErrorText>
      <p role="status" className={ui.muted} hidden={!sync.running || !sync.count}>
        {sync.running && sync.count > 0 && `Getting new messages from the phone: ${sync.count} so far…`}
      </p>
      {chosen ? (
        <Conversation key={chosen.id} data={data} conversation={chosen} count={sync.count} onBack={() => setChosen(null)} />
      ) : (
        <>
          <div className={ui.pageHead}>
            <h2>Conversations</h2>
            {data.live && (
              <Button kind="plain" onClick={reload}>
                Reload
              </Button>
            )}
          </div>
          {!data.live && <SavedAt at={savedAt} />}
          <LongList entries={entries} error={error} empty={data.live ? 'No text messages.' : 'Nothing saved yet.'}>
            {(conversation) => (
              <li key={conversation.id} className={ui.row}>
                <button type="button" className={`${ui.rowMain} ${css.open}`} onClick={() => setChosen(conversation)}>
                  <strong>{titleOf(conversation)}</strong>
                  <small className={css.oneLine}>{conversation.snippet}</small>
                  <small>{dateTime(conversation.atMs)}</small>
                </button>
                {conversation.unread && <span className={css.unread}>Unread</span>}
              </li>
            )}
          </LongList>
        </>
      )}
    </>
  )
}

/**
 * Lets the server save the messages that are new on the phone. It runs once for each `round`, so again on Reload.
 *
 * @param {{browseId: string, live: ?object}} data
 * @param {number} round
 * @returns {{running: boolean, count: number, error: ?string}} `count` grows with each part that is saved
 */
function useSync({ browseId, live }, round) {
  const [state, setState] = useState({ running: false, count: 0, error: null })
  useEffect(() => {
    if (!live) return undefined
    let current = true
    const run = async () => {
      setState({ running: true, count: 0, error: null })
      const { lastId, lastAt } = await loadSaved(browseId, 'conversations')
      await syncMessages(live, { lastId, lastAt }, (count) => {
        if (current) setState({ running: true, count, error: null })
        return current
      })
    }
    run().then(
      () => current && setState((old) => ({ ...old, running: false })),
      (error) => current && setState((old) => ({ ...old, running: false, error: error.message })),
    )
    return () => {
      current = false
    }
  }, [browseId, live, round])
  return state
}

/**
 * The messages of one conversation, always from the server. They are read again when `count` changes, because more was
 * saved then.
 */
function Conversation({ data: { browseId }, conversation, count, onBack }) {
  const [messages, setMessages] = useState(null)
  const [more, setMore] = useState(false)
  const [error, setError] = useState(null)
  const conversationId = Number(conversation.id)

  useEffect(() => {
    let current = true
    loadSaved(browseId, 'messages', { conversationId }).then(
      (page) => {
        if (!current) return
        // Older ones may have come after this page was read first, so it starts again with the newest.
        setMessages(page.entries)
        setMore(page.more)
        setError(null)
      },
      (failure) => current && setError(failure.message),
    )
    return () => {
      current = false
    }
  }, [browseId, conversationId, count])
  const showOlder = async () => {
    try {
      const page = await loadSaved(browseId, 'messages', { conversationId, ...olderThan(messages.at(-1)) })
      setMessages((known) => newestFirst(known, page.entries))
      setMore(page.more)
      setError(null)
    } catch (failure) {
      setError(failure.message)
    }
  }

  const names = new Map(conversation.people.map((person) => [person.number, personName(person)]))
  const from = ({ number }) => (conversation.people.length > 1 ? `From ${names.get(number) ?? number}` : 'Received')

  return (
    <>
      <div className={ui.pageHead}>
        <h2>{titleOf(conversation)}</h2>
        <Button kind="plain" onClick={onBack}>
          Back
        </Button>
      </div>
      {!messages && !error && <p className={ui.muted}>Loading…</p>}
      {messages?.length === 0 && <p className={ui.muted}>No text messages.</p>}
      <ul className={css.messages}>
        {messages?.map((message) => (
          <li key={`${message.id} ${message.atMs}`} className={message.sent ? css.sent : undefined}>
            <small>
              {message.sent ? 'Sent' : from(message)}, {dateTime(message.atMs)}
            </small>
            <p>{message.text}</p>
          </li>
        ))}
      </ul>
      <ErrorText>{error}</ErrorText>
      {more && <Older onClick={showOlder} />}
    </>
  )
}
