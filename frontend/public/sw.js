/* Service worker de SIFEC (lo registra src/pwa.js solo en producción; la app Android nativa no lo usa).
   Guarda la cáscara de la app para que abra rápido y vuelva a abrir sin red:
     - /assets/ (JS, CSS y fuentes, con hash en el nombre): primero la caché; si no está, la red y se
       guarda. Al instalarse guarda ya los de la entrada (los que nombra index.html y las fuentes que
       nombra su CSS): el SW se instala después de que la página cargó, así que sin esto la app recién
       abría sin red desde la tercera visita;
     - navegaciones: primero la red, pero si en 3,5 s no respondió se usa la última cáscara guardada
       (la red sigue y, cuando responda, la renueva para la próxima vez); sin red, la guardada al
       instante. Antes se esperaba a la red sin límite: con señal débil, pantalla en blanco;
     - el manifest: primero la red; sin red, el guardado.
   NUNCA guarda datos: las consultas a Supabase, los tiles del mapa y las imágenes de otros
   servidores van siempre a la red. Un dato viejo presentado como actual sería engañar: sin red, la
   app misma lo dice ("sin conexión"). */
// v2 (19-11-2026): deja pasar /descargas/ (el APK) y solo guarda HTML como cáscara; al activarse borra
// la caché anterior, donde el SW viejo pudo guardar el manifest o una descarga como /index.html.
// v3 (25-11-2026): la caché cambia de nombre con el producto; como al activarse se borra toda caché
// distinta de VERSION, la del nombre anterior se va sola.
// v4 (18-12-2026): Geist se sirve desde /assets/ (ya no desde Google, que este SW no guardaba); la
// navegación espera a la red 3,5 s como mucho; al instalarse guarda el JS, el CSS y las fuentes de la
// entrada; la copia para la caché se saca antes de entregar la respuesta (sacarla después podía
// fallar con el cuerpo ya leído y la caché quedaba sin guardar).
const VERSION = "sifec-v4";
const CASCARA = ["/", "/index.html", "/manifest.webmanifest"];
const ESPERA_RED_MS = 3500;

// rutas de /assets/ que nombra un texto (index.html o una hoja de estilos)
function assetsEn(texto) {
  const rutas = new Set();
  for (const m of texto.matchAll(/\/assets\/[^"'()\s>]+/g)) rutas.add(m[0]);
  return [...rutas];
}

// el JS y el CSS de la entrada (script, modulepreload y stylesheet de index.html) y las fuentes
// woff2 de su CSS; cada uno por su cuenta: si uno falla, los demás igual quedan
async function guardarEntrada(cache) {
  const html = await cache.match("/index.html");
  if (!html) return;
  const rutas = assetsEn(await html.text()).filter((u) => /\.(js|css)$/.test(u));
  await Promise.all(rutas.map((u) => cache.add(u).catch(() => {})));
  for (const hoja of rutas.filter((u) => u.endsWith(".css"))) {
    const r = await cache.match(hoja);
    if (!r) continue;
    const fuentes = assetsEn(await r.text()).filter((u) => u.endsWith(".woff2"));
    await Promise.all(fuentes.map((u) => cache.add(u).catch(() => {})));
  }
}

self.addEventListener("install", (e) => {
  e.waitUntil(
    caches
      .open(VERSION)
      .then((c) => c.addAll(CASCARA).then(() => guardarEntrada(c).catch(() => {})))
      .then(() => self.skipWaiting())
  );
});

self.addEventListener("activate", (e) => {
  e.waitUntil(
    caches
      .keys()
      .then((claves) => Promise.all(claves.filter((k) => k !== VERSION).map((k) => caches.delete(k))))
      .then(() => self.clients.claim())
  );
});

// navegación: la red, con 3,5 s de paciencia; después (o sin red) la cáscara guardada
function navegacion(e) {
  const red = fetch(e.request);
  // solo una respuesta HTML es la cáscara (una descarga navegada no lo es)
  e.waitUntil(
    red
      .then((r) => {
        const tipo = r.headers.get("content-type") || "";
        if (!r.ok || !tipo.includes("text/html")) return undefined;
        const copia = r.clone();
        return caches.open(VERSION).then((c) => c.put("/index.html", copia));
      })
      .catch(() => {})
  );
  const guardada = () => caches.open(VERSION).then((c) => c.match("/index.html"));
  return new Promise((resolver, rechazar) => {
    let listo = false;
    let reloj = 0;
    const dar = (r) => {
      if (listo) return;
      listo = true;
      clearTimeout(reloj);
      resolver(r);
    };
    reloj = setTimeout(() => {
      guardada().then((g) => g && dar(g), () => {});
    }, ESPERA_RED_MS);
    red.then(dar, (err) => {
      guardada().then(
        (g) => {
          if (g) dar(g);
          else if (!listo) {
            listo = true;
            clearTimeout(reloj);
            rechazar(err);
          }
        },
        () => {
          if (!listo) rechazar(err);
        }
      );
    });
  });
}

self.addEventListener("fetch", (e) => {
  const { request } = e;
  if (request.method !== "GET") return;
  const url = new URL(request.url);
  if (url.origin !== self.location.origin) return; // Supabase, tiles: solo red
  if (url.pathname.startsWith("/descargas/")) return; // el APK de la app: descarga directa, nunca en caché

  if (url.pathname.startsWith("/assets/")) {
    // con hash en el nombre: lo que está en caché es lo correcto para siempre
    e.respondWith(
      caches.match(request).then((hit) => {
        if (hit) return hit;
        return fetch(request).then((r) => {
          if (r.ok) {
            const copia = r.clone();
            caches.open(VERSION).then((c) => c.put(request, copia));
          }
          return r;
        });
      })
    );
    return;
  }

  if (request.mode === "navigate") {
    e.respondWith(navegacion(e));
    return;
  }

  if (CASCARA.includes(url.pathname)) {
    // el manifest (o la cáscara pedida sin navegar): primero la red; sin red, lo guardado
    e.respondWith(
      fetch(request)
        .then((r) => {
          if (r.ok) {
            const copia = r.clone();
            caches.open(VERSION).then((c) => c.put(request, copia));
          }
          return r;
        })
        .catch(() => caches.match(request).then((g) => g || Response.error()))
    );
  }
  // lo demás (íconos del manifest, etc.): red, como siempre
});
