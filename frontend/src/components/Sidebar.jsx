import { useContext } from "react";
import { Link, NavLink } from "react-router-dom";
import {
  Map,
  TriangleAlert,
  Users,
  MessageSquare,
  User,
  LogIn,
  Radio,
  BarChart3,
  Smartphone,
  CloudOff,
  Clock,
  CircleAlert,
} from "lucide-react";
import { Button } from "@/components/ui/button";
import TelefonoCopiable from "@/components/TelefonoCopiable";
import MarcaSifec from "@/components/MarcaSifec";
import { Rotulo } from "@/components/Rotulo";
import ErrorBoundary, { AvisoFallo } from "@/components/ErrorBoundary";
import { EsqContexto, EsqLista } from "@/components/Esqueleto";
import { ContextoApp } from "@/components/ContextoApp";
import { cn } from "@/lib/utils";
import { lineaEstado } from "@/lib/lineaEstado";
import { useSesion } from "@/hooks/useSesion";

export const SUBTITULO_SIFEC = "Sistema Inteligente de Acceso a Información del Fenómeno El Niño";

// ícono de la línea de estado de los datos (lib/lineaEstado.js): quieto y sin color de nivel
const ICONO_ESTADO = { sin_conexion: CloudOff, consultando: Radio, fallo: CircleAlert, atrasado: Clock, ana: CircleAlert, ok: Radio };

const NAV = [
  { to: "/", label: "Mapa", Icon: Map, end: true },
  { to: "/alertas", label: "Alertas", Icon: TriangleAlert, badgeKey: "alertCount" },
  { to: "/comunidad", label: "Comunidad", Icon: Users },
  { to: "/chat", label: "Chat", Icon: MessageSquare },
  { to: "/cuenta", label: "Cuenta", Icon: User },
];

// Una línea del contexto El Niño: la palabra primero, el número y la fuente en chico. Mientras se
// consulta, su esqueleto (nunca "Sin dato" antes de saberlo; el anuncio lo hace la lista); si la
// consulta falló, lo dice.
function Contexto({ titulo, valor, detalle, aviso, cargando = false, error = false }) {
  if (valor == null && cargando) return <EsqContexto etiqueta={null} />;
  return (
    <div className="rounded-lg border border-border bg-card px-3 py-2">
      <div className="text-xs text-muted-foreground">{titulo}</div>
      <div className={cn("text-sm font-semibold", valor == null && "font-medium text-muted-foreground")}>
        {valor ?? (error ? "No se pudo consultar" : "Sin dato")}
      </div>
      {detalle && <div className="mt-0.5 text-xs text-muted-foreground">{detalle}</div>}
      {aviso && <div className="mt-0.5 text-xs text-foreground">{aviso}</div>}
    </div>
  );
}

// Barra lateral (desde md). Lee del contexto de la app (si lo hay) lo que la línea de estado y las
// tarjetas de El Niño necesitan saber de la carga: qué falló, desde cuándo y qué sigue en camino.
export default function Sidebar({
  alertCount = 0,
  enfen,
  mar,
  pacifico,
  actualizado,
  desactualizado,
  sinConexion,
  onElNino,
}) {
  const { conSesion, nombre, cargando } = useSesion();
  const p = useContext(ContextoApp)?.p ?? null;
  const errores = p?.errores ?? {};
  const linea = lineaEstado({
    sinConexion,
    actualizado,
    desactualizado,
    fallasFuentes: p?.fallasFuentes,
    errores,
    ultimoOk: p?.ultimoOk,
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
  return (
    <aside className="hidden h-screen w-72 flex-none flex-col overflow-hidden border-r border-border bg-background md:flex">
      {/* Marca: la gota del ícono de la app y el nombre en un solo color */}
      <div className="px-5 pb-4 pt-5">
        <div className="flex items-center gap-3">
          <MarcaSifec tamano={32} className="shrink-0" />
          <div className="min-w-0">
            <div className="text-base font-semibold leading-5">SIFEC</div>
            <div className="text-xs text-muted-foreground">Ríos, lluvia y El Niño · Perú</div>
          </div>
        </div>
        <p className="mt-2 text-xs text-muted-foreground">{SUBTITULO_SIFEC}</p>
      </div>

      {/* Navegacion */}
      <nav className="px-3 flex flex-col gap-1" aria-label="Secciones">
        {NAV.map(({ to, label, Icon, badgeKey, end }) => {
          const badge = badgeKey === "alertCount" ? alertCount : 0;
          return (
            <NavLink
              key={to}
              to={to}
              end={end}
              className={({ isActive }) =>
                cn(
                  "flex items-center gap-3 rounded-lg px-3 py-2.5 text-sm font-medium transition-colors",
                  isActive
                    ? "bg-primary text-primary-foreground"
                    : "text-muted-foreground hover:bg-accent hover:text-foreground"
                )
              }
            >
              {({ isActive }) => (
                <>
                  <Icon className="h-[18px] w-[18px] shrink-0" />
                  <span className="min-w-0 truncate">{to === "/cuenta" && conSesion && nombre ? nombre : label}</span>
                  {/* contador neutro: el rojo y el naranja son de los niveles */}
                  {badge > 0 ? (
                    <span
                      className={cn(
                        "ml-auto grid h-5 min-w-5 place-items-center rounded-full px-1.5 text-xs font-medium tabular-nums",
                        isActive ? "bg-background text-foreground" : "bg-foreground text-background"
                      )}
                    >
                      {badge}
                    </span>
                  ) : null}
                </>
              )}
            </NavLink>
          );
        })}
      </nav>

      {/* Pie: estado de los datos y contexto El Niño en palabras (datos reales). Con su propio límite
          de error: si falla, la navegación de arriba sigue. */}
      <div className="mt-auto min-h-0 overflow-y-auto overscroll-contain border-t border-border p-4">
        <ErrorBoundary nombre="el resumen de El Niño" fallback={(f) => <AvisoFallo {...f} nombre="el resumen de El Niño" compacto className="mb-3" />}>
          {/* el rótulo de la sección (components/Rotulo.jsx); el ícono va del color del texto */}
          <Rotulo
            as="p"
            icono={<IconoEstado className="mt-px h-4 w-4 shrink-0" aria-hidden="true" />}
            className={cn("mb-3 items-start tabular-nums", !lineaNeutra && "text-foreground")}
          >
            {linea.texto}
          </Rotulo>
          <div className="flex flex-col gap-2">
            {todoEnCamino ? (
              <EsqLista n={3} de={EsqContexto} />
            ) : (
              <>
                <Contexto
                  titulo={enfen ? `${enfen.quien} (ENFEN)` : "Sistema de alerta ENFEN"}
                  valor={enfen?.corto}
                  detalle={enfen?.fuente}
                  aviso={enfen?.atrasado ? "Puede haber un comunicado más nuevo." : null}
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
              </>
            )}
            <Button variant="outline" size="sm" className="w-full" onClick={onElNino}>
              <BarChart3 className="h-4 w-4" />
              Ver El Niño en gráficos
            </Button>
          </div>
        </ErrorBoundary>
        <p className="my-3 text-xs text-muted-foreground">
          Emergencias:{" "}
          <span className="font-medium text-foreground">
            <TelefonoCopiable numero="105" /> (Policía) · <TelefonoCopiable numero="116" /> (Bomberos)
          </span>
        </p>
        {conSesion ? (
          <Button asChild variant="outline" className="w-full">
            <Link to="/cuenta">
              <User className="h-4 w-4" />
              <span className="truncate">{nombre ?? "Mi cuenta"}</span>
            </Link>
          </Button>
        ) : (
          <Button asChild className="w-full" disabled={cargando}>
            <Link to="/cuenta">
              <LogIn className="h-4 w-4" />
              Iniciar sesión
            </Link>
          </Button>
        )}
        {/* Acceso a la página /app (descargar el APK de la app Android) */}
        <NavLink
          to="/app"
          className={({ isActive }) =>
            cn(
              "mt-2 flex w-full items-center justify-center gap-2 rounded-md px-3 py-1.5 text-sm font-medium transition-colors",
              isActive ? "bg-accent text-foreground" : "text-muted-foreground hover:bg-accent hover:text-foreground"
            )
          }
        >
          <Smartphone className="h-4 w-4" />
          Descargar la app
        </NavLink>
      </div>
    </aside>
  );
}
