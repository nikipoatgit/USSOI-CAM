/** @file Which rooms a user may enter. A choice is { all, keys }, with the keys of the ticked rooms. */

/** The choice for a new user. */
export const ALL_ROOMS = { all: true, keys: [] }

/**
 * The choice a user has at the server.
 * @param {{allRooms: boolean, roomKeys: string[]}} user
 */
export const choiceOf = (user) => ({ all: user.allRooms, keys: user.roomKeys })

/**
 * The choice after one room was ticked or cleared.
 * @param {{all: boolean, keys: string[]}} choice
 * @param {string} roomKey
 * @param {boolean} on whether the room is ticked
 * @returns {{all: boolean, keys: string[]}} a new choice
 */
export const withRoom = (choice, roomKey, on) => ({
  ...choice,
  keys: on ? [...choice.keys, roomKey] : choice.keys.filter((key) => key !== roomKey),
})

/** Ticked rooms that still exist; one may have been removed while the form was open. */
const existing = (choice, rooms) => (rooms ?? []).map((room) => room.roomKey).filter((key) => choice.keys.includes(key))

/**
 * The request fields of a choice. Admins always have all rooms, so nothing is sent for them.
 * @param {string} role in lower case
 * @param {{all: boolean, keys: string[]}} choice
 * @param {object[] | null} rooms all rooms, or null while they are not loaded
 * @returns {{allRooms?: boolean, roomKeys?: string[]}}
 */
export function roomFields(role, choice, rooms) {
  if (role === 'admin') return {}
  return { allRooms: choice.all, roomKeys: choice.all ? [] : existing(choice, rooms) }
}

/**
 * Why the choice cannot be sent.
 * @param {string} role in lower case
 * @param {{all: boolean, keys: string[]}} choice
 * @param {object[] | null} rooms all rooms, or null while they are not loaded
 * @returns {string | null} text for the admin, or null when it can be sent
 */
export function roomProblem(role, choice, rooms) {
  if (role === 'admin' || choice.all || existing(choice, rooms).length > 0) return null
  return rooms?.length === 0 ? 'There are no rooms yet. Choose all rooms.' : 'Select at least one room.'
}

/**
 * The rooms of a user in words.
 * @param {{allRooms: boolean, roomKeys: string[]}} user
 * @param {object[] | null} rooms all rooms
 * @returns {string | null} null while the rooms are not loaded
 */
export function describeRooms(user, rooms) {
  if (user.allRooms) return 'All rooms'
  if (user.roomKeys.length === 0) return 'No rooms'
  if (!rooms) return null
  const names = rooms.filter((room) => user.roomKeys.includes(room.roomKey)).map((room) => room.roomName)
  return names.length ? `Rooms: ${names.join(', ')}` : 'No rooms'
}

/**
 * What the home page says when it has no rooms to show.
 * @param {string} role in lower case
 * @returns {string}
 */
export function noRoomsText(role) {
  if (role === 'admin') return 'No rooms yet. Phones sign in to a room, so add one first.'
  return 'No rooms yet. Ask an admin for access to a room.'
}
