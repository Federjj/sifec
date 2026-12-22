import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Clock } from "lucide-react";
import Seccion from "@/components/Seccion";
import { EsqBarras } from "@/components/Esqueleto";
import { ErrorCarga } from "@/components/EstadoCarga";
import { cn } from "@/lib/utils";
import { useContador } from "@/hooks/useContador";
import { cifra } from "@/lib/formato";
import { getLluvia24h, getLluviaAhora } from "@/lib/queries";
import { codDeEstacion, escalaBarras, estacionesCercanas, resumenSerie, serie24, textoKm } from "@/lib/serie24h";
import { deCuando, hhmmPeru, textoHace } from "@/lib/tiempo";
import { AGUA_HEX, NIVEL_HEX } from "@/map/palette";

// "Lluvia cerca de ti": una fila por cada una de las 3 estaciones automáticas de SENAMHI más cercanas,
// con la lluvia de la última hora en su barra y la marca de la referencia de SENAMHI de esa estación
// (lluvia_senamhi_actual); abajo, la serie de 24 barras (una por hora) de la más cercana
// (lectura_lluvia). Las horas sin dato son huecos, no ceros. Las dos consultas comparten la caché con el
// mapa y el panel (getLluviaAhora: la misma de 5 min de usePanorama), y se vuelven a pedir cuando el
// worker revisa la lluvia otra vez (cambia `hora`).
// Estados: consultando -> EsqBarras; no se pudo consultar -> ErrorCarga con Reintentar; no se pudo
// actualizar -> el aviso compacto y las barras de antes atenuadas; con datos -> las barras y, al pie,
// de cuándo es la lectura (resaltada si tiene más de 2 h o si el worker dejó de revisar la lluvia).
//   origen   [lat, lon] desde donde se mide (GPS o centro de la ciudad)   porGps  si es el GPS
//   ciudad   nombre de la ciudad (para decir "desde el centro de X")        depto  departamento
//   hora     p.lluviaActualizada (última revisión de la lluvia del worker): al cambiar, se vuelve a pedir
//   vieja    p.lluviaDesactualizada (más de 1,5 h sin revisar)
const LECTURA_VIEJA_H = 2; // SENAMHI publica cada hora y el worker revisa cada 30 min
const num = (v) => cifra(v, 1);

function FilaEstacion({ e, max }) {
  const f = e.pp_1h == null ? 0 : Math.max(e.pp_1h / max, e.pp_1h > 0 ? 0.02 : 0);
  // el valor medido desde el primer cuadro (sin contar desde 0); si llega otro, pasa al nuevo
  const mm = useContador(e.pp_1h ?? 0);
  const fRef = e.umbral_1h != null ? Math.min(1, e.umbral_1h / max) : null;
  // la hora en ámbar solo si pasó la referencia de 1 h; si pasó solo la de 6 h se dice cuánto llovió
  // en esas 6 h (antes un "0 mm" en ámbar con "Atentos a la lluvia" no se entendía)
  const pasa1 = e.pasa1 ?? e.pasa;
  const solo6 = e.pasa && !pasa1 && e.pp_6h != null;
  return (
    <li>
      <div className="flex items-baseline justify-between gap-3 text-sm leading-5">
        <span className="min-w-0 truncate">
          {e.corto} <span className="tz-num text-xs text-muted-foreground">{textoKm(e.km)}</span>
        </span>
        <span className={cn("tz-num shrink-0 font-medium", pasa1 && "text-tinta-aviso")}>{num(mm)} mm</span>
      </div>
      <div className="relative mt-1.5 h-2" aria-hidden="true">
        <div className="h-full overflow-hidden rounded-full bg-foreground/[0.07]">
          <div className="bl-barra h-full w-full" style={{ "--f": f, background: pasa1 ? NIVEL_HEX.aviso : AGUA_HEX.base }} />
        </div>
        {fRef != null && (
          <span
            className="absolute -bottom-0.5 -top-0.5 w-0.5 -translate-x-1/2 rounded-full bg-foreground ring-1 ring-card"
            style={{ left: `${fRef * 100}%` }}
            title={`Referencia de SENAMHI: ${num(e.umbral_1h)} mm en 1 h`}
          />
        )}
      </div>
      <p className="tz-num mt-1 text-xs text-muted-foreground">
        {e.pasa && <span className="font-medium text-tinta-aviso">Atentos a la lluvia. </span>}
        {solo6 && <>{num(e.pp_6h)}&nbsp;mm en 6&nbsp;h. </>}
        {e.umbral_1h != null && <>Referencia: {num(e.umbral_1h)} mm</>}
      </p>
    </li>
  );
}

function Serie({ serie, nombre }) {
  const r = resumenSerie(serie);
  const esc = escalaBarras(serie.map((b) => b.mm));
  if (!r.conDato) return null;
  const pico = r.pico ? ` (lo más intenso: lluvia ${r.pico.clase} a las ${hhmmPeru(r.pico.hora)})` : "";
  return (
    <div className="mt-5">
      <p className="text-sm leading-5">
        <span className="font-medium tabular-nums">
          En 24 h: {num(r.total)} mm en {nombre}
        </span>
        {r.total > 0 ? pico : " (no llovió)"}.
        {r.conDato < 24 && (
          <span className="text-muted-foreground">
            {" "}
            {24 - r.conDato} {24 - r.conDato === 1 ? "hora" : "horas"} sin dato.
          </span>
        )}
      </p>
      {/* 24 barras vacías no dicen más que "no llovió" */}
      {r.total > 0 && (
        <>
          <div className="mt-3 flex items-end gap-2">
            <ul className="flex h-14 flex-1 items-end gap-[2px] border-b border-foreground/15" aria-label={`Lluvia por hora en ${nombre}, últimas 24 horas`}>
              {serie.map((b) => (
                <li
                  key={b.hora.toISOString()}
                  className="relative h-full flex-1"
                  title={`${hhmmPeru(b.hora)}: ${b.mm == null ? "sin dato" : `${num(b.mm)} mm`}`}
                  aria-label={`${hhmmPeru(b.hora)}: ${b.mm == null ? "sin dato" : `${num(b.mm)} milímetros`}`}
                >
                  {b.mm == null ? (
                    <span className="absolute inset-0 rounded-t-[2px] bg-foreground/[0.04]" aria-hidden="true" />
                  ) : (
                    b.mm > 0 && (
                      <span className="bl-hora absolute inset-0 rounded-t-[2px] bg-agua" style={{ "--f": Math.max(esc.fraccion(b.mm), 0.05) }} aria-hidden="true" />
                    )
                  )}
                </li>
              ))}
            </ul>
            <span className="tz-num w-9 shrink-0 self-start text-xs text-muted-foreground" aria-hidden="true">
              {num(esc.max)} mm
            </span>
          </div>
          <div className="mr-11 mt-1 flex justify-between text-xs tabular-nums text-muted-foreground" aria-hidden="true">
            <span>Hace 24 h</span>
            <span>Hace 12 h</span>
            <span>Ahora</span>
          </div>
        </>
      )}
    </div>
  );
}

export default function BarrasLluvia({ origen, porGps, ciudad, depto, hora, vieja, className }) {
  const [ahora, setAhora] = useState({ datos: null, error: false });
  const [serie24h, setSerie24h] = useState({ depto: null, filas: [] });
  const vivo = useRef(true);
  useEffect(() => {
    vivo.current = true;
    return () => {
      vivo.current = false;
    };
  }, []);

  // la lluvia de la última hora (todo el país, caché de 5 min): un error no borra lo que ya se veía.
  // Devuelve la promesa, así "Reintentar" dice "Reintentando…" mientras tanto.
  const pedirAhora = useCallback(
    () =>
      getLluviaAhora().then(
        (d) => {
          if (vivo.current) setAhora({ datos: Array.isArray(d) ? d : [], error: false });
        },
        (e) => {
          console.error("lluvia ahora", e);
          if (vivo.current) setAhora((s) => ({ datos: s.datos, error: true }));
        }
      ),
    []
  );
  useEffect(() => {
    pedirAhora();
  }, [pedirAhora, hora]);

  // la serie de 24 h es del departamento: al cambiar de zona no se muestra la del anterior
  useEffect(() => {
    if (!depto) return undefined;
    let activo = true;
    getLluvia24h(depto)
      .then((f) => activo && setSerie24h({ depto, filas: f ?? [] }))
      .catch((e) => {
        console.error("lluvia 24 h", e);
        if (activo) setSerie24h((s) => (s.depto === depto ? s : { depto, filas: [] }));
      });
    return () => {
      activo = false;
    };
  }, [depto, hora]);
  const filas24 = serie24h.depto === depto ? serie24h.filas : [];

  const cercanas = useMemo(
    () => (origen && ahora.datos ? estacionesCercanas(ahora.datos, origen[0], origen[1], { n: 3 }) : []),
    [origen, ahora.datos]
  );
  const max = useMemo(() => {
    const vals = cercanas.flatMap((e) => [e.pp_1h, e.umbral_1h != null ? e.umbral_1h * 1.5 : null]);
    return Math.max(1, ...vals.filter((v) => v != null));
  }, [cercanas]);
  const masCercana = cercanas[0] ?? null;
  const serie = useMemo(() => {
    if (!masCercana || !filas24.length) return null;
    const cod = codDeEstacion(filas24, masCercana.nombre);
    return cod ? serie24(filas24, cod) : null;
  }, [filas24, masCercana]);

  // de cuándo es lo que se ve: la lectura más nueva de las estaciones mostradas
  const lecturaIso = useMemo(() => cercanas.map((e) => e.medido_en).filter(Boolean).sort().pop() ?? null, [cercanas]);
  const edadMs = lecturaIso ? Date.now() - Date.parse(lecturaIso) : null;
  const atrasada = lecturaIso != null && (Boolean(vieja) || (Number.isFinite(edadMs) && edadMs > LECTURA_VIEJA_H * 3_600_000));
  const cargando = Boolean(origen) && ahora.datos == null && !ahora.error;

  return (
    <Seccion
      titulo="Lluvia cerca de ti"
      detalle={!origen ? null : porGps || !ciudad ? "Última hora, estaciones de SENAMHI" : `Última hora, desde el centro de ${ciudad}`}
      className={className}
    >
      {!origen && <p className="text-sm text-muted-foreground">Elige tu ciudad o activa tu ubicación.</p>}
      {cargando && <EsqBarras />}
      {origen && ahora.error && (
        <ErrorCarga
          compacto
          onReintentar={pedirAhora}
          texto={
            ahora.datos
              ? `No se pudo actualizar la lluvia de las estaciones de SENAMHI${lecturaIso ? `: se muestran las lecturas ${deCuando(lecturaIso)}` : ""}.`
              : "No se pudo consultar la lluvia de las estaciones de SENAMHI. Revisa tu conexión."
          }
        />
      )}
      {origen && ahora.datos && cercanas.length === 0 && (
        <p className="text-sm text-muted-foreground">No hay estaciones de SENAMHI con lluvia de la última hora y referencia que SIFEC pueda revisar.</p>
      )}
      {cercanas.length > 0 && (
        <div className={cn("transition-opacity", ahora.error && "mt-3 opacity-60")}>
          {cercanas[0].lejos && (
            <p className="mb-3 text-sm text-muted-foreground">
              No hay estaciones de SENAMHI con lluvia de la última hora a menos de 30 km; la más cercana es {cercanas[0].corto}, a {textoKm(cercanas[0].km)}.
            </p>
          )}
          <ul className="space-y-3">
            {cercanas.map((e) => (
              <FilaEstacion key={e.nombre} e={e} max={max} />
            ))}
          </ul>
          {serie && <Serie serie={serie} nombre={masCercana.corto} />}
        </div>
      )}
      {lecturaIso && atrasada && (
        <p className="mt-3 flex items-start gap-1.5 text-xs font-medium text-foreground">
          <Clock className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          <span className="tabular-nums">
            Lecturas de SENAMHI {deCuando(lecturaIso)} ({textoHace(edadMs)}): la lluvia puede haber cambiado.
          </span>
        </p>
      )}
      {/* el pie va también mientras carga (su texto no depende de los datos): la tarjeta no crece al llegar */}
      {origen && (
        <p className="mt-3 text-xs text-muted-foreground">
          {lecturaIso && !atrasada && <span className="tabular-nums">Lecturas de SENAMHI {deCuando(lecturaIso)}. </span>}
          La marca es la referencia de SENAMHI para esa estación en 1 h: cambia por lugar y no es un aviso oficial.
        </p>
      )}
    </Seccion>
  );
}
