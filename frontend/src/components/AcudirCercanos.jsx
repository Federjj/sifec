import { Fragment, useEffect, useMemo, useState } from "react";
import { Cross, ExternalLink, Flame, MapPin, Shield } from "lucide-react";
import { EsqAcudir, EsqLinea } from "@/components/Esqueleto";
import { ErrorCarga } from "@/components/EstadoCarga";
import { EMERGENCIAS } from "@/data/emergencias";
import {
  NOTA_MUNICIPALIDAD,
  RADIO_KM,
  TIPO_ACUDIR,
  TIPOS_TARJETA,
  ZONA_SEGURA,
  fuentesCortas,
  getPuntosAcudir,
  masCercanos,
  telefonos,
  textoDistancia,
  tituloTipo,
} from "@/lib/acudir";
import TelefonoCopiable from "@/components/TelefonoCopiable";
import { cn } from "@/lib/utils";

// "A dónde acudir" cerca de un punto: el establecimiento de salud, la comisaría y la compañía de
// bomberos más cercanos (tabla punto_acudir), con distancia, teléfono y "Ver en el mapa". Arriba,
// los números de emergencia; abajo, la recomendación general de INDECI sobre la zona segura y de
// dónde sale cada dato. Sin lat/lon solo se ven los números.
// Sin cajas: va dentro de una sección de "Tu zona" (Seccion), que ya es la superficie; los puntos son
// filas separadas por una línea fina, con el ícono de su tipo en el gris del texto (el color de cada
// tipo queda para su marcador del mapa).
// Estados: la primera búsqueda -> EsqAcudir; al moverse el punto (el GPS se afina, otra ciudad) la
// lista ya dibujada se queda, atenuada y con aria-busy, con las distancias ya medidas desde el punto
// nuevo, hasta que llega la búsqueda nueva (no vuelve al esqueleto ni salta); no se pudo buscar ->
// ErrorCarga con Reintentar (si ya había una lista cerca, se queda atenuada debajo del aviso: sigue
// sirviendo). "No tenemos puntos a menos de 30 km" solo se dice con la búsqueda de ese mismo punto
// terminada.
//   lat, lon      desde dónde se mide (GPS o el centro de la ciudad elegida)
//   desde         opcional: cómo decirlo ("desde el centro de Cajamarca", "desde tu ubicación")
//   compacto      menos texto (para "Tu zona")
//   onVerEnMapa   ({ lat, lon, clave }) centra el mapa y enciende la capa "acudir"
const ICONO = { salud: Cross, comisaria: Shield, bomberos: Flame };
const URGENTES = ["105", "116", "106"];
const CORTO = { 105: "Policía", 116: "Bomberos", 106: "SAMU" };

// "105 Policía" no se parte; el punto que separa va pegado al anterior (espacio duro), así una línea
// nueva nunca empieza con "·"
function LineaEmergencia() {
  const lista = URGENTES.map((n) => EMERGENCIAS.find((e) => e.numero === n)).filter(Boolean);
  return (
    <p className="text-sm leading-6">
      <span className="font-medium">Si hay emergencia:</span>{" "}
      {lista.map((e, i) => (
        <Fragment key={e.numero}>
          {i > 0 && <span className="text-muted-foreground">{"\u00a0· "}</span>}
          <span className="whitespace-nowrap">
            <TelefonoCopiable
              numero={e.numero}
              titulo={`${e.nota ? `${e.servicio}. ${e.nota}` : e.servicio} (tocar para copiar)`}
              className="font-semibold"
            />{" "}
            {CORTO[e.numero]}
          </span>
        </Fragment>
      ))}
    </p>
  );
}

// Lista completa de números (cuando no hay desde dónde medir): a la izquierda quién, a la derecha el
// número (o los números, uno por línea).
function Numeros({ compacto }) {
  const lista = compacto ? EMERGENCIAS.filter((e) => e.ambito === "nacional") : EMERGENCIAS;
  return (
    <ul className="mt-3 divide-y divide-border">
      {lista.map((e) => (
        <li key={`${e.ambito}-${e.numero}`} className="flex items-start justify-between gap-4 py-2.5 first:pt-0">
          <span className="min-w-0">
            <span className="block text-sm leading-5">{e.servicio}</span>
            {e.nota && <span className="mt-0.5 block text-xs leading-4 text-muted-foreground">{e.nota}</span>}
          </span>
          <span className="flex shrink-0 flex-col items-end text-sm font-medium leading-5">
            {telefonos(e.numero).map((t) => (
              <TelefonoCopiable key={t} numero={t} className="whitespace-nowrap" />
            ))}
          </span>
        </li>
      ))}
    </ul>
  );
}

function Punto({ p, onVerEnMapa, compacto }) {
  const Icono = ICONO[p.tipo] ?? MapPin;
  const tels = telefonos(p.telefono);
  // "Hospital · a 1,2 km · atiende 24 h" y, con espacio, la dirección (o el distrito)
  const meta = [
    tituloTipo(p),
    textoDistancia(p.distancia_m),
    p.atiende_24h === true ? "atiende 24 h" : null,
    compacto ? null : p.direccion || p.distrito,
  ].filter(Boolean);
  const ver = () => {
    onVerEnMapa?.({ lat: p.lat, lon: p.lon, clave: p.clave });
    // la capa del mapa (map/layers/acudir.js) abre el popup de este punto cuando lo dibuja
    window.dispatchEvent(new CustomEvent("sifec:acudir-ver", { detail: { clave: p.clave } }));
  };
  return (
    <li className="flex items-start gap-3 py-3 first:pt-0">
      <Icono className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
      <div className="min-w-0 flex-1">
        <p className="text-sm font-medium leading-5">{p.nombre}</p>
        <p className="text-[13px] leading-5 tabular-nums text-muted-foreground">{meta.join(" · ")}</p>
        <p className="mt-1 flex flex-wrap items-center gap-x-4 gap-y-1 text-[13px] leading-5">
          {tels.length ? (
            tels.slice(0, 2).map((t) => <TelefonoCopiable key={t} numero={t} className="font-medium" />)
          ) : (
            <span className="text-muted-foreground">Sin teléfono en la fuente</span>
          )}
          {onVerEnMapa && (
            // enlace callado; el área de toque crece (::before) sin mover la fila
            <button
              type="button"
              onClick={ver}
              className="relative rounded-sm text-muted-foreground underline decoration-foreground/25 underline-offset-2 transition-colors duration-rapida before:absolute before:-inset-x-1 before:-inset-y-2.5 before:content-[''] hover:text-foreground hover:decoration-foreground"
            >
              Ver en el mapa
            </button>
          )}
        </p>
      </div>
    </li>
  );
}

export default function AcudirCercanos({ lat, lon, desde, compacto = false, onVerEnMapa, className }) {
  const hayPunto = lat != null && lon != null;
  const punto = hayPunto ? `${lat},${lon}` : null;
  // puntos: los de la última búsqueda (la caja alrededor de `en`); se conservan mientras llega la del
  // punto nuevo
  const [estado, setEstado] = useState({ puntos: null, en: null, cargando: hayPunto, error: null, vez: 0 });
  const reintentar = () => setEstado((s) => ({ ...s, cargando: true, error: null, vez: s.vez + 1 }));

  useEffect(() => {
    if (!hayPunto) return undefined;
    let vivo = true;
    setEstado((s) => ({ ...s, cargando: true, error: null }));
    getPuntosAcudir({ lat, lon, radioKm: RADIO_KM })
      .then((puntos) => {
        if (vivo) setEstado((s) => ({ ...s, puntos, en: `${lat},${lon}`, cargando: false, error: null }));
      })
      .catch((e) => {
        console.error("acudir", e);
        if (vivo) setEstado((s) => ({ ...s, cargando: false, error: e }));
      });
    return () => {
      vivo = false;
    };
  }, [lat, lon, hayPunto, estado.vez]);

  // las distancias siempre desde el punto de ahora (también con los puntos de la búsqueda anterior)
  const cercanos = useMemo(
    () =>
      hayPunto && estado.puntos
        ? masCercanos(estado.puntos, lat, lon, { porTipo: true, maximo: TIPOS_TARJETA.length, maxKm: RADIO_KM }).filter((p) => TIPOS_TARJETA.includes(p.tipo))
        : [],
    [estado.puntos, lat, lon, hayPunto]
  );
  // la búsqueda de este mismo punto ya terminó: recién ahí se puede decir qué falta
  const alDia = hayPunto && estado.en === punto && !estado.cargando && !estado.error;
  // primera búsqueda (el esqueleto): las notas de abajo ya van, o su lugar, para que no salte al llegar
  const primeraCarga = hayPunto && !estado.error && !alDia && cercanos.length === 0;
  const faltan = TIPOS_TARJETA.filter((t) => !cercanos.some((p) => p.tipo === t));
  const fuentes = fuentesCortas(cercanos);

  return (
    <section className={cn("text-sm", className)} aria-label="A dónde acudir">
      <LineaEmergencia />
      {!hayPunto && (
        <>
          <p className="mt-1 text-[13px] leading-5 text-muted-foreground">Elige tu ciudad o activa tu ubicación para ver qué hay cerca de ti.</p>
          <Numeros compacto={compacto} />
        </>
      )}
      {hayPunto && estado.error && (
        <ErrorCarga
          compacto
          texto={
            cercanos.length > 0
              ? "No se pudo actualizar lo que hay cerca: se muestran los puntos de la búsqueda anterior."
              : "No se pudo buscar lo que hay cerca. Revisa tu conexión."
          }
          onReintentar={reintentar}
          className="mt-3"
        />
      )}
      {/* el esqueleto y la lista arrancan a la misma altura (mt-3, primera fila sin aire arriba) */}
      {primeraCarga && <EsqAcudir className="mt-3" />}
      {hayPunto && cercanos.length > 0 && (
        <ul
          aria-busy={(!alDia && !estado.error) || undefined}
          className={cn(
            "mt-3 divide-y divide-border transition-opacity motion-reduce:transition-none",
            !alDia && "opacity-60"
          )}
        >
          {cercanos.map((p) => (
            <Punto key={p.clave} p={p} onVerEnMapa={onVerEnMapa} compacto={compacto} />
          ))}
        </ul>
      )}
      {alDia && cercanos.length === 0 && (
        <p className="mt-3 text-sm leading-5">No tenemos puntos registrados a menos de {RADIO_KM} km; llama al 105 o 116.</p>
      )}
      {alDia && cercanos.length > 0 && faltan.length > 0 && (
        <p className="mt-3 text-[13px] leading-5 text-muted-foreground">
          Sin {faltan.map((t) => TIPO_ACUDIR[t].label.toLowerCase()).join(" ni ")} registrados a menos de {RADIO_KM} km.
        </p>
      )}
      {hayPunto && (cercanos.length > 0 || primeraCarga) && (
        <p className="mt-3 text-[13px] leading-5 text-muted-foreground">
          Distancias en línea recta {desde ?? "desde el punto elegido (tu ubicación o la ciudad)"}.
        </p>
      )}
      <p className="mt-3 text-[13px] leading-5">
        <span className="font-medium">{ZONA_SEGURA.texto}</span>{" "}
        <a
          href={ZONA_SEGURA.url}
          target="_blank"
          rel="noopener noreferrer"
          title={ZONA_SEGURA.detalle}
          className="inline-flex items-baseline gap-1 rounded-sm text-muted-foreground underline decoration-foreground/25 underline-offset-2 transition-colors duration-rapida hover:text-foreground hover:decoration-foreground"
        >
          {compacto ? "INDECI" : ZONA_SEGURA.fuente}
          <ExternalLink className="h-3.5 w-3.5 shrink-0 self-center" aria-hidden="true" />
        </a>
        {!compacto && <span className="block text-muted-foreground">{NOTA_MUNICIPALIDAD}</span>}
        {compacto && <span className="text-muted-foreground"> {NOTA_MUNICIPALIDAD}</span>}
      </p>
      {hayPunto && fuentes ? (
        <p className="mt-2 text-xs leading-4 text-muted-foreground">
          Fuentes: {fuentes}
          {compacto ? "; toca un punto en el mapa para ver la suya." : "."}
        </p>
      ) : primeraCarga ? (
        <EsqLinea ancho="70%" className="mt-2 text-xs leading-4" />
      ) : null}
    </section>
  );
}
