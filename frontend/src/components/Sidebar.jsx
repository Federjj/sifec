import { useContext } from "react";
import { Link, useLocation } from "react-router-dom";
import {
  ChartLine,
  CircleAlert,
  CircleUser,
  Clock,
  CloudOff,
  LogIn,
  Map,
  MessageCircle,
  Radio,
  Smartphone,
  ThermometerSun,
  TriangleAlert,
  Users,
} from "lucide-react";
import TelefonoCopiable from "@/components/TelefonoCopiable";
import MarcaSifec from "@/components/MarcaSifec";
import ErrorBoundary, { AvisoFallo } from "@/components/ErrorBoundary";
import { EsqContexto, EsqLista } from "@/components/Esqueleto";
import { ContextoApp } from "@/components/ContextoApp";
import { Tooltip, TooltipContent, TooltipProvider, TooltipTrigger } from "@/components/ui/tooltip";
import { cn } from "@/lib/utils";
import { lineaEstado } from "@/lib/lineaEstado";
import { useSesion } from "@/hooks/useSesion";

export const SUBTITULO_SIFEC = "Sistema Inteligente de Acceso a Información del Fenómeno El Niño";

// ícono de la línea de estado de los datos (lib/lineaEstado.js): quieto y sin color de nivel
const ICONO_ESTADO = { sin_conexion: CloudOff, consultando: Radio, fallo: CircleAlert, atrasado: Clock, ana: CircleAlert, ok: Radio };

const NAV = [
  { to: "/", label: "Mapa", Icon: Map, end: true },
  { to: "/alertas", label: "Alertas", Icon: TriangleAlert, contador: true },
  { to: "/historico", label: "Histórico", Icon: ChartLine },
  { elNino: true, label: "El Niño", Icon: ThermometerSun },
  { to: "/comunidad", label: "Comunidad", Icon: Users },
  { to: "/chat", label: "Chat", Icon: MessageCircle },
];

// Fila de la navegación: 36 px con su texto desde xl; entre md y xl la barra es un riel de íconos (40 x
// 40) y el texto queda para el lector de pantalla y el globo. La elegida va sobre una superficie apenas
// más oscura con su línea fina: el azul queda para lo que se puede tocar en la página.
const FILA =
  "relative flex h-10 w-10 items-center justify-center gap-3 rounded-lg text-sm font-medium transition-colors duration-rapida xl:h-9 xl:w-full xl:justify-start xl:px-3";
const activa = (si) =>
  si ? "bg-foreground/[0.06] text-foreground shadow-[inset_0_0_0_1px_hsl(var(--foreground)/0.06)]" : "text-muted-foreground hover:bg-foreground/[0.04] hover:text-foreground";
// ¿La ruta actual es esta sección? Con `end`, solo la ruta exacta. Los enlaces son Link con la clase ya
// armada: dentro del globo (TooltipTrigger asChild) Radix Slot junta className como texto, y la clase
// en forma de función de un NavLink quedaba escrita tal cual y la fila elegida no se marcaba.
const esActiva = (pathname, to, end) => (end ? pathname === to : pathname === to || pathname.startsWith(`${to}/`));

// El globo con el nombre solo hace falta en el riel (desde xl el nombre está escrito).
function Globo({ texto, children }) {
  return (
    <Tooltip>
      <TooltipTrigger asChild>{children}</TooltipTrigger>
      <TooltipContent side="right" sideOffset={8} className="xl:hidden">
        {texto}
      </TooltipContent>
    </Tooltip>
  );
}

const ETIQUETA = "sr-only xl:not-sr-only xl:min-w-0 xl:truncate";

// Un dato del contexto El Niño: qué es, la palabra y, si está atrasado, que puede haber algo más nuevo.
// El número y la fuente van en el panel de El Niño (y en el título). Mientras se consulta, su esqueleto
// (nunca "Sin dato" antes de saberlo; el anuncio lo hace la lista); si la consulta falló, lo dice.
function Contexto({ titulo, valor, detalle, aviso, cargando = false, error = false }) {
  if (valor == null && cargando) return <EsqContexto etiqueta={null} />;
  return (
    <div title={detalle || undefined}>
      <dt className="text-xs text-muted-foreground">{titulo}</dt>
      <dd className={cn("m-0 text-[13px] leading-[18px]", valor == null ? "text-muted-foreground" : "font-medium")}>
        {valor ?? (error ? "No se pudo consultar" : "Sin dato")}
      </dd>
      {aviso && <dd className="m-0 text-xs text-muted-foreground">{aviso}</dd>}
    </div>
  );
}

// Barra lateral (desde md): marca, secciones, cómo viene El Niño en tres palabras y un pie quieto con el
// estado de los datos, los teléfonos y la cuenta. Lee del contexto de la app (si lo hay) lo que la línea
// de estado y El Niño necesitan saber de la carga: qué falló, desde cuándo y qué sigue en camino.
export default function Sidebar({ alertCount = 0, enfen, mar, pacifico, actualizado, desactualizado, sinConexion, onElNino }) {
  const { conSesion, nombre } = useSesion();
  const { pathname } = useLocation();
  const enlace = (to, end) => {
    const si = esActiva(pathname, to, end);
    return { to, "aria-current": si ? "page" : undefined, className: cn(FILA, activa(si)) };
  };
  const p = useContext(ContextoApp)?.p ?? null;
  const errores = p?.errores ?? {};
  const linea = lineaEstado({
    sinConexion,
    actualizado,
    desactualizado,
    fallasFuentes: p?.fallasFuentes,
    errores,
    ultimoOk: p?.ultimoOk,
    anaLarga: Boolean(p?.anaLarga),
  });
  const IconoEstado = ICONO_ESTADO[linea.tipo] ?? Radio;
  // La franja de conexión (AvisoConexion, arriba en todos los anchos) ya dice que no hay conexión o
  // que las alertas no se pudieron actualizar: entonces la línea va en gris, sin repetirlo con el
  // mismo peso. Una falla que la franja no cubre (solo el latido, el worker atrasado, ANA) sí resalta.
  const cubierta = linea.tipo === "sin_conexion" || (linea.tipo === "fallo" && Boolean(errores.alertas));
  const lineaNeutra = linea.tipo === "ok" || linea.tipo === "consultando" || cubierta;
  // ¿Sigue en camino la consulta `k` (enfen o indices de usePanorama)? Con `listos` (si usePanorama
  // lo da), lo que diga; si no: no, si falló; los índices ya llegaron si alguno de sus valores está
  // (un índice que falta en la base dice "Sin dato", no un esqueleto sin fin).
  const listos = p?.listos;
  const indicesListos = [p?.icen, p?.icenTmp, mar, pacifico].some((v) => v != null);
  const enCamino = (k) => {
    if (listos) return !listos[k];
    if (errores[k]) return false;
    return k === "indices" ? !indicesListos : true;
  };
  const todoEnCamino = enfen == null && mar == null && pacifico == null && enCamino("enfen") && enCamino("indices");
  const cuenta = conSesion ? nombre || "Mi cuenta" : "Iniciar sesión";
  const IconoCuenta = conSesion ? CircleUser : LogIn;

  return (
    <TooltipProvider delayDuration={200}>
      <aside className="hidden h-full w-riel flex-none flex-col items-center overflow-hidden border-r border-border bg-background md:flex xl:w-barra xl:items-stretch">
        <Link
          to="/"
          className="mt-3 flex h-10 w-10 shrink-0 items-center justify-center gap-3 rounded-lg xl:mx-3 xl:mt-4 xl:h-9 xl:w-auto xl:justify-start xl:px-2"
          aria-label="SIFEC, ir al mapa"
        >
          <MarcaSifec tamano={28} className="shrink-0" />
          <span className="hidden text-base font-semibold tracking-[-0.01em] xl:inline">SIFEC</span>
        </Link>

        <nav className="mt-4 flex flex-col gap-0.5 xl:px-3" aria-label="Secciones">
          {NAV.map(({ to, label, Icon, contador, elNino, end }) => {
            if (elNino)
              return (
                <Globo key="el-nino" texto="El Niño en gráficos">
                  <button type="button" onClick={onElNino} className={cn(FILA, activa(false))}>
                    <Icon className="h-[18px] w-[18px] shrink-0" aria-hidden="true" />
                    <span className={ETIQUETA}>{label}</span>
                  </button>
                </Globo>
              );
            const n = contador ? alertCount : 0;
            return (
              <Globo key={to} texto={n > 0 ? `${label} (${n})` : label}>
                <Link {...enlace(to, end)}>
                  <Icon className="h-[18px] w-[18px] shrink-0" aria-hidden="true" />
                  <span className={ETIQUETA}>{label}</span>
                  {/* cuántas alertas hay en el país: un número quieto (el rojo y el naranja son de los niveles) */}
                  {n > 0 && (
                    <span className="absolute right-0.5 top-0.5 text-[11px] font-medium leading-4 tabular-nums text-muted-foreground xl:static xl:ml-auto xl:text-xs">
                      {n}
                      <span className="sr-only"> en el país</span>
                    </span>
                  )}
                </Link>
              </Globo>
            );
          })}
        </nav>

        {/* El Niño en tres palabras: con su propio límite de error, si falla la navegación sigue */}
        <div className="con-scroll mt-6 hidden min-h-0 flex-1 overflow-y-auto overscroll-contain px-6 xl:block">
          <ErrorBoundary nombre="el resumen de El Niño" fallback={(f) => <AvisoFallo {...f} nombre="el resumen de El Niño" compacto />}>
            {todoEnCamino ? (
              <EsqLista n={3} de={EsqContexto} className="space-y-3" />
            ) : (
              <dl className="m-0 space-y-3">
                <Contexto
                  titulo={enfen ? `${enfen.quien} (ENFEN)` : "Sistema de alerta ENFEN"}
                  valor={enfen?.corto}
                  detalle={enfen?.fuente}
                  aviso={enfen?.atrasado ? "Puede haber un comunicado más nuevo" : null}
                  cargando={enCamino("enfen")}
                  error={Boolean(errores.enfen)}
                />
                <Contexto
                  titulo="Mar frente a la costa norte"
                  valor={mar?.corto}
                  detalle={mar?.detalle}
                  aviso={mar?.atrasado}
                  cargando={enCamino("indices")}
                  error={Boolean(errores.indices)}
                />
                <Contexto
                  titulo="Pacífico central"
                  valor={pacifico?.corto}
                  detalle={pacifico?.detalle}
                  cargando={enCamino("indices")}
                  error={Boolean(errores.indices)}
                />
              </dl>
            )}
          </ErrorBoundary>
        </div>
        <div className="flex-1 xl:hidden" />

        <div className="mb-3 mt-4 flex flex-col items-center gap-0.5 xl:items-stretch xl:px-3">
          <div className="hidden space-y-1 px-3 pb-3 text-xs text-muted-foreground xl:block">
            <p className={cn("flex items-start gap-2 tabular-nums", !lineaNeutra && "text-foreground")}>
              <IconoEstado className="h-4 w-4 shrink-0" aria-hidden="true" />
              <span className="min-w-0">{linea.texto}</span>
            </p>
            <p>
              Emergencias: <TelefonoCopiable numero="105" className="font-medium text-foreground" titulo="Policía: tocar para copiar" /> Policía,{" "}
              <TelefonoCopiable numero="116" className="font-medium text-foreground" titulo="Bomberos: tocar para copiar" /> Bomberos
            </p>
          </div>
          <Globo texto={linea.texto}>
            <span
              tabIndex={0}
              role="img"
              aria-label={linea.texto}
              className={cn("grid h-10 w-10 place-items-center rounded-lg xl:hidden", lineaNeutra ? "text-muted-foreground" : "text-foreground")}
            >
              <IconoEstado className="h-[18px] w-[18px]" aria-hidden="true" />
            </span>
          </Globo>
          <Globo texto="Descargar la app">
            <Link {...enlace("/app")}>
              <Smartphone className="h-[18px] w-[18px] shrink-0" aria-hidden="true" />
              <span className={ETIQUETA}>Descargar la app</span>
            </Link>
          </Globo>
          <Globo texto={cuenta}>
            <Link {...enlace("/cuenta")}>
              <IconoCuenta className="h-[18px] w-[18px] shrink-0" aria-hidden="true" />
              <span className={ETIQUETA}>{cuenta}</span>
            </Link>
          </Globo>
        </div>
      </aside>
    </TooltipProvider>
  );
}
