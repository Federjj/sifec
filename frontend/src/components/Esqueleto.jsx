import { createContext, useContext, useEffect, useRef, useState } from "react";
import { cn } from "@/lib/utils";

// Esqueletos del estado "cargando" (los mismos que ui/componentes/Esqueletos.kt de la app): en vez
// de "Cargando…" o, peor, "Sin datos", se dibuja la silueta de lo que va a llegar con el mismo alto
// final, así la hoja no salta cuando llegan los datos. "Sin datos" y "Sin medición" quedan para
// "se consultó y no hay".
//
// Cómo se ve: bloques grises con la clase .esq de index.css (tono --esq, más oscuro que --muted, y un
// latido suave de opacidad que se apaga con prefers-reduced-motion). La forma (píldora, círculo,
// esquinas) va en línea o en utilidades, que le ganan a .esq (capa components). Lo que llega en
// lugar de un esqueleto entra con .esq-entra (ContenidoConEstado).
//
// Alto: una línea de texto se reserva con un espacio duro invisible en las MISMAS clases de texto
// que la línea real (className="text-sm leading-snug", "tz-titular"...): el alto sale del
// line-height real y sigue a la tarjeta si cambia su tipografía. `alto` fija un alto en px cuando
// no hay clase de texto que imitar.
//
// Accesibilidad (igual en todos): el contenedor que carga lleva aria-busy, los bloques aria-hidden y
// un <span role="status" class="sr-only"> dice qué se consulta ("Consultando las alertas…"). Ese
// texto va al lado del contenedor ocupado (dentro, un lector podría callarlo hasta que deje de estar
// ocupado) y se escribe a los 500 ms: lo que carga al instante no se anuncia y la región ya existe
// cuando cambia, que es cuando los lectores la leen. Un esqueleto dentro de otro no se anuncia dos
// veces (contexto). Nunca poner un esqueleto con anuncio dentro de role="log".
//
// Primitivas: EsqLinea, EsqBloque, EsqCirculo, EsqTarjeta (contenedor accesible; sin hijos, una
// tarjeta genérica con título y líneas), EsqLista y ContenidoConEstado (cargando / error /
// contenido, como en Android).
// Cada esqueleto copia las clases de texto, márgenes y rellenos de su tarjeta real (TuZona,
// MedidorCaudal, BarrasLluvia, AcudirCercanos, FranjaPronostico, TarjetaAlerta, TarjetaReporte y
// Contexto de Sidebar), con el texto mínimo de 12 px y la rejilla de 4 px. Medidos contra la tarjeta
// real con datos de prueba en Edge sin ventana (18 dic 2026; alto en px en la hoja de 373 / la de
// una tablet de 776 / la de 418 desde lg; las páginas de 343 / 408), son iguales al píxel:
//   EsqTuZona 410 / 263 / 402, EsqMedidor 308,75 / 254,25 / 273,5, EsqBarras 154 / 139 / 139 (solo
//   la lista de 3 columnas), EsqAcudir 289,75 (la lista de 3 puntos con nombres de una línea),
//   EsqFranja 133 / 154 / 154 (con su sección y el pie: 246,5 / 231 / 247,5), EsqAlerta 189 (título
//   de 1 línea y detalle de 3), EsqReporte 186,5 / 162,5 y EsqContexto 72 (detalle de 1 línea).
// Un nombre, un título o un detalle más largo que el de prueba agrega sus líneas en la real.
// Si cambia la tipografía o el relleno de una de esas tarjetas, cambiar lo mismo aquí.

const BASE = "esq";
const NBSP = "\u00a0";
const ESPERA_ANUNCIO_MS = 500;
const PILDORA = 9999;

const DentroDeEsqueleto = createContext(false);

// El texto del lector de pantalla, escrito un rato después de montar.
function Anuncio({ texto }) {
  const [dicho, setDicho] = useState("");
  useEffect(() => {
    const id = setTimeout(() => setDicho(texto), ESPERA_ANUNCIO_MS);
    return () => clearTimeout(id);
  }, [texto]);
  return (
    <span role="status" className="sr-only">
      {dicho}
    </span>
  );
}

// Una línea de texto. `ancho`: largo de la barra (porcentaje o medida CSS) dentro de la línea, que
// ocupa todo el ancho disponible; en un flex con items-center o en una fila, darle ancho a la línea
// con className (w-12, w-4/5, flex-1). `className` lleva las clases de texto de la línea real.
export function EsqLinea({ ancho = "100%", alto, className, style }) {
  const fijo = alto != null;
  return (
    <span aria-hidden="true" className={cn("flex items-center", className)} style={fijo ? { ...style, height: alto } : style}>
      {!fijo && <span className="w-0 overflow-hidden">{NBSP}</span>}
      <span className={BASE} style={{ width: ancho, height: fijo ? "62%" : "0.8em", borderRadius: PILDORA }} />
    </span>
  );
}

// Un bloque: foto, gráfico, botón, chip, caja de una barra. `alto`/`ancho` en px o CSS, `aspecto`
// ("320 / 175") para que siga al ancho, `redondeo` (px o CSS) para la esquina. `children`: un
// espacio duro (u otro texto invisible) para que el alto salga de las clases de texto y relleno,
// como un chip.
export function EsqBloque({ alto, ancho, aspecto, redondeo, className, style, children }) {
  return (
    <span
      aria-hidden="true"
      className={cn(BASE, "rounded-md", className)}
      style={{ height: alto, width: ancho, aspectRatio: aspecto, borderRadius: redondeo, ...style }}
    >
      {children}
    </span>
  );
}

// Un círculo (disco del semáforo, ícono, avatar). Sin `tamano`, el tamaño va en className (h-14 w-14).
export function EsqCirculo({ tamano, className, style }) {
  const t = tamano ?? undefined;
  return <span aria-hidden="true" className={cn(BASE, "shrink-0", className)} style={{ width: t, height: t, borderRadius: PILDORA, ...style }} />;
}

// Anchos de las líneas de un párrafo (como anchoDeLinea de Android): la última corta, las impares
// un poco más cortas.
const anchoDeLinea = (i, n) => (i === n - 1 ? "60%" : i % 2 === 1 ? "85%" : "100%");

function TarjetaGenerica({ lineas = 3, conTitulo = true, className }) {
  return (
    <div className={cn("rounded-xl border border-border bg-card p-4", className)}>
      {conTitulo && <EsqLinea ancho="45%" className="text-sm leading-snug" />}
      <div className={cn(conTitulo && "mt-2")}>
        {Array.from({ length: lineas }, (_, i) => (
          <EsqLinea key={i} ancho={anchoDeLinea(i, lineas)} className="text-sm leading-snug" />
        ))}
      </div>
    </div>
  );
}

// Contenedor de lo que carga: aria-busy y el anuncio para el lector de pantalla. Con hijos, los
// envuelve tal cual (className es la caja: márgenes, grilla, marco); sin hijos, una tarjeta
// genérica con título y `lineas` líneas. `etiqueta`: qué se consulta ("Consultando las alertas…");
// null para no anunciar (si el que lo rodea ya anuncia). Dentro de otro esqueleto no se anuncia.
export function EsqTarjeta({ etiqueta = "Cargando…", lineas, conTitulo, className, children, ...props }) {
  const dentro = useContext(DentroDeEsqueleto);
  const contenido = children ?? <TarjetaGenerica lineas={lineas} conTitulo={conTitulo} />;
  if (dentro) {
    return (
      <div className={className} {...props}>
        {contenido}
      </div>
    );
  }
  return (
    <>
      <div aria-busy="true" className={className} {...props}>
        <DentroDeEsqueleto.Provider value>{contenido}</DentroDeEsqueleto.Provider>
      </div>
      {etiqueta ? <Anuncio texto={etiqueta} /> : null}
    </>
  );
}

// `n` esqueletos iguales en columna (space-y-2, como las listas de alertas y reportes), con un
// solo anuncio. `de`: el esqueleto de cada ítem (EsqAlerta, EsqReporte...; sin `de`, la tarjeta
// genérica). Las demás props van a cada ítem (p. ej. lineas={2}).
export function EsqLista({ n = 3, de: Item, etiqueta, className, ...props }) {
  const anuncio = etiqueta === undefined ? Item?.etiqueta ?? "Cargando…" : etiqueta;
  return (
    <EsqTarjeta etiqueta={anuncio} className={cn("space-y-2", className)}>
      {Array.from({ length: n }, (_, i) => (Item ? <Item key={i} {...props} /> : <TarjetaGenerica key={i} {...props} />))}
    </EsqTarjeta>
  );
}

// Los tres estados de una sección, como ContenidoConEstado de Android:
//   cargando sin datos todavía -> `esqueleto` (o una tarjeta genérica que anuncia `texto`)
//   error sin datos            -> `error` (un nodo: el ErrorCarga de la sección, con su texto y
//                                 su Reintentar)
//   con datos                  -> children; si está recargando, atenuados (opacity-60) con
//                                 aria-busy, sin volver al esqueleto (no salta). Si antes se vio el
//                                 esqueleto, entran con un fundido (.esq-entra, --dur-base); lo que
//                                 ya estaba en la caché aparece sin más.
// `hayDatos`: si ya hay algo que mostrar. Un error con datos viejos lo decide la sección (por
// ejemplo, un ErrorCarga compacto encima de los datos).
export function ContenidoConEstado({ cargando = false, error = null, hayDatos = false, texto, esqueleto, className, children }) {
  const conEsqueleto = !hayDatos && cargando;
  const vioEsqueleto = useRef(false);
  useEffect(() => {
    if (conEsqueleto) vioEsqueleto.current = true;
  }, [conEsqueleto]);

  if (conEsqueleto) return esqueleto ?? <EsqTarjeta etiqueta={texto ?? "Cargando…"} className={className} />;
  if (!hayDatos && error) return error;
  // transition-opacity: 150 ms con la curva de la app (la DEFAULT de tailwind.config.js); sin
  // duration-rapida, que con tailwindcss-animate también acortaría el fundido de .esq-entra
  return (
    <div
      aria-busy={cargando || undefined}
      className={cn(
        "transition-opacity motion-reduce:transition-none",
        vioEsqueleto.current && "esq-entra",
        cargando && "opacity-60",
        className
      )}
    >
      {children}
    </div>
  );
}

// --- esqueletos por tarjeta ---------------------------------------------------------------------

// "Tu zona ahora" (TuZona.jsx) abierta, en su forma más común al abrir la app: semáforo (columna de
// 72 px, disco 56 / 64 desde lg y su etiqueta), titular de 2 líneas con la nota del resumen, los 2
// chips del río (del largo de los reales: bajan a 2 filas en la hoja de 373 y de 418), la
// invitación al GPS, la línea de fuentes, el botón (44 px) y el pie; en la hoja ancha de una tablet
// (sm a lg) se acorta donde la real cabe en menos líneas.
// Lo que no depende de los datos puede ir real: `desde` ("Desde el centro de Cajamarca") abre la
// línea de fuentes y `pie` reemplaza las líneas del pie. `invitacion`: sin dar, se reserva la de
// "Activa tu ubicación…" (2 líneas y el enlace); false, no va (ubicación ya activa); un nodo, va
// tal cual (lo mejor: el texto real de textoSinGps). Sin "Sin datos" ni el disco gris mientras carga.
export function EsqTuZona({ etiqueta = EsqTuZona.etiqueta, desde, invitacion, pie, className }) {
  return (
    <EsqTarjeta etiqueta={etiqueta} className={cn("px-4 pt-3", className)}>
      <div className="flex items-start gap-3">
        <div className="flex w-[72px] shrink-0 flex-col items-center gap-1">
          <EsqCirculo className="h-14 w-14 lg:h-16 lg:w-16" />
          <EsqLinea className="tz-etiqueta w-11" />
        </div>
        <div className="min-w-0 flex-1">
          <EsqLinea className="tz-titular" />
          <EsqLinea ancho="70%" className="tz-titular sm:hidden lg:flex" />
          {/* la nota del resumen: 3 líneas en la hoja de 373, 1 en la tablet y 2 desde lg */}
          <div className="mt-1 text-xs">
            <EsqLinea />
            <EsqLinea ancho="85%" className="sm:hidden lg:flex" />
            <EsqLinea ancho="25%" className="sm:hidden" />
          </div>
        </div>
      </div>
      <div className="mt-3 flex flex-wrap gap-2">
        <Chip ancho="11rem" />
        <Chip ancho="16rem" />
      </div>
      {invitacion === undefined ? (
        <div className="mt-2 flex flex-wrap items-center gap-x-3 gap-y-1 text-sm">
          <span className="block w-full sm:w-[25rem] sm:max-w-full">
            <EsqLinea />
            <EsqLinea ancho="55%" className="sm:hidden" />
          </span>
          <EsqLinea className="w-28" />
        </div>
      ) : invitacion ? (
        <div className="mt-2">{invitacion}</div>
      ) : null}
      {desde ? (
        <p className="mt-2 flex flex-wrap items-center gap-x-1 text-xs leading-snug text-muted-foreground">
          <span>{desde}</span>
          <span aria-hidden="true">·</span>
          <EsqLinea className="w-[5.5rem]" />
          <span aria-hidden="true">·</span>
          <EsqLinea className="w-28" />
          <span aria-hidden="true">·</span>
          <EsqLinea className="w-36" />
        </p>
      ) : (
        <div className="mt-2 text-xs leading-snug">
          <EsqLinea />
          <EsqLinea ancho="40%" className="sm:hidden lg:flex" />
        </div>
      )}
      <div className="mt-3 flex gap-2">
        <EsqBloque className="block h-11 flex-1" redondeo={6} />
      </div>
      {pie ? (
        <p className="mt-2 text-xs leading-snug text-muted-foreground">{pie}</p>
      ) : (
        <div className="mt-2 text-xs leading-snug">
          <EsqLinea />
          <EsqLinea ancho="45%" className="sm:hidden lg:flex" />
        </div>
      )}
    </EsqTarjeta>
  );
}
EsqTuZona.etiqueta = "Consultando el estado de tu zona…";

// chip de TuZona: misma caja que .tz-chip (borde, relleno y texto: px-3 py-1 text-sm leading-5), en gris
function Chip({ ancho }) {
  return (
    <EsqBloque className="max-w-full border border-transparent px-3 py-1 text-sm leading-5" ancho={ancho} redondeo={PILDORA}>
      {NBSP}
    </EsqBloque>
  );
}

// Medidor del río (MedidorCaudal.jsx): cabecera (el rótulo de 12 px y la tendencia con su ícono de
// 16), el arco (la proporción del viewBox 320 x 175, así ocupa el mismo alto), la frase ("Estación X
// (ANA): tranquilo. Lleva…", 3 líneas en la hoja de 373 y 2 en la de 418 o en una tablet) y la hora
// de la lectura (una línea de 12 px).
export function EsqMedidor({ etiqueta = EsqMedidor.etiqueta, className }) {
  return (
    <EsqTarjeta etiqueta={etiqueta} className={cn("px-4 pt-3", className)}>
      {/* en la hoja de 373 el rótulo real (", a 1,2 km") ocupa la fila y la tendencia baja a otra */}
      <div className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1">
        <EsqLinea ancho="85%" className="w-full min-w-0 text-xs sm:w-auto sm:flex-1" />
        <span className="inline-flex items-center gap-1 text-xs">
          <EsqCirculo tamano={16} />
          <EsqLinea className="w-10" />
        </span>
      </div>
      <div className="mx-auto mt-1 max-w-[320px]">
        <ArcoMedidor />
      </div>
      {/* la frase: 3 líneas en la hoja de 373, 1 en la tablet y 2 desde lg */}
      <div className="mt-1">
        <EsqLinea className="text-sm leading-snug" />
        <EsqLinea ancho="92%" className="text-sm leading-snug sm:hidden lg:flex" />
        <EsqLinea ancho="40%" className="text-sm leading-snug sm:hidden" />
      </div>
      <EsqLinea ancho="38%" className="mt-1 text-xs" />
    </EsqTarjeta>
  );
}
EsqMedidor.etiqueta = "Consultando la medición de ANA…";

// El arco del medidor en gris: el mismo viewBox (320 x 175) y la misma media vuelta que el real
// (centro 160,150, radio 120 y 18 de grosor en MedidorCaudal.jsx), con el lugar del número y de la
// palabra del estado. Sin fondo: .esq en una forma de SVG solo pone el latido (el tono va en stroke
// y fill).
const TONO_ESQ = "hsl(var(--esq, 0 0% 92%))";
function ArcoMedidor() {
  return (
    <svg viewBox="0 0 320 175" className="block h-auto w-full" aria-hidden="true">
      <path className="esq" d="M 40 150 A 120 120 0 0 1 280 150" fill="none" strokeWidth="18" style={{ stroke: TONO_ESQ }} />
      <rect className="esq" x="124" y="98" width="72" height="30" rx="8" style={{ fill: TONO_ESQ }} />
      <rect className="esq" x="132" y="161" width="56" height="11" rx="5.5" style={{ fill: TONO_ESQ }} />
    </svg>
  );
}

// Barras de lluvia (BarrasLluvia.jsx): solo la lista de 3 columnas (la cabecera y el pie de la
// tarjeta van reales). Cada columna: los mm, la caja de la barra (40 de ancho y 80 de alto), el
// nombre de la estación y la distancia (12 px). El nombre ocupa 2 líneas en el celular (columnas de
// 108 px) y 1 en las más anchas; `compacto` lo deja en 1.
export function EsqBarras({ etiqueta = EsqBarras.etiqueta, compacto = false, className }) {
  return (
    <EsqTarjeta etiqueta={etiqueta} className={cn("mt-2 grid grid-cols-3 gap-2", className)}>
      {[0, 1, 2].map((i) => (
        <div key={i} className="flex min-w-0 flex-col items-center">
          <EsqLinea className="w-12 text-sm" />
          <EsqBloque alto={80} ancho={40} redondeo={6} className="mt-1" />
          <EsqLinea className="mt-1 w-4/5 text-xs leading-tight" />
          {!compacto && <EsqLinea ancho="70%" className="w-4/5 text-xs leading-tight sm:hidden" />}
          <EsqLinea className="w-[70%] text-xs" />
        </div>
      ))}
    </EsqTarjeta>
  );
}
EsqBarras.etiqueta = "Consultando las estaciones de SENAMHI…";

// A dónde acudir (AcudirCercanos.jsx): la lista de 3 puntos (salud, comisaría, bomberos), cada uno
// con su ícono redondo (32 px), el tipo, el nombre, la distancia y los teléfonos, con nombres de una
// línea. Solo para la primera carga: al afinar el GPS con una lista ya dibujada, conservarla
// atenuada (ContenidoConEstado).
export function EsqAcudir({ etiqueta = EsqAcudir.etiqueta, className }) {
  return (
    <EsqTarjeta etiqueta={etiqueta} className={cn("mt-2 divide-y divide-border rounded-xl border border-border bg-card text-sm", className)}>
      {["85%", "70%", "78%"].map((ancho) => (
        <div key={ancho} className="flex items-start gap-3 px-3 py-3">
          <EsqCirculo tamano={32} />
          <div className="min-w-0 flex-1">
            <EsqLinea ancho="30%" className="text-xs" />
            <EsqLinea ancho={ancho} className="text-sm leading-snug" />
            <EsqLinea ancho="22%" className="text-xs" />
            <EsqLinea ancho="55%" className="mt-1 text-xs" />
          </div>
        </div>
      ))}
    </EsqTarjeta>
  );
}
EsqAcudir.etiqueta = "Buscando qué hay cerca…";

// Franja de pronóstico (FranjaPronostico.jsx): los 3 días con el mismo marco y relleno que la
// tarjeta real (día, fecha, glifo, frase de 1 línea y temperaturas; p-2 y p-3 desde sm).
// `compacta`: siempre la medida chica.
export function EsqFranja({ etiqueta = EsqFranja.etiqueta, compacta = false, className }) {
  return (
    <EsqTarjeta etiqueta={etiqueta} className={cn("mt-2 grid grid-cols-3 gap-2", className)}>
      {[0, 1, 2].map((i) => (
        <div key={i} className={cn("flex h-full flex-col items-center rounded-xl border border-border p-2", !compacta && "sm:p-3")}>
          <EsqLinea className="w-3/5 text-xs" />
          <EsqLinea className="w-1/2 text-xs" />
          <EsqCirculo className={cn("my-1 h-9 w-9", !compacta && "sm:h-11 sm:w-11")} />
          <EsqLinea className={cn("w-4/5 text-xs leading-tight", !compacta && "sm:text-sm")} />
          <EsqLinea className="mt-auto w-1/2 pt-1 text-sm" />
        </div>
      ))}
    </EsqTarjeta>
  );
}
EsqFranja.etiqueta = "Consultando el pronóstico de SENAMHI…";

// Tarjeta de alerta (TarjetaAlerta.jsx): insignia del nivel (22 px: texto de 12, ícono de 16) y hora,
// título, zona, detalle de 3 líneas y la fuente. Para listas: <EsqLista n={3} de={EsqAlerta} />.
export function EsqAlerta({ etiqueta = EsqAlerta.etiqueta, className }) {
  return (
    <EsqTarjeta etiqueta={etiqueta} className={cn("rounded-xl border border-border bg-card p-4", className)}>
      <div className="flex items-center gap-2">
        <EsqBloque className="border border-transparent px-2 py-0.5 text-xs" ancho="7.5rem" redondeo={6}>
          {NBSP}
        </EsqBloque>
        <EsqLinea className="ml-auto w-10 text-xs" />
      </div>
      <EsqLinea ancho="80%" className="mt-2 text-sm leading-snug" />
      <EsqLinea ancho="30%" className="text-xs" />
      <div className="mt-2">
        <EsqLinea className="text-sm leading-snug" />
        <EsqLinea className="text-sm leading-snug" />
        <EsqLinea ancho="60%" className="text-sm leading-snug" />
      </div>
      <EsqLinea ancho="45%" className="mt-2 text-xs" />
    </EsqTarjeta>
  );
}
EsqAlerta.etiqueta = "Consultando las alertas…";

// Tarjeta de reporte ciudadano (TarjetaReporte.jsx): ícono del tipo, título y hora en una fila
// alineada por la base del texto (como la real), estado, descripción de 2 líneas y la fila de votos
// y enlaces (los enlaces bajan a otra línea en el celular, como en la real). `foto`: reserva la foto
// (4:3 a todo el ancho, mt-3, como la real) cuando se sabe que el reporte la tiene. Para listas:
// <EsqLista n={3} de={EsqReporte} />.
export function EsqReporte({ etiqueta = EsqReporte.etiqueta, foto = false, className }) {
  return (
    <EsqTarjeta etiqueta={etiqueta} className={cn("rounded-xl border border-border bg-card p-4", className)}>
      <div className="flex items-start gap-3">
        <EsqCirculo tamano={36} />
        <div className="min-w-0 flex-1">
          {/* text-sm sin leading-snug: en la real, cn() quita el leading-snug del título porque
              text-sm va después (tailwind-merge), y la línea queda de 20 px */}
          <div className="flex flex-wrap items-baseline gap-x-2">
            <EsqLinea className="w-28 text-sm" />
            <EsqLinea className="w-20 text-xs" />
          </div>
          <EsqLinea ancho="45%" className="text-xs" />
          <div className="mt-2">
            <EsqLinea className="text-sm leading-snug" />
            <EsqLinea ancho="75%" className="text-sm leading-snug" />
          </div>
        </div>
      </div>
      {foto && <EsqBloque aspecto="4 / 3" className="mt-3 block w-full" redondeo={8} />}
      <div className="mt-3 flex flex-wrap items-center gap-2">
        <Voto />
        <Voto />
        <EsqLinea className="w-48 basis-full text-xs sm:ml-auto sm:basis-auto" />
      </div>
    </EsqTarjeta>
  );
}
EsqReporte.etiqueta = "Cargando los reportes…";

// botón de voto de Votos.jsx: misma caja (borde, relleno, texto), en gris
function Voto() {
  return (
    <EsqBloque className="border border-transparent px-2.5 py-1.5 text-sm" ancho="3.5rem" redondeo={8}>
      {NBSP}
    </EsqBloque>
  );
}

// Una tarjeta del contexto de El Niño de la Sidebar (ENFEN, mar, Pacífico): quién (12 px), la
// palabra (14 px) y el detalle (12 px), con las mismas clases que Contexto en Sidebar.jsx. Para las
// tres, con un solo anuncio: <EsqLista n={3} de={EsqContexto} />.
export function EsqContexto({ etiqueta = EsqContexto.etiqueta, className }) {
  return (
    <EsqTarjeta etiqueta={etiqueta} className={cn("rounded-lg border border-border bg-card px-3 py-2", className)}>
      <EsqLinea ancho="55%" className="text-xs" />
      <EsqLinea ancho="80%" className="text-sm" />
      <EsqLinea ancho="90%" className="mt-0.5 text-xs" />
    </EsqTarjeta>
  );
}
EsqContexto.etiqueta = "Consultando El Niño…";
