import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Link } from "react-router-dom";
import { Plus, RefreshCw } from "lucide-react";
import PanelPagina from "@/components/PanelPagina";
import TarjetaReporte from "@/components/TarjetaReporte";
import { EntraPara, ErrorCarga, Vacio } from "@/components/EstadoCarga";
import { EsqLista, EsqReporte } from "@/components/Esqueleto";
import { Button } from "@/components/ui/button";
import { useApp } from "@/components/ContextoApp";
import { useSesion } from "@/hooks/useSesion";
import { useRecargaViva } from "@/hooks/useRecargaViva";
import { getMisVotos, getReportesComunidad } from "@/lib/queries";
import { aLoSumo } from "@/lib/redTope";
import { ordenarReportes } from "@/lib/comunidad";
import { cn } from "@/lib/utils";

const CADA_MS = 2 * 60_000;
// al volver a la pestaña (o al volver la red) se recarga si la última carga tiene más de 1 min
const MIN_ENTRE_CARGAS_MS = 60_000;

// Reportes ciudadanos vigentes (la BD solo entrega los de las últimas 12 h), ordenados por
// confianza y cercanía a la persona (su GPS o la ciudad elegida). Se refresca cada 2 min solo con la
// pestaña a la vista (hooks/useRecargaViva.js); una respuesta vieja nunca pisa a una nueva.
export default function Comunidad() {
  const { origen, ciudad, porGps, irAlMapa } = useApp();
  const { conSesion, cargando: cargandoSesion } = useSesion();
  const [estado, setEstado] = useState({ reportes: null, error: false, cargando: true });
  const [misVotos, setMisVotos] = useState({});
  const pos = useMemo(() => (origen ? { lat: origen[0], lon: origen[1] } : { lat: ciudad.lat, lon: ciudad.lon }), [origen, ciudad]);

  const turno = useRef(0);
  const cargar = useCallback(
    async (fresco = false) => {
      const t = ++turno.current;
      setEstado((s) => ({ ...s, cargando: true }));
      try {
        const reportes = await getReportesComunidad({ fresco });
        if (t !== turno.current) return;
        setEstado({ reportes, error: false, cargando: false });
        if (conSesion) {
          // si los votos no llegan se quedan los de antes (no se borran los botones marcados)
          const votos = await getMisVotos(reportes.map((r) => r.id)).catch(() => null);
          if (votos && t === turno.current) setMisVotos(votos);
        }
      } catch (e) {
        console.error("comunidad", e);
        if (t === turno.current) setEstado((s) => ({ reportes: s.reportes, error: true, cargando: false }));
      }
    },
    [conSesion]
  );
  useEffect(() => {
    cargar();
  }, [cargar]);
  useEffect(
    () => () => {
      turno.current += 1;
    },
    []
  );
  const marcar = useRecargaViva(() => cargar(true), { cadaMs: CADA_MS, minMs: MIN_ENTRE_CARGAS_MS });
  const actualizar = () => {
    marcar();
    return cargar(true);
  };

  const lista = useMemo(() => ordenarReportes(estado.reportes ?? [], pos), [estado.reportes, pos]);
  const alCambiar = (nuevo, voto) => {
    setEstado((s) => ({ ...s, reportes: s.reportes?.map((r) => (r.id === nuevo.id ? { ...r, ...nuevo } : r)) ?? null }));
    setMisVotos((v) => ({ ...v, [nuevo.id]: voto }));
  };
  // sin sesión, la acción principal de la pantalla es entrar (el botón de EntraPara): reportar queda al
  // lado, sin el azul (una sola acción principal por pantalla)
  const sinSesion = !cargandoSesion && !conSesion;
  // la lista entra con un fundido solo si antes se vio su esqueleto (lo que ya estaba en la caché aparece
  // sin más), como ContenidoConEstado
  const conEsqueleto = estado.reportes == null && !estado.error;
  const vioEsqueleto = useRef(false);
  useEffect(() => {
    if (conEsqueleto) vioEsqueleto.current = true;
  }, [conEsqueleto]);

  return (
    <PanelPagina
      titulo="Comunidad"
      subtitulo="Reportes de vecinos, validados por la misma comunidad con sus votos. Duran 12 horas."
      disclaimer
      acciones={
        <Button
          variant="ghost"
          size="icon"
          className="h-10 w-10 shrink-0 text-muted-foreground hover:text-foreground aria-disabled:cursor-wait sm:h-9 sm:w-9"
          onClick={() => !estado.cargando && actualizar()}
          aria-label={estado.cargando ? "Actualizando la lista" : "Actualizar la lista"}
          aria-disabled={estado.cargando || undefined}
          aria-busy={estado.cargando || undefined}
          title="Actualizar la lista"
        >
          <RefreshCw className={cn(estado.cargando && "animate-spin motion-reduce:animate-none")} aria-hidden="true" />
        </Button>
      }
    >
      <Button asChild variant={sinSesion ? "outline" : "default"} className="h-10 w-full">
        <Link to="/comunidad/nuevo">
          <Plus aria-hidden="true" />
          Reportar incidente
        </Link>
      </Button>
      {sinSesion && <EntraPara que="reportar, votar y comentar" compacto className="mt-3" />}
      <p className="mt-4 text-[13px] leading-5 text-muted-foreground">
        {porGps ? "Distancias desde tu ubicación." : `Distancias desde ${ciudad.name} (la ciudad elegida).`} Primero los reportes con más apoyo de la comunidad y más cercanos.
      </p>

      <div className="mt-3">
        {conEsqueleto && <EsqLista n={3} de={EsqReporte} />}
        {estado.error && (
          <ErrorCarga
            texto={estado.reportes ? "No se pudo actualizar la lista: se muestra la última que llegó." : "No se pudieron cargar los reportes."}
            onReintentar={() => aLoSumo(actualizar())}
            compacto={Boolean(estado.reportes)}
            className={cn(estado.reportes && "mb-2")}
          />
        )}
        {/* "no hay reportes" solo con la lista leída y sin error: nunca junto al aviso de que falló */}
        {estado.reportes != null && !estado.error && lista.length === 0 && (
          <Vacio titulo="No hay reportes vigentes ahora" texto="Cada reporte dura 12 horas. Si ves algo en tu zona, repórtalo desde donde estás." />
        )}
        {lista.length > 0 && (
          <div className={cn("space-y-2", vioEsqueleto.current && "esq-entra")}>
            {lista.map((r) => (
              <TarjetaReporte key={r.id} r={r} miVoto={misVotos[r.id] ?? null} onCambio={alCambiar} onVerMapa={(x) => irAlMapa({ lat: x.lat, lon: x.lon, zoom: 16 })} />
            ))}
          </div>
        )}
      </div>
    </PanelPagina>
  );
}
