import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { CalendarClock, CircleAlert, CloudOff, ExternalLink, Loader2, Megaphone, Waves } from "lucide-react";
import PanelPagina from "@/components/PanelPagina";
import TarjetaAlerta from "@/components/TarjetaAlerta";
import NivelBadge from "@/components/NivelBadge";
import { ErrorCarga, Vacio } from "@/components/EstadoCarga";
import { EsqAlerta, EsqLista } from "@/components/Esqueleto";
import { Button } from "@/components/ui/button";
import { useApp } from "@/components/ContextoApp";
import {
  GRUPOS_TIPO,
  NIVELES_FILTRO,
  agruparAvisosVigentes,
  alcanceAvisoEn,
  avisoEnZona,
  cubreTexto,
  cuotaColor,
  etiquetaAlerta,
  frasePrevista,
  nivelDe,
  notaAlcance,
  prepararAlertas,
  prepararProximas,
  rangoPasadas,
  textoDiasAviso,
  textoZonas,
  tituloAlerta,
} from "@/lib/alertas";
import { COLOR_AVISO, NIVEL, ordenNivel } from "@/lib/nivel";
import { COLOR_NIVEL, claveAviso, cuando, tituloAviso } from "@/lib/avisoTexto";
import { TITULO_NIVEL, ZONA_HEX, fraseCorta } from "@/lib/zonaRio";
import { diaLegible, fechaPeru, horaPeru, momentoPeru } from "@/lib/tiempo";
import { lectorFalla, lectorSinConfirmar } from "@/lib/salud";
import { CATEGORIAS_TIPO, FUENTES_ALERTAS, fallasDe, faltaMedicionRio, notasAlertas, revisionAlertas, vacioAlertas } from "@/lib/vacioAlertas";
import { getAlertasPasadas, getAvisosVigentes } from "@/lib/queries";
import { aLoSumo } from "@/lib/redTope";
import { CITIES } from "@/data/cities";
import { AVISO_ARO, SIN_DATO_HEX } from "@/map/palette";
import { ENLACES_SENAMHI } from "@/map/enlacesSenamhi";
import { cn } from "@/lib/utils";

const DEPTOS = [...new Set(CITIES.map((c) => c.depto))].sort((a, b) => a.localeCompare(b, "es"));

// Nivel de un aviso de SENAMHI (2 amarillo, 3 naranja, 4 rojo) en el semáforo y al revés (la franja
// de la tarjeta lleva el relleno, AVISO_ARO; la palabra del nivel, la tinta de lib/nivel.js NIVEL).
const NIVEL_AVISO = { 2: "aviso", 3: "alerta", 4: "emergencia" };
const NUM_AVISO = { aviso: 2, alerta: 3, emergencia: 4 };

const H2 = "mb-2 flex items-center gap-2 text-sm font-semibold text-foreground";
const H3 = "mb-2 mt-4 text-xs font-medium text-muted-foreground";

function Chip({ activo, onClick, children }) {
  return (
    <button
      type="button"
      onClick={onClick}
      aria-pressed={activo}
      className={cn(
        "rounded-full border px-2.5 py-1 text-xs font-medium transition-colors",
        activo ? "border-foreground bg-foreground text-background" : "border-border bg-card text-muted-foreground hover:bg-accent hover:text-foreground"
      )}
    >
      {children}
    </button>
  );
}

// Una fuente que SIFEC no pudo leer en su última revisión (lib/salud.js): en gris, no es un nivel de
// peligro ni un error de esta página (reintentar aquí no lo arregla).
function NotaFuente({ texto, className }) {
  return (
    <p role="status" className={cn("flex items-start gap-2 rounded-xl border border-border bg-card px-3 py-2 text-sm text-foreground", className)}>
      <CloudOff className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
      <span className="min-w-0">{texto}</span>
    </p>
  );
}

// Ícono del estado vacío mientras se revisan las fuentes: gira (es trabajo en curso), quieto con
// prefers-reduced-motion.
function Girando({ className }) {
  return <Loader2 className={cn(className, "animate-spin motion-reduce:animate-none")} aria-hidden="true" />;
}

// Avisos de SENAMHI vigentes (vista aviso_vigente), con guardia de turno: una respuesta vieja no pisa
// a la nueva. { lista: null mientras carga | [...], error, cargar } (cargar devuelve la promesa: el
// botón Reintentar dice "Reintentando…" hasta que termine).
function useAvisosVigentes() {
  const [estado, setEstado] = useState({ lista: null, error: false });
  const turno = useRef(0);
  const cargar = useCallback(async () => {
    const t = ++turno.current;
    setEstado((s) => ({ ...s, error: false }));
    try {
      const lista = await getAvisosVigentes();
      if (t === turno.current) setEstado({ lista: lista ?? [], error: false });
    } catch (e) {
      console.error("avisos de SENAMHI", e);
      if (t === turno.current) setEstado((s) => ({ lista: s.lista, error: s.lista == null }));
    }
  }, []);
  useEffect(() => {
    cargar();
    return () => {
      turno.current += 1;
    };
  }, [cargar]);
  return { ...estado, cargar };
}

// Alertas vigentes (vista alerta_actual, la misma del panel de estado), avisos de SENAMHI y ríos
// vigilados de la zona; y la pestaña "Por fechas" (tabla alerta).
export default function Alertas() {
  const { p, depto, rios, verRioEnMapa } = useApp();
  const [pestana, setPestana] = useState("ahora");
  const [nivel, setNivel] = useState("todos");
  const [tipo, setTipo] = useState("todos");
  const [zona, setZona] = useState("mia");
  const avisos = useAvisosVigentes();
  const errorAlertas = p.alertas == null && Boolean(p.errores?.alertas || p.sinConexion);
  // las filas de alerta de los avisos por lluvias, vigentes y de los próximos días: dicen cuánto cuenta
  // cada aviso de la sección de avisos en el departamento (lib/alertas.js alcanceAvisoEn)
  const filasAvisos = useMemo(() => [...(p.alertas ?? []), ...(p.proximas ?? [])], [p.alertas, p.proximas]);
  // si SIFEC leyó los avisos de SENAMHI en su última vuelta (lib/salud.js): sin confirmarlo no se dice
  // "no hay avisos". "cargando" mientras llega el latido; "desconocido" si no llegó o no tiene la tarea.
  const lectorAvisos = lectorFalla(p.salud, "avisos")
    ? "falla"
    : !lectorSinConfirmar(p.salud, "avisos")
      ? "ok"
      : !p.listos?.latido && !p.errores?.latido
        ? "cargando"
        : "desconocido";
  // Con los avisos de SENAMHI en su sección, las filas 'aviso' de alerta_actual salen de la lista: si
  // no, el mismo aviso se veía dos veces (cuatro en "Todo el país"). También mientras la sección
  // carga (muestra su esqueleto): antes las tarjetas salían arriba y se iban al segundo, al llegar los
  // avisos, y la lista saltaba. Solo si la sección no pudo cargar vuelven a la lista.
  const ocultarAvisos = !avisos.error;
  const lista = useMemo(
    () => (p.alertas ? prepararAlertas(p.alertas, { nivel, tipo, zona, depto, ocultarAvisos }) : []),
    [p.alertas, nivel, tipo, zona, depto, ocultarAvisos]
  );
  // el filtro "Avisos de SENAMHI" es la sección de abajo (y, aparte, los avisos hidrológicos, que esa
  // sección no tiene); "Ríos" y "Lluvia medida" la esconden, y los ríos vigilados van con "Todo" y "Ríos"
  const soloAvisos = tipo === "avisos" && ocultarAvisos;
  const verAvisos = tipo === "todos" || tipo === "avisos";
  const verVigilados = tipo === "todos" || tipo === "rios";
  const anaHora = p.frescura?.ana?.ultima ? horaPeru(p.frescura.ana.ultima) : "sin dato";
  const lluviaHora = p.lluviaActualizada ? horaPeru(p.lluviaActualizada) : "sin dato";
  // si SIFEC no pudo leer los avisos de SENAMHI, no se dice "no hay avisos" (puede haberlos)
  const fallaAvisos = lectorFalla(p.salud, "avisos")
    ? p.fallasFuentes?.find((f) => f.servicio === "avisos" || f.codigo === "sifec")?.texto ??
      "SIFEC no pudo leer los avisos de SENAMHI en su última revisión: puede haber avisos nuevos que no se muestran."
    : null;

  // La lista vacía solo dice "no hay" de lo que SIFEC pudo revisar (lib/vacioAlertas.js): con ANA sin
  // mediciones de la zona, por ejemplo, no se afirma que no haya alertas de ríos. El tipo ya va en el
  // título ("de ríos"); "con esos filtros" queda para el nivel. Los avisos de SENAMHI no se nombran:
  // tienen su sección, con su propio "no hay".
  const revision = revisionAlertas(p, { zona, depto });
  const vacio = vacioAlertas({ tipo, revision, zona, depto, conFiltros: nivel !== "todos" });
  const notas = notasAlertas(revision, tipo);
  // los avisos hidrológicos de SENAMHI van con los ríos vigilados (sin repetir lo de arriba)
  const notasHidro = fallasDe(p, FUENTES_ALERTAS.hidro).filter((t) => !notas.includes(t));
  const categorias = CATEGORIAS_TIPO[tipo] ?? [];
  const frescuraVacio = [
    categorias.includes("rios") && `medición más nueva de ANA: ${anaHora}`,
    categorias.includes("lluvia") && `lluvia revisada: ${lluviaHora}`,
  ]
    .filter(Boolean)
    .join(" · ");
  const textoVacio = vacio.cargando
    ? null
    : [vacio.texto, frescuraVacio && `${frescuraVacio.charAt(0).toUpperCase()}${frescuraVacio.slice(1)}.`].filter(Boolean).join(" ");

  return (
    <PanelPagina titulo="Alertas y avisos" subtitulo={`Tu zona: ${depto}`} disclaimer>
      <div role="tablist" aria-label="Vigentes o por fechas" className="mb-3 inline-flex rounded-xl border border-border bg-card p-1">
        {[
          ["ahora", "Vigentes"],
          ["pasadas", "Por fechas"],
        ].map(([id, label]) => (
          <button
            key={id}
            role="tab"
            type="button"
            aria-selected={pestana === id}
            onClick={() => setPestana(id)}
            className={cn(
              "rounded-lg px-3 py-1.5 text-sm font-semibold transition-colors",
              pestana === id ? "bg-foreground text-background" : "text-muted-foreground hover:text-foreground"
            )}
          >
            {label}
          </button>
        ))}
      </div>

      {/* filtros comunes: zona y nivel; el tipo solo en las vigentes */}
      <div className="mb-3 flex flex-wrap gap-1.5">
        <Chip activo={zona === "mia"} onClick={() => setZona("mia")}>
          Mi zona ({depto})
        </Chip>
        <Chip activo={zona === "pais"} onClick={() => setZona("pais")}>
          Todo el país
        </Chip>
      </div>
      <div className="mb-3 flex flex-wrap items-center gap-2">
        <label className="text-xs text-muted-foreground">
          Nivel{" "}
          <select value={nivel} onChange={(e) => setNivel(e.target.value)} className="rounded-md border border-border bg-background px-2 py-1 text-xs text-foreground">
            {NIVELES_FILTRO.map((n) => (
              <option key={n.id} value={n.id}>
                {n.label}
              </option>
            ))}
          </select>
        </label>
        {pestana === "ahora" && (
          <div className="flex flex-wrap gap-1.5">
            {GRUPOS_TIPO.map((g) => (
              <Chip key={g.id} activo={tipo === g.id} onClick={() => setTipo(g.id)}>
                {g.label}
              </Chip>
            ))}
          </div>
        )}
      </div>

      {pestana === "pasadas" ? (
        <Pasadas zona={zona} depto={depto} nivel={nivel} />
      ) : (
        <>
          {!soloAvisos && (
            <>
              {/* la frase de la zona solo con las alertas ya leídas: mientras carga o con error la dicen
                  el esqueleto y el aviso de error (antes salía dos veces) */}
              {p.alertas != null && <p className="mb-2 text-sm">{p.local}</p>}
              {/* lo que SIFEC no pudo leer en las fuentes de la lista (worker caído, ANA atrasada...) */}
              {p.alertas != null && notas.length > 0 && (
                <div className="mb-2 space-y-2">
                  {notas.map((t) => (
                    <NotaFuente key={t} texto={t} />
                  ))}
                </div>
              )}
              {p.alertas == null && !errorAlertas && <EsqLista n={3} de={EsqAlerta} />}
              {errorAlertas && <ErrorCarga texto="No se pudo consultar las alertas. Revisa tu conexión." onReintentar={p.refresh} />}
              {p.alertas != null && lista.length === 0 && vacio.mostrar && (
                <Vacio titulo={vacio.titulo} texto={textoVacio} icono={vacio.cargando ? Girando : undefined}>
                  {zona === "mia" && p.cuantasFuera > 0 && (
                    <Button variant="outline" size="sm" className="mt-3" onClick={() => setZona("pais")}>
                      {p.cuantasFuera === 1 ? "Ver la del resto del país" : `Ver las ${p.cuantasFuera} del resto del país`}
                    </Button>
                  )}
                </Vacio>
              )}
              <div className="space-y-2">
                {lista.map((a) => (
                  <TarjetaAlerta key={a.clave} a={a} depto={zona === "mia" ? depto : null} />
                ))}
              </div>
              {p.alertas != null && (
                <p className="mt-2 text-xs text-muted-foreground">
                  Ríos (ANA): medición más nueva {anaHora} · lluvia (SENAMHI): revisada {lluviaHora}. La lluvia medida no cuenta en el
                  contador de alertas: no es un aviso oficial.
                </p>
              )}
            </>
          )}

          {verAvisos && (
            <AvisosSenamhi
              avisos={avisos}
              zona={zona}
              depto={depto}
              nivel={nivel}
              falla={fallaAvisos}
              lector={lectorAvisos}
              filas={filasAvisos}
              primero={soloAvisos}
            />
          )}
          {/* con "Avisos de SENAMHI", los hidrológicos (la sección de arriba no los tiene) y, si SIFEC no
              pudo leerlos, la nota: sin ella se callaría (los ríos vigilados no salen con este filtro) */}
          {soloAvisos && (lista.length > 0 || notasHidro.length > 0) && (
            <section className="mt-6" aria-labelledby="avisos-hidro">
              <h2 id="avisos-hidro" className={H2}>
                <Waves className="h-4 w-4 text-muted-foreground" aria-hidden="true" />
                Avisos hidrológicos de SENAMHI
              </h2>
              {notasHidro.map((t) => (
                <NotaFuente key={t} texto={t} className="mb-2" />
              ))}
              <div className="space-y-2">
                {lista.map((a) => (
                  <TarjetaAlerta key={a.clave} a={a} depto={zona === "mia" ? depto : null} />
                ))}
              </div>
            </section>
          )}
          {verAvisos && <ProximosDias p={p} zona={zona} depto={depto} nivel={nivel} />}
          {verVigilados && <RiosVigilados rios={rios} depto={depto} onVer={verRioEnMapa} notas={notasHidro} />}
        </>
      )}
    </PanelPagina>
  );
}

// Avisos de SENAMHI que no han terminado, uno por aviso con sus días (lib/alertas.js
// agruparAvisosVigentes). En "Mi zona" cada uno dice su nivel EN el departamento (el aviso de 24 h
// puede ser rojo en Tumbes y amarillo en Cajamarca) y el texto de esa área; si sus filas de alerta dicen
// que ese color llega solo a una parte del departamento (modelo por zona: lib/alertas.js
// alcanceAvisoEn), lo dice ("Aviso rojo en parte de Cajamarca") y la tarjeta lleva el color del nivel
// que cuenta, como el titular y el push. En "Todo el país", el nivel más alto del aviso. Debajo, en qué
// nivel queda cada departamento. "No hay avisos" solo con la lectura de SENAMHI confirmada (`lector`:
// "ok"); si falló lo dice la nota de arriba, y sin saberlo se dice que no se puede confirmar.
function AvisosSenamhi({ avisos, zona, depto, nivel, falla, lector, filas, primero }) {
  const hoy = fechaPeru();
  const lista = useMemo(() => {
    const todas = agruparAvisosVigentes(avisos.lista ?? []).map((g) => {
      const aqui = zona === "mia" ? avisoEnZona(g, depto) : null;
      const n = aqui?.nivel ?? g.nivel;
      // sus filas de alerta solo valen si dicen el mismo color que el polígono (si no, el polígono)
      const alcance = aqui ? alcanceAvisoEn(g, depto, filas) : null;
      const usar = alcance && alcance.nivel === NIVEL_AVISO[n] ? alcance : null;
      return { g, aqui, n, alcance: usar, cuenta: usar ? nivelDe(usar) : NIVEL_AVISO[n] ?? "aviso" };
    });
    return todas
      .filter((f) => (zona !== "mia" || f.aqui) && (nivel === "todos" || f.cuenta === nivel))
      .sort((a, b) => ordenNivel(b.cuenta) - ordenNivel(a.cuenta) || b.n - a.n || String(a.g.inicio).localeCompare(String(b.g.inicio)));
  }, [avisos.lista, zona, depto, nivel, filas]);
  const deEseNivel = nivel !== "todos" ? " de ese nivel" : "";

  return (
    <section className={cn(!primero && "mt-6")} aria-labelledby="avisos-senamhi">
      <h2 id="avisos-senamhi" className={H2}>
        <Megaphone className="h-4 w-4 text-muted-foreground" aria-hidden="true" />
        Avisos de SENAMHI vigentes
      </h2>
      {falla && <NotaFuente texto={falla} className="mb-2" />}
      {avisos.lista == null && !avisos.error && <EsqLista n={1} de={EsqAlerta} etiqueta="Consultando los avisos de SENAMHI…" />}
      {avisos.error && <ErrorCarga texto="No se pudieron cargar los avisos de SENAMHI." onReintentar={() => aLoSumo(avisos.cargar())} />}
      {avisos.lista != null && lista.length === 0 && lector === "ok" && (
        <p className="text-sm text-muted-foreground">
          {zona === "mia"
            ? `No hay avisos de SENAMHI${deEseNivel} que cubran ${depto} ahora.`
            : `No hay avisos de SENAMHI${deEseNivel} vigentes ahora.`}
        </p>
      )}
      {avisos.lista != null && lista.length === 0 && lector === "cargando" && (
        <p className="text-sm text-muted-foreground">Comprobando la última lectura de los avisos de SENAMHI…</p>
      )}
      {avisos.lista != null && lista.length === 0 && lector === "desconocido" && (
        <p className="text-sm text-muted-foreground">
          {`No se ven avisos de SENAMHI${deEseNivel}${zona === "mia" ? ` que cubran ${depto}` : ""}, pero SIFEC no puede confirmar que los haya leído en su última revisión: puede haber avisos que no se muestran.`}
        </p>
      )}
      <div className="space-y-2">
        {lista.map(({ g, aqui, n, alcance, cuenta }) => {
          const color = COLOR_NIVEL[n];
          const dias = textoDiasAviso(g, (d) => cuando(d, hoy));
          const cubre = cubreTexto(g);
          const texto = aqui ? aqui.texto : g.texto_dia ?? g.descripcion;
          const parcial = Boolean(alcance?.parcial);
          const encabezado = !aqui
            ? `Aviso ${color} (nivel ${n} de 4)`
            : !parcial
              ? `Aviso ${color} en ${depto} (nivel ${n} de 4)`
              : cuenta === "aviso"
                ? `Aviso ${color} en parte de ${depto} (nivel ${n} de 4)`
                : `Aviso ${COLOR_AVISO[cuenta]} en ${depto}, ${color} en parte (nivel ${n} de 4)`;
          // la franja y la palabra con el color del nivel que cuenta en el departamento
          const nn = parcial ? NUM_AVISO[cuenta] : n;
          return (
            <article key={claveAviso(g)} className="rounded-xl border border-border bg-card p-4" style={{ boxShadow: `inset 4px 0 0 ${AVISO_ARO[nn] ?? SIN_DATO_HEX}` }}>
              <div className="flex flex-wrap items-center gap-x-2 gap-y-1 text-xs">
                <span className={cn("font-semibold", NIVEL[NIVEL_AVISO[nn]]?.text ?? "text-foreground")}>{encabezado}</span>
                <span className="text-muted-foreground">{g.en_curso ? "en curso" : "por empezar"}</span>
              </div>
              <h3 className="mt-1 text-sm font-semibold leading-snug">{tituloAviso(g)}</h3>
              {parcial && <p className="mt-1 text-xs text-foreground">{notaAlcance(alcance, { depto })}</p>}
              <p className="mt-1 text-xs text-muted-foreground">
                Días: {dias} · rige desde {momentoPeru(g.inicio)} hasta {momentoPeru(g.fin)}
              </p>
              {aqui?.otrasZonas && <p className="text-xs text-muted-foreground">En otras zonas llega a {aqui.otrasZonas}.</p>}
              {cubre && <p className="text-xs text-muted-foreground">{cubre}</p>}
              {texto && <p className="mt-2 text-sm leading-snug">{texto}</p>}
              <p className="mt-2 text-xs text-muted-foreground">
                Fuente: SENAMHI (aviso oficial).{" "}
                {g.url && /^https:/.test(g.url) && (
                  <a href={g.url} target="_blank" rel="noopener noreferrer" className="inline-flex items-center gap-1 underline hover:text-foreground">
                    Ver el aviso oficial <ExternalLink className="h-4 w-4" aria-hidden="true" />
                  </a>
                )}
              </p>
            </article>
          );
        })}
      </div>
    </section>
  );
}

// Los avisos de SENAMHI por lluvias que empiezan en los próximos 3 días (p.proximas: filas de la tabla
// alerta con `desde` en el futuro), uno por aviso y día, con el nivel con el que contará y la frase del
// titular y del push ("SENAMHI prevé lluvias de nivel rojo el domingo 20 en parte de Cajamarca"):
// primero el departamento y, en "Todo el país", el resto. En silencio si no hay ninguno, y sin afirmar
// que no haya (sin el modelo por zona en la base no hay de dónde saberlo; los que vienen siguen en la
// sección de arriba, "por empezar"). Si la consulta falló, lo dice con su botón para reintentar.
function ProximosDias({ p, zona, depto, nivel }) {
  const { aqui, resto } = useMemo(() => prepararProximas(p.proximas ?? [], { depto, nivel }), [p.proximas, depto, nivel]);
  // en "Todo el país" cada parte lleva su subtítulo: una fila sin "en parte de" no nombra el departamento
  const pais = zona === "pais";
  const verResto = pais && resto.length > 0;
  const fallo = p.proximas == null && Boolean(p.errores?.proximas);
  if (!fallo && !aqui.length && !verResto) return null;
  return (
    <section className="mt-6" aria-labelledby="proximos-dias">
      <h2 id="proximos-dias" className={H2}>
        <CalendarClock className="h-4 w-4 text-muted-foreground" aria-hidden="true" />
        Próximos días
      </h2>
      {fallo && <ErrorCarga compacto texto="No se pudo consultar los avisos de SENAMHI que empiezan en los próximos días." onReintentar={p.refresh} />}
      {aqui.length > 0 && (
        <>
          {pais && <h3 className={cn(H3, "mt-0")}>En {depto}</h3>}
          <ListaProximas tarjetas={aqui} depto={depto} />
        </>
      )}
      {verResto && (
        <>
          <h3 className={cn(H3, !aqui.length && "mt-0")}>En el resto del país</h3>
          <ListaProximas tarjetas={resto} />
        </>
      )}
      {(aqui.length > 0 || verResto) && (
        <p className="mt-2 text-xs text-muted-foreground">
          Todavía no rigen: el nivel de hoy no los cuenta. Fuente: SENAMHI (avisos oficiales).{" "}
          <a href={ENLACES_SENAMHI.avisos} target="_blank" rel="noopener noreferrer" className="inline-flex items-center gap-1 underline hover:text-foreground">
            Ver los avisos <ExternalLink className="h-4 w-4" aria-hidden="true" />
          </a>
        </p>
      )}
    </section>
  );
}

// Una fila por aviso y día que viene: su nivel (el que contará), la frase del titular y, en "Mi zona",
// hasta dónde llega su color más alto; en el resto del país, sus departamentos.
function ListaProximas({ tarjetas, depto = null }) {
  return (
    <ul className="divide-y divide-border rounded-xl border border-border bg-card">
      {tarjetas.map((t) => {
        const cuota = depto ? cuotaColor(t, depto) : null;
        return (
          <li key={t.clave} className="px-4 py-3">
            <div className="flex flex-wrap items-center gap-x-2 gap-y-1">
              <NivelBadge nivel={nivelDe(t)} etiqueta={etiquetaAlerta(t)} />
              <span className="text-xs text-muted-foreground">{tituloAlerta(t)}</span>
            </div>
            <p className="mt-2 text-sm leading-snug">{frasePrevista(t, depto)}.</p>
            {!depto && <p className="mt-1 text-xs text-muted-foreground">{textoZonas(t.zonas)}</p>}
            {cuota && <p className="mt-1 text-xs text-muted-foreground">{cuota}.</p>}
          </li>
        );
      })}
    </ul>
  );
}

// Ríos vigilados de la zona (hoy, el Mashcón en Cajamarca) con el nivel de la zona que podrían afectar.
// "No hay río vigilado aquí" solo con la lista ya leída (rios.datos): nunca mientras carga o si falló.
// Un río sin medición de ANA que sirva no sale "sin señales" (como si estuviera tranquilo): se dice que
// falta la medición, en gris. `notas`: lo que SIFEC no pudo leer de los avisos hidrológicos.
function RiosVigilados({ rios, depto, onVer, notas = [] }) {
  return (
    <section className="mt-6" aria-labelledby="rios-vigilados">
      <h2 id="rios-vigilados" className={H2}>
        <Waves className="h-4 w-4 text-muted-foreground" aria-hidden="true" />
        Ríos vigilados
      </h2>
      {notas.map((t) => (
        <NotaFuente key={t} texto={t} className="mb-2" />
      ))}
      {rios.cargando && <EsqLista n={1} lineas={3} etiqueta="Consultando los ríos vigilados…" />}
      {rios.error && <ErrorCarga texto="No se pudo consultar los ríos vigilados." onReintentar={rios.reintentar} />}
      {rios.datos?.length === 0 && (
        <p className="text-sm text-muted-foreground">
          SIFEC no tiene todavía un río vigilado con mapa de zonas en {depto}. Por ahora vigila el río Mashcón (Cajamarca).
        </p>
      )}
      <div className="space-y-2">
        {rios.map(({ rio, estado }) => {
          // sin señales pero sin una medición de ANA que sirva: no se dice "sin señales" (sonaría a tranquilo)
          const falta = estado.nivel === "sin_senales" ? faltaMedicionRio(estado) : null;
          const f = falta ? { texto: `${rio.nombre}: ${falta.falta}, así que SIFEC no puede decir si está crecido.`, accion: null } : fraseCorta(rio, estado);
          // señales y menciones (aviso de SENAMHI de mañana, web de SENAMHI sin responder...); "ANA no
          // tiene una medición" solo junto a otras señales: sin ellas ya lo dice la frase de arriba
          const lineas = [
            ...(estado.senales ?? []).slice(0, 3).map((s) => ({ clave: s.clave, texto: s.texto ?? s.titulo })),
            ...(estado.menciones ?? []).filter((m) => estado.senales?.length || m.clave !== "sin_ana").slice(0, 2),
          ];
          return (
            <article key={rio.id} className="rounded-xl border border-border bg-card p-4">
              <div className="flex items-center gap-2">
                <span
                  className="h-3 w-3 shrink-0 rounded-full"
                  style={{ background: falta ? SIN_DATO_HEX : ZONA_HEX[estado.nivel] }}
                  aria-hidden="true"
                />
                <h3 className="text-sm font-semibold">{rio.nombre}</h3>
                <span className="text-xs text-muted-foreground">· {falta ? falta.etiqueta : TITULO_NIVEL[estado.nivel]}</span>
              </div>
              <p className="mt-2 text-sm leading-snug">
                {f.texto}
                {f.accion ? ` ${f.accion}` : ""}
              </p>
              {lineas.length > 0 && (
                <ul className="mt-2 list-disc pl-5 text-xs text-muted-foreground">
                  {lineas.map((l) => (
                    <li key={l.clave}>{l.texto}</li>
                  ))}
                </ul>
              )}
              <p className="mt-1 text-xs text-muted-foreground">Fuentes: ANA (estación {rio.estacion_ana}) y avisos de SENAMHI.</p>
              <Button variant="outline" size="sm" className="mt-2" onClick={() => onVer(rio)}>
                Ver en el mapa
              </Button>
            </article>
          );
        })}
      </div>
    </section>
  );
}

// Pestaña "Por fechas": la tabla alerta (lectura pública) con filtro por fechas y zona. Hoy el worker
// reemplaza las alertas de cada fuente en cada revisión (no guarda historial), así que solo hay filas
// de la última revisión: la página lo dice en vez de prometer días anteriores.
function Pasadas({ zona, depto, nivel }) {
  const hoy = fechaPeru();
  const [fechas, setFechas] = useState(() => rangoPasadas({}, hoy));
  const [zonaLista, setZonaLista] = useState(zona === "mia" ? depto : "");
  useEffect(() => setZonaLista(zona === "mia" ? depto : ""), [zona, depto]);
  const [estado, setEstado] = useState({ filas: null, error: false, cargando: true });
  // cada cambio de fecha pide de nuevo: solo vale la respuesta del último pedido
  const turno = useRef(0);
  const cargar = useCallback(async () => {
    const t = ++turno.current;
    setEstado((s) => ({ filas: s.filas, error: false, cargando: true }));
    try {
      const filas = await getAlertasPasadas({ desde: fechas.desde, hasta: fechas.hasta, zona: zonaLista || null });
      if (t === turno.current) setEstado({ filas, error: false, cargando: false });
    } catch (e) {
      console.error("alertas por fechas", e);
      if (t === turno.current) setEstado({ filas: null, error: true, cargando: false });
    }
  }, [fechas.desde, fechas.hasta, zonaLista]);
  useEffect(() => {
    cargar();
  }, [cargar]);
  useEffect(
    () => () => {
      turno.current += 1;
    },
    []
  );
  const lista = useMemo(() => (estado.filas ? prepararAlertas(estado.filas, { nivel }) : []), [estado.filas, nivel]);
  const cambiar = (campo, valor) => setFechas((f) => rangoPasadas({ ...f, [campo]: valor }, hoy));
  // "entre el 11 dic y hoy", "de hoy", "del 11 dic" (lib/tiempo.js diaLegible, como el resto de la web)
  const relativo = (d) => d === "hoy" || d === "ayer";
  const elDia = (iso) => {
    const d = diaLegible(iso, hoy);
    return relativo(d) ? d : `el ${d}`;
  };
  const unDia = diaLegible(fechas.desde, hoy);
  const cuandoRango =
    fechas.desde !== fechas.hasta ? `entre ${elDia(fechas.desde)} y ${elDia(fechas.hasta)}` : relativo(unDia) ? `de ${unDia}` : `del ${unDia}`;

  return (
    <section aria-label="Alertas por fechas">
      <p className="mb-3 rounded-lg bg-muted px-3 py-2 text-xs text-muted-foreground">
        Por ahora SIFEC no guarda el historial de alertas: cada revisión reemplaza a la anterior. Aquí aparecen solo las de la última
        revisión de cada fuente que caen en esas fechas.
      </p>
      <div className="mb-3 flex flex-wrap items-end gap-2 text-xs">
        <label className="flex flex-col gap-1 text-muted-foreground">
          Desde
          <input type="date" value={fechas.desde} max={fechas.hasta} onChange={(e) => cambiar("desde", e.target.value)} className="rounded-md border border-border bg-background px-2 py-1 text-foreground" />
        </label>
        <label className="flex flex-col gap-1 text-muted-foreground">
          Hasta
          <input type="date" value={fechas.hasta} max={hoy} onChange={(e) => cambiar("hasta", e.target.value)} className="rounded-md border border-border bg-background px-2 py-1 text-foreground" />
        </label>
        <label className="flex flex-col gap-1 text-muted-foreground">
          Zona
          <select value={zonaLista} onChange={(e) => setZonaLista(e.target.value)} className="rounded-md border border-border bg-background px-2 py-1 text-foreground">
            <option value="">Todo el país</option>
            {DEPTOS.map((d) => (
              <option key={d} value={d}>
                {d}
              </option>
            ))}
          </select>
        </label>
      </div>
      {fechas.aviso && (
        <p className="mb-2 flex items-start gap-1.5 text-xs text-foreground">
          <CircleAlert className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          {fechas.aviso}
        </p>
      )}
      {estado.filas == null && estado.cargando && <EsqLista n={2} de={EsqAlerta} etiqueta="Buscando alertas en esas fechas…" />}
      {estado.error && <ErrorCarga texto="No se pudieron cargar las alertas de esas fechas." onReintentar={() => aLoSumo(cargar())} />}
      {estado.filas != null && lista.length === 0 && !estado.cargando && (
        <Vacio
          titulo="No hay alertas en esas fechas"
          texto="SIFEC todavía no guarda alertas de días anteriores: elige un rango que incluya hoy para ver las de la última revisión."
        />
      )}
      {estado.filas != null && lista.length > 0 && (
        <p className="mb-2 text-xs text-muted-foreground">
          <span className="tabular-nums">{lista.length}</span> {lista.length === 1 ? "registro" : "registros"} {cuandoRango}
          {estado.filas.length >= 500 ? " (se muestran los 500 más recientes)" : ""}.
        </p>
      )}
      {/* al cambiar las fechas, lo de antes se queda atenuado hasta que llega lo nuevo (no salta) */}
      <div className={cn("space-y-2 transition-opacity duration-rapida", estado.cargando && estado.filas != null && "opacity-60")} aria-busy={estado.cargando || undefined}>
        {lista.map((a) => (
          <TarjetaAlerta key={a.clave} a={a} depto={zonaLista || null} />
        ))}
      </div>
    </section>
  );
}
