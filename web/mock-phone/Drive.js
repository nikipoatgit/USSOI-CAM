/** @file A made up journey on real roads, from Milan to Zurich and back: where the phone is, and how fast it goes. */

import { readFileSync } from 'node:fs'

/** The ways from Milan to Zurich, each over another pass. */
const { routes: ROUTES } = JSON.parse(readFileSync(new URL('./roads.json', import.meta.url), 'utf8'))

/** The slowest and the fastest speed, in m/s: 1 and 300 km/h. */
export const SLOWEST = 1 / 3.6
export const FASTEST = 300 / 3.6
const IN_TOWN = 50 / 3.6
const ON_THE_ROAD = 80 / 3.6
/** How hard it speeds up, brakes and takes a bend, in m/s². */
const SPEED_UP = 2
const BRAKE = 2.5
const SIDEWAYS = 4

/** The first and last part of the journey is in town. */
const TOWN_M = 6000
/** After at most this far it picks another speed. */
const LONGEST_STRETCH_M = 8000
/** How likely a stretch begins with a traffic jam, and how many seconds it then crawls at most. */
const JAM = 0.2
const LONGEST_CRAWL_S = 20
const STEP_S = 0.2
/** After a longer pause the journey goes on where it was. */
const LONGEST_PAUSE_S = 60

const METERS_PER_DEGREE = 111_320
/** In the middle between the two cities. */
const METERS_PER_DEGREE_EAST = METERS_PER_DEGREE * Math.cos((46.4 * Math.PI) / 180)

const distance = (a, b) => Math.hypot(b.x - a.x, b.y - a.y)

/** Travels back and forth without an end, each time on another way than the last. */
export class Drive {
  #random
  #route
  #toZurich = false
  #path // the points of this trip, each { x, y, cruise, limit, crawlS }
  #at // index of the point that it passed last
  #done // meters since that point
  #speed = SLOWEST
  #crawlS = 0 // how long it still crawls

  /** @param {() => number} [random] like Math.random, for tests */
  constructor(random = Math.random) {
    this.#random = random
    this.#startTrip()
  }

  /**
   * Drives on.
   * @param {number} seconds since the last call
   * @returns {{latitude: number, longitude: number, speedMps: number}} where it is now
   */
  advance(seconds) {
    for (let left = Math.min(seconds, LONGEST_PAUSE_S); left > 0; left -= STEP_S) this.#step(Math.min(left, STEP_S))
    const [a, b] = this.#path.slice(this.#at, this.#at + 2)
    const part = this.#done / distance(a, b)
    return {
      latitude: (a.y + (b.y - a.y) * part) / METERS_PER_DEGREE,
      longitude: (a.x + (b.x - a.x) * part) / METERS_PER_DEGREE_EAST,
      speedMps: this.#speed,
    }
  }

  #step(seconds) {
    const next = this.#path[this.#at + 1]
    const left = distance(this.#path[this.#at], next) - this.#done
    const allowed = Math.min(next.cruise, Math.sqrt(next.limit ** 2 + 2 * BRAKE * left))
    const wanted = this.#crawlS > 0 ? SLOWEST : allowed
    this.#crawlS -= seconds
    this.#speed = Math.min(Math.max(wanted, this.#speed - BRAKE * seconds), this.#speed + SPEED_UP * seconds)
    this.#done += this.#speed * seconds
    while (this.#done >= distance(this.#path[this.#at], this.#path[this.#at + 1])) {
      this.#done -= distance(this.#path[this.#at], this.#path[this.#at + 1])
      this.#at++
      this.#crawlS = Math.max(this.#crawlS, this.#path[this.#at].crawlS)
      if (this.#at === this.#path.length - 1) return this.#startTrip()
    }
  }

  /** Turns around and picks a way by chance, with the speeds and traffic jams on it. */
  #startTrip() {
    const others = ROUTES.filter((route) => route !== this.#route)
    this.#route = others[Math.floor(this.#random() * others.length)]
    this.#toZurich = !this.#toZurich
    const places = this.#toZurich ? this.#route.points : this.#route.points.toReversed()
    const path = places.map(([latitude, longitude]) => ({
      x: longitude * METERS_PER_DEGREE_EAST,
      y: latitude * METERS_PER_DEGREE,
      crawlS: 0,
    }))
    const inTown = (point) => Math.min(distance(point, path[0]), distance(point, path.at(-1))) < TOWN_M
    let cruise
    let stretch = 0
    path.forEach((point, i) => {
      stretch -= i && distance(path[i - 1], point)
      const jam = stretch <= 0 && this.#random() < JAM
      if (stretch <= 0) {
        stretch = this.#random() * LONGEST_STRETCH_M
        cruise = ON_THE_ROAD + this.#random() * (FASTEST - ON_THE_ROAD)
      }
      point.cruise = inTown(point) ? Math.min(cruise, IN_TOWN) : cruise
      point.limit = i && i < path.length - 1 ? bendSpeed(path[i - 1], point, path[i + 1]) : SLOWEST
      if (jam) Object.assign(point, { limit: SLOWEST, crawlS: this.#random() * LONGEST_CRAWL_S })
    })
    // From the end to the start, so that it brakes in time for everything ahead.
    for (let i = path.length - 2; i >= 0; i--) {
      const next = path[i + 1]
      const canBrake = Math.sqrt(next.limit ** 2 + 2 * BRAKE * distance(path[i], next))
      path[i].limit = Math.min(path[i].limit, next.cruise, canBrake)
    }
    this.#path = path
    this.#at = 0
    this.#done = 0
  }
}

/** How fast it can go through a bend, in m/s. */
function bendSpeed(before, here, after) {
  const turn = Math.atan2(after.y - here.y, after.x - here.x) - Math.atan2(here.y - before.y, here.x - before.x)
  const bend = Math.abs(Math.atan2(Math.sin(turn), Math.cos(turn)))
  const radius = (distance(before, here) + distance(here, after)) / 2 / bend
  return Math.max(SLOWEST, Math.min(FASTEST, Math.sqrt(SIDEWAYS * radius)))
}
