import { useState } from "react";
import { Clock } from "lucide-react";
import { cn } from "@/lib/utils";
import Glifo from "@/components/Glifo";
import { EsqFranja, EsqLinea } from "@/components/Esqueleto";
import { ErrorCarga } from "@/components/EstadoCarga";
import { Rotulo } from "@/components/Rotulo";
import { km as textoKm } from "@/lib/formato";
import { aspecto, emitidoTexto } from "@/lib/pronostico";
import { DIAS_CORTOS, diaSemana } from "@/lib/tiempo";

// Franja de 3 días del panel de estado: el pronóstico oficial de SENAMHI para tu localidad (la
// de la ciudad elegida o la más cercana a tu GPS), con su ícono, una frase corta y las
// temperaturas. Tocar un día muestra el texto de SENAMHI tal cual. `pron` viene de
// hooks/usePronosticoLocal; `fechaMapa` es el día elegido en el mapa (se marca con el borde oscuro).
// Estados: consultando -> EsqFranja; no se pudo consultar -> ErrorCarga con Reintentar; no se pudo
// actualizar -> lo que ya se tenía y el aviso compacto; atrasado -> la nota de atraso (notaAtraso:
// no culpa a SENAMHI si el que falló es el lector de SIFEC).
// Las tarjetas son neutras (el color lo pone el glifo); borde punteado = SENAMHI escribe "tendencia
// a": es posible, no seguro.

const PIE =
  "Ícono y resumen de SIFEC, basados en SENAMHI. Es el pronóstico para la localidad, no para todo el departamento. " +
  "Toca un día para leer el texto de SENAMHI.";

function Temps({ fila, className }) {
  if (fila.tmax == null && fila.tmin == null) return <span className={className}>–</span>;
  return (
    <span className={cn("tabular-nums", className)}>
      <span className="font-semibold text-foreground">{fila.tmax != null ? `${fila.tmax}°` : "–"}</span>{" "}
      <span className="text-muted-foreground">{fila.tmin != null ? `${fila.tmin}°` : "–"}</span>
    </span>
  );
}

function Dia({ d, abierto, elegido, onToggle }) {
  if (!d.fila) {
    return (
      <div className="flex h-full flex-col items-center rounded-xl border border-dashed border-border p-2 text-center sm:p-3">
        <div className="text-xs font-semibold">{d.etiqueta}</div>
        <div className="text-xs text-muted-foreground">{d.fechaCorta}</div>
        <div className="my-1 grid h-9 w-9 place-items-center text-lg font-semibold text-muted-foreground sm:h-11 sm:w-11">?</div>
        <div className="text-xs leading-tight text-muted-foreground">Sin pronóstico para este día</div>
      </div>
    );
  }
  const a = aspecto(d.fila);
  return (
    <button
      type="button"
      onClick={onToggle}
      aria-expanded={abierto}
      aria-current={elegido ? "date" : undefined}
      className={cn(
        "flex h-full flex-col items-center rounded-xl border bg-card p-2 text-center transition-colors hover:bg-accent motion-reduce:transition-none sm:p-3",
        elegido ? "border-foreground" : "border-border",
        a.posible && "border-dashed",
        abierto && "bg-accent"
      )}
    >
      <span className="text-xs font-semibold">{d.etiqueta}</span>
      <span className="text-xs text-muted-foreground">{d.fechaCorta}</span>
      <Glifo nombre={a.glifo} className="mx-auto my-1 h-9 w-9 sm:h-11 sm:w-11" />
      <span className="line-clamp-2 text-xs font-medium leading-tight sm:text-sm">{a.corto}</span>
      {a.extra && <span className="text-xs text-muted-foreground">{a.extra}</span>}
      <Temps fila={d.fila} className="mt-auto pt-1 text-sm" />
    </button>
  );
}

export default function FranjaPronostico({ pron, fechaMapa }) {
  const [abierto, setAbierto] = useState(null);
  if (!pron || pron.estado === "sin_servicio") return null;
  const { estado, localidad, dias = [], emision } = pron;
  const conDatos = estado === "ok" || estado === "cercana";
  const distancia = localidad?.km != null && Number.isFinite(localidad.km) ? textoKm(localidad.km * 1000) : null;
  const diaAbierto = dias.find((d) => d.fecha === abierto && d.fila);

  return (
    <section className="px-4 pt-3" aria-label="Pronóstico de SENAMHI">
      <div className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1">
        <Rotulo as="h3">
          Pronóstico de SENAMHI{conDatos && localidad?.nombre ? ` · ${localidad.nombre}` : ""}
        </Rotulo>
        {/* mientras carga, el lugar de "Emitido… · Ver en SENAMHI": en el celular va en su propia fila */}
        {estado === "cargando" && <EsqLinea className="w-40 basis-full text-xs sm:basis-auto" />}
        {conDatos && (
          <p className="text-xs text-muted-foreground">
            {emitidoTexto(emision)}
            {localidad?.url && (
              <>
                {" · "}
                <a href={localidad.url} target="_blank" rel="noopener noreferrer" className="underline underline-offset-2 hover:text-foreground">
                  Ver en SENAMHI
                </a>
              </>
            )}
          </p>
        )}
      </div>

      {/* con GPS, la localidad del pronóstico puede no ser la tuya: se nombra y se dice a cuánto está */}
      {conDatos && (pron.otraLocalidad || estado === "cercana") && localidad?.nombre && (
        <p className="mt-1 text-xs text-muted-foreground">
          <span className="tabular-nums">
            Pronóstico de {localidad.nombre}
            {distancia ? `, a ${distancia} de tu ubicación` : ""}
          </span>
          {estado === "cercana" ? ": es la localidad con pronóstico más cercana y en tu zona el tiempo puede ser distinto." : "."}
        </p>
      )}

      {/* mientras carga, el pie ya va (no depende de los datos): la tarjeta no crece al llegar */}
      {estado === "cargando" && (
        <>
          <EsqFranja />
          <p className="mt-2 text-xs leading-snug text-muted-foreground">{PIE}</p>
        </>
      )}
      {estado === "error" && (
        <ErrorCarga compacto className="mt-2" texto="No se pudo consultar el pronóstico. Revisa tu conexión." onReintentar={pron.reintentar} />
      )}
      {estado === "sin_datos" && (
        <p className="mt-1 text-sm text-muted-foreground">
          El pronóstico de SENAMHI para {localidad?.nombre || "tu localidad"} no está disponible ahora.
        </p>
      )}
      {estado === "lejos" && (
        <p className="mt-1 text-sm text-muted-foreground">
          SENAMHI no publica pronóstico por localidad cerca de aquí (la más cercana es {localidad?.nombre}
          {distancia ? `, a ${distancia}` : ""}). Revisa los avisos del mapa.
        </p>
      )}
      {(estado === "sin_datos" || estado === "lejos") && pron.notaAtraso && (
        <p className="mt-1 flex items-start gap-1 text-xs font-medium leading-snug text-foreground">
          <Clock className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          <span>{pron.notaAtraso}</span>
        </p>
      )}

      {conDatos && (
        <>
          {pron.errorRefresco && (
            <ErrorCarga
              compacto
              className="mt-2"
              texto={`No se pudo actualizar el pronóstico. Se muestra el último que llegó${emision ? ` (${emitidoTexto(emision).toLowerCase()})` : ""}.`}
              onReintentar={pron.reintentar}
            />
          )}
          <div className="mt-2 grid grid-cols-3 gap-2">
            {dias.map((d) => (
              <Dia
                key={d.fecha}
                d={d}
                elegido={d.fecha === fechaMapa}
                abierto={abierto === d.fecha}
                onToggle={() => setAbierto((x) => (x === d.fecha ? null : d.fecha))}
              />
            ))}
          </div>
          {diaAbierto && (
            <p className="mt-2 text-xs text-muted-foreground">
              <span className="font-medium text-foreground">{diaAbierto.etiqueta}:</span> SENAMHI dice: «{diaAbierto.fila.texto}»
            </p>
          )}
          {pron.notaAtraso && (
            <p className="mt-2 flex items-start gap-1 text-xs font-medium leading-snug text-foreground">
              <Clock className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
              <span>{pron.notaAtraso}</span>
            </p>
          )}
          <p className="mt-2 text-xs leading-snug text-muted-foreground">{PIE}</p>
        </>
      )}
    </section>
  );
}

// Versión corta, con el panel plegado: "Hoy [glifo] 21°/10° · Mañana [glifo] 22°/9°" (y pasado desde sm).
export function FranjaMini({ pron }) {
  if (!pron || (pron.estado !== "ok" && pron.estado !== "cercana")) return null;
  const dias = pron.dias.filter((d) => d.fila);
  if (!dias.length) return null;
  return (
    <div className="mt-1 flex flex-wrap items-center gap-x-2 text-xs text-muted-foreground">
      {pron.dias.map((d, i) => {
        if (!d.fila) return null;
        const etiqueta = i === 2 ? DIAS_CORTOS[diaSemana(d.fecha)].replace(/^./, (c) => c.toUpperCase()) : d.etiqueta;
        return (
          <span key={d.fecha} className={cn("inline-flex items-center gap-1", i === 2 && "hidden sm:inline-flex")}>
            {i > 0 && <span aria-hidden="true">·</span>}
            <span className="font-medium text-foreground">{etiqueta}</span>
            <Glifo nombre={aspecto(d.fila).glifo} className="h-4 w-4" />
            <span className="tabular-nums">
              {d.fila.tmax ?? "–"}°/{d.fila.tmin ?? "–"}°
            </span>
          </span>
        );
      })}
    </div>
  );
}
