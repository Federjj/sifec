import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Clock, Droplets } from "lucide-react";
import { EsqBarras } from "@/components/Esqueleto";
import { ErrorCarga } from "@/components/EstadoCarga";
import { Rotulo } from "@/components/Rotulo";
import { cn } from "@/lib/utils";
import { useContador } from "@/hooks/useContador";
import { cifra } from "@/lib/formato";
import { getLluvia24h, getLluviaAhora } from "@/lib/queries";
import { codDeEstacion, escalaBarras, estacionesCercanas, resumenSerie, serie24, textoKm } from "@/lib/serie24h";
import { deCuando, hhmmPeru, textoHace } from "@/lib/tiempo";

// "Lluvia cerca de ti (SENAMHI)": arriba, una barra por cada una de las 3 estaciones automáticas
// más cercanas con la lluvia de la última hora frente a la referencia de SENAMHI de esa estación
// (lluvia_senamhi_actual); abajo, la serie de 24 barras (una por hora) de la más cercana
// (lectura_lluvia, hoy solo Cajamarca). Las horas sin dato son huecos, no ceros. Las dos consultas
// comparten la caché con el mapa y el panel (getLluviaAhora: la misma de 5 min de usePanorama), y
// se vuelven a pedir cuando el worker revisa la lluvia otra vez (cambia `hora`).
// Estados: consultando -> EsqBarras; no se pudo consultar -> ErrorCarga con Reintentar; no se pudo
// actualizar -> el aviso compacto y las barras de antes atenuadas; con datos -> las barras y, al pie,
// de cuándo es la lectura (resaltada si tiene más de 2 h o si el worker dejó de revisar la lluvia).
//   origen   [lat, lon] desde donde se mide (GPS o centro de la ciudad)   porGps  si es el GPS
//   ciudad   nombre de la ciudad (para decir "desde el centro de X")        depto  departamento
//   hora     p.lluviaActualizada (última revisión de la lluvia del worker): al cambiar, se vuelve a pedir
//   vieja    p.lluviaDesactualizada (más de 1,5 h sin revisar)
const AMBAR = "#EAB308"; // relleno del semáforo "aviso": la estación pasó la referencia
const AGUA = "#1C7ED6"; // lluvia (el azul agua de los gráficos; 4:1 sobre blanco)
const SIN_LLUVIA = "hsl(var(--border))";
const LECTURA_VIEJA_H = 2; // SENAMHI publica cada hora y el worker revisa cada 30 min
const num = (v) => cifra(v, 1);

function BarraHora({ e, i, max }) {
  const f = e.pp_1h == null ? 0 : Math.max(e.pp_1h / max, e.pp_1h > 0 ? 0.03 : 0);
  // el valor medido desde el primer cuadro (sin contar desde 0); si llega otro, pasa al nuevo
  const mm = useContador(e.pp_1h ?? 0);
  const fRef = e.umbral_1h != null ? Math.min(1, e.umbral_1h / max) : null;
  // la hora en ámbar solo si pasó la referencia de 1 h; si pasó solo la de 6 h se dice cuánto llovió
  // en esas 6 h (antes un "0 mm" en ámbar con "Atentos a la lluvia" no se entendía)
  const pasa1 = e.pasa1 ?? e.pasa;
  const solo6 = e.pasa && !pasa1 && e.pp_6h != null;
  return (
    <li className="flex min-w-0 flex-col items-center text-center">
      <span className={cn("tz-num text-sm font-semibold", pasa1 && "text-tinta-aviso")}>{num(mm)} mm</span>
      <div className="relative mt-1 h-20 w-10 rounded-md bg-muted/70" aria-hidden="true">
        <div className="bl-barra absolute inset-x-1 bottom-0 rounded-t-sm" style={{ "--f": f, "--i": i, height: "100%", background: pasa1 ? AMBAR : AGUA }} />
        {fRef != null && (
          <div className="bl-ref absolute inset-x-0 text-foreground" style={{ bottom: `${fRef * 100}%` }} title={`Referencia de SENAMHI: ${num(e.umbral_1h)} mm en 1 h`} />
        )}
      </div>
      <span className="mt-1 line-clamp-2 text-xs font-medium leading-tight">{e.corto}</span>
      <span className="tz-num text-xs text-muted-foreground">
        {textoKm(e.km)}
        {e.umbral_1h != null && <> · ref. {num(e.umbral_1h)} mm</>}
      </span>
      {e.pasa && <span className="text-xs font-semibold text-tinta-aviso">Atentos a la lluvia</span>}
      {solo6 && <span className="tz-num text-xs text-muted-foreground">{num(e.pp_6h)}&nbsp;mm en 6&nbsp;h</span>}
    </li>
  );
}

function Serie({ serie, nombre }) {
  const r = resumenSerie(serie);
  const esc = escalaBarras(serie.map((b) => b.mm));
  if (!r.conDato) return null;
  const pico = r.pico ? ` (lo más intenso: lluvia ${r.pico.clase} a las ${hhmmPeru(r.pico.hora)})` : "";
  return (
    <div className="mt-3">
      <p className="text-sm leading-snug">
        <span className="font-semibold tabular-nums">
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
      <ul className="mt-2 flex h-12 items-end gap-px" aria-label={`Lluvia por hora en ${nombre}, últimas 24 horas`}>
        {serie.map((b, i) => (
          <li
            key={b.hora.toISOString()}
            className="relative flex-1"
            style={{ height: "100%" }}
            title={`${hhmmPeru(b.hora)}: ${b.mm == null ? "sin dato" : `${num(b.mm)} mm`}`}
            aria-label={`${hhmmPeru(b.hora)}: ${b.mm == null ? "sin dato" : `${num(b.mm)} milímetros`}`}
          >
            {b.mm == null ? (
              <span className="absolute inset-x-0 bottom-0 h-full border-b border-dashed border-border" aria-hidden="true" />
            ) : (
              <span
                className="bl-barra absolute inset-x-0 bottom-0 rounded-t-[2px]"
                style={{ "--f": Math.max(esc.fraccion(b.mm), b.mm > 0 ? 0.06 : 0.02), "--i": i, height: "100%", background: b.mm > 0 ? AGUA : SIN_LLUVIA }}
                aria-hidden="true"
              />
            )}
          </li>
        ))}
      </ul>
      <div className="mt-1 flex justify-between text-xs text-muted-foreground" aria-hidden="true">
        <span>hace 24 h</span>
        <span>hace 12 h</span>
        <span>ahora</span>
      </div>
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
    <section className={cn("px-4 pt-3", className)} aria-label="Lluvia cerca de ti">
      <div className="flex flex-wrap items-baseline justify-between gap-x-3">
        <Rotulo icono={Droplets}>Lluvia cerca de ti (SENAMHI)</Rotulo>
        {!porGps && ciudad && <span className="text-xs text-muted-foreground">desde el centro de {ciudad}</span>}
      </div>
      {!origen && <p className="mt-1 text-sm text-muted-foreground">Elige tu ciudad o activa tu ubicación.</p>}
      {cargando && <EsqBarras />}
      {origen && ahora.error && (
        <ErrorCarga
          compacto
          className="mt-2"
          onReintentar={pedirAhora}
          texto={
            ahora.datos
              ? `No se pudo actualizar la lluvia de las estaciones de SENAMHI${lecturaIso ? `: se muestran las lecturas ${deCuando(lecturaIso)}` : ""}.`
              : "No se pudo consultar la lluvia de las estaciones de SENAMHI. Revisa tu conexión."
          }
        />
      )}
      {origen && ahora.datos && cercanas.length === 0 && (
        <p className="mt-1 text-sm text-muted-foreground">No hay estaciones de SENAMHI con lluvia de la última hora y referencia que SIFEC pueda revisar.</p>
      )}
      {cercanas.length > 0 && (
        <div className={cn("transition-opacity motion-reduce:transition-none", ahora.error && "opacity-60")}>
          {cercanas[0].lejos && (
            <p className="mt-1 text-sm text-muted-foreground">
              No hay estaciones de SENAMHI con lluvia de la última hora a menos de 30 km; la más cercana es {cercanas[0].corto}, a {textoKm(cercanas[0].km)}.
            </p>
          )}
          <ul className={cn("mt-2 grid gap-2", cercanas.length === 1 ? "grid-cols-1" : cercanas.length === 2 ? "grid-cols-2" : "grid-cols-3")}>
            {cercanas.map((e, i) => (
              <BarraHora key={e.nombre} e={e} i={i} max={max} />
            ))}
          </ul>
          {serie && <Serie serie={serie} nombre={masCercana.corto} />}
        </div>
      )}
      {lecturaIso && atrasada && (
        <p className="mt-2 flex items-start gap-1 text-xs font-medium leading-snug text-foreground">
          <Clock className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          <span className="tabular-nums">
            Lecturas de SENAMHI {deCuando(lecturaIso)} ({textoHace(edadMs)}): la lluvia puede haber cambiado.
          </span>
        </p>
      )}
      {/* el pie va también mientras carga (su texto no depende de los datos): la tarjeta no crece al llegar */}
      {origen && (
        <p className="mt-2 text-xs leading-snug text-muted-foreground">
          {lecturaIso && !atrasada && <span className="tabular-nums">Lecturas de SENAMHI {deCuando(lecturaIso)} · </span>}
          La referencia cambia por lugar; no es un aviso oficial. La línea punteada es la referencia de SENAMHI de cada estación en 1 h.
        </p>
      )}
    </section>
  );
}
