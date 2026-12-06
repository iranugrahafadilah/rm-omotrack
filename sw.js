/* Service worker minimal: membuat OmoTrack bisa dipasang ke home screen.
   Tidak menyimpan cache, supaya perubahan aplikasi selalu langsung terlihat. */
self.addEventListener('install', function(){
  self.skipWaiting();
});

self.addEventListener('activate', function(event){
  event.waitUntil(self.clients.claim());
});

self.addEventListener('fetch', function(event){
  if (event.request.method !== 'GET') return;
  event.respondWith(fetch(event.request));
});
