import { Suspense, lazy, useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Link, Route, Routes, useLocation, useNavigate } from "react-router-dom";
import { Map as IconoMapa } from "lucide-react";
import { Button } from "@/components/ui/button";
import Sidebar from "@/components/Sidebar";
import BarraInferior from "@/components/BarraInferior";
import ErrorBoundary, { AvisoFallo } from "@/components/ErrorBoundary";
import AvisoConexion from "@/components/AvisoConexion";
import { ErrorCarga } from "@/components/EstadoCarga";
import MarcaSifec from "@/components/MarcaSifec";
import { ContextoApp } from "@/components/ContextoApp";
import { EsqLista } from "@/components/Esqueleto";
import PanelPagina from "@/components/PanelPagina";
import Mapa from "@/pages/Mapa";
import { CITIES, DEFAULT_CITY, nearestCity } from "@/data/cities";
import { LAYERS } from "@/map/layers";
import { departamentoEn } from "@/lib/ubicacion";
import { haversineKm } from "@/lib/geo";
import { centroCiudad } from "@/lib/pronostico";
import { guardarZonaLocal, leerZonaLocal } from "@/lib/sesion";
import { espera } from "@/lib/red";
import { marcoRuta } from "@/lib/rutas";
import { esperarPagina } from "@/lib/recargaChunk";
import { usePanorama } from "@/hooks/usePanorama";
import { useConexion } from "@/hooks/useConexion";
import { useGeolocation } from "@/hooks/useGeolocation";
import { useLayerVisibility } from "@/hooks/useLayerVisibility";
import { usePronosticoLocal } from "@/hooks/usePronosticoLocal";
import { useRiosVigilados } from "@/hooks/useRiosVigilados";
import { SesionProvider, useSesion } from "@/hooks/useSesion";
import { useZonaAhora } from "@/hooks/useZonaAhora";
import { origenZona } from "@/lib/zonaAhora";

// Las páginas que no son el mapa se cargan cuando se entra a ellas (lazy): el mapa arranca igual
// de rápido que antes. Después, en reposo, se precargan (usePrecargaPaginas), en este orden.
const PAGINAS = {
  Alertas: () => import("@/pages/Alertas"),
  Comunidad: () => import("@/pages/Comunidad"),
  ReporteDetalle: () => import("@/pages/ReporteDetalle"),
  ReporteNuevo: () => import("@/pages/ReporteNuevo"),
  Chat: () => import("@/pages/Chat"),
  Cuenta: () => import("@/pages/Cuenta"),
  Historico: () => import("@/pages/Historico"),
  DescargarApp: () => import("@/pages/DescargarApp"),
};
const Alertas = lazy(PAGINAS.Alertas);
const Comunidad = lazy(PAGINAS.Comunidad);
const ReporteNuevo = lazy(PAGINAS.ReporteNuevo);
const ReporteDetalle = lazy(PAGINAS.ReporteDetalle);
const Chat = lazy(PAGINAS.Chat);
const Cuenta = lazy(PAGINAS.Cuenta);
const Historico = lazy(PAGINAS.Historico);
const DescargarApp = lazy(PAGINAS.DescargarApp);

// Precarga en reposo del código de las páginas, una por vez y unos segundos después de arrancar (el
// mapa y sus datos van primero): abrir Alertas o Comunidad ya no espera la red y, con el service
// worker, quedan guardadas para abrirlas sin conexión. No precarga sin red, con "ahorro de datos" ni
// en 2G. Si una falla, se deja (la página se pedirá al abrirla).
const ESPERA_PRECARGA_MS = 4000;
function usePrecargaPaginas() {
  useEffect(() => {
    const con = typeof navigator !== "undefined" ? navigator.connection : null;
    if (con?.saveData || /2g$/.test(con?.effectiveType ?? "")) return undefined;
    const ocioso = typeof window.requestIdleCallback === "function";
    const enReposo = (f) => (ocioso ? window.requestIdleCallback(f, { timeout: 5000 }) : window.setTimeout(f, 1000));
    const cancelar = (id) => (ocioso ? window.cancelIdleCallback(id) : window.clearTimeout(id));
    const cola = Object.values(PAGINAS);
    let vivo = true;
    let id = null;
    const siguiente = () => {
      id = null;
      if (!vivo || !cola.length || navigator.onLine === false) return;
      cola
        .shift()()
        .catch(() => {})
        .finally(() => {
          if (vivo) id = enReposo(siguiente);
        });
    };
    const inicio = window.setTimeout(() => {
      id = enReposo(siguiente);
    }, ESPERA_PRECARGA_MS);
    return () => {
      vivo = false;
      window.clearTimeout(inicio);
      if (id != null) cancelar(id);
    };
  }, []);
}

// La zona del GPS se aplica a los 3 s aunque la estación más cercana (982 estaciones; con datos
// lentos tarda) no haya llegado: mientras, vale el departamento de la ciudad más cercana, y si la
// estación llega después y dice otro (un borde, como Jaén), se corrige.
const TOPE_DEPTO_GPS_MS = 3000;

// true mientras la pantalla es más angosta que el corte lg de Tailwind (1024 px): ahí la página
// tapa el mapa entero. Desde lg van lado a lado y el mapa sigue usable.
const ANGOSTA = "(max-width: 1023.98px)";
function usePantallaAngosta() {
  const [angosta, setAngosta] = useState(() => {
    try {
      return window.matchMedia(ANGOSTA).matches;
    } catch {
      return false;
    }
  });
  useEffect(() => {
    let mq;
    try {
      mq = window.matchMedia(ANGOSTA);
    } catch {
      return undefined;
    }
    const al = () => setAngosta(mq.matches);
    al();
    mq.addEventListener("change", al);
    return () => mq.removeEventListener("change", al);
  }, []);
  return angosta;
}

// [[sur, oeste], [norte, este]] de una geometría GeoJSON (el cauce de un río vigilado), o null
function cajaGeo(g) {
  const pts = [];
  const juntar = (c) => (typeof c?.[0] === "number" ? pts.push(c) : c?.forEach(juntar));
  juntar(g?.coordinates);
  if (!pts.length) return null;
  const lons = pts.map((p) => p[0]);
  const lats = pts.map((p) => p[1]);
  return [
    [Math.min(...lats), Math.min(...lons)],
    [Math.max(...lats), Math.max(...lons)],
  ];
}

export default function App() {
  return (
    // Último límite de error: lo que corre por encima de los límites de cada zona (la sesión, la zona
    // del GPS, el panorama, useZonaAhora) también puede fallar, y sin este la pantalla quedaba en blanco.
    <ErrorBoundary nombre="SIFEC" fallback={(f) => <FalloApp {...f} />}>
      <SesionProvider>
        <Marco />
      </SesionProvider>
    </ErrorBoundary>
  );
}

// El marco: barra lateral (md+), barra inferior (menos de md), el mapa siempre montado y, cuando
// la ruta no es "/", la página encima del mapa (celular) o en una columna a su lado (desde lg).
function Marco() {
  const navigate = useNavigate();
  const { pathname } = useLocation();
  const { perfil } = useSesion();
  // capas encendidas y opciones, recordadas en este navegador (o en la cuenta, con sesión)
  const { visible, toggle, mostrar, opciones, elegir, nuevas, conocerTodas, cambios, restablecer, dondeGuarda } =
    useLayerVisibility(LAYERS);
  // Día elegido para los avisos y el pronóstico (opción vinculada); el nowcasting solo va con "Hoy".
  const dia = opciones.avisos ?? "ahora";
  const visibleMapa = useMemo(() => ({ ...visible, nowcast: visible.nowcast && dia === "ahora" }), [visible, dia]);
  // la ciudad por defecto recordada en este navegador (Cuenta > Mi zona), si no, Cajamarca
  const [city, setCity] = useState(() => leerZonaLocal() ?? DEFAULT_CITY.name);
  const inicial = CITIES.find((c) => c.name === city) ?? DEFAULT_CITY;
  const [focus, setFocus] = useState({ lat: inicial.lat, lon: inicial.lon, zoom: 14 });
  const { pos: userPos, status: gpsStatus, afinando: gpsAfinando, locate, cancelar: gpsCancelar } = useGeolocation();
  // Zona del usuario: el departamento de la ciudad elegida o el de su GPS.
  const [depto, setDepto] = useState(inicial.depto);
  const [porGps, setPorGps] = useState(false);
  const p = usePanorama(depto);
  // ríos vigilados de la zona con el nivel de su zona (panel de estado; no cambian el contador)
  // en un corte largo de ANA la estación de un río sin dato de hoy se nombra con la fecha de su última lectura
  const rios = useRiosVigilados(depto, { corteLargo: Boolean(p.anaLarga) });
  // Pronóstico de SENAMHI de tu localidad (franja de 3 días) y su disco marcado en el mapa.
  const ciudad = useMemo(() => CITIES.find((c) => c.name === city) ?? DEFAULT_CITY, [city]);
  const pron = usePronosticoLocal({ ciudad, porGps, userPos });
  // Desde dónde se mide todo lo "cercano" (ríos de "Tu zona ahora", a dónde acudir, estaciones de
  // lluvia, distancias de los reportes): el GPS solo mientras la zona sale de él; tras elegir una
  // ciudad a mano, su centro (userPos se queda con la última lectura para el punto azul del mapa).
  // Uno solo para todos: así ninguna parte mide desde un lugar y rotula desde otro.
  const origen = useMemo(() => origenZona({ porGps, userPos, ciudad }), [porGps, userPos, ciudad]);
  const codigoLocal = pron.estado !== "lejos" ? pron.localidad?.codigo ?? null : null;
  const localidadUsuario = useMemo(() => ({ codigo: codigoLocal, departamento: depto }), [codigoLocal, depto]);
  // Al elegir ciudad (y al arrancar) el mapa se corre hacia el punto de su localidad del pronóstico
  // (lib/pronostico.js centroCiudad), para que el disco de tu localidad se vea; el zoom no cambia.
  // Solo si el foco sigue en la ciudad (no con GPS ni tras "ver evento"), y una vez.
  const locLat = porGps ? null : pron.localidad?.lat ?? null;
  const locLon = porGps ? null : pron.localidad?.lon ?? null;
  useEffect(() => {
    if (porGps || focus.lat !== ciudad.lat || focus.lon !== ciudad.lon) return;
    const c = centroCiudad(ciudad, { lat: locLat, lon: locLon });
    if (c.lat !== focus.lat || c.lon !== focus.lon) setFocus({ ...c, zoom: focus.zoom });
  }, [focus, ciudad, porGps, locLat, locLon]);

  // Cada elección de zona (una ciudad o un GPS) lleva un número: lo que vuelva tarde de una
  // elección anterior (la búsqueda del GPS, departamentoEn) no pisa a la nueva.
  const eleccion = useRef(0);
  // Elegir ciudad (selector del mapa, hoja de bienvenida o Cuenta > Mi zona) corta la búsqueda del
  // GPS en curso: si no, la lectura que llegara medio minuto después movería el mapa a otro lado.
  const pickCity = useCallback(
    (name) => {
      eleccion.current += 1;
      gpsCancelar();
      const c = CITIES.find((x) => x.name === name) || DEFAULT_CITY;
      setCity(c.name);
      setDepto(c.depto);
      setPorGps(false);
      setFocus({ lat: c.lat, lon: c.lon, zoom: 14 });
    },
    [gpsCancelar]
  );

  // Ubicación real (con permiso); si falla, el mapa se queda en la ciudad elegida. La primera
  // lectura llega rápido pero puede ser gruesa (la red, a cientos de metros); el GPS la afina
  // después (hooks/useGeolocation.js) y userPos se reemplaza por la mejor.
  const centradoEn = useRef(null); // [lat, lon] donde se centró el mapa por el GPS
  // La ciudad, el departamento y porGps se cambian juntos, después de saber el departamento: antes
  // la ciudad cambiaba primero y, mientras departamentoEn respondía, la hoja mezclaba la ciudad
  // nueva con el departamento anterior. Si mientras tanto se eligió otra zona, esta lectura no se
  // aplica.
  const geolocate = useCallback(async () => {
    const vez = ++eleccion.current;
    const lugar = await locate();
    if (!lugar || vez !== eleccion.current) return null;
    const [lat, lon] = lugar;
    centradoEn.current = lugar;
    setFocus({ lat, lon, zoom: 15 });
    const cercana = nearestCity(lat, lon);
    const preciso = departamentoEn(lat, lon).catch(() => null);
    const deptoGps = (await Promise.race([preciso, espera(TOPE_DEPTO_GPS_MS).then(() => null)])) ?? cercana.depto;
    if (vez !== eleccion.current) return null;
    setCity(cercana.name);
    setDepto(deptoGps);
    setPorGps(true);
    preciso.then((d) => {
      if (d && d !== deptoGps && vez === eleccion.current) setDepto(d);
    });
    return lugar; // OnboardingGps cierra la hoja con esto
  }, [locate]);
  // Mientras el GPS afina, si la lectura mejor queda a más de 100 m de donde se centró el mapa,
  // se vuelve a centrar (si no, el punto de la persona se iría fuera de la vista). Terminado el
  // afinado no se toca más el encuadre.
  useEffect(() => {
    if (!gpsAfinando || !porGps || !userPos || !centradoEn.current) return;
    const [lat, lon] = userPos;
    if (haversineKm(lat, lon, centradoEn.current[0], centradoEn.current[1]) * 1000 < 100) return;
    centradoEn.current = userPos;
    setFocus((f) => ({ lat, lon, zoom: Math.max(f.zoom, 15) }));
  }, [userPos, gpsAfinando, porGps]);

  // Al arrancar solo se usa el GPS si el navegador ya tenía el permiso concedido: nadie ve un pedido
  // de permiso sin explicación. La primera vez lo pide la pantalla de bienvenida del mapa
  // (components/OnboardingGps.jsx) o el botón "Mi ubicación".
  useEffect(() => {
    let vivo = true;
    try {
      navigator.permissions
        ?.query({ name: "geolocation" })
        .then((r) => vivo && r.state === "granted" && geolocate())
        .catch(() => {});
    } catch {
      /* navegador sin Permissions API: se queda en la ciudad hasta que la persona toque el botón */
    }
    return () => {
      vivo = false;
    };
  }, []); // eslint-disable-line react-hooks/exhaustive-deps

  // "Mi zona" guardada en la cuenta: la primera vez que llega el perfil, si este navegador no tenía
  // una ciudad elegida y no se está usando el GPS, se toma la de la cuenta.
  const zonaAplicada = useRef(false);
  useEffect(() => {
    if (!perfil?.ciudad || zonaAplicada.current) return;
    zonaAplicada.current = true;
    if (leerZonaLocal() || porGps) return;
    pickCity(perfil.ciudad);
    guardarZonaLocal(perfil.ciudad);
  }, [perfil, porGps, pickCity]);

  // Desde el panel de estado (que se pliega): prende el río y sus zonas y encuadra el cauce entero
  // en lo que queda libre entre los chips de arriba y el panel (MapView), hasta zoom 14.
  const verRio = useCallback(
    (r) => {
      mostrar("rio");
      mostrar("zona");
      setFocus({ lat: r.centro_lat, lon: r.centro_lon, zoom: Math.max(r.zoom ?? 13, 14), bounds: cajaGeo(r.cauce) });
    },
    [mostrar]
  );

  // Para las páginas: volver al mapa centrado en un punto (un reporte) o en un río vigilado.
  const irAlMapa = useCallback(
    ({ lat, lon, zoom = 16 }) => {
      setFocus({ lat, lon, zoom });
      navigate("/");
    },
    [navigate]
  );
  const verRioEnMapa = useCallback(
    (r) => {
      verRio(r);
      navigate("/");
    },
    [verRio, navigate]
  );

  // "Tu zona ahora": nivel máximo de la zona (alerta_actual, ríos vigilados y avisos), su etiqueta y
  // lo que la hoja del mapa muestra (hooks/useZonaAhora.js). Una sola vez para toda la app: la barra
  // lateral, el mapa y las páginas dicen el mismo nivel.
  const zona = useZonaAhora({ p, rios, origen, porGps, ciudad, depto });

  const contexto = useMemo(
    () => ({ depto, porGps, userPos, origen, city, ciudad, pickCity, geolocate, p, rios, pron, zona, irAlMapa, verRioEnMapa }),
    [depto, porGps, userPos, origen, city, ciudad, pickCity, geolocate, p, rios, pron, zona, irAlMapa, verRioEnMapa]
  );
  usePrecargaPaginas();
  // red del equipo para la franja de conexión (las consultas de usePanorama ya se repiten solas al
  // volver la red)
  const { enLinea } = useConexion();

  const enMapa = pathname === "/";
  // En el celular y la tablet la página tapa el mapa entero: el mapa se marca inerte (inert +
  // aria-hidden) para que el teclado y el lector de pantalla no lleguen a sus controles tapados
  // ("Elegir ciudad", "Capas", "A dónde acudir"...). Sigue montado y vivo; al volver a "/" se libera.
  const angosta = usePantallaAngosta();
  const mapaTapado = !enMapa && angosta;

  return (
    <ContextoApp.Provider value={contexto}>
      <div className="flex h-dvh overflow-hidden">
        {/* Cada zona que puede fallar sola lleva su límite de error: un fallo en la barra lateral, la
            página o la barra inferior no deja la app en blanco ni se lleva el mapa. */}
        <ErrorBoundary nombre="la barra lateral" fallback={(f) => <FalloSidebar {...f} />}>
          <Sidebar
            alertCount={p.cuantasTotal}
            enfen={p.enfen}
            mar={p.mar}
            pacifico={p.pacifico}
            actualizado={p.actualizado}
            desactualizado={p.desactualizado}
            sinConexion={p.sinConexion}
            onElNino={() => navigate("/", { state: { elNino: Date.now() } })}
          />
        </ErrorBoundary>

        <div className="flex min-w-0 flex-1 flex-col">
          {/* Franja de conexión, en todos los anchos y sobre el mapa y las páginas: sin red, o si las
              alertas no se pudieron actualizar, dice de cuándo es lo que se ve. Vacía si todo va bien. */}
          <AvisoConexion enLinea={enLinea} ultimoOk={p.ultimoOk} fallando={Boolean(p.errores?.alertas)} onReintentar={p.refresh} className="shrink-0" />
          <div className="relative flex min-h-0 flex-1">
            {/* La página actual: a pantalla completa sobre el mapa en el celular y la tablet, y como
                columna junto al mapa desde lg, del mismo ancho que la de "Tu zona" (pages/Mapa.jsx): al
                pasar de una a otra el mapa no cambia de tamaño. El mapa sigue montado y vivo. */}
            {!enMapa && (
              <section
                aria-label="Página"
                className="absolute inset-0 z-[1200] flex min-h-0 flex-col bg-card lg:static lg:z-auto lg:w-columna lg:flex-none lg:border-r lg:border-border xl:w-columna-xl"
              >
                {/* resetKey: al ir a otra ruta el aviso de error se va y se vuelve a intentar dibujar */}
                <ErrorBoundary resetKey={pathname} nombre="esta página" fallback={(f) => <FalloPagina {...f} depto={depto} />}>
                  <Suspense fallback={<PaginaCargando depto={depto} />}>
                    <Routes>
                      <Route path="/alertas" element={<Alertas />} />
                      <Route path="/comunidad" element={<Comunidad />} />
                      <Route path="/comunidad/nuevo" element={<ReporteNuevo />} />
                      <Route path="/comunidad/:id" element={<ReporteDetalle />} />
                      <Route path="/chat" element={<Chat />} />
                      <Route path="/cuenta/*" element={<Cuenta />} />
                      <Route path="/historico" element={<Historico />} />
                      <Route path="/app" element={<DescargarApp />} />
                      <Route path="*" element={<NoEncontrada />} />
                    </Routes>
                  </Suspense>
                </ErrorBoundary>
              </section>
            )}

            <main
              className="relative min-w-0 flex-1"
              aria-label="Mapa"
              aria-hidden={mapaTapado || undefined}
              // React 18 no conoce `inert` como booleano: "" lo pone y undefined lo quita
              inert={mapaTapado ? "" : undefined}
            >
              <ErrorBoundary nombre="el mapa" fallback={(f) => <FalloMapa {...f} />}>
                <Mapa
                  visible={visible}
                  visibleMapa={visibleMapa}
                  toggle={toggle}
                  mostrar={mostrar}
                  opciones={opciones}
                  elegir={elegir}
                  nuevas={nuevas}
                  conocerTodas={conocerTodas}
                  cambios={cambios}
                  restablecer={restablecer}
                  dondeGuarda={dondeGuarda}
                  dia={dia}
                  city={city}
                  pickCity={pickCity}
                  focus={focus}
                  setFocus={setFocus}
                  userPos={userPos}
                  gpsStatus={gpsStatus}
                  geolocate={geolocate}
                  ciudad={ciudad}
                  depto={depto}
                  p={p}
                  rios={rios}
                  pron={pron}
                  localidadUsuario={localidadUsuario}
                  verRio={verRio}
                  zona={zona}
                  enInicio={enMapa}
                  angosta={angosta}
                />
              </ErrorBoundary>
            </main>
          </div>
          <ErrorBoundary nombre="la barra de navegación" fallback={(f) => <FalloBarraInferior {...f} />}>
            <BarraInferior alertCount={p.cuantasTotal} />
          </ErrorBoundary>
        </div>
      </div>
    </ContextoApp.Provider>
  );
}

// Mientras baja el código de una página que todavía no se abrió: su mismo marco (título, botón de
// volver y pie; lib/rutas.js) con un esqueleto de lista, en vez de "Cargando" y un spinner que después
// saltaba al contenido. Mientras está a la vista, un chunk que no baja porque se publicó una versión
// nueva recarga la página una vez (main.jsx, lib/recargaChunk.js).
function PaginaCargando({ depto }) {
  const { pathname, search } = useLocation();
  useEffect(() => esperarPagina(), []);
  const marco = marcoRuta(pathname, { search, depto });
  return (
    <PanelPagina titulo={marco.titulo} volver={marco.volver} disclaimer={marco.disclaimer}>
      <EsqLista n={3} etiqueta="Abriendo la página…" />
    </PanelPagina>
  );
}

// La página no se pudo abrir (sin red al abrirla por primera vez, o una versión nueva publicada: pide
// recargar) o falló al dibujarse (Reintentar). Con el marco de la página, para que se sepa dónde se está.
function FalloPagina({ depto, ...f }) {
  const { pathname, search } = useLocation();
  const marco = marcoRuta(pathname, { search, depto });
  return (
    <PanelPagina titulo={marco.titulo} volver={marco.volver}>
      <AvisoFallo {...f} nombre="esta página" />
    </PanelPagina>
  );
}

// Toda la app falló (el límite de App): la marca, qué pasó con "Recargar" (reintentar el mismo
// dibujo volvería a fallar) y los teléfonos de emergencia, que no dependen de nada.
function FalloApp({ deModulo, recargar }) {
  return (
    <div className="grid min-h-screen place-items-center bg-background p-6 text-foreground">
      <div className="w-full max-w-sm space-y-4">
        <div className="flex items-center gap-3">
          <MarcaSifec tamano={40} className="shrink-0" />
          <h1 className="text-lg font-semibold">SIFEC</h1>
        </div>
        <ErrorCarga
          texto={
            deModulo
              ? "No se pudo abrir SIFEC. Revisa tu conexión o recarga para usar la versión nueva."
              : "SIFEC tuvo un problema al mostrarse. Recarga la página para volver a intentarlo."
          }
          accion="Recargar"
          onReintentar={recargar}
        />
        <p className="text-sm text-muted-foreground">
          Si es una emergencia, llama al <span className="font-semibold tabular-nums text-foreground">105</span> (Policía) o al{" "}
          <span className="font-semibold tabular-nums text-foreground">116</span> (Bomberos).
        </p>
      </div>
    </div>
  );
}

function FalloMapa(f) {
  return (
    <div className="grid h-full place-items-center bg-muted p-6">
      <AvisoFallo {...f} nombre="el mapa" className="w-full max-w-sm" />
    </div>
  );
}

// Mismo ancho y marco que la Sidebar (solo desde md), para que el resto no se corra. En el riel de 64 px
// (antes de xl) el aviso con texto no cabe: `riel` deja solo un botón de ícono.
function FalloSidebar(f) {
  return (
    <aside className="hidden h-full w-riel flex-none flex-col overflow-auto border-r border-border bg-background p-2 md:flex xl:w-barra xl:p-4">
      <AvisoFallo {...f} nombre="la barra lateral" compacto riel />
    </aside>
  );
}

// La barra inferior solo existe en el celular (menos de md).
function FalloBarraInferior(f) {
  return (
    <nav aria-label="Navegación" className="shrink-0 border-t border-border bg-card p-2 md:hidden">
      <AvisoFallo {...f} nombre="la barra de navegación" compacto />
    </nav>
  );
}

function NoEncontrada() {
  return (
    <PanelPagina titulo="Esta página no existe">
      <p className="text-sm text-muted-foreground">Revisa la dirección o vuelve al mapa.</p>
      <Button asChild variant="outline" className="mt-4 h-10 sm:h-9">
        <Link to="/">
          <IconoMapa aria-hidden="true" />
          Ir al mapa
        </Link>
      </Button>
    </PanelPagina>
  );
}
