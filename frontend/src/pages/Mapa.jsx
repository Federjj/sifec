import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useLocation, useNavigate } from "react-router-dom";
import { CircleAlert, Clock, Layers, Loader2, LocateFixed, Plus, TriangleAlert, X } from "lucide-react";
import MapView from "@/components/MapView";
import LayersPanel from "@/components/LayersPanel";
import StatusPanel from "@/components/StatusPanel";
import ElNinoPanel from "@/components/ElNinoPanel";
import ErrorBoundary, { AvisoFallo } from "@/components/ErrorBoundary";
import CitySelector from "@/components/CitySelector";
import DiaSelector from "@/components/DiaSelector";
import ChipNowcast from "@/components/ChipNowcast";
import OnboardingGps from "@/components/OnboardingGps";
import { copiarTexto } from "@/components/TelefonoCopiable";
import { Button } from "@/components/ui/button";
import { Tooltip, TooltipContent, TooltipProvider, TooltipTrigger } from "@/components/ui/tooltip";
import { LAYERS } from "@/map/layers";
import { etiquetaBotonCapas, resumenCapas } from "@/map/estadoCapas";
import { cn } from "@/lib/utils";
import { fechaDeOpcion } from "@/lib/pronostico";
import { cajaTuYRio, esFuerte, gpsVisto } from "@/lib/zonaAhora";
import { lineaEstado } from "@/lib/lineaEstado";
import { TEXTO_ESTADO, esFalloGps } from "@/lib/geolocalizacion";
import { useAnchoGrafico } from "@/hooks/useAnchoGrafico";

const NOWCAST_OTRO_DIA = { texto: "El nowcasting es solo para las próximas 2 horas: elige Hoy." };
// Una nota es un texto o un objeto {texto, corto, estado}: la misma nota que llega otra vez (al mover
// el mapa, una capa la vuelve a avisar) no vuelve a dibujar la página.
const igualNota = (a, b) =>
  a === b ||
  (a != null && b != null && typeof a === "object" && typeof b === "object" && a.texto === b.texto && a.corto === b.corto && a.estado === b.estado);
const AVISO_GPS_MS = 8000; // cuánto queda el aviso de fallo junto al botón "Mi ubicación"

// La página del mapa: lo que antes era App.jsx entero. El estado que comparten las otras páginas
// (capas, ciudad, zona, panorama, ríos vigilados, posición) vive en App y llega por props; aquí
// queda solo lo propio de esta pantalla (paneles abiertos, notas y estado de carga de las capas, la
// hoja "Tu zona ahora" y el modo emergencia). MapView nunca se desmonta al cambiar de ruta: las
// demás páginas se dibujan encima o al costado. El mapa, la hoja, El Niño y el chip del nowcasting
// llevan cada uno su límite de error: si uno falla al dibujarse, lo demás sigue en pie.
export default function Mapa({
  visible,
  visibleMapa,
  toggle,
  mostrar,
  opciones,
  elegir,
  nuevas,
  conocerTodas,
  cambios,
  restablecer,
  dondeGuarda,
  dia,
  city,
  pickCity,
  focus,
  setFocus,
  userPos,
  gpsStatus,
  geolocate,
  ciudad,
  depto,
  p,
  rios,
  pron,
  localidadUsuario,
  verRio,
  zona, // "Tu zona ahora" (App: useZonaAhora, una sola vez para toda la app)
}) {
  const navigate = useNavigate();
  // Texto corto de cada capa encendida (qué muestra, de cuándo es el dato o si falló).
  const [notas, setNotas] = useState({});
  const notasPanel = useMemo(() => (dia === "ahora" ? notas : { ...notas, nowcast: NOWCAST_OTRO_DIA }), [notas, dia]);
  const onNota = useCallback((id, texto) => setNotas((n) => (igualNota(n[id], texto) ? n : { ...n, [id]: texto })), []);
  // Estado de carga de cada capa (MapView onEstado; map/estadoCapas.js): el botón de capas cuenta las
  // encendidas con error, las que arrancan encendidas avisan sobre el mapa (con Reintentar) y una
  // barra fina arriba acompaña la primera carga. `cerrados`: avisos que la persona cerró (por capa,
  // con el estado que tenía: si vuelve a fallar distinto, se avisa de nuevo).
  const [estados, setEstados] = useState({});
  const [cerrados, setCerrados] = useState({});
  const onEstado = useCallback((id, estado) => {
    setEstados((e) => (e[id] === estado ? e : { ...e, [id]: estado }));
    // la capa cargó: un aviso cerrado antes ya no cuenta (si vuelve a fallar, se avisa)
    if (estado === "listo") {
      setCerrados((c) => {
        if (!(id in c)) return c;
        const resto = { ...c };
        delete resto[id];
        return resto;
      });
    }
  }, []);
  const [recarga, setRecarga] = useState(null);
  const reintentarCapa = useCallback((id) => setRecarga((r) => ({ id, vez: (r?.vez ?? 0) + 1 })), []);
  const resumen = useMemo(() => resumenCapas(LAYERS, visibleMapa, estados, cerrados), [visibleMapa, estados, cerrados]);
  const [showLayers, setShowLayers] = useState(false);
  // al cerrar el panel de capas, las capas nuevas pasan a conocidas (deja de verse "Nueva")
  const capasAbiertas = useRef(false);
  useEffect(() => {
    if (capasAbiertas.current && !showLayers) conocerTodas();
    capasAbiertas.current = showLayers;
  }, [showLayers, conocerTodas]);
  const [showElNino, setShowElNino] = useState(false);
  // capa a traer a la vista en el panel de capas; `vez` cambia en cada pedido, así un segundo
  // "ver evento" con el panel ya abierto vuelve a desplazarlo
  const [destacar, setDestacar] = useState({ id: null, vez: 0 });
  const cerrarElNino = useCallback(() => setShowElNino(false), []);
  // la barra lateral pide abrir El Niño navegando a "/" con state.elNino (un número distinto cada vez)
  const pedidoElNino = useLocation().state?.elNino;
  useEffect(() => {
    if (pedidoElNino) setShowElNino(true);
  }, [pedidoElNino]);
  // Más angosto que lg, la columna izquierda baja hasta el chip del nowcasting (~140 px): en
  // pantallas bajas la hoja se acorta para no taparlo. (El selector de día vive en la hoja.)
  const topePanel = visible.nowcast ? "max-lg:max-h-[min(66vh,calc(100vh-12rem))]" : undefined;
  // Ancho del mapa: desde lg, con una página abierta al lado (Alertas, Histórico...) el mapa puede
  // quedar en ~350 px; ahí el día y el nowcasting no caben arriba al centro (se montaban sobre el
  // selector de ciudad y el chip de estado quedaba en un círculo vacío) y se usa el arreglo del
  // celular: chip a lo ancho, nowcasting en la columna izquierda.
  const [medidaMapa, anchoMapa] = useAnchoGrafico({ inicial: 1024, minimo: 0 });
  const estrecho = anchoMapa < 720;
  const abrirNowcast = () => {
    setShowLayers(true);
    setDestacar((d) => ({ id: "nowcast", vez: d.vez + 1 }));
  };

  // Desde el panel El Niño: prende la capa de eventos pasados con ese evento y encuadra el norte.
  const verEvento = (evento) => {
    elegir("fen", evento);
    mostrar("fen");
    setFocus({ lat: -7.2, lon: -78.8, zoom: 6 });
    setShowElNino(false);
    setDestacar((d) => ({ id: "fen", vez: d.vez + 1 }));
    setShowLayers(true);
  };

  // Enlaces internos dentro de los popups de Leaflet (<a data-ruta href="/historico?...">): se
  // navegan sin recargar la página. Leaflet corta la propagación del clic en el popup, así que se
  // escucha en captura, antes de que lo haga.
  useEffect(() => {
    const alClic = (e) => {
      const tel = e.target?.closest?.("a[data-copiar]");
      if (tel) {
        e.preventDefault();
        const texto = tel.getAttribute("data-copiar");
        const original = tel.textContent;
        copiarTexto(texto).then((ok) => {
          if (!ok) return;
          tel.textContent = "Copiado";
          setTimeout(() => (tel.textContent = original), 1800);
        });
        return;
      }
      const a = e.target?.closest?.("a[data-ruta]");
      if (!a) return;
      e.preventDefault();
      navigate(a.getAttribute("href"));
    };
    document.addEventListener("click", alClic, true);
    return () => document.removeEventListener("click", alClic, true);
  }, [navigate]);

  const reportar = () => navigate("/comunidad/nuevo");
  const verAlertas = () => navigate("/alertas");

  // "Tu zona ahora": nivel máximo (alerta_actual + ríos vigilados), titular corto, distancias al
  // río y a la zona, botón por nivel (hooks/useZonaAhora.js, en App)
  const zonaRef = useRef(zona);
  zonaRef.current = zona;
  const nivelMax = zona.nivel;
  const fuerte = esFuerte(nivelMax);
  const gps = useMemo(() => ({ status: gpsStatus, geolocate }), [gpsStatus, geolocate]);
  // pedidos a la hoja: { vez, altura, forzar, seccion }
  const [pedido, setPedido] = useState(null);
  // la hoja "Tu zona ahora" va detrás de un botón flotante; cualquier pedido a la hoja la abre
  const [hojaAbierta, setHojaAbierta] = useState(false);
  const pedir = (altura, extra = {}) => {
    setHojaAbierta(true);
    setPedido({ vez: Date.now(), altura, ...extra });
  };

  // Modo emergencia: cuando la zona pasa a alerta o emergencia (por alerta_actual o por un río
  // vigilado), una vez por cambio de nivel: se prenden el río y su zona y se encuadra el cauce. Nunca
  // se cierra solo: la información no se borra por una fuente caída.
  const nivelPrevio = useRef(null);
  useEffect(() => {
    if (nivelPrevio.current === nivelMax) return;
    const antes = nivelPrevio.current;
    nivelPrevio.current = nivelMax;
    if (!esFuerte(nivelMax)) return;
    // de alerta a emergencia (o al revés) también se vuelve a abrir
    if (antes === nivelMax) return;
    // la hoja no se abre sola: el botón "Alertas" ya toma el color del nivel y el cauce se ve
    mostrar("rio");
    mostrar("zona");
    const rio = zonaRef.current.principal?.rio;
    if (rio) verRio(rio);
  }, [nivelMax, mostrar, verRio]);

  // El botón del nivel de "Tu zona ahora": lo que lleva al mapa pliega la hoja (en el celular
  // abierta lo tapa) y después encuadra
  const accion = (que) => {
    const z = zonaRef.current;
    const rio = z.principal?.rio ?? null;
    if (que === "zona") {
      setHojaAbierta(false);
      mostrar("rio");
      mostrar("zona");
      const caja = cajaTuYRio(z.origen, rio?.cauce);
      if (caja) setFocus({ lat: z.origen[0], lon: z.origen[1], zoom: 16, bounds: caja });
      else if (rio) verRio(rio);
      else if (z.origen) setFocus({ lat: z.origen[0], lon: z.origen[1], zoom: 14 });
    } else if (que === "pasar") {
      setHojaAbierta(false);
      if (rio) verRio(rio);
      mostrar("desbordes");
    } else if (que === "acudir") {
      mostrar("acudir");
      pedir("media", { forzar: true, seccion: "acudir" });
    } else if (que === "avisos") {
      setHojaAbierta(false);
      mostrar("avisos");
      if (ciudad) setFocus({ lat: ciudad.lat, lon: ciudad.lon, zoom: 8 });
    }
  };

  // Desde "A dónde acudir": enciende la capa y encuadra tu punto y el destino (línea recta, no ruta).
  const verPunto = useCallback(
    ({ lat, lon }) => {
      mostrar("acudir");
      const o = zonaRef.current.origen;
      if (o) {
        const caja = [
          [Math.min(o[0], lat), Math.min(o[1], lon)],
          [Math.max(o[0], lat), Math.max(o[1], lon)],
        ];
        setFocus({ lat, lon, zoom: 16, bounds: caja });
      } else {
        setFocus({ lat, lon, zoom: 16 });
      }
    },
    [mostrar, setFocus]
  );

  // Bienvenida del GPS: una vez, antes de pedir el permiso; no sale si ya se vio, si no hay GPS en
  // el navegador o si el permiso ya estaba concedido (App pide la ubicación solo) o denegado.
  // (solo en desarrollo, ?bienvenida=1 la fuerza para mirarla aunque el permiso ya esté decidido)
  const forzada = import.meta.env.DEV && new URLSearchParams(window.location.search).has("bienvenida");
  // Con Permissions API arranca cerrada y se abre solo si el permiso está por pedirse: antes se
  // abría siempre y se cerraba al llegar la respuesta, y con el permiso ya concedido o denegado la
  // tarjeta asomaba cerca de un segundo en cada carga.
  const puedeBienvenida = () => !gpsVisto() && typeof navigator !== "undefined" && Boolean(navigator.geolocation);
  const [bienvenida, setBienvenida] = useState(() => forzada || (puedeBienvenida() && !navigator.permissions?.query));
  useEffect(() => {
    if (forzada || !puedeBienvenida() || !navigator.permissions?.query) return undefined;
    let vivo = true;
    const abrir = () => vivo && puedeBienvenida() && setBienvenida(true);
    try {
      navigator.permissions
        .query({ name: "geolocation" })
        .then((r) => r.state === "prompt" && abrir())
        .catch(abrir);
    } catch {
      abrir(); // el navegador no sabe del permiso de ubicación: se muestra igual
    }
    return () => {
      vivo = false;
    };
  }, []); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => {
    if (userPos && !forzada) setBienvenida(false);
  }, [userPos, forzada]);

  // El botón redondo "Mi ubicación": mientras busca gira y se deshabilita; si falla fuera de la hoja
  // de bienvenida (ella ya lo dice), un aviso corto junto al botón cuenta qué pasó
  // (lib/geolocalizacion.js TEXTO_ESTADO) y se va solo a los 8 s o al tocarlo. Solo tras tocar este
  // botón (los fallos de "Tu zona ahora" o de la hoja los dicen ellas) y una vez por intento.
  const gpsBuscando = gpsStatus === "pending";
  const [avisoGps, setAvisoGps] = useState(null);
  const [intentoGps, setIntentoGps] = useState(0); // cambia con cada toque, por si el estado no cambia (sin https)
  const avisoPendiente = useRef(false);
  const temporizadorAviso = useRef(null);
  const mostrarAvisoGps = useCallback((texto) => {
    clearTimeout(temporizadorAviso.current);
    setAvisoGps(texto);
    if (texto) temporizadorAviso.current = setTimeout(() => setAvisoGps(null), AVISO_GPS_MS);
  }, []);
  useEffect(() => () => clearTimeout(temporizadorAviso.current), []);
  const ubicarme = () => {
    avisoPendiente.current = true;
    setIntentoGps((n) => n + 1);
    geolocate();
  };
  useEffect(() => {
    if (gpsStatus === "pending") {
      mostrarAvisoGps(null); // empezó una búsqueda: lo que decía el aviso ya no vale
      return;
    }
    if (!avisoPendiente.current) return;
    avisoPendiente.current = false;
    if (esFalloGps(gpsStatus) && !bienvenida) mostrarAvisoGps(TEXTO_ESTADO[gpsStatus]);
  }, [intentoGps, gpsStatus, bienvenida, mostrarAvisoGps]);

  // Chip de arriba: el nivel máximo de la zona (incluido el río), con la misma etiqueta que la barra
  // lateral y la hoja (zona.etiqueta), con fondo del nivel en alerta y emergencia. Mientras se
  // consulta dice "Consultando…" en tono neutro (nunca "Sin datos": todavía no se sabe) y, si la
  // consulta falló sin un nivel que mostrar, que no se pudo consultar. Un nivel fuerte se muestra
  // aunque lo demás siga cargando.
  // El lugar es aquel del que habla el nivel: el departamento si es el de todo el departamento
  // (p.nivelLocal); si sale del punto (un río cercano, un aviso que cubre solo una parte del
  // departamento), el punto: "Normal en tu ubicación" con GPS o "Normal en Chachapoyas" con la
  // ciudad elegida. "Normal en Amazonas" con un aviso en otra parte de Amazonas era falso. El GPS y
  // el punto vienen en la zona (useZonaAhora: zona.porGps, zona.origen).
  // Si lo que falló es el cálculo de la zona (zona.error "zona": un dato con forma inesperada), se
  // dice eso, no que fallaron los ríos.
  const lugarNivel = zona.nivel === p.nivelLocal ? depto : zona.porGps ? "tu ubicación" : ciudad?.name || depto;
  const consultando = Boolean(zona.cargando) && !fuerte;
  const fallo = !consultando && nivelMax === "sin_dato" && Boolean(zona.error);
  const neutro = consultando || fallo;
  const textoChip = consultando
    ? `Consultando el nivel de ${depto}…`
    : fallo
      ? zona.error === "zona"
        ? "No se pudo calcular el estado de tu zona"
        : zona.error === "alertas"
          ? "No se pudieron consultar las alertas"
          : "No se pudieron consultar los ríos"
      : `${zona.etiqueta} en ${lugarNivel}`;
  // Datos atrasados (SIFEC sin actualizar, sin conexión o la última consulta de alertas falló): el
  // chip lleva un reloj y lo dice al lector de pantalla y al pasar el puntero. En el celular no hay
  // barra lateral: sin esto, "Normal en Cajamarca" de hace horas se veía igual que uno de ahora.
  const linea = lineaEstado({
    sinConexion: p.sinConexion,
    actualizado: p.actualizado,
    desactualizado: p.desactualizado,
    fallasFuentes: p.fallasFuentes,
    errores: p.errores ?? {},
    ultimoOk: p.ultimoOk,
  });
  const atrasado = !neutro && (linea.tipo === "atrasado" || linea.tipo === "sin_conexion" || (linea.tipo === "fallo" && Boolean(p.ultimoOk)));
  // El lector de pantalla oye los cambios de nivel (o de lugar), no la carga ni el primer nivel al
  // abrir: el chip ya no es role=status (anunciaba "Sin datos en Cajamarca" al abrir la app). Con la
  // hoja abierta lo dice su titular (TuZona, aria-live): aquí se calla para no oírlo dos veces.
  const [anuncio, setAnuncio] = useState("");
  const nivelAnunciado = useRef(null);
  useEffect(() => {
    if (neutro) return;
    const clave = `${nivelMax}|${depto}`;
    const antes = nivelAnunciado.current;
    nivelAnunciado.current = clave;
    if (antes != null && antes !== clave) setAnuncio(hojaAbierta ? "" : textoChip);
  }, [neutro, nivelMax, depto, textoChip, hojaAbierta]);
  const nErrores = resumen.conError.length;

  return (
    <>
      {/* El mapa con su propio límite de error: si Leaflet falla, la hoja, los chips y las alertas
          siguen funcionando encima de un fondo neutro con "Reintentar". */}
      <ErrorBoundary
        nombre="el mapa"
        fallback={(f) => (
          <div className="absolute inset-0 grid place-items-center bg-muted p-6">
            <AvisoFallo {...f} nombre="el mapa" className="w-full max-w-sm" />
          </div>
        )}
      >
        <MapView
          layers={LAYERS}
          visible={visibleMapa}
          opciones={opciones}
          focus={focus}
          userPos={userPos}
          onNota={onNota}
          onEstado={onEstado}
          recarga={recarga}
          ocupado={resumen.cargando > 0}
          localidadUsuario={localidadUsuario}
        />
      </ErrorBoundary>

      {/* Barra fina de 2 px mientras alguna capa encendida carga por primera vez: avanza con las capas
          que ya llegaron (no late ni se repite; sin transición con movimiento reducido). */}
      {resumen.cargando > 0 && (
        <div aria-hidden="true" className="pointer-events-none absolute inset-x-0 top-0 z-[620] h-0.5">
          <div
            className="h-full bg-primary transition-[width] duration-base motion-reduce:transition-none"
            style={{ width: `${Math.max(10, Math.round(resumen.progreso * 100))}%` }}
          />
        </div>
      )}

      {/* Chip de estado: el nivel más alto de la zona contando el río vigilado. En alerta y emergencia
          va con fondo del nivel. No pasa bajo los botones de la derecha; desde lg deja libre el
          centro de arriba para el selector de día. 36 px de alto: 16 + 36 + 8 = 60, el selector de
          ciudad. */}
      <div
        data-tapa-mapa="arriba"
        aria-busy={consultando || undefined}
        className={cn(
          "chip-estado absolute left-4 top-4 z-[600] flex h-9 max-w-[calc(100%-5rem)] items-center gap-2 rounded-full border px-3 text-sm font-semibold shadow-flota sm:px-4",
          !estrecho && "lg:max-w-[calc(50%-9.5rem)]",
          neutro ? "border-border bg-card text-muted-foreground" : [`tz-${nivelMax}`, fuerte ? "tz-relleno border-transparent" : "border-border bg-card"]
        )}
      >
        <span className={cn("min-w-0 truncate", !neutro && !fuerte && "tz-tinta")} title={atrasado ? `${textoChip}. ${linea.texto}.` : textoChip}>
          {textoChip}
          {atrasado && <span className="sr-only">. {linea.texto}.</span>}
        </span>
        {atrasado && <Clock className="h-4 w-4 shrink-0 opacity-80" aria-hidden="true" />}
      </div>
      <p role="status" className="sr-only">
        {anuncio}
      </p>

      {/* Selector de ciudad (mueve el mapa y cambia la zona del estado); más angosto que lg, debajo
          el chip del nowcasting. El día y El Niño viven en la hoja (en escritorio, arriba al centro
          y en la barra lateral). */}
      <div
        data-tapa-mapa="arriba"
        className="absolute left-4 top-[60px] z-[600] flex flex-col items-start gap-2"
        style={{ "--ancho-mapa": `${anchoMapa}px` }}
      >
        <CitySelector value={city} onChange={pickCity} />
        {visible.nowcast && (
          <ErrorBoundary nombre="el chip del nowcasting" fallback={null}>
            <ChipNowcast
              nota={notas.nowcast}
              dia={dia}
              onAbrir={abrirNowcast}
              className={cn("max-w-[min(26rem,calc(var(--ancho-mapa,100vw)-6rem))]", !estrecho && "lg:hidden")}
            />
          </ErrorBoundary>
        )}
      </div>
      {/* mide el ancho del mapa (el de main: toda la pantalla en el celular, lo que deja la página
          abierta desde lg) */}
      <div ref={medidaMapa} aria-hidden="true" className="pointer-events-none absolute inset-x-0 top-0 h-0" />

      {/* lg: el día arriba al centro (50 px de alto: 16 + 50 = 66) y, debajo, el chip del nowcasting
          (su ancho deja libre la columna izquierda, 16 + 192 px y aire, a cada lado); con el mapa
          estrecho, no (el día sigue en la hoja) */}
      {!estrecho && (visible.avisos || visible.pronostico) && (
        <div data-tapa-mapa="arriba" className="absolute left-1/2 top-4 z-[600] hidden -translate-x-1/2 lg:block">
          <DiaSelector valor={dia} onCambiar={(v) => elegir("avisos", v)} />
        </div>
      )}
      {!estrecho && visible.nowcast && (
        <div data-tapa-mapa="arriba" className="absolute left-1/2 top-[72px] z-[600] hidden max-w-[min(26rem,calc(100%-27rem))] -translate-x-1/2 lg:block">
          <ErrorBoundary nombre="el chip del nowcasting" fallback={null}>
            <ChipNowcast nota={notas.nowcast} dia={dia} onAbrir={abrirNowcast} />
          </ErrorBoundary>
        </div>
      )}

      {/* Herramientas */}
      <TooltipProvider delayDuration={200}>
        <div data-tapa-mapa="arriba" className="absolute right-4 top-4 z-[600] flex flex-col gap-2">
          <Tooltip>
            <TooltipTrigger asChild>
              <Button
                variant="outline"
                size="icon"
                className="relative rounded-xl bg-card shadow-flota"
                onClick={() => setShowLayers((s) => !s)}
                aria-label={etiquetaBotonCapas(nErrores)}
                aria-expanded={showLayers}
                aria-controls={showLayers ? "panel-capas" : undefined}
              >
                <Layers className="h-4 w-4" />
                {/* alguna capa encendida no cargó: punto neutro (el color es de los niveles) */}
                {nErrores > 0 && (
                  <span aria-hidden="true" className="absolute right-1.5 top-1.5 h-2 w-2 rounded-full bg-foreground ring-2 ring-card" />
                )}
              </Button>
            </TooltipTrigger>
            <TooltipContent side="left">{nErrores > 0 ? `Capas (${nErrores} con error)` : "Capas"}</TooltipContent>
          </Tooltip>
          <Tooltip>
            <TooltipTrigger asChild>
              <Button
                variant="outline"
                size="icon"
                className="rounded-xl bg-card shadow-flota disabled:opacity-100"
                onClick={ubicarme}
                disabled={gpsBuscando}
                aria-busy={gpsBuscando || undefined}
                aria-label="Mi ubicación"
              >
                {gpsBuscando ? (
                  <Loader2 className="h-4 w-4 animate-spin motion-reduce:animate-none" />
                ) : (
                  <LocateFixed className="h-4 w-4" />
                )}
              </Button>
            </TooltipTrigger>
            <TooltipContent side="left">{gpsBuscando ? "Buscando tu ubicación…" : "Mi ubicación"}</TooltipContent>
          </Tooltip>
        </div>
      </TooltipProvider>

      {/* Avisos de la derecha, debajo de la columna de herramientas (16 + 36 + 8 + 36 + 8 px) y, desde
          lg, debajo del botón Reportar (100 + 36 + 8 px): el fallo del GPS y las capas que arrancan
          encendidas y no cargaron (con el panel de capas abierto, lo dice el panel). La columna está
          siempre montada (aria-live): lo que aparece se lee una vez. */}
      <div
        data-tapa-mapa="arriba"
        aria-live="polite"
        className="absolute right-4 top-[104px] z-[610] flex max-w-[calc(100%-2rem)] flex-col items-end gap-2 sm:max-w-xs lg:top-[144px]"
      >
        {avisoGps && (
          <div
            onClick={() => mostrarAvisoGps(null)}
            className="flex cursor-pointer items-start gap-2 rounded-xl border border-border bg-card px-3 py-2 text-sm shadow-flota"
          >
            <span className="min-w-0">{avisoGps}</span>
            <button
              type="button"
              onClick={() => mostrarAvisoGps(null)}
              aria-label="Cerrar el aviso"
              className="-mr-1 shrink-0 rounded p-0.5 text-muted-foreground hover:text-foreground"
            >
              <X className="h-4 w-4" />
            </button>
          </div>
        )}
        {!showLayers &&
          resumen.avisos.map((a) => (
            <div key={a.id} className="flex items-start gap-2 rounded-xl border border-border bg-card px-3 py-2 text-sm shadow-flota">
              <CircleAlert className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
              <div className="min-w-0">
                <p>{a.texto}</p>
                <Button variant="outline" size="sm" className="mt-2 h-7 px-2.5" onClick={() => reintentarCapa(a.id)}>
                  Reintentar
                </Button>
              </div>
              <button
                type="button"
                onClick={() => setCerrados((c) => ({ ...c, [a.id]: a.estado }))}
                aria-label="Cerrar el aviso"
                className="-mr-1 shrink-0 rounded p-0.5 text-muted-foreground hover:text-foreground"
              >
                <X className="h-4 w-4" />
              </button>
            </div>
          ))}
      </div>

      {showLayers && (
        <LayersPanel
          layers={LAYERS}
          visible={visible}
          opciones={opciones}
          notas={notasPanel}
          destacar={destacar}
          nuevas={nuevas}
          cambios={cambios}
          dondeGuarda={dondeGuarda}
          estados={estados}
          onToggle={toggle}
          onOpcion={elegir}
          onRestablecer={restablecer}
          onReintentar={reintentarCapa}
        />
      )}

      {showElNino && (
        <ErrorBoundary
          nombre="el panel de El Niño"
          fallback={(f) => (
            <FalloFlotante
              {...f}
              texto="No se pudo mostrar el panel de El Niño."
              onCerrar={cerrarElNino}
              className="inset-x-4 top-4 z-[1100] mx-auto max-w-md"
            />
          )}
        >
          <ElNinoPanel
            enfen={p.enfen}
            mar={p.mar}
            icen={p.icen}
            icenTmp={p.icenTmp}
            onVerEvento={verEvento}
            onCerrar={cerrarElNino}
          />
        </ErrorBoundary>
      )}

      {/* Botón reportar flotante (desde lg, bajo las herramientas de la derecha: la hoja ocupa la
          esquina de abajo a la izquierda; más angosto va dentro de la hoja). Se retira mientras el
          panel de capas está abierto: el panel arranca a 72 px del borde derecho y el botón, más
          ancho que la columna de herramientas, quedaba encima de sus interruptores (el de Avisos
          de SENAMHI entre ellos). Vuelve al cerrar el panel con el botón de capas. */}
      {!showLayers && (
        <Button
          variant="outline"
          className="absolute right-4 top-[6.25rem] z-[610] hidden rounded-xl bg-card shadow-flota lg:inline-flex"
          onClick={reportar}
        >
          <Plus className="h-4 w-4" />
          Reportar
        </Button>
      )}

      {bienvenida ? (
        <OnboardingGps
          ciudad={ciudad}
          city={city}
          pickCity={pickCity}
          geolocate={geolocate}
          status={gpsStatus}
          onCerrar={() => setBienvenida(false)}
        />
      ) : !hojaAbierta ? (
        <button
          type="button"
          data-tapa-mapa="abajo"
          onClick={() => setHojaAbierta(true)}
          className={cn(
            "absolute bottom-4 left-4 z-[600] flex h-11 items-center gap-2 rounded-xl border px-4 text-sm font-semibold shadow-flota transition-colors duration-base",
            neutro || !fuerte ? "border-border bg-card text-foreground hover:bg-accent" : [`tz-${nivelMax}`, "tz-relleno border-transparent"]
          )}
          aria-label={`Ver alertas: ${textoChip}`}
        >
          <TriangleAlert className="h-4 w-4" />
          Alertas
          {p.cuantasTotal > 0 && (
            <span className="grid h-5 min-w-5 place-items-center rounded-full bg-foreground px-1.5 text-xs font-medium tabular-nums text-background">
              {p.cuantasTotal}
            </span>
          )}
        </button>
      ) : (
        <ErrorBoundary
          nombre="el estado de tu zona"
          fallback={(f) => (
            <FalloFlotante
              {...f}
              texto="No se pudo mostrar el estado de tu zona."
              onCerrar={() => setHojaAbierta(false)}
              tapa="abajo"
              className="inset-x-4 bottom-4 z-[600] lg:right-auto lg:w-[420px] lg:max-w-[calc(100%-2rem)]"
            />
          )}
        >
          <StatusPanel
            onCerrar={() => setHojaAbierta(false)}
            p={p}
            zona={zona}
            depto={depto}
            ciudad={ciudad}
            gps={gps}
            pron={pron}
            fechaMapa={visible.pronostico || visible.avisos ? fechaDeOpcion(dia) : null}
            rios={rios}
            dia={dia}
            elegir={elegir}
            conDia={Boolean(visible.avisos || visible.pronostico)}
            diaEnHoja={estrecho}
            onElNino={() => setShowElNino(true)}
            onVerRio={verRio}
            onAccion={accion}
            verPunto={verPunto}
            pedido={pedido}
            tope={topePanel}
            onReportar={reportar}
            onVerAlertas={verAlertas}
            onReintentar={p.refresh}
          />
        </ErrorBoundary>
      )}
    </>
  );
}

// Reemplazo de un panel flotante que falló al dibujarse (la hoja, El Niño): dice cuál, con
// Reintentar (o Recargar si lo que faltó es el código de la sección) y Cerrar, en su mismo lugar.
function FalloFlotante({ texto, deModulo, reintentar, recargar, onCerrar, tapa, className }) {
  return (
    <div
      role="alert"
      data-tapa-mapa={tapa}
      className={cn("absolute flex flex-wrap items-center gap-3 rounded-2xl border border-border bg-card px-4 py-3 text-sm shadow-panel", className)}
    >
      <CircleAlert className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
      <span className="min-w-0 flex-1">
        {deModulo ? "No se pudo abrir esta sección. Revisa tu conexión o recarga para usar la versión nueva de SIFEC." : texto}
      </span>
      <div className="flex gap-2">
        <Button variant="outline" size="sm" onClick={deModulo ? recargar : reintentar}>
          {deModulo ? "Recargar" : "Reintentar"}
        </Button>
        <Button variant="ghost" size="sm" onClick={onCerrar}>
          Cerrar
        </Button>
      </div>
    </div>
  );
}
