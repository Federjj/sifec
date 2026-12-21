import { useEffect, useRef, useState } from "react";
import { CalendarClock, CloudRain, LocateFixed, MapPin, Minus, Phone, RotateCw, Waves } from "lucide-react";
import { Button } from "@/components/ui/button";
import TelefonoCopiable from "@/components/TelefonoCopiable";
import { EsqTuZona } from "@/components/Esqueleto";
import { EtiquetaFija } from "@/components/EstadoCarga";
import { cn } from "@/lib/utils";
import { useAccionOcupada } from "@/hooks/useAccionOcupada";
import { useContador } from "@/hooks/useContador";
import { ICONO } from "@/lib/nivel";
import { ETIQUETA_NIVEL, PIE_OFICIAL, TELEFONOS, elRio, textoMetros } from "@/lib/zonaAhora";
import { FRASES_RIO_PAIS } from "@/lib/lenguaje";
import { textoSinGps } from "@/lib/geolocalizacion";

// "Tu zona ahora": lo que se lee en 5 segundos al abrir la app. De arriba abajo: 1 el semáforo
// (color + ícono + etiqueta, nunca solo color), 2 el titular corto (lib/zonaAhora.js titularCorto) y
// debajo las notas de lo que no se pudo leer (zona.notas) y UNA línea tranquila con lo que SENAMHI
// prevé para los días que vienen si sube el nivel (zona.proxima), 3 los chips de distancia al río más
// cercano (el vigilado o uno del país con trazo de ANA; si no tiene estación de medición, se dice), a
// la zona que podría inundarse (o que no tiene mapa de zonas), a otra estación del mismo río en
// alerta, el aviso hidrológico de tu río (o el que todavía no rige, con desde cuándo), lo que marca la
// red hidrométrica de SENAMHI en tu río y un río del departamento en alerta lejos de aquí (cuando el
// titular habla de otra cosa), 4 el botón según el nivel. En alerta o emergencia se suma UNA instrucción grande y los botones de llamada
// (105/116). Un cambio de nivel con la hoja abierta se anuncia al lector de pantalla una vez (no
// cada cambio de texto del titular).
// Todo texto trae fuente y hora; sin GPS se mide desde el centro de la ciudad.
// Estados: consultando -> el esqueleto (EsqTuZona, sin "Sin datos" ni el disco gris); no se pudo
// consultar -> el titular lo dice y va "Reintentar"; con datos -> la tarjeta (si una consulta de la
// tarjeta falló, su nota "No se pudo consultar…" va bajo el titular, también con "Reintentar").
//   zona         lo que devuelve hooks/useZonaAhora.js
//   depto        nombre del departamento (para los textos de degradación)
//   gps          { status, geolocate }  (hooks/useGeolocation)
//   plegado      la hoja está en su altura mínima (celular): solo semáforo, titular, instrucción,
//                fuente y hora y el botón; los chips, el texto del GPS y el pie salen al abrirla
//   onAccion     (accion: "zona"|"pasar"|"acudir"|"avisos") -> Mapa decide qué hace el mapa
//   onVerRio     (rio) -> "Ver en el mapa" del río más cercano (zona.verRio: para un río del país,
//                encuadra a la persona y el tramo más cercano del cauce)
//   onReintentar opcional: el "Reintentar" del titular cuando no se pudo consultar (si devuelve una
//                promesa, el botón dice "Reintentando…"); sin él, zona.reintentar

// el ícono de cada chip: el río (el más cercano, otra estación del mismo río, su aviso hidrológico,
// el que viene, lo que marca SENAMHI, que no tiene estación o un río en alerta lejos), un lugar (la
// zona que podría inundarse) o la lluvia (un aviso de SENAMHI en otra parte)
const ICONO_CHIP = {
  rio: Waves,
  otra_estacion: Waves,
  hidro: Waves,
  hidro_proximo: Waves,
  senamhi: Waves,
  sin_estacion: Waves,
  rio_lejos: Waves,
  zona: MapPin,
  sin_zonas: MapPin,
  contexto: CloudRain,
};
const CHIP = "tz-chip inline-flex max-w-full items-center gap-2 rounded-full border px-3 py-1 text-sm leading-5";

function Semaforo({ nivel, etiqueta }) {
  const Icono = ICONO[nivel] ?? Minus;
  return (
    <div className="flex w-[72px] shrink-0 flex-col items-center gap-1">
      {/* key: al cambiar de nivel el disco se vuelve a montar y hace un solo "respiro" */}
      <div key={nivel} className="tz-disco" aria-hidden="true">
        <Icono fill={nivel === "normal" ? "currentColor" : "none"} />
      </div>
      <span className="tz-etiqueta tz-tinta text-center">{etiqueta ?? ETIQUETA_NIVEL[nivel]}</span>
    </div>
  );
}

// La distancia siempre en su valor real: al montar no cuenta desde 0 (un "a 0 m del río" sería un
// dato falso); si el GPS la afina, pasa del valor anterior al nuevo en 400 ms (sin animación con
// menos movimiento).
function Metros({ metros }) {
  const m = useContador(metros);
  return <span className="tz-num">{textoMetros(m)}</span>;
}

function Chip({ chip, i }) {
  const Icono = ICONO_CHIP[chip.clave] ?? MapPin;
  const conNivel = chip.nivel ? `tz-${chip.nivel}` : null;
  // punteado: "este río no tiene mapa de zonas" (no afirma nada del nivel)
  if (chip.punteado)
    return (
      <li className={cn(CHIP, "border-dashed border-border text-muted-foreground")} style={{ "--i": i }}>
        <Icono className="h-4 w-4 shrink-0" aria-hidden="true" />
        <span className="min-w-0">{chip.texto}</span>
      </li>
    );
  return (
    <li
      className={cn(
        CHIP,
        "font-medium",
        conNivel,
        chip.dentro ? "tz-relleno border-transparent" : chip.nivel ? "tz-suave tz-tinta border-transparent" : "border-border bg-card text-foreground"
      )}
      style={{ "--i": i }}
    >
      <Icono className="h-4 w-4 shrink-0" aria-hidden="true" />
      <span className="min-w-0">
        {chip.metros != null && chip.antes != null ? (
          <>
            {chip.antes}
            <Metros metros={chip.metros} />
            {chip.despues}
          </>
        ) : (
          chip.texto
        )}
      </span>
    </li>
  );
}

// "Reintentar" bajo un titular o una nota que dice que no se pudo consultar: ellos explican qué falló.
function Reintentar({ accion }) {
  const [ocupado, ejecutar] = useAccionOcupada(accion);
  return (
    <Button
      variant="outline"
      size="sm"
      className="mt-2 aria-disabled:cursor-wait aria-disabled:opacity-60"
      onClick={() => !ocupado && ejecutar()}
      aria-disabled={ocupado || undefined}
      aria-busy={ocupado || undefined}
    >
      <RotateCw className="h-4 w-4" aria-hidden="true" />
      <EtiquetaFija activa={ocupado} normal="Reintentar" ocupada="Reintentando…" />
    </Button>
  );
}

export default function TuZona({ zona, depto, gps, plegado = false, onAccion, onVerRio, onReintentar, className }) {
  const { nivel, titular = {}, instruccion, chips = [], boton = {}, fuentes = [], cercano, verRio, porGps, hayRios, hayTrazadosDepto, fuerte, origen, proxima } = zona;
  const notas = zona.notas ?? [];
  const sinGps = !porGps;
  const gpsPidiendo = gps?.status === "pending";
  // qué pasó con la ubicación y qué enlace va (lib/geolocalizacion.js textoSinGps): "Usar mi
  // ubicación" si no se pidió, "Volver a intentar" si el GPS tardó o no hubo señal, ninguno con el
  // permiso negado o sin https (ahí primero hay que cambiar algo)
  const sinUbicacion = textoSinGps(gps?.status);
  const pie = fuerte ? PIE_OFICIAL : `Información referencial; no reemplaza los canales oficiales (105 / 116). Zona: ${depto}.`;
  const reintentar = onReintentar ?? zona.reintentar;
  const cargando = titular.origen === "cargando";
  // lo que falló en este equipo (el titular de error o una nota "No se pudo consultar…") se puede
  // reintentar; lo que dicen las fuentes caídas del servidor (lib/salud.js) no depende de este botón
  const conReintentar = titular.origen === "error" || notas.some((n) => n.startsWith("No se pudo"));

  // el lector de pantalla oye el cambio de nivel con la hoja abierta (con la hoja cerrada lo dice el
  // chip del mapa), una sola vez: no el primer nivel al abrir ni cada cambio de texto del titular (el
  // titular ya no es aria-live: al afinar el GPS o refrescar volvía a leerse entero)
  const [anuncio, setAnuncio] = useState("");
  const nivelVisto = useRef(null);
  useEffect(() => {
    if (cargando) return;
    const antes = nivelVisto.current;
    nivelVisto.current = nivel;
    if (antes != null && antes !== nivel) setAnuncio(`${titular.etiqueta ?? ETIQUETA_NIVEL[nivel]}. ${titular.texto ?? ""}`.trim());
  }, [cargando, nivel, titular.etiqueta, titular.texto]);

  const invitacionGps = (
    <div className="tz-chip flex flex-wrap items-center gap-x-3 gap-y-1 text-sm text-muted-foreground" style={{ "--i": 2 }}>
      <span className="inline-flex items-center gap-2">
        <LocateFixed className="h-4 w-4 shrink-0" aria-hidden="true" />
        {sinUbicacion.texto}
      </span>
      {gps?.geolocate && sinUbicacion.enlace && (
        <button type="button" onClick={gps.geolocate} disabled={gpsPidiendo} className="font-medium text-foreground underline underline-offset-2 disabled:opacity-60">
          {gpsPidiendo ? "Buscando tu ubicación…" : sinUbicacion.enlace}
        </button>
      )}
    </div>
  );

  // consultando: la silueta de la tarjeta (mismo alto), con lo que no depende de los datos ya real:
  // desde dónde se mide, la invitación al GPS (se puede activar mientras carga) y el pie
  if (cargando) {
    return (
      <EsqTuZona
        etiqueta={titular.texto || EsqTuZona.etiqueta}
        desde={fuentes[0]?.texto}
        invitacion={plegado || !sinGps ? false : invitacionGps}
        pie={plegado ? undefined : pie}
        className={className}
      />
    );
  }

  return (
    <section className={cn("px-4 pt-3", className)} aria-label="Tu zona ahora">
      <div className="flex items-start gap-3">
        <Semaforo nivel={nivel} etiqueta={titular.etiqueta} />
        <div className="min-w-0 flex-1">
          <h2 className="tz-titular">{titular.texto}</h2>
          <p className="sr-only" aria-live="polite">
            {anuncio}
          </p>
          {instruccion && fuerte && <p className="mt-2 text-lg font-semibold leading-snug">{instruccion}</p>}
          {titular.interpretado && (
            <p className="mt-1 text-xs text-muted-foreground">
              Resumen {titular.interpretado === "llm" ? "redactado automáticamente con las cifras oficiales" : "del servidor de SIFEC"}; el nivel lo calcula SIFEC con los datos de ANA y SENAMHI.
            </p>
          )}
          {/* lo que no se pudo leer y cambia lo que la tarjeta puede afirmar (ANA sin responder, avisos
              de SENAMHI sin leer, el río sin medición reciente): con su hora, en gris */}
          {notas.length > 0 && (
            <ul className="mt-1 space-y-1 text-sm leading-snug text-muted-foreground">
              {notas.map((n) => (
                <li key={n}>{n}</li>
              ))}
            </ul>
          )}
          {conReintentar && typeof reintentar === "function" && <Reintentar accion={reintentar} />}
          {/* lo que viene: una sola línea, sin color de nivel (todavía no rige) */}
          {!plegado && proxima?.texto && (
            <p className="mt-2 flex items-start gap-2 text-sm leading-snug text-muted-foreground">
              <CalendarClock className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
              <span className="min-w-0">{proxima.texto}.</span>
            </p>
          )}
        </div>
      </div>

      {/* chips: dónde estás respecto del río más cercano (vigilado o con trazo de ANA) y de su zona, o
          que no tiene mapa de zonas (lib/zonaAhora.js chipsDistancia y chipSinZonas), y otra estación
          del mismo río en alerta; sin GPS, cómo activarlo. "No vigila ríos" solo si el departamento no
          tiene ningún río con trazo ni vigilado (plegada, la hoja los guarda para cuando se abra: el
          mapa tiene que verse) */}
      {!plegado && (chips.length > 0 || (!hayRios && !hayTrazadosDepto && !cercano && nivel !== "sin_dato")) && (
        <ul className="mt-3 flex flex-wrap gap-2" aria-label="Dónde estás">
          {chips.map((c, i) => (
            <Chip key={c.clave} chip={c} i={i} />
          ))}
          {!hayRios && !hayTrazadosDepto && !cercano && nivel !== "sin_dato" && (
            <li className={cn(CHIP, "border-dashed border-border text-muted-foreground")}>
              <Waves className="h-4 w-4 shrink-0" aria-hidden="true" />
              {FRASES_RIO_PAIS.sinRiosDepto}
            </li>
          )}
        </ul>
      )}
      {!plegado && sinGps && hayRios && <div className="mt-2">{invitacionGps}</div>}

      {/* fuente y hora de cada cosa que se afirma arriba; lo atrasado, en el color del texto */}
      <p className="mt-2 text-xs leading-snug text-muted-foreground">
        {fuentes.map((f, i) => (
          <span key={f.texto}>
            {i > 0 && " · "}
            <span className={cn("tabular-nums", f.mal && "font-medium text-foreground")}>{f.texto}</span>
          </span>
        ))}
        {cercano && verRio && onVerRio && (
          <>
            {" · "}
            <button type="button" onClick={() => onVerRio(verRio)} className="underline underline-offset-2 hover:text-foreground">
              Ver {elRio(cercano.rio)} en el mapa
            </button>
          </>
        )}
      </p>

      {/* el botón del nivel y, en alerta o emergencia, las llamadas */}
      <div className={cn("mt-3 flex gap-2", fuerte ? "flex-wrap items-center" : "")}>
        {boton.accion && boton.accion !== "acudir" && (
          <Button
            // en alerta o emergencia, relleno del nivel; al pasar el puntero el texto sigue en su color sobre
            // el relleno (el ghost lo pasaba a casi negro: sobre el rojo de emergencia no se leía)
            className={cn("h-11 flex-1 text-base font-semibold", `tz-${nivel}`, fuerte && "tz-relleno hover:text-[var(--nv-sobre)]")}
            variant={fuerte ? "ghost" : "default"}
            disabled={!origen && boton.accion !== "avisos"}
            onClick={() => onAccion?.(boton.accion)}
          >
            {boton.texto}
          </Button>
        )}
        {fuerte && (
          <p className="flex flex-wrap items-center gap-x-1 text-sm font-semibold">
            <Phone className="h-4 w-4 shrink-0" aria-hidden="true" />
            {TELEFONOS.map((t, i) => (
              <span key={t.numero}>
                {i > 0 && <span className="text-muted-foreground"> · </span>}
                <TelefonoCopiable numero={t.numero} titulo={`${t.quien}: tocar para copiar`} /> <span className="font-normal text-muted-foreground">{t.quien}</span>
              </span>
            ))}
          </p>
        )}
      </div>
      {/* plegada no lleva pie: en alerta o emergencia los teléfonos están arriba y la instrucción ya
          manda a Defensa Civil; el texto completo sale al abrir la hoja */}
      {!plegado && <p className="mt-2 text-xs leading-snug text-muted-foreground">{pie}</p>}
    </section>
  );
}
