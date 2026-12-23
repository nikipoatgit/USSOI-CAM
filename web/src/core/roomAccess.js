/** Which rooms a user may enter. A choice is { all, keys }, with the keys of the ticked rooms. */

export const ALL_ROOMS = { all: true, keys: [] }

export const choiceOf = (user) => ({ all: user.allRooms, keys: user.roomKeys })

export const withRoom = (choice, roomKey, on) => ({
  ...choice,
  keys: on ? [...choice.keys, roomKey] : choice.keys.filter((key) => key !== roomKey),
})

/** Ticked rooms that still exist; one may have been removed while the form was open. */
const existing = (choice, rooms) => (rooms ?? []).map((room) => room.roomKey).filter((key) => choice.keys.includes(key))

/** The request fields of a choice. Admins always have all rooms, so nothing is sent for them. */
export function roomFields(role, choice, rooms) {
  if (role === 'admin') return {}
  return { allRooms: choice.all, roomKeys: choice.all ? [] : existing(choice, rooms) }
}

/** Why the choice cannot be sent, or null. */
export function roomProblem(role, choice, rooms) {
  if (role === 'admin' || choice.all || existing(choice, rooms).length > 0) return null
  return rooms?.length === 0 ? 'There are no rooms yet. Choose all rooms.' : 'Select at least one room.'
}

/** The rooms of a user in words, or null while the rooms are not loaded. */
export function describeRooms(user, rooms) {
  if (user.allRooms) return 'All rooms'
  if (user.roomKeys.length === 0) return 'No rooms'
  if (!rooms) return null
  const names = rooms.filter((room) => user.roomKeys.includes(room.roomKey)).map((room) => room.roomName)
  return names.length ? `Rooms: ${names.join(', ')}` : 'No rooms'
}

/** What the home page says when it has no rooms to show. */
export function noRoomsText(role) {
  if (role === 'admin') return 'No rooms yet. Phones sign in to a room, so add one first.'
  if (role === 'operator') return 'No rooms yet. Add one for your phones, or ask an admin for access to a room.'
  return 'No rooms yet. Ask an admin for access to a room.'
}
