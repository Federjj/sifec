import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useLocation, useNavigate } from "react-router-dom";
import { CircleAlert, Clock, Layers, Loader2, LocateFixed, Plus, X } from "lucide-react";
import MapView from "@/components/MapView";
import EsqMapa from "@/components/EsqMapa";
import LayersPanel from "@/components/LayersPanel";
import PanelZona, { ColumnaZona } from "@/components/PanelZona";
import HojaZona from "@/components/HojaZona";
import ElNinoPanel from "@/components/ElNinoPanel";
import ErrorBoundary, { AvisoFallo } from "@/components/ErrorBoundary";
import CitySelector from "@/components/CitySelector";
import DiaSelector from "@/components/DiaSelector";
import ChipNowcast from "@/components/ChipNowcast";
import OnboardingGps from "@/components/OnboardingGps";
import { copiarTexto } from "@/components/TelefonoCopiable";
import { Button } from "@/components/ui/button";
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

// Si la persona ocultó la columna de "Tu zona" en el escritorio, se respeta en la próxima visita. La
// clave conserva el prefijo simpac a propósito (las claves locales no cambiaron con el nombre SIFEC).
const CLAVE_PANEL = "simpac.panel";
function leerPanel() {
  try {
    return localStorage.getItem(CLAVE_PANEL) !== "oculto";
  } catch {
    return true;
  }
}
function guardarPanel(abierto) {
  try {
    if (abierto) localStorage.removeItem(CLAVE_PANEL);
    else localStorage.setItem(CLAVE_PANEL, "oculto");
  } catch {
    // sin almacenamiento (modo privado estricto): vale solo por esta visita
  }
}

// Botón sobre el mapa: la misma superficie que los demás controles flotantes.
const FLOTA = "bg-card shadow-flota hover:bg-muted";

// La página del mapa. El estado que comparten las otras páginas (capas, ciudad, zona, panorama, ríos
// vigilados, posición) vive en App y llega por props; aquí queda lo propio de esta pantalla: los
// paneles abiertos, las notas y el estado de carga de las capas, "Tu zona" y el modo emergencia.
// MapView nunca se desmonta al cambiar de ruta: las demás páginas se dibujan encima (celular) o al
// costado (escritorio).
// "Tu zona" se ve al abrir la app, sin tocar nada: desde lg es una columna fija a la izquierda del mapa
// (se puede ocultar; queda una pastilla con el nivel para volver a abrirla) y más angosto es una hoja
// que asoma abajo con el nivel y su porqué y se abre arrastrándola. Antes vivía detrás de un botón
// "Alertas" y quien abría la app no veía su nivel.
// El mapa, "Tu zona", El Niño y el chip del nowcasting llevan cada uno su límite de error: si uno falla
// al dibujarse, lo demás sigue en pie.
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
  zona, // "Tu zona" (App: useZonaAhora, una sola vez para toda la app)
  enInicio = true, // la ruta es "/" (con otra página abierta, "Tu zona" no se muestra)
  angosta = false, // más angosto que lg: hoja abajo en vez de columna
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
  // El mapa base (las imágenes de fondo): hasta que dibuja las primeras, su esqueleto; si no carga, lo
  // dice. Reintentar vuelve a montar el mapa (las capas se vuelven a pedir).
  const [base, setBase] = useState("cargando");
  const [vezMapa, setVezMapa] = useState(0);
  const reintentarBase = useCallback(() => {
    setBase("cargando");
    setVezMapa((v) => v + 1);
  }, []);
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
  // la barra lateral pide abrir El Niño navegando a "/" con state.elNino (un número distinto cada vez).
  // El pedido se consume: el state del historial sobrevive a una recarga, y sin borrarlo recargar la
  // página volvía a abrir El Niño.
  const ubicacion = useLocation();
  const pedidoElNino = ubicacion.state?.elNino;
  useEffect(() => {
    if (!pedidoElNino) return;
    setShowElNino(true);
    navigate(`${ubicacion.pathname}${ubicacion.search}${ubicacion.hash}`, { replace: true, state: null });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [pedidoElNino]);
  // Ancho del mapa: con la columna de "Tu zona" o una página al lado, a 1024 px el mapa queda en unos
  // 580 px; ahí los botones de la derecha van solo con su ícono para no montarse sobre el día.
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

  // "Tu zona": nivel máximo (alerta_actual + ríos vigilados), titular, distancias al río y a la zona,
  // botón por nivel (hooks/useZonaAhora.js, en App)
  const zonaRef = useRef(zona);
  zonaRef.current = zona;
  const nivelMax = zona.nivel;
  const fuerte = esFuerte(nivelMax);
  const gps = useMemo(() => ({ status: gpsStatus, geolocate }), [gpsStatus, geolocate]);

  // La columna del escritorio (se puede ocultar y se recuerda) y la hoja del celular (abierta o
  // asomando). Un pedido ({ vez, seccion }) baja hasta una sección de "Tu zona" (A dónde acudir).
  const [panelAbierto, setPanelAbierto] = useState(leerPanel);
  const cambiarPanel = useCallback((abierto) => {
    setPanelAbierto(abierto);
    guardarPanel(abierto);
  }, []);
  const [hojaAbierta, setHojaAbierta] = useState(false);
  const [pedido, setPedido] = useState(null);
  const pedir = (extra) => {
    if (angosta) setHojaAbierta(true);
    else cambiarPanel(true);
    setPedido({ vez: Date.now(), ...extra });
  };
  // la pastilla del nivel (columna oculta u otra página abierta) vuelve a "Tu zona"
  const abrirZona = () => {
    cambiarPanel(true);
    if (!enInicio) navigate("/");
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
    // de alerta a emergencia (o al revés) también se vuelve a encuadrar
    if (antes === nivelMax) return;
    // "Tu zona" ya muestra el nivel sin abrirse: aquí solo se prende y se encuadra el cauce
    mostrar("rio");
    mostrar("zona");
    const rio = zonaRef.current.principal?.rio;
    if (rio) verRio(rio);
  }, [nivelMax, mostrar, verRio]);

  // Lo que lleva al mapa recoge la hoja del celular (abierta tapa el mapa); la columna del escritorio
  // queda donde está.
  const recogerHoja = () => angosta && setHojaAbierta(false);
  // El botón del nivel de "Tu zona"
  const accion = (que) => {
    const z = zonaRef.current;
    const rio = z.principal?.rio ?? null;
    if (que === "zona") {
      recogerHoja();
      mostrar("rio");
      mostrar("zona");
      const caja = cajaTuYRio(z.origen, rio?.cauce);
      if (caja) setFocus({ lat: z.origen[0], lon: z.origen[1], zoom: 16, bounds: caja });
      else if (rio) verRio(rio);
      else if (z.origen) setFocus({ lat: z.origen[0], lon: z.origen[1], zoom: 14 });
    } else if (que === "pasar") {
      recogerHoja();
      if (rio) verRio(rio);
      mostrar("desbordes");
    } else if (que === "acudir") {
      mostrar("acudir");
      pedir({ seccion: "acudir" });
    } else if (que === "avisos") {
      recogerHoja();
      mostrar("avisos");
      if (ciudad) setFocus({ lat: ciudad.lat, lon: ciudad.lon, zoom: 8 });
    }
  };
  const verRioDesdeZona = (rio) => {
    recogerHoja();
    verRio(rio);
  };

  // Desde "A dónde acudir": enciende la capa y encuadra tu punto y el destino (línea recta, no ruta).
  const verPunto = useCallback(
    ({ lat, lon }) => {
      if (angosta) setHojaAbierta(false);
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
    [angosta, mostrar, setFocus]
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

  // Dónde va "Tu zona": la columna desde lg (si no se ocultó) y la hoja en el celular (después de la
  // bienvenida del GPS, que ocupa su lugar).
  const conColumna = enInicio && !angosta && panelAbierto;
  const conHoja = enInicio && angosta && !bienvenida;

  // "Mi ubicación": mientras busca gira y se deshabilita; si falla fuera de la bienvenida (ella ya lo
  // dice), un aviso corto cuenta qué pasó (lib/geolocalizacion.js TEXTO_ESTADO) y se va solo a los 8 s
  // o al tocarlo. Solo tras tocar este botón (los fallos de "Tu zona" o de la bienvenida los dicen
  // ellas) y una vez por intento.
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

  // La pastilla del nivel (escritorio, con la columna oculta o con otra página abierta): el nivel de la
  // zona con la misma etiqueta que "Tu zona" (zona.etiqueta). Mientras se consulta dice "Consultando…"
  // en tono neutro (nunca "Sin datos": todavía no se sabe) y, si la consulta falló sin un nivel que
  // mostrar, que no se pudo consultar. Un nivel fuerte se muestra aunque lo demás siga cargando.
  // El lugar es aquel del que habla el nivel: el departamento si es el de todo el departamento
  // (p.nivelLocal); si sale del punto (un río cercano, un aviso que cubre solo una parte del
  // departamento), el punto: "Normal en tu ubicación" con GPS o "Normal en Chachapoyas" con la
  // ciudad elegida. Si lo que falló es el cálculo de la zona (zona.error "zona"), se dice eso.
  // un lector de SENAMHI caído (origen fuente_caida) es del departamento entero, no del punto
  const lugarNivel =
    zona.nivel === p.nivelLocal || zona.titular?.origen === "fuente_caida"
      ? depto
      : zona.porGps
        ? "tu ubicación"
        : ciudad?.name || depto;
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
  // Datos atrasados (SIFEC sin actualizar, sin conexión o la última consulta de alertas falló): la
  // pastilla lleva un reloj y lo dice al lector de pantalla y al pasar el puntero.
  const linea = lineaEstado({
    sinConexion: p.sinConexion,
    actualizado: p.actualizado,
    desactualizado: p.desactualizado,
    fallasFuentes: p.fallasFuentes,
    errores: p.errores ?? {},
    ultimoOk: p.ultimoOk,
    anaLarga: Boolean(p.anaLarga),
  });
  const atrasado = !neutro && (linea.tipo === "atrasado" || linea.tipo === "sin_conexion" || (linea.tipo === "fallo" && Boolean(p.ultimoOk)));
  // El lector de pantalla oye los cambios de nivel (o de lugar), no la carga ni el primer nivel al
  // abrir. Con "Tu zona" a la vista lo dice su resumen (TuZona.jsx ResumenZona, aria-live): aquí se
  // calla para no oírlo dos veces.
  const resumenALaVista = conColumna || conHoja;
  const [anuncio, setAnuncio] = useState("");
  const nivelAnunciado = useRef(null);
  useEffect(() => {
    if (neutro) return;
    const clave = `${nivelMax}|${depto}`;
    const antes = nivelAnunciado.current;
    nivelAnunciado.current = clave;
    if (antes != null && antes !== clave) setAnuncio(resumenALaVista ? "" : textoChip);
  }, [neutro, nivelMax, depto, textoChip, resumenALaVista]);
  const nErrores = resumen.conError.length;
  // las capas que comparten el día (vínculo "dia" en map/layers): los avisos, los de temperatura y
  // viento, y el pronóstico
  const conDia = Boolean(visible.avisos || visible.avisosClima || visible.pronostico);

  // Lo mismo en la columna y en la hoja
  const contenidoZona = {
    p,
    zona,
    depto,
    ciudad,
    gps,
    pron,
    fechaMapa: conDia ? fechaDeOpcion(dia) : null,
    rios,
    dia,
    elegir,
    conDia,
    onElNino: () => setShowElNino(true),
    onVerRio: verRioDesdeZona,
    onAccion: accion,
    verPunto,
    pedido,
    onReportar: reportar,
    onVerAlertas: verAlertas,
    onReintentar: p.refresh,
  };

  const botonCapas = (
    <Button
      variant="outline"
      size={estrecho ? "icon" : "default"}
      className={cn("relative", FLOTA)}
      onClick={() => setShowLayers((s) => !s)}
      aria-label={etiquetaBotonCapas(nErrores)}
      aria-expanded={showLayers}
      aria-controls={showLayers ? "panel-capas" : undefined}
      title={estrecho ? (nErrores > 0 ? `Capas (${nErrores} con error)` : "Capas") : undefined}
    >
      <Layers aria-hidden="true" />
      {!estrecho && "Capas"}
      {/* alguna capa encendida no cargó: punto neutro (el color es de los niveles) */}
      {nErrores > 0 && <span aria-hidden="true" className="absolute right-1 top-1 h-2 w-2 rounded-full bg-foreground ring-2 ring-card" />}
    </Button>
  );

  return (
    <div className="flex h-full min-w-0">
      {/* "Tu zona" en el escritorio: la columna, con su propio límite de error */}
      {conColumna && (
        <ErrorBoundary
          nombre="el estado de tu zona"
          resetKey={depto}
          fallback={(f) => (
            <div className="flex h-full w-columna flex-none flex-col justify-center border-r border-border bg-card p-5 xl:w-columna-xl">
              <AvisoFallo {...f} nombre="el estado de tu zona" />
            </div>
          )}
        >
          <ColumnaZona city={city} pickCity={pickCity} ubicando={gpsBuscando} onUbicar={ubicarme} onOcultar={() => cambiarPanel(false)}>
            <PanelZona {...contenidoZona} />
          </ColumnaZona>
        </ErrorBoundary>
      )}

      <div className="relative min-w-0 flex-1 overflow-hidden">
        {/* El mapa con su propio límite de error: si Leaflet falla, "Tu zona" y las alertas siguen
            funcionando encima de un fondo neutro con "Reintentar". */}
        <ErrorBoundary
          nombre="el mapa"
          fallback={(f) => (
            <div className="absolute inset-0 grid place-items-center bg-muted p-6">
              <AvisoFallo {...f} nombre="el mapa" className="w-full max-w-sm" />
            </div>
          )}
        >
          <MapView
            key={vezMapa}
            layers={LAYERS}
            visible={visibleMapa}
            opciones={opciones}
            focus={focus}
            userPos={userPos}
            onNota={onNota}
            onEstado={onEstado}
            onBase={setBase}
            recarga={recarga}
            ocupado={resumen.cargando > 0}
            localidadUsuario={localidadUsuario}
          />
        </ErrorBoundary>
        <EsqMapa estado={base} onReintentar={reintentarBase} />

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
        <p role="status" className="sr-only">
          {anuncio}
        </p>
        {/* mide el ancho del mapa */}
        <div ref={medidaMapa} aria-hidden="true" className="pointer-events-none absolute inset-x-0 top-0 h-0" />

        {/* Arriba a la izquierda. Celular: la ciudad (cambia la zona) y, debajo, el nowcasting; el día
            vive en la hoja. Escritorio: la pastilla del nivel si "Tu zona" no está a la vista, el día
            del mapa y, debajo, el nowcasting. */}
        {angosta ? (
          <div data-tapa-mapa="arriba" className="absolute left-4 top-4 z-[600] flex max-w-[calc(100%-6rem)] flex-col items-start gap-2">
            <CitySelector forma="mapa" value={city} onChange={pickCity} />
            {visible.nowcast && (
              <ErrorBoundary nombre="el chip del nowcasting" fallback={null}>
                <ChipNowcast nota={notas.nowcast} dia={dia} onAbrir={abrirNowcast} className="max-w-full" />
              </ErrorBoundary>
            )}
          </div>
        ) : (
          <div
            data-tapa-mapa="arriba"
            className={cn("absolute left-4 top-4 z-[600] flex flex-col items-start gap-2", estrecho ? "max-w-[calc(100%-8rem)]" : "max-w-[calc(100%-15rem)]")}
          >
            {(!conColumna || conDia) && (
              <div className="flex max-w-full flex-wrap items-center gap-2">
                {!conColumna && (
                  <button
                    type="button"
                    onClick={abrirZona}
                    aria-busy={consultando || undefined}
                    title={atrasado ? `${textoChip}. ${linea.texto}.` : undefined}
                    className={cn(
                      "flex h-9 min-w-0 max-w-[22rem] items-center gap-2 rounded-lg border border-border px-3 text-sm font-medium transition-colors duration-rapida active:scale-[.98]",
                      FLOTA,
                      `tz-${nivelMax}`
                    )}
                  >
                    <span aria-hidden="true" className={cn("h-2.5 w-2.5 shrink-0 rounded-[3px]", neutro ? "bg-foreground/20" : "tz-relleno")} />
                    <span className={cn("min-w-0 truncate", neutro ? "text-muted-foreground" : "tz-tinta")}>{textoChip}</span>
                    {atrasado && (
                      <>
                        <Clock className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
                        <span className="sr-only">. {linea.texto}.</span>
                      </>
                    )}
                    <span className="sr-only">. Ver tu zona</span>
                  </button>
                )}
                {conDia && <DiaSelector valor={dia} onCambiar={(v) => elegir("avisos", v)} />}
              </div>
            )}
            {visible.nowcast && (
              <ErrorBoundary nombre="el chip del nowcasting" fallback={null}>
                <ChipNowcast nota={notas.nowcast} dia={dia} onAbrir={abrirNowcast} className="max-w-full" />
              </ErrorBoundary>
            )}
          </div>
        )}

        {/* Arriba a la derecha. Celular: capas, mi ubicación y reportar en una sola columna de íconos.
            Escritorio: reportar y capas con su nombre (solo el ícono si el mapa es estrecho) y, si la
            columna de "Tu zona" está oculta, mi ubicación (con la columna, va en su cabecera). */}
        {angosta ? (
          <div data-tapa-mapa="arriba" className="absolute right-4 top-4 z-[600] flex flex-col overflow-hidden rounded-xl border border-border bg-card shadow-flota">
            <button
              type="button"
              onClick={() => setShowLayers((s) => !s)}
              aria-label={etiquetaBotonCapas(nErrores)}
              aria-expanded={showLayers}
              aria-controls={showLayers ? "panel-capas" : undefined}
              className={cn("relative grid h-11 w-11 place-items-center transition-colors duration-rapida", showLayers ? "bg-muted text-foreground" : "text-foreground/80 active:bg-muted")}
            >
              <Layers className="h-5 w-5" aria-hidden="true" />
              {nErrores > 0 && <span aria-hidden="true" className="absolute right-2 top-2 h-2 w-2 rounded-full bg-foreground ring-2 ring-card" />}
            </button>
            <button
              type="button"
              onClick={ubicarme}
              disabled={gpsBuscando}
              aria-busy={gpsBuscando || undefined}
              aria-label={gpsBuscando ? "Buscando tu ubicación" : "Usar mi ubicación"}
              className="grid h-11 w-11 place-items-center border-t border-border text-foreground/80 transition-colors duration-rapida active:bg-muted"
            >
              {gpsBuscando ? <Loader2 className="h-5 w-5 animate-spin motion-reduce:animate-none" aria-hidden="true" /> : <LocateFixed className="h-5 w-5" aria-hidden="true" />}
            </button>
            <button
              type="button"
              onClick={reportar}
              aria-label="Reportar un incidente"
              className="grid h-11 w-11 place-items-center border-t border-border text-foreground/80 transition-colors duration-rapida active:bg-muted"
            >
              <Plus className="h-5 w-5" aria-hidden="true" />
            </button>
          </div>
        ) : (
          <div data-tapa-mapa="arriba" className="absolute right-4 top-4 z-[600] flex items-center gap-2">
            {!conColumna && (
              <Button
                variant="outline"
                size="icon"
                className={cn(FLOTA, "disabled:opacity-100")}
                onClick={ubicarme}
                disabled={gpsBuscando}
                aria-busy={gpsBuscando || undefined}
                aria-label={gpsBuscando ? "Buscando tu ubicación" : "Usar mi ubicación"}
                title={gpsBuscando ? "Buscando tu ubicación…" : "Usar mi ubicación"}
              >
                {gpsBuscando ? <Loader2 className="animate-spin motion-reduce:animate-none" aria-hidden="true" /> : <LocateFixed aria-hidden="true" />}
              </Button>
            )}
            {!showLayers && (
              <Button
                variant="outline"
                size={estrecho ? "icon" : "default"}
                className={FLOTA}
                onClick={reportar}
                aria-label={estrecho ? "Reportar un incidente" : undefined}
                title={estrecho ? "Reportar un incidente" : undefined}
              >
                <Plus aria-hidden="true" />
                {!estrecho && "Reportar"}
              </Button>
            )}
            {botonCapas}
          </div>
        )}

        {/* Avisos de la derecha, debajo de los botones: el fallo del GPS y las capas que arrancan
            encendidas y no cargaron. Con el panel de capas abierto no se muestran (quedarían encima
            de él; las capas que fallan las dice el panel). La columna está siempre montada
            (aria-live): lo que aparece se lee una vez. */}
        <div
          data-tapa-mapa="arriba"
          aria-live="polite"
          className={cn(
            "absolute right-4 z-[610] flex max-w-[calc(100%-2rem)] flex-col items-end gap-2 sm:max-w-xs",
            angosta ? "top-[164px]" : "top-[64px]"
          )}
        >
          {avisoGps && !showLayers && (
            <div
              onClick={() => mostrarAvisoGps(null)}
              className="flex cursor-pointer items-start gap-2 rounded-xl border border-border bg-card px-3 py-2.5 text-sm shadow-flota"
            >
              <CircleAlert className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
              <span className="min-w-0">{avisoGps}</span>
              <button
                type="button"
                onClick={() => mostrarAvisoGps(null)}
                aria-label="Cerrar el aviso"
                className="-mr-1 shrink-0 rounded-md p-0.5 text-muted-foreground hover:text-foreground"
              >
                <X className="h-4 w-4" />
              </button>
            </div>
          )}
          {!showLayers &&
            resumen.avisos.map((a) => (
              <div key={a.id} className="flex items-start gap-2 rounded-xl border border-border bg-card px-3 py-2.5 text-sm shadow-flota">
                <CircleAlert className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
                <div className="min-w-0">
                  <p>{a.texto}</p>
                  <Button variant="outline" size="sm" className="mt-2" onClick={() => reintentarCapa(a.id)}>
                    Reintentar
                  </Button>
                </div>
                <button
                  type="button"
                  onClick={() => setCerrados((c) => ({ ...c, [a.id]: a.estado }))}
                  aria-label="Cerrar el aviso"
                  className="-mr-1 shrink-0 rounded-md p-0.5 text-muted-foreground hover:text-foreground"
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
            notaRios={p.notaComunidad ?? null}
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
            <ElNinoPanel enfen={p.enfen} mar={p.mar} icen={p.icen} icenTmp={p.icenTmp} onVerEvento={verEvento} onCerrar={cerrarElNino} />
          </ErrorBoundary>
        )}

        {bienvenida && (
          <OnboardingGps
            ciudad={ciudad}
            city={city}
            pickCity={pickCity}
            geolocate={geolocate}
            status={gpsStatus}
            onCerrar={() => setBienvenida(false)}
          />
        )}

        {/* "Tu zona" en el celular: la hoja que asoma con el nivel y se abre arrastrándola */}
        {conHoja && (
          <ErrorBoundary
            nombre="el estado de tu zona"
            resetKey={depto}
            fallback={(f) => (
              <FalloFlotante {...f} texto="No se pudo mostrar el estado de tu zona." onCerrar={null} tapa="abajo" className="inset-x-3 bottom-3 z-[650]" />
            )}
          >
            <HojaZona zona={zona} abierta={hojaAbierta} onCambiar={setHojaAbierta}>
              <PanelZona {...contenidoZona} enHoja />
            </HojaZona>
          </ErrorBoundary>
        )}
      </div>
    </div>
  );
}

// Reemplazo de un panel flotante que falló al dibujarse (la hoja, El Niño): dice cuál, con
// Reintentar (o Recargar si lo que faltó es el código de la sección) y Cerrar, en su mismo lugar.
function FalloFlotante({ texto, deModulo, reintentar, recargar, onCerrar, tapa, className }) {
  return (
    <div
      role="alert"
      data-tapa-mapa={tapa}
      className={cn("absolute flex flex-wrap items-center gap-3 rounded-xl border border-border bg-card px-4 py-3 text-sm shadow-panel", className)}
    >
      <CircleAlert className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
      <span className="min-w-0 flex-1">
        {deModulo ? "No se pudo abrir esta sección. Revisa tu conexión o recarga para usar la versión nueva de SIFEC." : texto}
      </span>
      <div className="flex gap-2">
        <Button variant="outline" size="sm" onClick={deModulo ? recargar : reintentar}>
          {deModulo ? "Recargar" : "Reintentar"}
        </Button>
        {onCerrar && (
          <Button variant="ghost" size="sm" onClick={onCerrar}>
            Cerrar
          </Button>
        )}
      </div>
    </div>
  );
}
