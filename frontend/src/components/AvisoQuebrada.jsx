import { Clock, Info, Mountain } from "lucide-react";
import Seccion from "@/components/Seccion";
import { ContenidoConEstado, EsqLinea, EsqTarjeta } from "@/components/Esqueleto";
import { ErrorCarga } from "@/components/EstadoCarga";
import { cn } from "@/lib/utils";
import { SIN_LECTURA_QUEBRADA, TITULO_QUEBRADA, textoQuebrada } from "@/lib/quebrada";
import { ATRIBUCION_SENAMHI } from "@/map/senamhi";

// El aviso oficial de SENAMHI de posibles huaicos (activación de quebradas) en "Tu zona" (PanelZona), con
// los datos de hooks/useQuebrada.js y los textos de lib/quebrada.js. Va aparte del nivel de la zona: no
// cambia el semáforo ni entra en "Por qué este nivel". PanelZona lo pone en dos lugares y cada uno dibuja
// solo lo suyo:
//   posicion="arriba"  dentro de una zona o a 1 km o menos: justo después de la tarjeta del nivel (en
//                      alerta o emergencia, después de "A dónde acudir"), con el color del aviso solo en
//                      el ícono y en el borde (el texto, en el color de siempre),
//                      qué hacer, el distrito de la zona y que no cambia el nivel de tu zona
//   posicion="abajo"   lo demás, después de "Próximos días": zonas a más de 1 km, aviso sin zonas, todavía
//                      no sale o no se pudo leer, en gris (nunca verde ni "sin peligro"). Mientras se
//                      consulta por primera vez, su esqueleto (EsqQuebrada); si la consulta falla en este
//                      equipo, "No pudimos leer el aviso de huaicos de SENAMHI." con Reintentar, en gris
// Con datos del aviso van su número, de cuándo a cuándo rige, cuándo se leyó (con más de 90 min, resaltado y
// con su edad) y la leyenda literal de SENAMHI. Si la función no existe en la BD (q.oculto), nada.
//   q        lo que devuelve useQuebrada
//   porGps   el punto es tu ubicación; si no, el centro de `ciudad` (y los textos lo dicen)

// El bloque de abajo mientras carga, con el alto del caso más común (zonas, ninguna a 1 km o menos): la
// frase (14/20, cuatro líneas en la columna y en el celular) y el pie (12/16: los datos del aviso y la
// leyenda). El título de la sección va real.
export function EsqQuebrada({ etiqueta = EsqQuebrada.etiqueta, className }) {
  return (
    <EsqTarjeta etiqueta={etiqueta} className={className}>
      <div className="text-sm leading-5">
        <EsqLinea />
        <EsqLinea ancho="85%" />
        <EsqLinea />
        <EsqLinea ancho="35%" />
      </div>
      <div className="mt-2 text-xs">
        <EsqLinea />
        <EsqLinea ancho="70%" />
      </div>
      <div className="mt-1 text-xs">
        <EsqLinea />
        <EsqLinea ancho="85%" />
        <EsqLinea ancho="35%" />
      </div>
    </EsqTarjeta>
  );
}
EsqQuebrada.etiqueta = "Consultando el aviso de huaicos de SENAMHI…";

// Número y vigencia del aviso, cuándo se leyó y la leyenda de SENAMHI. Una lectura de más de 90 min va
// con el reloj y en el color del texto, como las demás horas atrasadas del panel, y el texto dice su edad
// ("Leído a las 03:14 (hace 1 h 31 min)."; lib/quebrada.js): no queda solo en el estilo.
function Pie({ t }) {
  const lecturaAlDia = t.lectura && !t.lecturaVieja ? t.lectura : null;
  if (!t.datos && !t.lectura) return null;
  return (
    <div className="mt-2 space-y-1 text-xs text-muted-foreground">
      {(t.datos || lecturaAlDia) && <p className="tabular-nums">{[t.datos, lecturaAlDia].filter(Boolean).join(" ")}</p>}
      {t.lectura && t.lecturaVieja && (
        <p className="flex items-start gap-1.5 font-medium text-foreground">
          <Clock className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          <span className="tabular-nums">{t.lectura}</span>
        </p>
      )}
      {t.conFuente && <p>{ATRIBUCION_SENAMHI}</p>}
    </div>
  );
}

function Destacado({ t, recargando, className }) {
  return (
    <section aria-label={TITULO_QUEBRADA} className={cn("border-t border-border py-5", `tz-${t.tono}`, className)}>
      <div
        aria-busy={recargando || undefined}
        className={cn("pl-3 transition-opacity motion-reduce:transition-none", recargando && "opacity-60")}
        style={{ borderLeft: "3px solid var(--nv)" }}
      >
        <h3 className="flex items-center gap-2 text-sm font-semibold leading-5">
          <Mountain className="tz-tinta h-4 w-4 shrink-0" aria-hidden="true" />
          {TITULO_QUEBRADA}
        </h3>
        <p className="mt-2 text-pretty text-sm font-medium leading-5">{t.frase}</p>
        {t.accion && <p className="mt-1 text-pretty text-sm leading-5">{t.accion}</p>}
        {t.lugar && <p className="mt-1 text-[13px] leading-5 text-muted-foreground">{t.lugar}</p>}
        {t.aparte && (
          <p className="mt-2 flex items-start gap-1.5 text-[13px] leading-5">
            <Info className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
            <span className="min-w-0">{t.aparte}</span>
          </p>
        )}
        <Pie t={t} />
      </div>
    </section>
  );
}

export default function AvisoQuebrada({ q, posicion = "abajo", porGps = false, ciudad = null, className }) {
  if (!q || q.oculto) return null;
  const t = q.fila ? textoQuebrada(q.fila, { porGps, ciudad }) : null;
  if (posicion === "arriba") return t?.destacado ? <Destacado t={t} recargando={q.recargando} className={className} /> : null;
  if (t?.destacado) return null;
  // sin datos que tenga la consulta (falló en este equipo): se dice que no se pudo leer, sin calma
  const fallo = !q.cargando && !t;
  const gris = t?.estado === "pendiente" || t?.estado === "sin_lectura";
  return (
    <Seccion titulo={TITULO_QUEBRADA} className={className}>
      <ContenidoConEstado cargando={q.cargando || q.recargando} hayDatos={!q.cargando} esqueleto={<EsqQuebrada />}>
        {fallo ? (
          <ErrorCarga compacto texto={SIN_LECTURA_QUEBRADA} onReintentar={q.reintentar} />
        ) : (
          t && (
            <>
              <p className={cn("text-pretty text-sm leading-5", gris && "text-muted-foreground")}>
                {t.frase}
                {t.nota ? ` ${t.nota}` : ""}
              </p>
              <Pie t={t} />
            </>
          )
        )}
      </ContenidoConEstado>
    </Seccion>
  );
}
