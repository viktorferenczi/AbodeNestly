// PANT-16: shows a pushed notification and opens the thing it names when tapped. Kept to plain JS so Vite serves it
// from the site root without a build entry. The payload is { type, title, body, data } (api/_lib/push/webpush.ts).
self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', (event) => event.waitUntil(self.clients.claim()));

function targetOf(payload) {
  const data = (payload && payload.data) || {};
  if (payload && payload.type === 'eat_soon' && typeof data.pantry_item_id === 'string' && data.pantry_item_id) return '/pantry?item=' + encodeURIComponent(data.pantry_item_id);
  // MAINT-08: a task-due push opens the task.
  if (payload && payload.type === 'task_due' && typeof data.task_id === 'string' && data.task_id) return '/maintenance/tasks/' + encodeURIComponent(data.task_id);
  // MAINT-11: a warranty push opens the asset.
  if (payload && payload.type === 'warranty' && typeof data.asset_id === 'string' && data.asset_id) return '/maintenance/assets/' + encodeURIComponent(data.asset_id);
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
      tag: payload.data && payload.data.pantry_item_id ? 'eat-soon-' + payload.data.pantry_item_id : payload.data && payload.data.task_id ? 'task-due-' + payload.data.task_id : payload.data && payload.data.asset_id ? 'warranty-' + payload.data.asset_id : undefined,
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
