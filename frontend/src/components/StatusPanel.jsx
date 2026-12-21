import { useEffect, useRef, useState } from "react";
import { ChevronDown, ChevronRight, CircleAlert, Clock, CloudOff, Droplets, LifeBuoy, Megaphone, Plus, ShieldAlert, TriangleAlert, Waves, X } from "lucide-react";
import { Button } from "@/components/ui/button";
import { cn } from "@/lib/utils";
import { ENFEN_HEX, ZONA_OSCURO } from "@/map/palette";
import { fraseCorta } from "@/lib/zonaRio";
import { LEJOS_M, TONOS } from "@/lib/zonaAhora";
import { botonAlertas } from "@/lib/botonAlertas";
import { ATRIBUCION_SENAMHI } from "@/map/senamhi";
import { ENLACES_SENAMHI } from "@/map/enlacesSenamhi";
import FranjaPronostico from "@/components/FranjaPronostico";
import DiaSelector from "@/components/DiaSelector";
import TuZona from "@/components/TuZona";
import MedidorCaudal from "@/components/MedidorCaudal";
import BarrasLluvia from "@/components/BarrasLluvia";
import AcudirCercanos from "@/components/AcudirCercanos";
import ErrorBoundary, { AvisoFallo } from "@/components/ErrorBoundary";
import { ErrorCarga } from "@/components/EstadoCarga";
import { EsqLinea, EsqMedidor } from "@/components/Esqueleto";
import { Rotulo } from "@/components/Rotulo";
import { resumenSinRepetir } from "@/lib/lenguaje";
import { useAltoHoja } from "@/hooks/useAltoHoja";

const COLOR_AVISO = { aviso: "amarillo", alerta: "naranja", emergencia: "rojo" };
// la página oficial del aviso en el observatorio de SENAMHI (las de www.senamhi.gob.pe/?p=... ya no llevan)
const URL_AVISO = (referencia) => (referencia === "SENAMHI lluvia 24h" ? ENLACES_SENAMHI.aviso24h : ENLACES_SENAMHI.avisos);

// Las cuatro alturas de la hoja (Material: hoja estándar expansible; el mapa sigue vivo detrás):
//   plegado   lo mínimo para leer en 5 segundos: semáforo, titular, instrucción (en alerta o
//             emergencia), fuente y hora y el botón del nivel (~200-280 px: el mapa queda a la vista)
//   vistazo   + chips de distancia al río y a la zona, cómo activar el GPS y el pie
//   media     + los gráficos vivos: medidor del río, lluvia cerca de ti, a dónde acudir, pronóstico
//   completa  + avisos de SENAMHI, ríos con señales, resto del país, El Niño, "Qué significa esto",
//             Reportar, Ver alertas y la atribución literal de SENAMHI
// En el celular la hoja arranca plegada y el modo emergencia y "ver en el mapa" la pliegan (antes el
// "vistazo" ocupaba el 61 % de la pantalla y el mapa quedaba casi invisible); desde lg es una tarjeta
// a la izquierda que no tapa el mapa y arranca en "vistazo".
// Ahora la hoja solo está abierta (mostrando todo, altura "completa") o cerrada (el botón flotante
// "Alertas" de Mapa). Se cierra arrastrando la parte de arriba hacia abajo, con la X o con un
// clic fuera de ella.
const altura = "completa";
const ARRASTRE_PX = 40; // cuánto hay que arrastrar el asa hacia abajo para cerrar

// `aviso`: el dato puede estar atrasado (un comunicado o un índice viejo): con el reloj y en el
// color del texto, como el resto de lo atrasado de la hoja (no es un nivel de peligro: sin naranja)
function Explica({ titulo, children, pie, aviso }) {
  return (
    <div className="text-sm leading-snug">
      <span className="font-semibold">{titulo}</span> {children}
      {aviso && (
        <span className="mt-1 flex items-start gap-1 text-xs font-medium text-foreground">
          <Clock className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          <span>{aviso}</span>
        </span>
      )}
      {pie && <span className="block text-xs text-muted-foreground">{pie}</span>}
    </div>
  );
}

// Cada tarjeta de la hoja con su propio límite de error: si una falla al dibujarse, dice cuál y
// ofrece "Reintentar"; las demás siguen (el medidor roto no se lleva la lluvia ni "A dónde acudir").
function Tarjeta({ nombre, resetKey, children }) {
  return (
    <ErrorBoundary
      nombre={nombre}
      resetKey={resetKey}
      fallback={(f) => (
        <div className="px-4 pt-3">
          <AvisoFallo {...f} nombre={nombre} compacto />
        </div>
      )}
    >
      {children}
    </ErrorBoundary>
  );
}

export default function StatusPanel({
  p, // usePanorama(depto)
  zona, // useZonaAhora
  depto,
  ciudad, // la ciudad elegida (data/cities)
  gps, // { status, geolocate }
  pron,
  fechaMapa,
  rios = [], // ríos vigilados de la zona con el nivel de su zona: [{rio, estado}] (useRiosVigilados; [] mientras carga)
  dia,
  elegir,
  conDia = false, // si las capas de avisos o pronóstico están prendidas (el selector de día tiene sentido)
  diaEnHoja = false, // desde lg el día va arriba al centro del mapa; con el mapa estrecho (una página abierta al lado), aquí
  onElNino, // () -> abre el panel de El Niño en gráficos
  onVerRio, // (rio) -> prende las capas del río y de sus zonas y lleva el mapa hasta él
  onAccion, // (accion) -> el botón del nivel (zona | pasar | acudir | avisos)
  verPunto, // ({lat, lon, clave}) -> centra el mapa en un punto de "A dónde acudir"
  pedido, // { vez, altura, forzar, seccion } desde Mapa (modo emergencia, botón del nivel)
  tope, // clase de alto máximo en pantallas bajas (no tapar el chip del nowcasting)
  onReportar,
  onVerAlertas,
  onReintentar,
  onCerrar, // () -> la hoja vuelve a ser el botón flotante de alertas
}) {
  const [abierto, setAbierto] = useState(false); // "Qué significa esto"
  const hojaRef = useRef(null);
  const acudirRef = useRef(null);
  useAltoHoja(hojaRef);

  // el botón "A dónde acudir" del nivel pide bajar hasta esa sección
  useEffect(() => {
    if (pedido?.seccion !== "acudir") return;
    // la tarjeta recién se monta: se baja hasta ella en el cuadro siguiente
    requestAnimationFrame(() => acudirRef.current?.scrollIntoView({ block: "start", behavior: "smooth" }));
  }, [pedido]);

  // clic o toque fuera de la hoja: se cierra (captura: Leaflet corta la propagación en el mapa)
  useEffect(() => {
    if (!onCerrar) return undefined;
    const alPulsar = (e) => {
      if (hojaRef.current && !hojaRef.current.contains(e.target)) onCerrar();
    };
    document.addEventListener("pointerdown", alPulsar, true);
    return () => document.removeEventListener("pointerdown", alPulsar, true);
  }, [onCerrar]);

  // "Ver en el mapa" cierra la hoja (abierta tapa el río) y lleva el mapa hasta el río
  const verRio = (rio) => {
    onCerrar?.();
    onVerRio?.(rio);
  };
  // "Ver en el mapa" de un punto de "A dónde acudir": igual, primero se cierra
  const verPuntoPlegando = verPunto
    ? (punto) => {
        onCerrar?.();
        verPunto(punto);
      }
    : undefined;

  // arrastre del asa con el puntero: la hoja sigue al dedo (transform) y al soltar hacia abajo
  // se cierra
  const arrastre = useRef(null);
  const alBajarPuntero = (e) => {
    if (e.button != null && e.button !== 0) return;
    arrastre.current = { y0: e.clientY, dy: 0, id: e.pointerId };
    e.currentTarget.setPointerCapture?.(e.pointerId);
    hojaRef.current?.classList.add("arrastrando");
  };
  const alMoverPuntero = (e) => {
    const a = arrastre.current;
    if (!a || a.id !== e.pointerId) return;
    a.dy = e.clientY - a.y0;
    const dy = Math.max(0, Math.min(160, a.dy));
    if (hojaRef.current) hojaRef.current.style.transform = `translateY(${dy}px)`;
  };
  const alSoltarPuntero = (e) => {
    const a = arrastre.current;
    if (!a || a.id !== e.pointerId) return;
    arrastre.current = null;
    if (hojaRef.current) {
      hojaRef.current.style.transform = "";
      hojaRef.current.classList.remove("arrastrando");
    }
    if (a.dy >= ARRASTRE_PX) onCerrar?.();
  };

  const nivel = zona?.nivel ?? "sin_dato";
  const fuerte = zona?.fuerte;
  const medidor = zona?.medidor ?? null;
  const riosConSenales = (rios ?? []).filter((r) => r?.estado && r.estado.nivel !== "sin_senales");
  const avisosZona = p.avisosAqui ?? [];
  const lluviaZona = p.lluviaAqui ?? [];
  const masLluvia = lluviaZona.length - 3;
  const alertasCargadas = p.alertas != null;
  const alertasFallaron = !alertasCargadas && (Boolean(p.errores?.alertas) || /^No se pudo/.test(p.local ?? ""));
  // el botón del pie: "No hay alertas ahora" solo si SIFEC pudo revisar sus fuentes (lib/botonAlertas.js)
  const botonPie = botonAlertas(p);
  // lo que no se pudo leer: lo que ya dice "Tu zona ahora" bajo el titular (zona.notas) no se repite
  const notasZona = new Set(zona?.notas ?? []);
  const avisosFuentes = (p.avisos ?? []).filter((a) => !notasZona.has(a));
  // El Niño: consultando (primera carga), no se pudo, sin comunicado o con dato. "En camino" lo dice
  // p.listos (la consulta del comunicado no terminó nunca); sin él, se deduce de las alertas
  const enfenEnCamino = p.listos ? !p.listos.enfen : p.alertas == null && !alertasFallaron;
  const estadoEnfen = p.enfen ? "ok" : p.errores?.enfen ? "error" : enfenEnCamino ? "cargando" : "sin_dato";
  // "Reintentar" de la tarjeta: zona.reintentar olvida las consultas de la zona y vuelve a pedir todo
  // (también p.refresh y los ríos vigilados) y devuelve una promesa que termina cuando terminan, así el
  // botón dice "Reintentando…" hasta entonces; sin él, onReintentar (p.refresh)
  const reintentarZona = () => (zona?.reintentar ? zona.reintentar() : onReintentar?.());
  // Medidor del río. Si la medición de ANA (o los cauces, sin los que no se sabe cuál es tu río) no
  // se pudo consultar, no es "sin medición": el medidor no se dibuja vacío y se dice que falló. Si el
  // titular ya lo dice ("No se pudo consultar los ríos de ANA", con Reintentar), no se repite.
  const sinFila = !medidor?.c;
  const caudalesFallaron = zona?.consultas?.caudales === "error";
  const caucesFallaron = zona?.consultas?.cauces === "error" && !medidor;
  const titularDiceRios = zona?.titular?.origen === "error" && (zona?.error === "caudales" || zona?.error === "cauces");
  const textoFalloMedidor =
    !sinFila || titularDiceRios
      ? null
      : caudalesFallaron && (medidor || zona?.hayRios)
        ? "No se pudo consultar la medición de ANA. Revisa tu conexión."
        : caucesFallaron
          ? "No se pudo consultar los ríos cercanos: falta la distancia al río y su medidor. Revisa tu conexión."
          : null;
  // si "Tu zona ahora" ya lo dice bajo el titular (con su Reintentar), aquí no se repite
  const falloMedidor = textoFalloMedidor && !notasZona.has(textoFalloMedidor) ? textoFalloMedidor : null;
  const ocultarMedidor = sinFila && (caudalesFallaron || titularDiceRios);
  // el esqueleto del medidor solo si se espera un medidor: hay río principal o uno a 30 km o menos, o
  // todavía no se sabe (los cauces cargan). Sin río cerca, el esqueleto aparecía y desaparecía. Un río
  // sin estación de medición (zona.sinEstacion: el Moche en Trujillo) no tendrá lecturas: no se espera.
  const rioEsperado =
    Boolean(medidor) ||
    (zona?.cercano?.metros != null && zona.cercano.metros <= LEJOS_M && !zona.cercano.soloTrazo && !zona?.sinEstacion) ||
    zona?.consultas?.cauces === "cargando";
  const medidorCargando =
    Boolean(medidor?.cargando) || (Boolean(zona?.cargando) && !medidor && rioEsperado && !falloMedidor && !ocultarMedidor);
  // ríos vigilados: consultando ([] sin afirmar que no hay) o no se pudo (se dice, con Reintentar)
  const riosFallaron = Boolean(rios?.error);
  const origen = zona?.origen ?? null;
  const desdeTxt = zona?.porGps ? "desde tu ubicación" : `desde el centro de ${ciudad?.name ?? "la ciudad"} (activa tu ubicación para afinar)`;
  const botonVer = (rio) =>
    onVerRio && (
      <button type="button" onClick={() => verRio(rio)} className="whitespace-nowrap text-xs text-muted-foreground underline hover:text-foreground">
        Ver en el mapa
      </button>
    );

  const resumenServidor =
    zona?.resumenBd && zona.resumenBd.titular !== zona.titular?.texto ? resumenSinRepetir(zona.resumenBd.titular, zona.resumenBd.detalle, [p.local]) : "";

  const acudir = origen && (
    <section ref={acudirRef} className="scroll-mt-2 px-4 pt-3" aria-label="A dónde acudir">
      <Rotulo icono={LifeBuoy}>A dónde acudir</Rotulo>
      <Tarjeta nombre="a dónde acudir" resetKey={depto}>
        <AcudirCercanos lat={origen[0]} lon={origen[1]} desde={desdeTxt} compacto onVerEnMapa={verPuntoPlegando} className="mt-1" />
      </Tarjeta>
    </section>
  );

  return (
    <div className="pointer-events-none absolute inset-x-0 bottom-0 z-[600] lg:bottom-4 lg:left-4 lg:right-auto lg:w-[420px] lg:max-w-[calc(100%-2rem)]">
      <div
        ref={hojaRef}
        data-tapa-mapa="abajo"
        data-altura={altura}
        className={cn(
          "hoja hoja-entra pointer-events-auto relative flex flex-col overflow-hidden rounded-t-2xl border border-border bg-card shadow-panel lg:rounded-2xl",
          `tz-${nivel}`,
          nivel === "emergencia" && "es-emergencia",
          "max-h-[88vh] lg:max-h-[80vh]",
          tope
        )}
        // en alerta o emergencia, el tinte del nivel sobre el blanco de la tarjeta (la hoja sigue
        // opaca: .tz-suave solo, sin fondo debajo, dejaba ver el mapa a través del texto)
        style={fuerte ? { background: "linear-gradient(var(--nv-suave), var(--nv-suave)), hsl(var(--card))" } : undefined}
      >
        <div className="hoja-franja shrink-0" aria-hidden="true" />
        {/* asa: arrastrarla hacia abajo cierra la hoja (Escape o Enter, con teclado) */}
        <div className="flex shrink-0 items-center px-2">
          <div
            role="button"
            tabIndex={0}
            aria-label="Arrastra hacia abajo para cerrar las alertas"
            className="hoja-arrastre flex flex-1 cursor-grab justify-center py-3"
            style={{ touchAction: "none" }}
            onPointerDown={alBajarPuntero}
            onPointerMove={alMoverPuntero}
            onPointerUp={alSoltarPuntero}
            onPointerCancel={alSoltarPuntero}
            onKeyDown={(e) => {
              if (e.key === "ArrowDown" || e.key === "Enter" || e.key === " " || e.key === "Escape") {
                e.preventDefault();
                onCerrar?.();
              }
            }}
          >
            <span className="hoja-asa" />
          </div>
          <div className="absolute right-2 top-2 flex items-center">
            {onCerrar && (
              <Button variant="ghost" size="icon" className="h-8 w-8" onClick={onCerrar} aria-label="Cerrar las alertas">
                <X className="h-4 w-4" />
              </Button>
            )}
          </div>
        </div>

        <div className="min-h-0 flex-1 overflow-y-auto overscroll-contain pb-2">
          {/* "Tu zona ahora": consultando -> su esqueleto; no se pudo -> el titular lo dice y lleva
              "Reintentar" (antes un enlace suelto aquí abajo) */}
          {zona && (
            <Tarjeta nombre="el estado de tu zona" resetKey={depto}>
              <TuZona
                zona={zona}
                depto={depto}
                gps={gps}
                plegado={altura === "plegado"}
                onAccion={onAccion}
                onVerRio={onVerRio ? verRio : null}
                onReintentar={reintentarZona}
              />
            </Tarjeta>
          )}

          {altura !== "plegado" && altura !== "vistazo" && (
            <>
              {/* en alerta o emergencia, a dónde acudir va primero */}
              {fuerte && acudir}
              {/* medidor del río: consultando -> su esqueleto; ANA no respondió -> se dice, con
                  Reintentar; sin lectura vigente -> el medidor vacío con la última lectura y su edad */}
              {falloMedidor ? (
                <div className="px-4 pt-3">
                  <ErrorCarga compacto texto={falloMedidor} onReintentar={reintentarZona} />
                </div>
              ) : ocultarMedidor ? null : medidorCargando && sinFila ? (
                <EsqMedidor />
              ) : (
                medidor && (
                  <Tarjeta nombre="el medidor del río" resetKey={depto}>
                    <MedidorCaudal
                      c={medidor.c}
                      rio={medidor.rio}
                      estado={medidor.estado ?? zona?.principal?.est?.zona ?? null}
                      estacion={medidor.estacion}
                      km={medidor.km}
                      ultima={medidor.ultima}
                      fresca={medidor.fresca}
                      suelta={medidor.suelta}
                      viejo={p.desactualizado}
                    />
                  </Tarjeta>
                )
              )}
              <Tarjeta nombre="la lluvia cerca de ti" resetKey={depto}>
                <BarrasLluvia
                  origen={origen}
                  porGps={zona?.porGps}
                  ciudad={ciudad?.name}
                  depto={depto}
                  hora={p.lluviaActualizada}
                  vieja={p.lluviaDesactualizada}
                />
              </Tarjeta>
              {!fuerte && acudir}
              <Tarjeta nombre="el pronóstico" resetKey={depto}>
                <FranjaPronostico pron={pron} fechaMapa={fechaMapa} />
              </Tarjeta>
              {conDia && dia && elegir && (
                <div className={cn("px-4 pt-3", !diaEnHoja && "lg:hidden")}>
                  <Rotulo>Día de los avisos y del pronóstico en el mapa</Rotulo>
                  <DiaSelector valor={dia} onCambiar={(v) => elegir("avisos", v)} className="mt-1 shadow-none" />
                </div>
              )}
            </>
          )}

          {altura === "completa" && (
            <>
              <div className="space-y-2 px-4 pt-4 text-sm text-muted-foreground">
                <Rotulo>Qué dicen las fuentes hoy</Rotulo>
                <p className={alertasCargadas ? "text-foreground" : "text-muted-foreground"}>{p.local}</p>
                {/* el titular largo (<= 240) y el detalle de la BD; la tarjeta de arriba lleva solo
                    titular_corto (<= 110), así que aquí va lo que no cabía. El detalle del worker
                    repite el titular: va una sola vez, y sin la frase de la zona de arriba
                    (lib/lenguaje.js resumenSinRepetir) */}
                {resumenServidor && (
                  <p className="text-foreground">
                    {resumenServidor}{" "}
                    <span className="text-xs text-muted-foreground">
                      (resumen {zona.resumenBd.origen === "llm" ? "redactado automáticamente con las cifras oficiales" : "del servidor de SIFEC"})
                    </span>
                  </p>
                )}
                {/* fuentes que no se pudieron leer: no son un nivel de peligro (gris, sin naranja) */}
                {avisosFuentes.map((a) => (
                  <p key={a} className="flex gap-2 text-foreground">
                    <CloudOff className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
                    <span>{a}</span>
                  </p>
                ))}
                {riosFallaron && (
                  <ErrorCarga
                    compacto
                    texto={`No se pudo consultar los ríos vigilados${depto ? ` de ${depto}` : ""}. Revisa tu conexión.`}
                    onReintentar={rios.reintentar}
                  />
                )}
                {avisosZona.map((a) => (
                  <p key={a.referencia} className="flex gap-2 text-foreground">
                    <Megaphone className="mt-0.5 h-4 w-4 shrink-0" style={{ color: TONOS[a.nivel]?.tinta }} aria-hidden="true" />
                    <span>
                      <span className="font-semibold">Aviso {COLOR_AVISO[a.nivel]} (según SENAMHI):</span> {a.detalle}.{" "}
                      <a href={URL_AVISO(a.referencia)} target="_blank" rel="noopener noreferrer" className="whitespace-nowrap text-xs text-muted-foreground underline">
                        Ver el aviso oficial
                      </a>
                    </span>
                  </p>
                ))}
                {riosConSenales.map(({ rio, estado }) => {
                  const f = fraseCorta(rio, estado);
                  return (
                    <p key={rio.id} className="flex gap-2 text-foreground">
                      <Waves className="mt-0.5 h-4 w-4 shrink-0" style={{ color: ZONA_OSCURO[estado.nivel] }} aria-hidden="true" />
                      <span>
                        <span className="font-semibold">{f.texto}</span>
                        {f.accion ? ` ${f.accion}` : ""} {botonVer(rio)}
                      </span>
                    </p>
                  );
                })}
                {/* lluvia medida sobre la referencia: no es un aviso oficial, no lleva enlace a uno */}
                {lluviaZona.slice(0, 3).map((a) => (
                  <p key={a.referencia} className="flex gap-2 text-foreground">
                    <Droplets className="mt-0.5 h-4 w-4 shrink-0" style={{ color: TONOS.aviso.tinta }} aria-hidden="true" />
                    <span>
                      <span className="font-semibold">Lluvia medida:</span> {a.detalle}
                    </span>
                  </p>
                ))}
                {masLluvia > 0 && (
                  <p className="pl-6 text-foreground">
                    {masLluvia === 1
                      ? `Y 1 estación más en ${depto} pasó la referencia de SENAMHI.`
                      : `Y ${masLluvia} estaciones más en ${depto} pasaron la referencia de SENAMHI.`}
                  </p>
                )}
                {p.pais && <p>{p.pais}</p>}
                {p.lluvia && (
                  <p className="flex gap-2">
                    <Droplets className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
                    <span>{p.lluvia.frase}</span>
                  </p>
                )}
              </div>

              {/* El Niño: contexto de meses, no de hoy (en escritorio ya está en la barra lateral) */}
              <div className="px-4 pt-3">
                <button
                  type="button"
                  onClick={onElNino}
                  className="flex w-full items-center gap-3 rounded-xl border border-border bg-card px-3 py-2 text-left transition-colors hover:bg-accent motion-reduce:transition-none"
                >
                  <span
                    className="grid h-8 w-8 shrink-0 place-items-center rounded-full"
                    style={{ background: ENFEN_HEX[p.enfen?.corto] ?? "#9CA3AF", color: TONOS.sin_dato.sobre }}
                    aria-hidden="true"
                  >
                    <ShieldAlert className="h-4 w-4" />
                  </span>
                  <span className="min-w-0 flex-1 leading-tight">
                    <span className="block text-xs text-muted-foreground">{p.enfen?.quien ?? "El Niño costero"} (ENFEN)</span>
                    {estadoEnfen === "ok" && <span className="font-semibold">{p.enfen.corto}</span>}
                    {estadoEnfen === "cargando" && (
                      <>
                        <EsqLinea className="w-24 font-semibold" />
                        <span className="sr-only">Consultando el comunicado</span>
                      </>
                    )}
                    {estadoEnfen === "error" && <span className="text-muted-foreground">No se pudo consultar</span>}
                    {estadoEnfen === "sin_dato" && <span className="font-semibold">Sin dato</span>}
                    {p.mar && <span className="block text-xs text-muted-foreground">Mar frente a la costa norte: {p.mar.corto}</span>}
                  </span>
                  <span className="text-xs text-muted-foreground">Ver gráficos</span>
                  <ChevronRight className="h-4 w-4 text-muted-foreground" aria-hidden="true" />
                </button>
              </div>

              <button
                type="button"
                onClick={() => setAbierto((a) => !a)}
                className="flex w-full items-center gap-2 px-4 pb-2 pt-3 text-left text-xs font-medium text-muted-foreground hover:text-foreground"
                aria-expanded={abierto}
              >
                {abierto ? <ChevronDown className="h-4 w-4" aria-hidden="true" /> : <ChevronRight className="h-4 w-4" aria-hidden="true" />}
                Qué significa esto
              </button>
              {abierto && (
                <div className="space-y-3 px-4 pb-3">
                  {p.enfen && (
                    <Explica titulo={p.enfen.titulo + "."} pie={p.enfen.fuente} aviso={p.enfen.atrasado ? "Puede haber un comunicado más nuevo." : null}>
                      {p.enfen.explica} {p.enfen.accion}
                    </Explica>
                  )}
                  {p.mar && (
                    <Explica titulo="Mar frente a la costa norte:" pie={p.mar.detalle} aviso={p.mar.atrasado}>
                      {p.mar.frase} Un mar más caliente suele traer lluvias fuertes a la costa norte y a las partes altas que miran
                      al mar (como el oeste de Cajamarca), sobre todo de diciembre a abril.
                    </Explica>
                  )}
                  {p.pacifico && (
                    <Explica titulo={p.pacifico.frase} pie={p.pacifico.detalle}>
                      Es el índice mundial de El Niño; para las lluvias del norte del Perú pesa más el mar frente a nuestra costa.
                    </Explica>
                  )}
                  <p className="text-xs text-muted-foreground">
                    Las alertas de ríos usan los niveles de ANA. Los avisos (amarillo, naranja y rojo) vienen de SENAMHI, y SIFEC
                    los resume en palabras simples: el aviso oficial es el que publica SENAMHI. “Atentos a la lluvia” es otra cosa:
                    una estación automática de SENAMHI midió más lluvia que la referencia que SENAMHI usa para ese lugar, en la
                    última hora o sumando las últimas 6 horas. Esa referencia cambia de un lugar a otro: es baja donde casi no
                    llueve (1 mm en una hora en partes de la costa) y alta en la selva (hasta 25 mm). No es un aviso oficial, es la
                    lectura de una sola estación (que puede fallar) y en temporada de lluvias puede pasar varias veces. Ante una
                    emergencia, sigue las indicaciones de SENAMHI, INDECI y Defensa Civil.
                  </p>
                  <p className="text-xs text-muted-foreground">
                    En el mapa, un círculo con borde amarillo, naranja o rojo marca una zona con aviso de SENAMHI: la gota quiere
                    decir que puede llover en algún momento dentro de esa zona, no en toda ni todo el día. Los círculos blancos son
                    el pronóstico de SENAMHI para cada localidad (hoy, mañana y pasado); con borde punteado, SENAMHI escribe
                    «tendencia a»: es posible, no seguro. Las manchas azules con borde punteado son el nowcasting de SENAMHI: una
                    estimación experimental de las próximas 2 horas, no un aviso.
                  </p>
                  {rios.length > 0 && (
                    <p className="text-xs text-muted-foreground">
                      Las franjas junto al río Mashcón marcan la zona que podría inundarse si el río se desborda. Las rayadas son
                      una estimación de SIFEC hecha con el relieve; las lisas vienen del estudio de INDECI de 2005 para la ciudad;
                      ninguna es un mapa oficial vigente. Se pintan de ámbar cuando hay señales en la cuenca (lluvia fuerte medida,
                      aviso naranja o rojo de SENAMHI por lluvias, el río cerca de su nivel de alerta o un aviso hidrológico
                      amarillo), de naranja o rojo solo cuando ANA mide el río sobre su nivel de alerta o de emergencia o SENAMHI
                      emite un aviso hidrológico naranja o rojo, y de azul cuando no hay señales (siguen siendo zonas que podrían
                      inundarse). Los rombos con un año son desbordes y daños pasados documentados.
                    </p>
                  )}
                  <p className="text-xs text-muted-foreground">
                    El medidor del río compara la última lectura de ANA con los niveles de alerta y emergencia que ANA publica para
                    esa estación; “cerca” (80 % del caudal de alerta) es un criterio de SIFEC. Las distancias al río y a la zona
                    son en línea recta desde tu ubicación o desde el centro de la ciudad elegida.
                  </p>
                </div>
              )}

              {/* Reportar dentro de la hoja (desde lg es el botón flotante) */}
              <div className="px-4 pb-3 lg:hidden">
                <Button className="w-full" onClick={onReportar}>
                  <Plus className="h-4 w-4" aria-hidden="true" />
                  Reportar incidente
                </Button>
              </div>

              <Button
                variant="ghost"
                disabled={!botonPie.activo}
                onClick={onVerAlertas}
                className={cn(
                  "h-auto w-full justify-start gap-2 rounded-none border-t border-border py-3 text-left",
                  // en el color del nivel solo cuando lleva a algo; consultando, sin alertas, sin poder
                  // revisarlo todo o con la consulta caída, en gris y legible (sin la opacidad de desactivado)
                  botonPie.activo ? [`tz-${nivel}`, "tz-tinta"] : "text-muted-foreground disabled:opacity-100"
                )}
              >
                {botonPie.estado === "duda" ? (
                  <CircleAlert className="h-4 w-4 shrink-0" aria-hidden="true" />
                ) : botonPie.estado === "error" ? (
                  <CloudOff className="h-4 w-4 shrink-0" aria-hidden="true" />
                ) : (
                  <TriangleAlert className="h-4 w-4 shrink-0" aria-hidden="true" />
                )}
                <span className="min-w-0 whitespace-normal">{botonPie.texto}</span>
                {botonPie.activo && <ChevronRight className="ml-auto h-4 w-4 shrink-0" aria-hidden="true" />}
              </Button>
            </>
          )}

          {/* Fuentes y la leyenda literal que exigen los términos de SENAMHI (también en el panel de
              capas). Al final del contenido, no fija abajo: a 12 px son 4 líneas en el celular y fija
              le quitaba ~80 px a la hoja todo el tiempo. La hoja ya no tiene alturas: siempre va completa */}
          <p className="border-t border-border px-4 pb-1 pt-2 text-xs leading-snug text-muted-foreground">
            Fuentes: SENAMHI, ANA, ENFEN, IGP, NOAA y NASA. {ATRIBUCION_SENAMHI}
          </p>
        </div>
      </div>
    </div>
  );
}
