import { useEffect, useState } from 'react'
import { personName } from '../../../core/browse.js'
import { dateTime } from '../../../core/format.js'
import { Button, ErrorText } from '../../../ui/ui.jsx'
import ui from '../../../ui/ui.module.css'
import css from './data.module.css'
import LongList from './LongList.jsx'
import { useList } from './useList.js'

const titleOf = ({ people }) => people.map(personName).join(', ') || 'Unknown'

export default function Messages({ client }) {
  const { entries, error, reload } = useList(client, 'listConversations')
  const [chosen, setChosen] = useState(null)
  if (chosen) return <Conversation key={chosen.id} client={client} conversation={chosen} onBack={() => setChosen(null)} />
  return (
    <>
      <div className={ui.pageHead}>
        <h2>Conversations</h2>
        <Button kind="plain" onClick={reload}>
          Reload
        </Button>
      </div>
      <LongList entries={entries} error={error} empty="No text messages.">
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
  )
}

function Conversation({ client, conversation, onBack }) {
  const [messages, setMessages] = useState(null)
  const [more, setMore] = useState(false)
  const [error, setError] = useState(null)

  // Newest first, so older ones are added at the end.
  const add = ({ entries, more: older }) => {
    setMessages((known) => [...(known ?? []), ...entries])
    setMore(older)
    setError(null)
  }
  useEffect(() => {
    let current = true
    client.request('listMessages', { conversationId: conversation.id }).then(
      (answer) => current && add(answer),
      (failure) => current && setError(failure.message),
    )
    return () => {
      current = false
    }
  }, [client, conversation.id])
  const showOlder = () =>
    client.request('listMessages', { conversationId: conversation.id, beforeId: messages.at(-1).id }).then(add, (failure) => setError(failure.message))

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
          <li key={message.id} className={message.sent ? css.sent : undefined}>
            <small>
              {message.sent ? 'Sent' : from(message)}, {dateTime(message.atMs)}
            </small>
            <p>{message.text}</p>
          </li>
        ))}
      </ul>
      <ErrorText>{error}</ErrorText>
      {more && (
        <div>
          <Button onClick={showOlder}>Show older</Button>
        </div>
      )}
    </>
  )
}
