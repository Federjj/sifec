import { useEffect, useMemo, useState } from "react";
import { Cross, ExternalLink, Flame, MapPin, Mountain, Phone, Shield } from "lucide-react";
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
// Estados: la primera búsqueda -> EsqAcudir; al moverse el punto (el GPS se afina, otra ciudad) la
// lista ya dibujada se queda, atenuada y con aria-busy, con las distancias ya medidas desde el punto
// nuevo, hasta que llega la búsqueda nueva (no vuelve al esqueleto ni salta); no se pudo buscar ->
// ErrorCarga con Reintentar (si ya había una lista cerca, se queda atenuada debajo del aviso: sigue
// sirviendo). "No tenemos puntos a menos de 30 km" solo se dice con la búsqueda de ese mismo punto
// terminada.
//   lat, lon      desde dónde se mide (GPS o el centro de la ciudad elegida)
//   desde         opcional: cómo decirlo ("desde el centro de Cajamarca", "desde tu ubicación")
//   compacto      menos texto (para la tarjeta del inicio)
//   onVerEnMapa   ({ lat, lon, clave }) centra el mapa y enciende la capa "acudir"
const ICONO = { salud: Cross, comisaria: Shield, bomberos: Flame };
const URGENTES = ["105", "116", "106"];
const CORTO = { 105: "Policía", 116: "Bomberos", 106: "SAMU" };

function LineaEmergencia() {
  const lista = URGENTES.map((n) => EMERGENCIAS.find((e) => e.numero === n)).filter(Boolean);
  return (
    <p className="text-sm font-semibold leading-snug">
      Si hay emergencia:{" "}
      {lista.map((e, i) => (
        <span key={e.numero}>
          {i > 0 && <span className="text-muted-foreground"> · </span>}
          <TelefonoCopiable numero={e.numero} titulo={`${e.nota ? `${e.servicio}. ${e.nota}` : e.servicio} (tocar para copiar)`} />{" "}
          <span className="font-normal">{CORTO[e.numero]}</span>
        </span>
      ))}
    </p>
  );
}

// Lista completa de números (cuando no hay desde dónde medir).
function Numeros({ compacto }) {
  const lista = compacto ? EMERGENCIAS.filter((e) => e.ambito === "nacional") : EMERGENCIAS;
  return (
    <ul className="mt-2 divide-y divide-border rounded-xl border border-border bg-card text-sm">
      {lista.map((e) => (
        <li key={`${e.ambito}-${e.numero}`} className="flex items-start gap-2 px-3 py-2">
          <Phone className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          <span className="min-w-0 flex-1">
            <span className="block leading-snug">{e.servicio}</span>
            {e.nota && <span className="block text-xs text-muted-foreground">{e.nota}</span>}
          </span>
          <span className="shrink-0 whitespace-nowrap text-right font-semibold">
            {telefonos(e.numero).map((t, i) => (
              <span key={t}>
                {i > 0 && <br />}
                <TelefonoCopiable numero={t} />
              </span>
            ))}
          </span>
        </li>
      ))}
    </ul>
  );
}

function Tarjeta({ p, onVerEnMapa, compacto }) {
  const Icono = ICONO[p.tipo] ?? MapPin;
  const tels = telefonos(p.telefono);
  const ver = () => {
    onVerEnMapa?.({ lat: p.lat, lon: p.lon, clave: p.clave });
    // la capa del mapa (map/layers/acudir.js) abre el popup de este punto cuando lo dibuja
    window.dispatchEvent(new CustomEvent("sifec:acudir-ver", { detail: { clave: p.clave } }));
  };
  return (
    <li className="flex items-start gap-3 px-3 py-3">
      <span className="ac-icono" style={{ background: TIPO_ACUDIR[p.tipo]?.color }} aria-hidden="true">
        <Icono />
      </span>
      <div className="min-w-0 flex-1">
        <p className="flex items-center gap-2 text-xs font-medium text-muted-foreground">
          {tituloTipo(p)}
          {p.atiende_24h === true && <span className="rounded bg-muted px-1 text-foreground">24 h</span>}
        </p>
        <p className="text-sm font-semibold leading-snug">{p.nombre}</p>
        <p className="text-xs text-muted-foreground">
          <span className="tabular-nums">{textoDistancia(p.distancia_m)}</span>
          {!compacto && p.direccion && <> · {p.direccion}</>}
          {!compacto && !p.direccion && p.distrito && <> · {p.distrito}</>}
        </p>
        <p className="mt-1 flex flex-wrap items-center gap-x-3 gap-y-1 text-xs">
          {tels.length ? (
            tels.slice(0, 2).map((t) => (
              <TelefonoCopiable key={t} numero={t} className="font-medium" />
            ))
          ) : (
            <span className="text-muted-foreground">Sin teléfono en la fuente</span>
          )}
          {onVerEnMapa && (
            <button type="button" onClick={ver} className="inline-flex items-center gap-1 font-medium text-muted-foreground underline underline-offset-2 hover:text-foreground">
              <MapPin className="h-4 w-4" aria-hidden="true" />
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
          <p className="mt-1 text-xs text-muted-foreground">Elige tu ciudad o activa tu ubicación para ver qué hay cerca de ti.</p>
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
          className="mt-2"
        />
      )}
      {primeraCarga && <EsqAcudir />}
      {hayPunto && cercanos.length > 0 && (
        <ul
          aria-busy={(!alDia && !estado.error) || undefined}
          className={cn(
            "mt-2 divide-y divide-border rounded-xl border border-border bg-card transition-opacity motion-reduce:transition-none",
            !alDia && "opacity-60"
          )}
        >
          {cercanos.map((p) => (
            <Tarjeta key={p.clave} p={p} onVerEnMapa={onVerEnMapa} compacto={compacto} />
          ))}
        </ul>
      )}
      {alDia && cercanos.length === 0 && (
        <p className="mt-2 rounded-xl border border-dashed border-border px-3 py-3 text-sm">
          No tenemos puntos registrados a menos de {RADIO_KM} km; llama al 105 o 116.
        </p>
      )}
      {alDia && cercanos.length > 0 && faltan.length > 0 && (
        <p className="mt-2 text-xs text-muted-foreground">
          Sin {faltan.map((t) => TIPO_ACUDIR[t].label.toLowerCase()).join(" ni ")} registrados a menos de {RADIO_KM} km.
        </p>
      )}
      {hayPunto && (cercanos.length > 0 || primeraCarga) && (
        <p className="mt-2 text-xs text-muted-foreground">
          Distancias en línea recta {desde ?? "desde el punto elegido (tu ubicación o la ciudad)"}.
        </p>
      )}
      <p className="mt-2 flex items-start gap-2 text-xs leading-snug">
        <Mountain className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
        <span>
          <span className="font-semibold">{ZONA_SEGURA.texto}</span>{" "}
          <a
            href={ZONA_SEGURA.url}
            target="_blank"
            rel="noopener noreferrer"
            title={ZONA_SEGURA.detalle}
            className="inline-flex items-center gap-1 text-muted-foreground underline decoration-dotted underline-offset-2"
          >
            {compacto ? "INDECI" : ZONA_SEGURA.fuente}
            <ExternalLink className="h-4 w-4" aria-hidden="true" />
          </a>
          {!compacto && <span className="block text-muted-foreground">{NOTA_MUNICIPALIDAD}</span>}
          {compacto && <span className="text-muted-foreground"> {NOTA_MUNICIPALIDAD}</span>}
        </span>
      </p>
      {hayPunto && fuentes ? (
        <p className="mt-2 text-xs leading-snug text-muted-foreground">
          Fuentes: {fuentes}
          {compacto ? "; toca un punto en el mapa para ver la suya." : "."}
        </p>
      ) : primeraCarga ? (
        <EsqLinea ancho="70%" className="mt-2 text-xs leading-snug" />
      ) : null}
    </section>
  );
}
