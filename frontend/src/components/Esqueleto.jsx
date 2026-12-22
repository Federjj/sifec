import { createContext, useContext, useEffect, useRef, useState } from "react";
import { cn } from "@/lib/utils";

// Esqueletos del estado "cargando" (los mismos que ui/componentes/Esqueletos.kt de la app): en vez
// de "Cargando…" o, peor, "Sin datos", se dibuja la silueta de lo que va a llegar con el mismo alto
// final, así la hoja no salta cuando llegan los datos. "Sin datos" y "Sin medición" quedan para
// "se consultó y no hay".
//
// Cómo se ve: bloques grises con la clase .esq de index.css (tono --esq, más oscuro que --muted) que
// una luz suave recorre a todos a la vez; con prefers-reduced-motion quedan quietos. La forma (píldora,
// círculo, esquinas) va en línea o en utilidades, que le ganan a .esq (capa components). Lo que llega
// en lugar de un esqueleto entra con .esq-entra (ContenidoConEstado).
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
// Cada esqueleto copia las clases de texto, márgenes y rellenos de su parte real (ResumenZona y
// DetalleZona de TuZona.jsx, MedidorCaudal, BarrasLluvia, AcudirCercanos, FranjaPronostico,
// TarjetaAlerta, TarjetaReporte y el contexto de El Niño de Sidebar), con el texto mínimo de 12 px y la
// rejilla de 4 px: el alto de cada línea sale de su clase de texto, así el panel no salta cuando llegan
// los datos. Un nombre, un título o un detalle más largo que el del esqueleto agrega sus líneas en la
// real. Si cambia la tipografía o el relleno de una de esas partes, cambiar lo mismo aquí.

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

// El resumen de tu zona (TuZona.jsx ResumenZona): el cuadro del nivel (40 px) con su palabra (28/32)
// y la frase que lo explica (16/24, dos líneas). Va dentro de la tarjeta tintada de la columna y en la
// cabecera de la hoja del celular, que ponen el fondo. `etiqueta`: lo que se anuncia (el titular de
// "consultando" que ya trae la zona).
export function EsqResumenZona({ etiqueta, className }) {
  return (
    <EsqTarjeta etiqueta={etiqueta || EsqResumenZona.etiqueta} className={className}>
      <div className="flex items-center gap-3">
        <EsqBloque alto={40} ancho={40} redondeo={10} className="shrink-0" />
        <EsqLinea className="w-32 text-[28px] leading-8" />
      </div>
      <div className="mt-3 text-base leading-6">
        <EsqLinea />
        <EsqLinea ancho="62%" />
      </div>
    </EsqTarjeta>
  );
}
EsqResumenZona.etiqueta = "Consultando el estado de tu zona…";

// El detalle de tu zona (TuZona.jsx DetalleZona) mientras carga: la escala de niveles (en la hoja; en la
// columna va debajo del resumen), las dos filas de "por qué" con su ícono de 16 px, el botón del nivel y
// la línea de fuentes. Lo que no depende de los datos va real: `desde` ("Desde el centro de
// Cajamarca"), `invitacion` (el texto real de activar la ubicación) y `pie`. No se anuncia: lo anuncia
// el resumen.
export function EsqDetalleZona({ conEscala = true, desde, invitacion, pie, className }) {
  return (
    <EsqTarjeta etiqueta={null} className={className}>
      {conEscala && <EsqBloque alto={6} redondeo={3} className="mb-9 mt-2.5 block w-full" />}
      {["78%", "64%"].map((ancho) => (
        <div key={ancho} className="flex items-center gap-2.5 py-1.5 text-sm leading-5">
          <EsqCirculo tamano={16} />
          <EsqLinea ancho={ancho} className="flex-1" />
        </div>
      ))}
      {invitacion ? <div className="mt-2">{invitacion}</div> : null}
      <EsqBloque alto={36} redondeo={10} className="mt-3 block w-full" />
      <div className="mt-3 text-xs">{desde ? <p className="text-muted-foreground">{desde}</p> : <EsqLinea ancho="55%" />}</div>
      {pie ? <p className="mt-1 text-xs text-muted-foreground">{pie}</p> : null}
    </EsqTarjeta>
  );
}

// El río en su regla (MedidorCaudal.jsx), con su sección: el nombre (14/20) y la estación (13/20); la
// regla (44 x 176, con el lugar de los números a la izquierda y de los niveles a la derecha); la
// medida (32/36), la palabra del estado y la tendencia; la frase de dos líneas y la hora de la lectura.
export function EsqMedidor({ etiqueta = EsqMedidor.etiqueta, className }) {
  return (
    <EsqTarjeta etiqueta={etiqueta} className={cn("border-t border-border py-5", className)}>
      <EsqLinea className="w-28 text-sm leading-5" />
      <EsqLinea className="w-52 max-w-full text-[13px] leading-5" />
      <div className="mt-3 flex items-stretch gap-4">
        <div className="flex shrink-0">
          <span className="mr-1.5 w-6" />
          <EsqBloque alto={176} ancho={44} redondeo={8} />
          <span className="ml-1 w-[92px]" />
        </div>
        <div className="flex min-w-0 flex-1 flex-col justify-end">
          <EsqLinea className="w-20 text-[32px] leading-9" />
          <EsqLinea className="mt-1 w-28 text-sm leading-5" />
          <EsqLinea className="mt-1 w-16 text-[13px] leading-5" />
        </div>
      </div>
      <div className="mt-4 text-sm leading-5">
        <EsqLinea />
        <EsqLinea ancho="70%" />
      </div>
      <EsqLinea ancho="55%" className="mt-2 text-xs" />
    </EsqTarjeta>
  );
}
EsqMedidor.etiqueta = "Consultando la medición de ANA…";

// La lluvia cerca de ti (BarrasLluvia.jsx), solo la lista (el título y el pie de la sección van reales):
// tres filas con la estación y los mm (14/20), la barra de 8 px y la referencia (12/16).
export function EsqBarras({ etiqueta = EsqBarras.etiqueta, className }) {
  return (
    <EsqTarjeta etiqueta={etiqueta} className={cn("space-y-3", className)}>
      {["58%", "46%", "52%"].map((ancho) => (
        <div key={ancho}>
          <div className="flex items-baseline justify-between gap-3 text-sm leading-5">
            <EsqLinea ancho={ancho} className="flex-1" />
            <EsqLinea className="w-12" />
          </div>
          <EsqBloque alto={8} redondeo={PILDORA} className="mt-1.5 block w-full" />
          <EsqLinea className="mt-1 w-28 text-xs" />
        </div>
      ))}
    </EsqTarjeta>
  );
}
EsqBarras.etiqueta = "Consultando las estaciones de SENAMHI…";

// A dónde acudir (AcudirCercanos.jsx): tres filas separadas por una línea fina, cada una con el
// ícono de su tipo, el nombre (14/20), el tipo y la distancia y los teléfonos (13/20). Solo para la
// primera carga: al afinar el GPS con una lista ya dibujada, se conserva atenuada.
export function EsqAcudir({ etiqueta = EsqAcudir.etiqueta, className }) {
  return (
    <EsqTarjeta etiqueta={etiqueta} className={cn("divide-y divide-border", className)}>
      {["70%", "58%", "64%"].map((ancho) => (
        <div key={ancho} className="flex items-start gap-3 py-3 first:pt-0">
          <EsqBloque alto={16} ancho={16} redondeo={4} className="mt-0.5 shrink-0" />
          <div className="min-w-0 flex-1">
            <EsqLinea ancho={ancho} className="text-sm leading-5" />
            <EsqLinea ancho="40%" className="text-[13px] leading-5" />
            <EsqLinea ancho="35%" className="mt-1 text-[13px] leading-5" />
          </div>
        </div>
      ))}
    </EsqTarjeta>
  );
}
EsqAcudir.etiqueta = "Buscando qué hay cerca…";

// Próximos días (FranjaPronostico.jsx): tres columnas sin caja, cada una con el día (13/20), la fecha
// (12/16), el glifo (32 px) y la frase de dos líneas.
export function EsqFranja({ etiqueta = EsqFranja.etiqueta, className }) {
  return (
    <EsqTarjeta etiqueta={etiqueta} className={cn("-mx-1.5 grid grid-cols-3 gap-1", className)}>
      {[0, 1, 2].map((i) => (
        <div key={i} className="flex flex-col items-center px-1.5 py-2.5">
          <EsqLinea className="w-12 text-[13px] leading-5" />
          <EsqLinea className="w-10 text-xs" />
          <EsqCirculo tamano={32} className="my-2" />
          <EsqLinea className="w-4/5 text-[13px] leading-[18px]" />
          <EsqLinea className="w-1/2 text-[13px] leading-[18px]" />
        </div>
      ))}
    </EsqTarjeta>
  );
}
EsqFranja.etiqueta = "Consultando el pronóstico de SENAMHI…";

// Tarjeta de alerta (TarjetaAlerta.jsx): el nivel (NivelBadge: cuadrito y palabra, 13/20) y la hora,
// título (14/20), zona, detalle de 3 líneas y la fuente. Para listas: <EsqLista n={3} de={EsqAlerta} />.
export function EsqAlerta({ etiqueta = EsqAlerta.etiqueta, className }) {
  return (
    <EsqTarjeta etiqueta={etiqueta} className={cn("rounded-xl border border-border bg-card p-4", className)}>
      <div className="flex items-start gap-x-3">
        <EsqLinea className="w-36 text-[13px] leading-5" />
        <EsqLinea className="ml-auto w-10 text-xs leading-5" />
      </div>
      <EsqLinea ancho="80%" className="mt-2 text-sm leading-5" />
      <EsqLinea ancho="30%" className="text-xs" />
      <div className="mt-2">
        <EsqLinea className="text-sm leading-5" />
        <EsqLinea className="text-sm leading-5" />
        <EsqLinea ancho="60%" className="text-sm leading-5" />
      </div>
      <EsqLinea ancho="45%" className="mt-2 text-xs" />
    </EsqTarjeta>
  );
}
EsqAlerta.etiqueta = "Consultando las alertas…";

// Tarjeta de reporte ciudadano (TarjetaReporte.jsx): ícono del tipo (cuadro de 36 px), título y hora
// en una fila alineada por la base del texto (como la real), estado, descripción de 2 líneas y la fila
// de votos y acciones, botones fantasma de 40 px en el celular y 36 desde sm (las acciones bajan a
// otra línea cuando no caben, como en la real). `foto`: reserva la foto
// (4:3 a todo el ancho, mt-3, como la real) cuando se sabe que el reporte la tiene. Para listas:
// <EsqLista n={3} de={EsqReporte} />.
export function EsqReporte({ etiqueta = EsqReporte.etiqueta, foto = false, className }) {
  return (
    <EsqTarjeta etiqueta={etiqueta} className={cn("rounded-xl border border-border bg-card p-4", className)}>
      <div className="flex items-start gap-3">
        <EsqBloque alto={36} ancho={36} redondeo={10} className="shrink-0" />
        <div className="min-w-0 flex-1">
          <div className="flex flex-wrap items-baseline gap-x-2">
            <EsqLinea className="w-28 text-sm leading-5" />
            <EsqLinea className="w-20 text-xs" />
          </div>
          <EsqLinea ancho="45%" className="text-xs" />
          <div className="mt-2">
            <EsqLinea className="text-sm leading-5" />
            <EsqLinea ancho="75%" className="text-sm leading-5" />
          </div>
        </div>
      </div>
      {foto && <EsqBloque aspecto="4 / 3" className="mt-3 block w-full" redondeo={8} />}
      <div className="mt-3 flex flex-wrap items-center gap-x-2 gap-y-1">
        <span className="-ml-2.5 flex gap-x-1">
          <Voto />
          <Voto />
        </span>
        <span className="-mr-2.5 ml-auto inline-flex h-10 items-center px-2.5 sm:h-9">
          <EsqLinea className="w-40 text-sm leading-5" />
        </span>
      </div>
    </EsqTarjeta>
  );
}
EsqReporte.etiqueta = "Cargando los reportes…";

// botón de voto de Votos.jsx: fantasma, sin fondo; solo se ve su contenido (ícono y número) en la
// misma caja de 40 px en el celular y 36 desde sm
function Voto() {
  return (
    <span className="inline-flex h-10 min-w-[3.5rem] items-center px-2.5 sm:h-9">
      <EsqLinea className="w-8 text-sm leading-5" />
    </span>
  );
}

// Un dato del contexto de El Niño de la barra lateral (ENFEN, mar, Pacífico): qué es (12/16) y la
// palabra (13/18), sin caja, con las mismas clases que Contexto en Sidebar.jsx. Para los tres, con un
// solo anuncio: <EsqLista n={3} de={EsqContexto} />.
export function EsqContexto({ etiqueta = EsqContexto.etiqueta, className }) {
  return (
    <EsqTarjeta etiqueta={etiqueta} className={className}>
      <EsqLinea className="w-28 text-xs" />
      <EsqLinea className="w-20 text-[13px] leading-[18px]" />
    </EsqTarjeta>
  );
}
EsqContexto.etiqueta = "Consultando El Niño…";
