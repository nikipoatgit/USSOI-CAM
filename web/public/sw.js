/** @file Shows alerts while no page is open. The browser keeps this file and starts it by itself. It caches nothing. */

self.addEventListener('push', (event) => {
  const { title, body, deviceId, timestamp, sound } = event.data.json()
  event.waitUntil(self.registration.showNotification(title, { body, timestamp, silent: !sound, requireInteraction: Boolean(sound), icon: '/ussoilogo.png', data: { deviceId } }))
})

self.addEventListener('notificationclick', (event) => {
  event.notification.close()
  const path = `/device/${encodeURIComponent(event.notification.data.deviceId)}`
  event.waitUntil(
    self.clients.matchAll({ type: 'window' }).then((pages) => {
      const open = pages.find((page) => new URL(page.url).pathname === path)
      return open ? open.focus() : self.clients.openWindow(path)
    }),
  )
})
