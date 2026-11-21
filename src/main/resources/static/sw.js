// Mail's notices: the rules missed some emails (only how many; the emails are listed on the page).
// The server encrypts each one for this phone; the phone's push service wakes this worker, which draws it.
// iOS cancels the subscription of an app that receives a push without showing one,
// so every push shows a notification. Silent: no sound or vibration, only the notification.
self.addEventListener('install', function () { self.skipWaiting(); });
self.addEventListener('activate', function (event) { event.waitUntil(self.clients.claim()); });

self.addEventListener('push', function (event) {
  var m = {};
  try { m = event.data ? event.data.json() : {}; } catch (e) { m = { body: event.data ? event.data.text() : '' }; }
  event.waitUntil(self.registration.showNotification(m.title || 'Mail', {
    body: m.body || '',
    tag: m.tag || undefined,
    icon: '/icon-192.png',
    silent: true,
    data: { url: m.url || '/' }
  }));
});

// A tap opens the app on the page the notification is about. Already open there, it is only brought forward:
// navigating would reload it, losing the place and any open row (the page refreshes itself when it shows).
self.addEventListener('notificationclick', function (event) {
  event.notification.close();
  var url = new URL((event.notification.data && event.notification.data.url) || '/', self.location.origin).href;
  event.waitUntil(self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then(function (open) {
    for (var i = 0; i < open.length; i++) {
      if ('focus' in open[i]) {
        var c = open[i];
        var there = new URL(c.url).pathname === new URL(url).pathname;
        return c.focus().then(function () { return !there && c.navigate ? c.navigate(url) : null; }).catch(function () {});
      }
    }
    return self.clients.openWindow(url);
  }));
});
