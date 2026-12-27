/* Tangaza service worker: the app opens even without internet, and pictures already seen stay on the phone. */
const VERSION = '/mnt/user-data/outputs/Tangaza.html';
const SHELL = ['./', './index.html', './manifest.webmanifest', './icons/icon-192.png', './icons/icon-512.png', './splash/fashion.webp', './splash/food.webp', './splash/cake.webp', './splash/shoes.webp', './splash/phones.webp', './splash/juice.webp', './splash/donuts.webp', './splash/dress.webp'];
const PIC_HOSTS = ['cdn.pixabay.com', 'images.unsplash.com', 'images.pexels.com', 'wsrv.nl', 'i0.wp.com', 'fonts.gstatic.com', 'fonts.googleapis.com', 'cdn.jsdelivr.net'];
const PIC_LIMIT = 400;

self.addEventListener('install', e => {
  e.waitUntil(caches.open(VERSION).then(c => c.addAll(SHELL)).then(() => self.skipWaiting()));
});
self.addEventListener('activate', e => {
  e.waitUntil(caches.keys().then(keys => Promise.all(keys.filter(k => k.startsWith('tangaza-') && k !== VERSION && k !== 'tangaza-pics' && k !== 'tangaza-ai').map(k => caches.delete(k))))
    .then(() => self.clients.claim()));
});
async function trim(cache){ const keys = await cache.keys(); for (let i = 0; i < keys.length - PIC_LIMIT; i++) await cache.delete(keys[i]); }

self.addEventListener('fetch', e => {
  const req = e.request; if (req.method !== 'GET') return;
  const url = new URL(req.url);
  // the app itself: use the network when there is internet (always the newest version), the saved copy when not
  if (url.origin === location.origin && /\.apk$/.test(url.pathname)) return;   // the Android app file: straight from the internet, never stored
  if (url.origin === location.origin){
    e.respondWith(fetch(req).then(r => { if (r.ok){ const copy = r.clone(); caches.open(VERSION).then(c => c.put(req, copy)); } return r; })
      .catch(() => caches.match(req).then(r => r || caches.match('./index.html'))));
    return;
  }
  // pictures, fonts and tools: the saved copy first (fast, no data), the internet when it is new
  if (PIC_HOSTS.includes(url.hostname)){
    e.respondWith(caches.open('tangaza-pics').then(async c => {
      const hit = await c.match(req); if (hit) return hit;
      const r = await fetch(req); if (r.ok || r.type === 'opaque'){ c.put(req, r.clone()); trim(c); } return r;
    }));
  }
  // everything else (Supabase, AI pictures): straight to the internet
});
