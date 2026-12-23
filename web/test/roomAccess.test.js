import { describe, expect, it } from 'vitest'
import { ALL_ROOMS, choiceOf, describeRooms, noRoomsText, roomFields, roomProblem, withRoom } from '../src/core/roomAccess.js'

const rooms = [
  { roomKey: 'k1', roomId: 'hall', roomName: 'Hall' },
  { roomKey: 'k2', roomId: 'roof', roomName: 'Roof' },
]
const selected = (...keys) => ({ all: false, keys })

describe('room access', () => {
  it('sends the choice for viewers and operators, and nothing for admins', () => {
    expect(roomFields('viewer', ALL_ROOMS, rooms)).toEqual({ allRooms: true, roomKeys: [] })
    expect(roomFields('operator', selected('k2'), rooms)).toEqual({ allRooms: false, roomKeys: ['k2'] })
    expect(roomFields('admin', selected('k2'), rooms)).toEqual({})
  })

  it('does not send ticks that no longer count', () => {
    expect(roomFields('viewer', { all: true, keys: ['k1'] }, rooms).roomKeys).toEqual([])
    expect(roomFields('viewer', selected('k1', 'gone'), rooms).roomKeys).toEqual(['k1'])
  })

  it('needs at least one existing room when rooms are selected', () => {
    expect(roomProblem('viewer', selected(), rooms)).toMatch(/at least one/)
    expect(roomProblem('viewer', selected('gone'), rooms)).toMatch(/at least one/)
    expect(roomProblem('viewer', selected(), [])).toMatch(/no rooms yet/)
    expect(roomProblem('viewer', selected('k1'), rooms)).toBeNull()
    expect(roomProblem('viewer', ALL_ROOMS, rooms)).toBeNull()
    expect(roomProblem('admin', selected(), rooms)).toBeNull()
  })

  it('starts from the rooms of the user and ticks and unticks', () => {
    const choice = choiceOf({ allRooms: false, roomKeys: ['k1'] })
    expect(withRoom(choice, 'k2', true)).toEqual(selected('k1', 'k2'))
    expect(withRoom(choice, 'k1', false)).toEqual(selected())
  })

  it('describes the rooms of a user', () => {
    expect(describeRooms({ allRooms: true, roomKeys: [] }, rooms)).toBe('All rooms')
    expect(describeRooms({ allRooms: false, roomKeys: [] }, rooms)).toBe('No rooms')
    expect(describeRooms({ allRooms: false, roomKeys: ['k2', 'k1'] }, rooms)).toBe('Rooms: Hall, Roof')
    expect(describeRooms({ allRooms: false, roomKeys: ['k1'] }, null)).toBeNull()
  })

  it('tells people without rooms who can help', () => {
    expect(noRoomsText('viewer')).toMatch(/admin/)
    expect(noRoomsText('operator')).toMatch(/admin/)
    expect(noRoomsText('admin')).not.toMatch(/admin/)
  })
})
