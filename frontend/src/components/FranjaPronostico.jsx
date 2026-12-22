import { useContext, useState } from "react";
import { Clock } from "lucide-react";
import { cn } from "@/lib/utils";
import Glifo from "@/components/Glifo";
import Seccion from "@/components/Seccion";
import { EsqFranja, EsqLinea } from "@/components/Esqueleto";
import { ErrorCarga } from "@/components/EstadoCarga";
import { ContextoApp } from "@/components/ContextoApp";
import { km as textoKm } from "@/lib/formato";
import { aspecto, emitidoTexto, notaAtrasoDe } from "@/lib/pronostico";

// Franja de 3 días del panel de estado: el pronóstico oficial de SENAMHI para tu localidad (la
// de la ciudad elegida o la más cercana a tu GPS), con su ícono, una frase corta y las
// temperaturas. Tocar un día muestra el texto de SENAMHI tal cual. `pron` viene de
// hooks/usePronosticoLocal; `fechaMapa` es el día elegido en el mapa (se marca con un punto).
// Estados: consultando -> EsqFranja; no se pudo consultar -> ErrorCarga con Reintentar; no se pudo
// actualizar -> lo que ya se tenía y el aviso compacto; atrasado -> la nota de atraso (lib/pronostico.js
// notaAtrasoDe, con la salud del lector de SIFEC de usePanorama: si falló, dice desde cuándo y no culpa
// a SENAMHI; con una falla menor, no explica el atraso).
// Tres columnas sin cajas: el color lo pone el glifo, y si SENAMHI escribe "tendencia a" la frase dice
// "Puede llover" (es posible, no seguro).

const PIE =
  "Ícono y resumen de SIFEC, basados en SENAMHI. Es el pronóstico para la localidad, no para todo el departamento. " +
  "Toca un día para leer el texto de SENAMHI.";

function Temps({ fila, className }) {
  if (fila.tmax == null && fila.tmin == null) return <span className={className}>–</span>;
  return (
    <span className={cn("tabular-nums", className)}>
      <span className="font-medium text-foreground">{fila.tmax != null ? `${fila.tmax}°` : "–"}</span>{" "}
      <span className="text-muted-foreground">{fila.tmin != null ? `${fila.tmin}°` : "–"}</span>
    </span>
  );
}

const DIA = "flex h-full w-full flex-col items-center rounded-lg px-1.5 py-2.5 text-center";

function Dia({ d, abierto, elegido, onToggle }) {
  const cabecera = (
    <>
      <span className="text-[13px] font-medium leading-5">{d.etiqueta}</span>
      <span className="text-xs text-muted-foreground">{d.fechaCorta}</span>
    </>
  );
  if (!d.fila) {
    return (
      <div className={DIA}>
        {cabecera}
        <span className="my-2 grid h-8 w-8 place-items-center text-muted-foreground" aria-hidden="true">
          –
        </span>
        <span className="text-xs text-muted-foreground">Sin pronóstico para este día</span>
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
      className={cn(DIA, "transition-colors duration-rapida hover:bg-foreground/[0.04]", abierto && "bg-foreground/[0.06]")}
    >
      {cabecera}
      <Glifo nombre={a.glifo} className="my-2 h-8 w-8" />
      <span className="line-clamp-2 text-[13px] leading-[18px]">{a.corto}</span>
      {a.extra && <span className="text-xs text-muted-foreground">{a.extra}</span>}
      <Temps fila={d.fila} className="mt-auto pt-1.5 text-sm" />
      {/* el día que se ve en el mapa */}
      <span className={cn("mt-1.5 h-1 w-1 rounded-full", elegido ? "bg-primary" : "bg-transparent")} title={elegido ? "El día que se ve en el mapa" : undefined} />
    </button>
  );
}

export default function FranjaPronostico({ pron, fechaMapa }) {
  const [abierto, setAbierto] = useState(null);
  // latido 'pronostico' (p.salud de usePanorama); fuera de la app, la nota que ya trae `pron`
  const salud = useContext(ContextoApp)?.p?.salud ?? null;
  if (!pron || pron.estado === "sin_servicio") return null;
  const notaAtraso = notaAtrasoDe(pron, salud);
  const { estado, localidad, dias = [], emision } = pron;
  const conDatos = estado === "ok" || estado === "cercana";
  const distancia = localidad?.km != null && Number.isFinite(localidad.km) ? textoKm(localidad.km * 1000) : null;
  const diaAbierto = dias.find((d) => d.fecha === abierto && d.fila);

  return (
    <Seccion
      titulo="Próximos días"
      detalle={
        estado === "cargando" ? (
          <EsqLinea className="w-48" />
        ) : conDatos ? (
          <>
            Pronóstico de SENAMHI{localidad?.nombre ? ` para ${localidad.nombre}` : ""}
            {emision ? `, ${emitidoTexto(emision).toLowerCase()}` : ""}
          </>
        ) : (
          "Pronóstico de SENAMHI"
        )
      }
      aria-label="Pronóstico de SENAMHI"
    >
      {/* con GPS, la localidad del pronóstico puede no ser la tuya: se nombra y se dice a cuánto está */}
      {conDatos && (pron.otraLocalidad || estado === "cercana") && localidad?.nombre && (
        <p className="mb-2 text-xs text-muted-foreground">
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
          <p className="mt-2 text-xs text-muted-foreground">{PIE}</p>
        </>
      )}
      {estado === "error" && <ErrorCarga compacto texto="No se pudo consultar el pronóstico. Revisa tu conexión." onReintentar={pron.reintentar} />}
      {estado === "sin_datos" && (
        <p className="text-sm text-muted-foreground">El pronóstico de SENAMHI para {localidad?.nombre || "tu localidad"} no está disponible ahora.</p>
      )}
      {estado === "lejos" && (
        <p className="text-sm text-muted-foreground">
          SENAMHI no publica pronóstico por localidad cerca de aquí (la más cercana es {localidad?.nombre}
          {distancia ? `, a ${distancia}` : ""}). Revisa los avisos del mapa.
        </p>
      )}
      {(estado === "sin_datos" || estado === "lejos") && notaAtraso && <Atraso texto={notaAtraso} />}

      {conDatos && (
        <>
          {pron.errorRefresco && (
            <ErrorCarga
              compacto
              className="mb-2"
              texto={`No se pudo actualizar el pronóstico. Se muestra el último que llegó${emision ? ` (${emitidoTexto(emision).toLowerCase()})` : ""}.`}
              onReintentar={pron.reintentar}
            />
          )}
          <div className="-mx-1.5 grid grid-cols-3 gap-1">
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
            <p className="mt-2 rounded-lg bg-muted px-3 py-2 text-[13px] leading-5">
              <span className="font-medium">{diaAbierto.etiqueta}:</span> SENAMHI dice: «{diaAbierto.fila.texto}»
            </p>
          )}
          {notaAtraso && <Atraso texto={notaAtraso} />}
          <p className="mt-2 text-xs text-muted-foreground">
            {PIE}
            {localidad?.url && (
              <>
                {" "}
                <a href={localidad.url} target="_blank" rel="noopener noreferrer" className="enlace whitespace-nowrap">
                  Ver en SENAMHI
                </a>
              </>
            )}
          </p>
        </>
      )}
    </Seccion>
  );
}

function Atraso({ texto }) {
  return (
    <p className="mt-2 flex items-start gap-1.5 text-xs font-medium text-foreground">
      <Clock className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
      <span>{texto}</span>
    </p>
  );
}
