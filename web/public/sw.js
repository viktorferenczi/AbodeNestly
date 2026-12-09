// PANT-16: shows a pushed notification and opens the thing it names when tapped. Kept to plain JS so Vite serves it
// from the site root without a build entry. The payload is { type, title, body, data } (api/_lib/push/webpush.ts).
self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', (event) => event.waitUntil(self.clients.claim()));

function targetOf(payload) {
  const id = payload && payload.data && payload.data.pantry_item_id;
  if (payload && payload.type === 'eat_soon' && typeof id === 'string' && id) return '/pantry?item=' + encodeURIComponent(id);
  return '/inbox';
}

self.addEventListener('push', (event) => {
  let payload = {};
  try {
    payload = event.data ? event.data.json() : {};
  } catch {
    payload = {};
  }
  event.waitUntil(
    self.registration.showNotification(payload.title || 'AbodeNestly', {
      body: payload.body || '',
      tag: payload.data && payload.data.pantry_item_id ? 'eat-soon-' + payload.data.pantry_item_id : undefined,
      data: { url: targetOf(payload) },
    }),
  );
});

self.addEventListener('notificationclick', (event) => {
  event.notification.close();
  const url = (event.notification.data && event.notification.data.url) || '/inbox';
  event.waitUntil(
    self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then((windows) => {
      for (const client of windows) {
        if ('navigate' in client && 'focus' in client) return client.navigate(url).then((c) => c && c.focus());
      }
      return self.clients.openWindow(url);
    }),
  );
});
