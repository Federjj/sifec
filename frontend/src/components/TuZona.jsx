import { useEffect, useRef, useState } from "react";
import { CalendarClock, CloudRain, Info, LocateFixed, MapPin, Minus, Phone, RotateCw, Waves } from "lucide-react";
import { Button } from "@/components/ui/button";
import TelefonoCopiable from "@/components/TelefonoCopiable";
import EscalaNivel from "@/components/EscalaNivel";
import { EsqDetalleZona, EsqResumenZona } from "@/components/Esqueleto";
import { EtiquetaFija } from "@/components/EstadoCarga";
import { cn } from "@/lib/utils";
import { useAccionOcupada } from "@/hooks/useAccionOcupada";
import { useContador } from "@/hooks/useContador";
import { ICONO } from "@/lib/nivel";
import { ETIQUETA_NIVEL, PIE_OFICIAL, TELEFONOS, elRio, textoMetros } from "@/lib/zonaAhora";
import { FRASES_RIO_PAIS } from "@/lib/lenguaje";
import { textoSinGps } from "@/lib/geolocalizacion";

// "Tu zona": lo que se lee en 5 segundos al abrir la app, en dos partes para que la hoja del celular
// pueda asomar solo la primera (components/HojaZona.jsx):
//   ResumenZona  el nivel (color, ícono y palabra: nunca solo el color), la frase que lo explica
//                (lib/zonaAhora.js titularCorto) y, en alerta o emergencia, UNA instrucción y los
//                teléfonos 105 y 116.
//   DetalleZona  la escala de los cuatro niveles; lo que no se pudo leer (zona.notas), con Reintentar; por
//                qué ese nivel, en filas (la distancia al río más cercano y a la zona que podría
//                inundarse, otra estación del mismo río, el aviso hidrológico, lo que marca SENAMHI, un
//                río en alerta lejos de aquí); en un corte largo de ANA, su nota, una sola vez y después
//                del nivel (zona.notaAna); lo que viene los próximos días (zona.proxima); el botón
//                según el nivel, y la fuente y la hora de cada cosa.
// Todo texto trae fuente y hora; sin GPS se mide desde el centro de la ciudad.
// Estados: consultando -> su esqueleto (sin "Sin datos" ni el gris de ese nivel); no se pudo consultar ->
// el titular lo dice y va "Reintentar"; con datos -> la tarjeta (si una consulta falló, su nota va
// también con "Reintentar").
//   zona         lo que devuelve hooks/useZonaAhora.js
//   depto        nombre del departamento (para los textos de degradación)
//   gps          { status, geolocate }  (hooks/useGeolocation)
//   onAccion     (accion: "zona"|"pasar"|"acudir"|"avisos") -> Mapa decide qué hace el mapa
//   onVerRio     (rio) -> "Ver en el mapa" del río más cercano (zona.verRio: para un río del país,
//                encuadra a la persona y el tramo más cercano del cauce)
//   onReintentar opcional: el "Reintentar" cuando no se pudo consultar (si devuelve una promesa, el
//                botón dice "Reintentando…"); sin él, zona.reintentar

// el ícono de cada razón: el río (el más cercano, otra estación del mismo río, su aviso hidrológico, el
// que viene, lo que marca SENAMHI, que no tiene estación o un río en alerta lejos), un lugar (la zona que
// podría inundarse) o la lluvia (un aviso de SENAMHI en otra parte)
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

const cargandoZona = (zona) => zona?.titular?.origen === "cargando";

export function ResumenZona({ zona, className }) {
  const { nivel, titular = {}, instruccion, fuerte } = zona;
  const cargando = cargandoZona(zona);
  const etiqueta = titular.etiqueta ?? ETIQUETA_NIVEL[nivel];

  // el lector de pantalla oye el cambio de nivel, una sola vez: no el primer nivel al abrir ni cada
  // cambio de texto del titular (al afinar el GPS o refrescar volvía a leerse entero)
  const [anuncio, setAnuncio] = useState("");
  const nivelVisto = useRef(null);
  useEffect(() => {
    if (cargando) return;
    const antes = nivelVisto.current;
    nivelVisto.current = nivel;
    if (antes != null && antes !== nivel) setAnuncio(`${etiqueta}. ${titular.texto ?? ""}`.trim());
  }, [cargando, nivel, etiqueta, titular.texto]);

  if (cargando) return <EsqResumenZona etiqueta={titular.texto} className={className} />;
  const Icono = ICONO[nivel] ?? Minus;
  return (
    <div className={cn(`tz-${nivel}`, className)}>
      <div className="flex items-center gap-3">
        <span className="tz-relleno grid h-10 w-10 shrink-0 place-items-center rounded-lg" aria-hidden="true">
          <Icono className="h-[22px] w-[22px] stroke-2" />
        </span>
        <p className="tz-tinta min-w-0 text-[28px] font-semibold leading-8 tracking-[-0.02em]">{etiqueta}</p>
      </div>
      <h2 className="mt-3 text-pretty text-base font-medium leading-6">{titular.texto}</h2>
      <p className="sr-only" aria-live="polite">
        {anuncio}
      </p>
      {fuerte && (
        <>
          {instruccion && <p className="mt-2 text-base font-semibold leading-6">{instruccion}</p>}
          <p className="mt-3 flex flex-wrap items-center gap-x-4 gap-y-1 text-sm">
            <Phone className="h-4 w-4 shrink-0" aria-hidden="true" />
            {TELEFONOS.map((t) => (
              <span key={t.numero}>
                <TelefonoCopiable numero={t.numero} titulo={`${t.quien}: tocar para copiar`} className="text-base font-semibold" /> {t.quien}
              </span>
            ))}
          </p>
        </>
      )}
    </div>
  );
}

// La distancia siempre en su valor real: al montar no cuenta desde 0 (un "a 0 m del río" sería un dato
// falso); si el GPS la afina, pasa del valor anterior al nuevo en 400 ms (sin animación con menos
// movimiento).
function Metros({ metros }) {
  const m = useContador(metros);
  return <span className="tz-num">{textoMetros(m)}</span>;
}

// Una razón del nivel. El color va en el ícono y, si estás dentro de una zona, en toda la fila (dentro
// sin peligro, un relleno neutro: nunca en verde); las que no afirman nada del nivel ("este río no tiene
// mapa de zonas", "a 940 m de la zona") van en gris.
function Razon({ chip }) {
  const Icono = ICONO_CHIP[chip.clave] ?? MapPin;
  return (
    <li
      className={cn(
        "flex items-start gap-2.5 py-1.5 text-sm leading-5",
        chip.nivel && `tz-${chip.nivel}`,
        chip.dentro && "-mx-2.5 rounded-lg px-2.5 font-medium",
        chip.dentro && (chip.nivel ? "tz-relleno" : "bg-foreground/[0.06]"),
        chip.punteado && "text-muted-foreground"
      )}
    >
      <Icono className={cn("mt-0.5 h-4 w-4 shrink-0", !chip.dentro && (chip.nivel ? "tz-tinta" : "text-muted-foreground"))} aria-hidden="true" />
      <span className={cn("min-w-0", chip.nivel && !chip.dentro && "font-medium")}>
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
      className="aria-disabled:cursor-wait aria-disabled:opacity-60"
      onClick={() => !ocupado && ejecutar()}
      aria-disabled={ocupado || undefined}
      aria-busy={ocupado || undefined}
    >
      <RotateCw aria-hidden="true" />
      <EtiquetaFija activa={ocupado} normal="Reintentar" ocupada="Reintentando…" />
    </Button>
  );
}

export function DetalleZona({ zona, depto, gps, conEscala = true, onAccion, onVerRio, onReintentar, className }) {
  const { nivel, titular = {}, chips = [], boton = {}, fuentes = [], cercano, verRio, porGps, hayRios, hayTrazadosDepto, fuerte, origen, proxima, notaAna } = zona;
  const notas = zona.notas ?? [];
  const sinGps = !porGps;
  const gpsPidiendo = gps?.status === "pending";
  // qué pasó con la ubicación y qué enlace va (lib/geolocalizacion.js textoSinGps): "Usar mi ubicación"
  // si no se pidió, "Volver a intentar" si el GPS tardó o no hubo señal, ninguno con el permiso negado o
  // sin https (ahí primero hay que cambiar algo)
  const sinUbicacion = textoSinGps(gps?.status);
  const pie = fuerte ? PIE_OFICIAL : `Información referencial; no reemplaza los canales oficiales (105 / 116). Zona: ${depto}.`;
  const reintentar = onReintentar ?? zona.reintentar;
  // lo que falló en este equipo (el titular de error o una nota "No se pudo consultar…") se puede
  // reintentar; lo que dicen las fuentes caídas del servidor (lib/salud.js) no depende de este botón
  const conReintentar = titular.origen === "error" || notas.some((n) => n.startsWith("No se pudo"));
  // "No vigila ríos" solo si el departamento no tiene ningún río con trazo ni vigilado
  const sinRios = !hayRios && !hayTrazadosDepto && !cercano && nivel !== "sin_dato";

  const invitacionGps = (
    <div className="flex items-start gap-2.5 py-1.5 text-sm leading-5 text-muted-foreground">
      <LocateFixed className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
      <p>
        {sinUbicacion.texto}{" "}
        {gps?.geolocate && sinUbicacion.enlace && (
          <button type="button" onClick={gps.geolocate} disabled={gpsPidiendo} className="enlace disabled:opacity-60">
            {gpsPidiendo ? "Buscando tu ubicación…" : sinUbicacion.enlace}
          </button>
        )}
      </p>
    </div>
  );

  // consultando: la silueta, con lo que no depende de los datos ya real: la invitación al GPS (se puede
  // activar mientras carga), desde dónde se mide y el pie
  if (cargandoZona(zona)) {
    return <EsqDetalleZona conEscala={conEscala} desde={fuentes[0]?.texto} invitacion={sinGps ? invitacionGps : null} pie={pie} className={className} />;
  }

  return (
    <div className={className}>
      {conEscala && <EscalaNivel nivel={nivel} className="mb-4" />}

      {/* lo que no se pudo leer y cambia lo que la tarjeta puede afirmar (ANA sin responder, avisos de
          SENAMHI sin leer, el río sin medición reciente): con su hora, en gris */}
      {(notas.length > 0 || conReintentar) && (
        <div className="mb-3 rounded-lg bg-muted px-3 py-2.5 text-sm leading-5">
          {notas.length > 0 && (
            <ul className="space-y-1.5">
              {notas.map((n) => (
                <li key={n} className="flex items-start gap-2.5">
                  <Info className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
                  <span className="min-w-0">{n}</span>
                </li>
              ))}
            </ul>
          )}
          {conReintentar && typeof reintentar === "function" && (
            <div className={cn(notas.length > 0 && "mt-2.5 pl-[26px]")}>
              <Reintentar accion={reintentar} />
            </div>
          )}
        </div>
      )}

      {(chips.length > 0 || sinRios) && (
        <ul aria-label="Por qué este nivel">
          {chips.map((c) => (
            <Razon key={c.clave} chip={c} />
          ))}
          {sinRios && <Razon chip={{ clave: "sin_estacion", texto: FRASES_RIO_PAIS.sinRiosDepto, punteado: true }} />}
        </ul>
      )}
      {/* el corte largo de ANA ("Los caudales de ANA no llegan a SIFEC desde el 19 dic."): una sola vez,
          después del nivel y de por qué, en gris (no es un nivel de peligro) */}
      {notaAna && (
        <p className="flex items-start gap-2.5 py-1.5 text-sm leading-5 text-muted-foreground">
          <Info className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
          <span className="min-w-0">{notaAna}</span>
        </p>
      )}
      {/* lo que viene: una sola línea, sin color de nivel (todavía no rige) */}
      {proxima?.texto && (
        <p className="flex items-start gap-2.5 py-1.5 text-sm leading-5">
          <CalendarClock className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          <span className="min-w-0">{proxima.texto}.</span>
        </p>
      )}
      {sinGps && hayRios && invitacionGps}

      {/* el botón del nivel: con el relleno del nivel en alerta y emergencia; si no, uno más */}
      {boton.accion && boton.accion !== "acudir" && (
        <Button
          variant={fuerte ? "ghost" : "outline"}
          className={cn("mt-3 w-full", fuerte && `tz-${nivel} tz-relleno h-11 text-base font-semibold hover:text-[var(--nv-sobre)]`)}
          disabled={!origen && boton.accion !== "avisos"}
          onClick={() => onAccion?.(boton.accion)}
        >
          {boton.texto}
        </Button>
      )}

      {/* fuente y hora de cada cosa que se afirma arriba; lo atrasado, en el color del texto */}
      <p className="mt-3 text-xs text-muted-foreground">
        {fuentes.map((f, i) => (
          <span key={f.texto}>
            {i > 0 && " · "}
            <span className={cn("tabular-nums", f.mal && "font-medium text-foreground")}>{f.texto}</span>
          </span>
        ))}
        {cercano && verRio && onVerRio && (
          <>
            {" · "}
            <button type="button" onClick={() => onVerRio(verRio)} className="enlace">
              Ver {elRio(cercano.rio)} en el mapa
            </button>
          </>
        )}
      </p>
      {titular.interpretado && (
        <p className="mt-1 text-xs text-muted-foreground">
          Resumen {titular.interpretado === "llm" ? "redactado automáticamente con las cifras oficiales" : "del servidor de SIFEC"}; el nivel lo calcula SIFEC con los datos de ANA y SENAMHI.
        </p>
      )}
      <p className="mt-1 text-xs text-muted-foreground">{pie}</p>
    </div>
  );
}
