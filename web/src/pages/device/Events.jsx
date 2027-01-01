import { Suspense, useEffect, useRef, useState } from 'react'
import { api } from '../../api.js'
import { SIZES, moveArea, newArea, shapeOf, sizeOf } from '../../core/area.js'
import { FIRST_SIZE, addableKinds, distanceText, kindOf, newRule, ruleDetail, ruleProblem } from '../../core/events.js'
import { dateTime } from '../../core/format.js'
import { Push, disablePush, enablePush, pushState } from '../../core/push.js'
import { useApi } from '../../hooks.js'
import { lazyPart } from '../../ui/lazyPart.js'
import { Button, Check, ErrorText, Field, State } from '../../ui/ui.jsx'
import ui from '../../ui/ui.module.css'
import css from './Events.module.css'

const AreaMap = lazyPart(() => import('./AreaMap.jsx'))

/**
 * The events of a phone, in place of the video and its buttons: what the phone watches for, SOS, and what
 * happened. The rules are kept by the phone. Viewers only read.
 *
 * @param {object} props
 * @param {string} props.deviceId
 * @param {import('../../core/DeviceModel.js').DeviceModel} props.model takes the commands
 * @param {object} props.view snapshot of the model
 * @param {object} props.reasons from `controlReasons`
 */
export default function Events({ deviceId, model, view, reasons }) {
  const support = view.deviceHello?.eventSupport
  return (
    <section className={css.events} aria-label="Events">
      <div className={ui.page}>
        {support ? (
          <Rules model={model} view={view} support={support} reasons={reasons} />
        ) : (
          <p className={ui.muted}>{view.deviceHello ? 'Update the app on the phone to use events.' : 'This phone has not connected yet.'}</p>
        )}
        <Alerts />
        <History deviceId={deviceId} events={view.events} />
      </div>
    </section>
  )
}

/** Starts SOS at once, as sound or light, and stops it, also one that an event started. */
function Sos({ model, alarm, support, reason }) {
  const set = (label, next) => model.command(label, 'setAlarm', { sound: false, light: false, ...next })
  const runs = alarm?.sound || alarm?.light
  const what = [alarm?.sound && 'sound', alarm?.light && 'light'].filter(Boolean).join(' and ')
  return (
    <div className={css.sos} role="group" aria-label="SOS">
      {runs && <State tone="bad">SOS {what} is on</State>}
        {support.alarmSound && !alarm?.sound && (
          <Button reason={reason} onClick={() => set('Starting SOS', { ...alarm, sound: true })}>
            Sound SOS
          </Button>
        )}
        {support.alarmLight && !alarm?.light && (
          <Button reason={reason} onClick={() => set('Starting SOS', { ...alarm, light: true })}>
            Blink SOS
          </Button>
        )}
        {runs && (
          <Button kind="primary" reason={reason} onClick={() => set('Stopping SOS')}>
            Stop SOS
          </Button>
        )}
    </div>
  )
}

/** What the phone watches for: the buttons and the form for a new event on top, below them the list. One form is open at a time. */
function Rules({ model, view, support, reasons }) {
  const [editing, setEditing] = useState(null) // the rule as it was when the form opened
  const rules = view.state?.eventRules?.rules ?? []
  const kinds = addableKinds(support, rules)
  const areaKind = kinds.find((kind) => kind.hasArea)
  const location = view.telemetry?.location
  const save = async (rule) => (await model.command('Saving the event', 'saveEventRule', { rule })) !== undefined
  const adding = editing !== null && !rules.some((rule) => rule.ruleId === editing.ruleId)
  const form = editing && (
    <RuleForm
      key={editing.ruleId}
      first={editing}
      kinds={adding ? kinds : null}
      support={support}
      location={location}
      reason={reasons.general}
      onSave={save}
      onClose={() => setEditing(null)}
    />
  )
  return (
    <section className={ui.section} aria-label="Watched events">
      {!reasons.viewer && (
        <div className={css.head}>
          <div className={ui.actions}>
            {kinds.length > 0 && (
              <Button aria-expanded={adding} reason={reasons.general} onClick={() => setEditing(adding ? null : newRule(kinds[0].trigger, location))}>
                Add event
              </Button>
            )}
            {areaKind && (
              <Button reason={reasons.general} onClick={() => setEditing(newRule(areaKind.trigger, location))}>
                Add area on map
              </Button>
            )}
          </div>
          <Sos model={model} alarm={view.state?.alarm} support={support} reason={reasons.general} />
        </div>
      )}
      {adding && <div className={css.adding}>{form}</div>}
      <h2>Tell me when</h2>
      <ul className={ui.list}>
        {rules.map((rule) => {
          const { label } = kindOf(rule.trigger)
          return (
            <li key={rule.ruleId}>
              <div className={ui.row}>
                <span className={ui.rowMain}>
                  <strong>{label}</strong>
                  <small>{ruleDetail(rule)}</small>
                </span>
                {reasons.viewer ? (
                  <span className={ui.muted}>{rule.enabled ? 'On' : 'Off'}</span>
                ) : (
                  <span className={ui.rowActions}>
                    {!rule.builtIn && (
                      <Button kind="plain" reason={reasons.general} aria-label={`Remove: ${label}`} onClick={() => model.command('Removing the event', 'removeEventRule', { ruleId: rule.ruleId })}>
                        Remove
                      </Button>
                    )}
                    <Button kind="plain" reason={reasons.general} aria-label={`Change: ${label}`} onClick={() => setEditing(rule)}>
                      Change
                    </Button>
                    <span className={css.toggle} title={reasons.general || undefined}>
                      <Check label={rule.enabled ? 'On' : 'Off'} checked={rule.enabled} disabled={Boolean(reasons.general)} onChange={(enabled) => save({ ...rule, enabled })} />
                    </span>
                  </span>
                )}
              </div>
              {editing?.ruleId === rule.ruleId && form}
            </li>
          )
        })}
      </ul>
    </section>
  )
}

/**
 * The form for a new rule or a change.
 *
 * @param {object} props
 * @param {object} props.first the rule to begin with
 * @param {?object[]} props.kinds to choose from, null when the kind is fixed
 * @param {function(object): Promise<boolean>} props.onSave false if the phone refused; the page then shows why
 */
function RuleForm({ first, kinds, support, location, reason, onSave, onClose }) {
  const [rule, setRule] = useState(first)
  const [error, setError] = useState(null)
  const change = (fields) => setRule((old) => ({ ...old, ...fields }))
  const { area } = rule
  const shape = area ? shapeOf(area) : 'circle'
  const size = area ? sizeOf(area) : FIRST_SIZE
  const reshape = (nextShape, nextSize) => change({ area: newArea(nextShape, area, nextSize, area.name) })
  const { label, unit, limit, hasArea, noAlarm, highest = 100 } = kindOf(rule.trigger)
  const sizes = size === null || SIZES.includes(size) ? SIZES : [...SIZES, size].sort((a, b) => a - b)

  const save = async () => {
    const problem = ruleProblem(rule)
    setError(problem)
    if (problem) return
    if (await onSave(rule)) onClose()
    else setError('The phone did not take it. The log says why.')
  }

  return (
    <div className={`${ui.section} ${css.form}`} role="group" aria-label={kinds ? 'New event' : `Change: ${label}`}>
      {kinds && (
        <Field label="Event">
          <select value={rule.trigger} onChange={(event) => setRule({ ...newRule(Number(event.target.value), location), ruleId: rule.ruleId })} autoFocus>
            {kinds.map((kind) => (
              <option key={kind.trigger} value={kind.trigger}>
                {kind.label}
              </option>
            ))}
          </select>
        </Field>
      )}
      {limit && (
        <Field label={`Limit in ${unit}`}>
          <input type="number" min="1" max={highest} value={rule.threshold || ''} onChange={(event) => change({ threshold: Number(event.target.value) })} />
        </Field>
      )}
      {hasArea && (
        <>
          <Suspense fallback={<p className={ui.muted}>Loading map…</p>}>
            <AreaMap area={area} location={location} onPick={(place) => change({ area: area ? moveArea(area, place) : newArea('circle', place, FIRST_SIZE) })} onChange={(next) => change({ area: next })} />
          </Suspense>
          <p className={ui.muted}>Press on the map to move the area.{area?.corners?.length > 0 && ' Drag a corner to change its shape.'}</p>
          {support.areaCorners && (
            <Field label="Shape">
              <select value={shape ?? ''} onChange={(event) => reshape(event.target.value, size ?? FIRST_SIZE)} disabled={!area}>
                {shape === null && <option value="">Own shape</option>}
                <option value="circle">Circle</option>
                <option value="square">Square</option>
                <option value="triangle">Triangle</option>
              </select>
            </Field>
          )}
          <Field label="Distance from the middle">
            <select value={size ?? ''} onChange={(event) => reshape(shape, Number(event.target.value))} disabled={!area || !shape}>
              {size === null && <option value="">As drawn</option>}
              {sizes.map((meters) => (
                <option key={meters} value={meters}>
                  {distanceText(meters)}
                </option>
              ))}
            </select>
          </Field>
          <Field label="Name, if you like">
            <input maxLength={40} value={area?.name ?? ''} disabled={!area} onChange={(event) => change({ area: { ...area, name: event.target.value } })} />
          </Field>
        </>
      )}
      <Field label="Alert">
        <select value={rule.alertSound ? 'sound' : 'basic'} onChange={(event) => change({ alertSound: event.target.value === 'sound' })}>
          <option value="basic">Basic</option>
          <option value="sound">With sound</option>
        </select>
      </Field>
      {!noAlarm && (
        <div>
          {support.alarmSound && <Check label="The phone itself also sounds SOS" checked={rule.alarmSound} onChange={(alarmSound) => change({ alarmSound })} />}
          {support.alarmLight && <Check label="The phone itself also blinks SOS" checked={rule.alarmLight} onChange={(alarmLight) => change({ alarmLight })} />}
        </div>
      )}
      <ErrorText>{error}</ErrorText>
      <div className={ui.actions}>
        <Button kind="primary" reason={reason} onClick={save}>
          Save
        </Button>
        <Button kind="plain" onClick={onClose}>
          Cancel
        </Button>
      </div>
    </div>
  )
}

const PUSH_TEXT = {
  [Push.INSECURE]: 'Open this page over HTTPS to get alerts while it is closed.',
  [Push.UNSUPPORTED]: 'This browser cannot show alerts while the page is closed.',
  [Push.BLOCKED]: 'Notifications of this page are blocked. Allow them in the settings of the browser.',
}

/** The switch for alerts of this browser. They are for all phones, and come also while no page is open. */
function Alerts() {
  const [state, setState] = useState(null)
  const [error, setError] = useState(null)
  const run = (work) =>
    work().then(
      (next) => {
        setState(next)
        setError(null)
      },
      (failure) => setError(`Not changed. ${failure.message}`),
    )
  useEffect(() => {
    pushState().then(setState, (failure) => {
      setState(Push.OFF)
      setError(failure.message)
    })
  }, [])
  return (
    <section className={ui.section} aria-label="Alerts">
      <h2>Alerts in this browser</h2>
      {PUSH_TEXT[state] ? (
        <p className={ui.muted}>{PUSH_TEXT[state]}</p>
      ) : (
        <Check
          label="Show a notification for every phone, also when this page is closed"
          checked={state === Push.ON}
          disabled={state === null}
          onChange={(on) => run(on ? enablePush : disablePush)}
        />
      )}
      <ErrorText>{error}</ErrorText>
    </section>
  )
}

/** What happened, newest first, from the server. It is read again when the phone reports something. */
function History({ deviceId, events }) {
  const { data, error, reload } = useApi('/api/alerts/list', { body: { deviceId } })
  const [older, setOlder] = useState([])
  const [moreError, setMoreError] = useState(null)
  const newest = events.findLast((event) => event.trigger)?.id
  const seen = useRef(newest)
  useEffect(() => {
    if (seen.current === newest) return
    seen.current = newest
    reload()
  }, [newest, reload])

  const all = [...(data ?? []), ...older.filter((old) => !data?.some(({ id }) => id === old.id))]
  const last = older.at(-1) ?? data?.at(-1)
  const [ended, setEnded] = useState(false)
  const more = async () => {
    try {
      const next = await api('/api/alerts/list', { deviceId, beforeId: last.id })
      setOlder([...older, ...next])
      setEnded(next.length < 100)
      setMoreError(null)
    } catch (failure) {
      setMoreError(failure.message)
    }
  }
  return (
    <section className={ui.section} aria-label="What happened">
      <h2>What happened</h2>
      <ErrorText>{error ?? moreError}</ErrorText>
      {data && all.length === 0 && <p className={ui.muted}>Nothing yet.</p>}
      <ul className={ui.list}>
        {all.map(({ id, timestamp, message }) => (
          <li key={id} className={ui.row}>
            <span className={ui.rowMain}>
              {message}
              <small>{dateTime(timestamp)}</small>
            </span>
          </li>
        ))}
      </ul>
      {data?.length === 100 && !ended && (
        <div>
          <Button onClick={more}>Show more</Button>
        </div>
      )}
    </section>
  )
}
