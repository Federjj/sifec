import { useEffect, useRef, useState } from "react";
import {
  ChevronDown,
  ChevronRight,
  CircleAlert,
  Clock,
  CloudOff,
  Droplets,
  Loader2,
  LocateFixed,
  Megaphone,
  PanelLeftClose,
  Plus,
  TriangleAlert,
  Waves,
} from "lucide-react";
import { Button } from "@/components/ui/button";
import AcudirCercanos from "@/components/AcudirCercanos";
import AvisoQuebrada from "@/components/AvisoQuebrada";
import BarrasLluvia from "@/components/BarrasLluvia";
import CitySelector from "@/components/CitySelector";
import DiaSelector from "@/components/DiaSelector";
import ErrorBoundary, { AvisoFallo } from "@/components/ErrorBoundary";
import EscalaNivel from "@/components/EscalaNivel";
import { ErrorCarga } from "@/components/EstadoCarga";
import { EsqLinea, EsqMedidor } from "@/components/Esqueleto";
import FranjaPronostico from "@/components/FranjaPronostico";
import MedidorCaudal from "@/components/MedidorCaudal";
import Seccion from "@/components/Seccion";
import { DetalleZona, ResumenZona } from "@/components/TuZona";
import { useQuebrada } from "@/hooks/useQuebrada";
import { ENLACES_SENAMHI } from "@/map/enlacesSenamhi";
import { ATRIBUCION_SENAMHI } from "@/map/senamhi";
import { botonAlertas } from "@/lib/botonAlertas";
import { FRASES_RIO_PAIS, cerrarFrase } from "@/lib/lenguaje";
import { cn } from "@/lib/utils";
import { LEJOS_M, TONOS, incluyeFrase, resumenServidor } from "@/lib/zonaAhora";
import { fraseCorta } from "@/lib/zonaRio";

// La página oficial del aviso en el observatorio de SENAMHI (las de www.senamhi.gob.pe/?p=... ya no llevan)
const urlAviso = (referencia) => (referencia === "SENAMHI lluvia 24h" ? ENLACES_SENAMHI.aviso24h : ENLACES_SENAMHI.avisos);
// nivel de la zona de un río (lib/zonaRio.js) -> tinta de su nivel
const TINTA_ZONA = { atentos: TONOS.aviso.tinta, alerta: TONOS.alerta.tinta, emergencia: TONOS.emergencia.tinta };

// Cada parte con su propio límite de error: si una falla al dibujarse, dice cuál y ofrece "Reintentar";
// las demás siguen (la regla del río rota no se lleva la lluvia ni "A dónde acudir").
function Parte({ nombre, resetKey, children }) {
  return (
    <ErrorBoundary
      nombre={nombre}
      resetKey={resetKey}
      fallback={(f) => (
        <div className="border-t border-border py-5">
          <AvisoFallo {...f} nombre={nombre} compacto />
        </div>
      )}
    >
      {children}
    </ErrorBoundary>
  );
}

// Lo que dice una fuente, en una fila: el ícono (con la tinta del nivel si lo hay) y la frase.
function Dice({ Icono, tinta, children }) {
  return (
    <li className="flex items-start gap-2.5">
      <Icono className={cn("mt-0.5 h-4 w-4 shrink-0", !tinta && "text-muted-foreground")} style={tinta ? { color: tinta } : undefined} aria-hidden="true" />
      <span className="min-w-0">{children}</span>
    </li>
  );
}

// `aviso`: el dato puede estar atrasado (un comunicado o un índice viejo): con el reloj y en el color del
// texto (no es un nivel de peligro: sin naranja)
function Explica({ titulo, children, pie, aviso }) {
  return (
    <div>
      <span className="font-semibold">{titulo}</span> {children}
      {aviso && (
        <span className="mt-1 flex items-start gap-1.5 text-xs font-medium">
          <Clock className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          <span>{aviso}</span>
        </span>
      )}
      {pie && <span className="block text-xs text-muted-foreground">{pie}</span>}
    </div>
  );
}

// Todo lo que SIFEC sabe de tu zona, de lo urgente a lo que da contexto: el nivel y por qué, el río en su
// regla, la lluvia de las estaciones, los próximos días, a dónde acudir (en alerta o emergencia va antes
// que nada), qué dice cada fuente, El Niño y cómo se lee el mapa. Va en la columna fija del escritorio
// (ColumnaZona) y dentro de la hoja del celular (components/HojaZona.jsx, `enHoja`: ahí el resumen del
// nivel es la cabecera de la hoja).
export default function PanelZona({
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
  enHoja = false,
  onElNino, // () -> abre el panel de El Niño en gráficos
  onVerRio, // (rio) -> prende las capas del río y de sus zonas y lleva el mapa hasta él
  onAccion, // (accion) -> el botón del nivel (zona | pasar | acudir | avisos)
  verPunto, // ({lat, lon, clave}) -> centra el mapa en un punto de "A dónde acudir"
  pedido, // { vez, seccion } desde Mapa (el botón del nivel)
  onReportar,
  onVerAlertas,
  onReintentar,
}) {
  const [abierto, setAbierto] = useState(false); // "Cómo se lee esto"
  const acudirRef = useRef(null);

  // el botón "A dónde acudir" del nivel pide bajar hasta esa sección
  useEffect(() => {
    if (pedido?.seccion !== "acudir") return;
    // la sección recién se monta: se baja hasta ella en el cuadro siguiente
    requestAnimationFrame(() => acudirRef.current?.scrollIntoView({ block: "start", behavior: "smooth" }));
  }, [pedido]);

  const nivel = zona?.nivel ?? "sin_dato";
  const cargando = zona?.titular?.origen === "cargando";
  const fuerte = zona?.fuerte;
  const medidor = zona?.medidor ?? null;
  const riosConSenales = (rios ?? []).filter((r) => r?.estado && r.estado.nivel !== "sin_senales");
  const avisosZona = p.avisosAqui ?? [];
  const hidroZona = p.hidroAqui ?? [];
  const lluviaZona = p.lluviaAqui ?? [];
  const masLluvia = lluviaZona.length - 3;
  const alertasCargadas = p.alertas != null;
  const alertasFallaron = !alertasCargadas && (Boolean(p.errores?.alertas) || /^No se pudo/.test(p.local ?? ""));
  // el botón del pie: "No hay alertas ahora" solo si SIFEC pudo revisar sus fuentes (lib/botonAlertas.js)
  const botonPie = botonAlertas(p);
  // lo que no se pudo leer: lo que ya dice "Tu zona" (zona.notas y la nota del corte largo de ANA) no se repite
  const notasZona = new Set([...(zona?.notas ?? []), zona?.notaAna].filter(Boolean));
  // una falla de un lector que ya va en el titular (origen fuente_caida) no se repite aquí; tampoco la que el
  // titular dice tras dos puntos, en minúscula ("En Cajamarca: ningún teléfono con la app SIFEC confirma los
  // caudales de ANA desde las 13:35.": lib/zonaAhora.js incluyeFrase)
  const titularTexto = zona?.titular?.texto ?? "";
  // en un corte largo de ANA la tarjeta lo dice una sola vez (su titular o zona.notaAna): aquí no va la falla
  // de ANA ni, del resumen del servidor, la oración que lo dice con otras palabras
  const anaDicha = Boolean(zona?.anaLarga);
  const textosAna = new Set(anaDicha ? (p.fallasFuentes ?? []).filter((f) => f?.codigo === "ana").map((f) => f.texto) : []);
  const avisosFuentes = (p.avisos ?? []).filter((a) => !notasZona.has(a) && !textosAna.has(a) && !incluyeFrase(titularTexto, a));
  // El Niño: consultando (primera carga), no se pudo, sin comunicado o con dato. "En camino" lo dice
  // p.listos (la consulta del comunicado no terminó nunca); sin él, se deduce de las alertas
  const enfenEnCamino = p.listos ? !p.listos.enfen : p.alertas == null && !alertasFallaron;
  const estadoEnfen = p.enfen ? "ok" : p.errores?.enfen ? "error" : enfenEnCamino ? "cargando" : "sin_dato";
  // "Reintentar" de la tarjeta: zona.reintentar olvida las consultas de la zona y vuelve a pedir todo
  // (también p.refresh y los ríos vigilados) y devuelve una promesa que termina cuando terminan, así el
  // botón dice "Reintentando…" hasta entonces; sin él, onReintentar (p.refresh)
  const reintentarZona = () => (zona?.reintentar ? zona.reintentar() : onReintentar?.());
  // Medidor del río. Si la medición de ANA (o los cauces, sin los que no se sabe cuál es tu río) no
  // se pudo consultar, no es "sin medición": la regla no se dibuja vacía y se dice que falló. Si el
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
  // si "Tu zona" ya lo dice bajo el titular (con su Reintentar), aquí no se repite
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
  // "Las zonas junto al río" se explican (con su límite) si hay ríos vigilados o si el río más cercano
  // tiene zonas (las estimadas con el relieve de Piura, Huancavelica, Arequipa...)
  const hayZonas = rios.length > 0 || Boolean(zona?.d?.zona);
  const origen = zona?.origen ?? null;
  // el aviso de SENAMHI de posibles huaicos en el mismo punto (hooks/useQuebrada.js): va aparte del nivel
  // de la zona. Dentro de una de sus zonas o a 1 km o menos, debajo de la tarjeta del nivel (en alerta o
  // emergencia, después de "A dónde acudir"); si no, una línea en gris después de "Próximos días"
  // (components/AvisoQuebrada.jsx)
  const porGps = Boolean(zona?.porGps);
  const quebrada = useQuebrada({ origen, grupo: porGps ? "gps" : ciudad?.name ?? null });
  const desdeTxt = zona?.porGps ? "desde tu ubicación" : `desde el centro de ${ciudad?.name ?? "la ciudad"} (activa tu ubicación para afinar)`;
  // sin las oraciones que ya dicen la frase de la zona (p.local), el titular de la tarjeta, sus chips y sus
  // notas: con un departamento sin lecturas de ANA, "No sabemos cómo están los ríos de Ucayali: ..." iba en los
  // dos; "SENAMHI marca en naranja su estación Huallape...", en el chip y aquí (lib/zonaAhora.js resumenServidor)
  const resumenBd = resumenServidor(zona, p);

  const acudir = origen && (
    <Seccion ref={acudirRef} titulo="A dónde acudir">
      <Parte nombre="a dónde acudir" resetKey={depto}>
        <AcudirCercanos lat={origen[0]} lon={origen[1]} desde={desdeTxt} compacto onVerEnMapa={verPunto} />
      </Parte>
    </Seccion>
  );

  return (
    <div>
      {zona && (
        <Parte nombre="el estado de tu zona" resetKey={depto}>
          {!enHoja && (
            <div className={cn("rounded-xl p-4", `tz-${nivel}`, cargando || nivel === "sin_dato" ? "bg-muted" : "tz-suave")}>
              <ResumenZona zona={zona} />
              {!cargando && <EscalaNivel nivel={nivel} className="mt-4" />}
            </div>
          )}
          <DetalleZona
            zona={zona}
            depto={depto}
            gps={gps}
            conEscala={enHoja}
            onAccion={onAccion}
            onVerRio={onVerRio}
            onReintentar={reintentarZona}
            className={cn("pb-5", !enHoja && "pt-3")}
          />
        </Parte>
      )}

      {/* en alerta o emergencia, a dónde acudir va primero (antes que el aviso de huaicos, que no cambia el nivel) */}
      {fuerte && acudir}

      {/* el aviso de huaicos si estás en una de sus zonas o a 1 km o menos (si no, no dibuja nada aquí) */}
      <Parte nombre="el aviso de huaicos" resetKey={depto}>
        <AvisoQuebrada q={quebrada} posicion="arriba" porGps={porGps} ciudad={ciudad?.name ?? null} />
      </Parte>

      {/* el río en su regla: consultando -> su esqueleto; ANA no respondió -> se dice, con Reintentar; sin
          lectura vigente -> la regla vacía con la última lectura y su edad */}
      {falloMedidor ? (
        <div className="border-t border-border py-5">
          <ErrorCarga compacto texto={falloMedidor} onReintentar={reintentarZona} />
        </div>
      ) : ocultarMedidor ? null : medidorCargando && sinFila ? (
        <EsqMedidor />
      ) : (
        medidor && (
          <Parte nombre="el medidor del río" resetKey={depto}>
            <MedidorCaudal
              c={medidor.c}
              rio={medidor.rio}
              estado={medidor.estado ?? zona?.principal?.est?.zona ?? null}
              estacion={medidor.estacion}
              km={medidor.km}
              ultima={medidor.ultima}
              fresca={medidor.fresca}
              suelta={medidor.suelta}
              viejo={medidor.viejo}
              corteLargo={Boolean(zona?.anaLarga)}
              otroRio={medidor.otroRio}
            />
          </Parte>
        )
      )}
      <Parte nombre="la lluvia cerca de ti" resetKey={depto}>
        <BarrasLluvia origen={origen} porGps={zona?.porGps} ciudad={ciudad?.name} depto={depto} hora={p.lluviaActualizada} vieja={p.lluviaDesactualizada} />
      </Parte>
      <Parte nombre="el pronóstico" resetKey={depto}>
        <FranjaPronostico pron={pron} fechaMapa={fechaMapa} />
      </Parte>
      {/* el aviso de huaicos sin zona a 1 km o menos, sin zonas, todavía sin publicar o sin leer: en gris */}
      <Parte nombre="el aviso de huaicos" resetKey={depto}>
        <AvisoQuebrada q={quebrada} posicion="abajo" porGps={porGps} ciudad={ciudad?.name ?? null} />
      </Parte>
      {enHoja && conDia && dia && elegir && (
        <Seccion titulo="Día que se ve en el mapa">
          <DiaSelector plano valor={dia} onCambiar={(v) => elegir("avisos", v)} />
        </Seccion>
      )}
      {!fuerte && acudir}

      <Seccion titulo="Qué dicen las fuentes hoy">
        <ul className="space-y-2.5 text-sm leading-5">
          <Dice Icono={TriangleAlert}>{p.local}</Dice>
          {/* el titular largo (<= 240) y el detalle de la BD; arriba va solo titular_corto (<= 110), así
              que aquí va lo que no cabía, sin repetir la frase de la zona ni lo que ya dice la tarjeta
              (lib/zonaAhora.js resumenServidor) */}
          {resumenBd && (
            <Dice Icono={Megaphone}>
              {resumenBd}{" "}
              <span className="text-xs text-muted-foreground">
                (resumen {zona.resumenBd.origen === "llm" ? "redactado automáticamente con las cifras oficiales" : "del servidor de SIFEC"})
              </span>
            </Dice>
          )}
          {/* fuentes que no se pudieron leer: no son un nivel de peligro (gris, sin naranja) */}
          {avisosFuentes.map((a) => (
            <Dice key={a} Icono={CloudOff}>
              {a}
            </Dice>
          ))}
          {/* los avisos, con su nombre oficial y el color con el que cuentan para tu zona */}
          {avisosZona.map((a) => (
            <Dice key={a.referencia} Icono={Megaphone} tinta={TONOS[a.nivelEfectivo ?? a.nivel]?.tinta}>
              <span className="font-medium">{a.etiqueta} (según SENAMHI):</span> {cerrarFrase(a.detalle)}{" "}
              <a href={urlAviso(a.referencia)} target="_blank" rel="noopener noreferrer" className="enlace whitespace-nowrap">
                Ver el aviso oficial
              </a>
            </Dice>
          ))}
          {hidroZona.map((h) => (
            <Dice key={h.referencia} Icono={Waves} tinta={TONOS[h.nivelEfectivo ?? h.nivel]?.tinta}>
              <span className="font-medium">
                {h.etiqueta}
                {h.rio ? ` por el río ${h.rio}` : ""}:
              </span>{" "}
              {cerrarFrase(h.detalle)}{" "}
              <a href={ENLACES_SENAMHI.hidrologicos} target="_blank" rel="noopener noreferrer" className="enlace whitespace-nowrap">
                Ver el aviso oficial
              </a>
            </Dice>
          ))}
          {riosConSenales.map(({ rio, estado }) => {
            const f = fraseCorta(rio, estado);
            return (
              <Dice key={rio.id} Icono={Waves} tinta={TINTA_ZONA[estado.nivel]}>
                <span className="font-medium">{f.texto}</span>
                {f.accion ? ` ${f.accion}` : ""}{" "}
                {onVerRio && (
                  <button type="button" onClick={() => onVerRio(rio)} className="enlace whitespace-nowrap">
                    Ver en el mapa
                  </button>
                )}
              </Dice>
            );
          })}
          {/* lluvia medida sobre la referencia: no es un aviso oficial, no lleva enlace a uno */}
          {lluviaZona.slice(0, 3).map((a) => (
            <Dice key={a.referencia} Icono={Droplets} tinta={TONOS.aviso.tinta}>
              <span className="font-medium">Lluvia medida:</span> {a.detalle}
            </Dice>
          ))}
          {masLluvia > 0 && (
            <li className="pl-[26px]">
              {masLluvia === 1
                ? `Y 1 estación más en ${depto} pasó la referencia de SENAMHI.`
                : `Y ${masLluvia} estaciones más en ${depto} pasaron la referencia de SENAMHI.`}
            </li>
          )}
          {p.pais && <Dice Icono={TriangleAlert}>{p.pais}</Dice>}
          {p.lluvia && <Dice Icono={Droplets}>{p.lluvia.frase}</Dice>}
        </ul>
        {riosFallaron && (
          <ErrorCarga
            compacto
            className="mt-3"
            texto={`No se pudo consultar los ríos vigilados${depto ? ` de ${depto}` : ""}. Revisa tu conexión.`}
            onReintentar={rios.reintentar}
          />
        )}
        {/* a la página Alertas: activo solo cuando lleva a algo; consultando, sin alertas, sin poder
            revisarlo todo o con la consulta caída, el texto dice por qué */}
        {botonPie.activo ? (
          <Button variant="outline" className="mt-4 w-full" onClick={onVerAlertas}>
            {botonPie.texto}
            <ChevronRight aria-hidden="true" />
          </Button>
        ) : (
          <p className="mt-3 flex items-start gap-2.5 text-sm leading-5 text-muted-foreground">
            {botonPie.estado === "error" ? <CloudOff className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" /> : <CircleAlert className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />}
            {botonPie.texto}
          </p>
        )}
      </Seccion>

      {/* El Niño: contexto de meses, no de hoy (desde xl ya está en la barra lateral) */}
      <Seccion
        titulo="El Niño"
        className="xl:hidden"
        accion={
          <Button variant="ghost" size="sm" className="-mr-3 -mt-1.5" onClick={onElNino}>
            Ver gráficos
            <ChevronRight aria-hidden="true" />
          </Button>
        }
      >
        <dl className="m-0 space-y-2 text-sm leading-5">
          <div className="flex items-baseline justify-between gap-4">
            <dt className="text-muted-foreground">{p.enfen?.quien ?? "El Niño costero"} (ENFEN)</dt>
            <dd className="m-0 text-right font-medium">
              {estadoEnfen === "ok" && p.enfen.corto}
              {estadoEnfen === "cargando" && (
                <>
                  <EsqLinea className="w-24" />
                  <span className="sr-only">Consultando el comunicado</span>
                </>
              )}
              {estadoEnfen === "error" && <span className="font-normal text-muted-foreground">No se pudo consultar</span>}
              {estadoEnfen === "sin_dato" && <span className="font-normal text-muted-foreground">Sin dato</span>}
            </dd>
          </div>
          {p.mar && (
            <div className="flex items-baseline justify-between gap-4">
              <dt className="text-muted-foreground">Mar frente a la costa norte</dt>
              <dd className="m-0 text-right font-medium">{p.mar.corto}</dd>
            </div>
          )}
        </dl>
      </Seccion>

      <div className="border-t border-border py-3">
        <button
          type="button"
          onClick={() => setAbierto((a) => !a)}
          className="flex h-9 w-full items-center justify-between gap-2 text-left text-sm font-semibold"
          aria-expanded={abierto}
        >
          Cómo se lee esto
          <ChevronDown className={cn("h-4 w-4 shrink-0 text-muted-foreground transition-transform duration-rapida", abierto && "rotate-180")} aria-hidden="true" />
        </button>
        {abierto && (
          <div className="space-y-3 pb-3 pt-1 text-[13px] leading-5">
            {p.enfen && (
              <Explica titulo={p.enfen.titulo + "."} pie={p.enfen.fuente} aviso={p.enfen.atrasado ? "Puede haber un comunicado más nuevo." : null}>
                {p.enfen.explica} {p.enfen.accion}
              </Explica>
            )}
            {p.mar && (
              <Explica titulo="Mar frente a la costa norte:" pie={p.mar.detalle} aviso={p.mar.atrasado}>
                {p.mar.frase} Un mar más caliente suele traer lluvias fuertes a la costa norte y a las partes altas que miran al mar
                (como el oeste de Cajamarca), sobre todo de diciembre a abril.
              </Explica>
            )}
            {p.pacifico && (
              <Explica titulo={p.pacifico.frase} pie={p.pacifico.detalle}>
                Es el índice mundial de El Niño; para las lluvias del norte del Perú pesa más el mar frente a nuestra costa.
              </Explica>
            )}
            <p>
              <span className="font-semibold">Los niveles.</span> Los de los ríos son los de ANA. Los avisos (amarillo, naranja y rojo)
              vienen de SENAMHI y SIFEC los resume en palabras simples: el oficial es el que publica SENAMHI. “Atentos a la lluvia” es
              otra cosa: una estación automática midió más lluvia que la referencia que SENAMHI usa para ese lugar, en la última hora
              o sumando las últimas 6. Esa referencia es baja donde casi no llueve (1 mm en una hora en partes de la costa) y alta en
              la selva (hasta 25 mm). No es un aviso oficial: es la lectura de una sola estación, que puede fallar. Ante una
              emergencia, sigue a SENAMHI, INDECI y Defensa Civil.
            </p>
            <p>
              <span className="font-semibold">El mapa.</span> Un cuadrado de color es un aviso de SENAMHI: puede llover en algún momento
              dentro de su zona, no en toda ni todo el día. Un círculo con aro es una estación que mide un río, con el color de su
              nivel. Los íconos del tiempo son el pronóstico de cada localidad; con borde punteado, SENAMHI escribe «tendencia a»: es
              posible, no seguro. Las manchas azules son el nowcasting, una estimación experimental de las próximas 2 horas. Los rombos
              son desbordes y daños pasados documentados.
            </p>
            {hayZonas && (
              <p>
                <span className="font-semibold">Las zonas junto al río.</span> Marcan lo que podría inundarse si el río se desborda. Con
                borde continuo vienen de un estudio (en Cajamarca, el de INDECI de 2005); con borde punteado son una estimación de
                SIFEC hecha con el relieve. {FRASES_RIO_PAIS.limite} Ninguna es un mapa oficial vigente. Van en azul cuando una medición
                reciente de ANA dice que el río está tranquilo o, sin ella, una estación de SENAMHI del mismo río, a 40 km o menos, lo
                marca en nivel normal, y en gris cuando no sabemos si está crecido (por ejemplo, el río no tiene estación de medición, o
                no hay una medición reciente de ANA ni de SENAMHI cerca que lo diga); en amarillo cuando hay señales en la cuenca (lluvia fuerte medida, aviso
                naranja o rojo por lluvias, el río cerca de su nivel de alerta o un aviso hidrológico amarillo), y en naranja o rojo solo
                cuando ANA mide el río sobre su nivel de alerta o de emergencia, o SENAMHI emite un aviso hidrológico naranja o rojo.
              </p>
            )}
            <p>
              <span className="font-semibold">El río.</span> La regla compara la última lectura de ANA con los niveles de alerta y de
              emergencia que ANA publica para esa estación; “cerca” (80 % del caudal de alerta) es un criterio de SIFEC. Las distancias
              al río y a la zona son en línea recta desde tu ubicación o desde el centro de la ciudad elegida.
            </p>
          </div>
        )}
      </div>

      {/* en el celular, reportar vive en la hoja (en el escritorio, sobre el mapa) */}
      {enHoja && (
        <Button className="mb-4 h-11 w-full" onClick={onReportar}>
          <Plus aria-hidden="true" />
          Reportar un incidente
        </Button>
      )}

      {/* fuentes y la leyenda literal que exigen los términos de SENAMHI (también en el panel de capas); con el
          relevo comunitario, de dónde llegan los caudales de ANA (usePanorama notaComunidad; sin él, nada) */}
      <p className="border-t border-border pt-3 text-xs text-muted-foreground">
        Fuentes: SENAMHI, ANA, ENFEN, IGP, NOAA y NASA. {p.notaComunidad ? `${p.notaComunidad} ` : null}
        {ATRIBUCION_SENAMHI}
      </p>
    </div>
  );
}

// La columna fija del escritorio: la ciudad como título (se cambia ahí mismo), usar la ubicación y
// ocultar el panel. Del mismo ancho que la columna de las páginas (App.jsx).
export function ColumnaZona({ city, pickCity, ubicando = false, onUbicar, onOcultar, children }) {
  return (
    <section aria-label="Tu zona" className="flex h-full w-columna flex-none flex-col border-r border-border bg-card xl:w-columna-xl">
      <header className="flex shrink-0 items-center gap-1 px-3 pb-3 pt-4">
        <div className="min-w-0 flex-1">
          <CitySelector forma="titulo" value={city} onChange={pickCity} />
        </div>
        <Button
          variant="ghost"
          size="icon"
          className="text-muted-foreground hover:text-foreground disabled:opacity-100"
          onClick={onUbicar}
          disabled={ubicando}
          aria-busy={ubicando || undefined}
          aria-label="Usar mi ubicación"
          title="Usar mi ubicación"
        >
          {ubicando ? <Loader2 className="animate-spin" /> : <LocateFixed />}
        </Button>
        <Button variant="ghost" size="icon" className="text-muted-foreground hover:text-foreground" onClick={onOcultar} aria-label="Ocultar el panel de tu zona" title="Ocultar el panel">
          <PanelLeftClose />
        </Button>
      </header>
      <div className="con-scroll min-h-0 flex-1 overflow-y-auto overscroll-contain px-5 pb-6">{children}</div>
    </section>
  );
}
