import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { CircleAlert, CloudOff, SlidersHorizontal } from "lucide-react";
import PanelPagina from "@/components/PanelPagina";
import TarjetaAlerta from "@/components/TarjetaAlerta";
import NivelBadge from "@/components/NivelBadge";
import { ErrorCarga, Vacio } from "@/components/EstadoCarga";
import { ContenidoConEstado, EsqAlerta, EsqLinea, EsqLista } from "@/components/Esqueleto";
import Seccion from "@/components/Seccion";
import { Button } from "@/components/ui/button";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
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
import { TITULO_NIVEL, ZONA_HEX, ZONA_OSCURO, fraseCorta } from "@/lib/zonaRio";
import { diaLegible, fechaPeru, horaPeru, momentoPeru } from "@/lib/tiempo";
import { lectorFalla, lectorSinConfirmar } from "@/lib/salud";
import { CATEGORIAS_TIPO, FUENTES_ALERTAS, fallasDe, faltaMedicionRio, notasAlertas, revisionAlertas, vacioAlertas } from "@/lib/vacioAlertas";
import { getAlertasPasadas, getAvisosVigentes } from "@/lib/queries";
import { aLoSumo } from "@/lib/redTope";
import { CITIES } from "@/data/cities";
import { SIN_DATO_HEX } from "@/map/palette";
import { ENLACES_SENAMHI } from "@/map/enlacesSenamhi";
import { cn } from "@/lib/utils";

const DEPTOS = [...new Set(CITIES.map((c) => c.depto))].sort((a, b) => a.localeCompare(b, "es"));
// "Todo el país" en el selector de zona de "Por fechas" (el selector no admite un valor vacío)
const TODO_EL_PAIS = "pais";

// Nivel de un aviso de SENAMHI (2 amarillo, 3 naranja, 4 rojo) en el semáforo y al revés (el cuadrito y
// la palabra de la tarjeta van con el nivel que cuenta en el departamento).
const NIVEL_AVISO = { 2: "aviso", 3: "alerta", 4: "emergencia" };
const NUM_AVISO = { aviso: 2, alerta: 3, emergencia: 4 };

const PESTANAS = [
  ["ahora", "Vigentes"],
  ["pasadas", "Por fechas"],
];

const minuscula = (s) => (s ? `${s.charAt(0).toLowerCase()}${s.slice(1)}` : s);

// Control segmentado (el de DiaSelector dentro de un panel): las opciones sobre un riel gris y la elegida
// sobre la superficie de la tarjeta. Dos usos:
//   pestanas  role="tablist": Vigentes / Por fechas, con flechas, Inicio y Fin (el foco va solo a la elegida)
//   opciones  role="group" con aria-pressed: la zona
function Segmentado({ opciones, valor, onCambiar, pestanas = false, className, ...props }) {
  const refs = useRef({});
  const teclas = (e) => {
    if (!pestanas) return;
    const i = opciones.findIndex(([id]) => id === valor);
    const n = opciones.length;
    const j = { ArrowRight: (i + 1) % n, ArrowLeft: (i - 1 + n) % n, Home: 0, End: n - 1 }[e.key];
    if (j == null) return;
    e.preventDefault();
    const id = opciones[j][0];
    onCambiar(id);
    refs.current[id]?.focus();
  };
  return (
    <div
      role={pestanas ? "tablist" : "group"}
      onKeyDown={teclas}
      className={cn("flex h-9 items-stretch gap-0.5 rounded-lg bg-foreground/[0.06] p-0.5", className)}
      {...props}
    >
      {opciones.map(([id, etiqueta]) => {
        const activo = valor === id;
        return (
          <button
            key={id}
            ref={(el) => {
              refs.current[id] = el;
            }}
            type="button"
            {...(pestanas
              ? { role: "tab", id: `tab-${id}`, "aria-selected": activo, "aria-controls": `panel-${id}`, tabIndex: activo ? 0 : -1 }
              : { "aria-pressed": activo })}
            onClick={() => onCambiar(id)}
            className={cn(
              "min-w-0 flex-1 truncate whitespace-nowrap rounded-md px-3 text-[13px] font-medium transition-colors duration-rapida",
              activo ? "bg-card text-foreground shadow-chica" : "text-muted-foreground hover:text-foreground"
            )}
          >
            {etiqueta}
          </button>
        );
      })}
    </div>
  );
}

// Un campo con su etiqueta arriba (13 px, 500).
function Campo({ id, etiqueta, className, children }) {
  return (
    <div className={cn("min-w-0", className)}>
      <label htmlFor={id} className="mb-2 block text-[13px] font-medium leading-5">
        {etiqueta}
      </label>
      {children}
    </div>
  );
}

// El nivel, con el cuadrito de su color en cada opción (la leyenda de las tarjetas de abajo).
function SelectNivel({ id, valor, onCambiar }) {
  return (
    <Select value={valor} onValueChange={onCambiar}>
      <SelectTrigger id={id} className="h-10">
        <SelectValue />
      </SelectTrigger>
      <SelectContent>
        {NIVELES_FILTRO.map((n) => (
          <SelectItem key={n.id} value={n.id}>
            <span className="flex items-center gap-2">
              {NIVEL[n.id] && <span className={cn("h-2.5 w-2.5 shrink-0 rounded-[3px]", NIVEL[n.id].dot)} aria-hidden="true" />}
              {n.label}
            </span>
          </SelectItem>
        ))}
      </SelectContent>
    </Select>
  );
}

// Una sección de la página: components/Seccion.jsx con el título en h2 (debajo del h1 de la página). El
// id queda en la sección, para llegar a ella con un enlace.
function Bloque(props) {
  return <Seccion como="h2" {...props} />;
}

// Lo que SIFEC no pudo leer en su última revisión (lib/salud.js): en gris, no es un nivel de peligro ni
// un error de esta página (reintentar aquí no lo arregla).
function NotasFuente({ textos, className }) {
  if (!textos?.length) return null;
  return (
    <div className={cn("space-y-1.5 rounded-lg bg-muted px-3 py-2.5 text-[13px] leading-5 text-foreground", className)}>
      {textos.map((t) => (
        <p key={t} role="status" className="flex items-start gap-2.5">
          <CloudOff className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          <span className="min-w-0">{t}</span>
        </p>
      ))}
    </div>
  );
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
// Arriba, una sola fila: Vigentes / Por fechas y "Filtros" (zona, nivel y tipo, que casi nunca se tocan:
// se abren debajo y, cerrados, una línea dice cuáles están puestos). Cada fuente va en su sección con su
// título y su propio "no hay": la lista de ríos y lluvia medida no se lee como si hablara de los avisos.
export default function Alertas() {
  const { p, depto, rios, verRioEnMapa } = useApp();
  const [pestana, setPestana] = useState("ahora");
  const [nivel, setNivel] = useState("todos");
  const [tipo, setTipo] = useState("todos");
  const [zona, setZona] = useState("mia");
  const [conFiltros, setConFiltros] = useState(false);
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
  // con la lista vacía, lo que ya dice su texto (el corte largo de ANA, con su fecha) no va también arriba
  const vacioDice = lista.length === 0 && vacio.mostrar ? vacio.dice ?? [] : [];
  const notasLista = notas.filter((t) => !vacioDice.includes(t));
  const categorias = CATEGORIAS_TIPO[tipo] ?? [];
  // en un corte largo de ANA (del país o, en tu zona, el de su departamento solo: revision.rios.corte) la
  // página ya lo dice una vez, con su fecha (nota o lista vacía): la hora de ANA del país no va
  const sinHoraAna = Boolean(p.anaLarga || revision.rios?.corte);
  const frescuraVacio = [
    categorias.includes("rios") && !vacioDice.length && !sinHoraAna && `medición más nueva de ANA: ${anaHora}`,
    categorias.includes("lluvia") && `lluvia revisada: ${lluviaHora}`,
  ]
    .filter(Boolean)
    .join(" · ");
  const textoVacio = vacio.cargando
    ? null
    : [vacio.texto, frescuraVacio && `${frescuraVacio.charAt(0).toUpperCase()}${frescuraVacio.slice(1)}.`].filter(Boolean).join(" ");

  // El título de la lista dice qué fuentes trae: el vacío de abajo ("No hay alertas de lluvia") habla de
  // la lluvia medida por las estaciones, no de los avisos de SENAMHI por lluvias, que van en su sección.
  // Si esa sección no pudo cargar, sus avisos vuelven a la lista y el título los incluye.
  const tituloLista =
    tipo === "rios"
      ? "Alertas de ríos"
      : tipo === "lluvia"
        ? "Alertas de lluvia medida"
        : tipo === "avisos"
          ? "Avisos de SENAMHI"
          : ocultarAvisos
            ? "Alertas de ríos y de lluvia medida"
            : "Alertas vigentes";

  // los filtros puestos, en palabras (con el panel cerrado no se ve cuáles son)
  const puestos = [
    zona === "pais" && "Todo el país",
    nivel !== "todos" && `Nivel: ${minuscula(NIVELES_FILTRO.find((n) => n.id === nivel)?.label ?? nivel)}`,
    tipo !== "todos" && `Tipo: ${minuscula(GRUPOS_TIPO.find((g) => g.id === tipo)?.label ?? tipo)}`,
  ].filter(Boolean);
  const quitarFiltros = () => {
    setZona("mia");
    setNivel("todos");
    setTipo("todos");
  };
  const ahora = pestana === "ahora";

  return (
    <PanelPagina titulo="Alertas y avisos" subtitulo={`Tu zona: ${depto}`} disclaimer>
      <div className="flex items-center gap-2">
        <Segmentado pestanas opciones={PESTANAS} valor={pestana} onCambiar={setPestana} aria-label="Vigentes o por fechas" className="h-10 flex-1 sm:h-9" />
        {ahora && (
          <Button variant="outline" className="h-10 shrink-0 sm:h-9" onClick={() => setConFiltros((v) => !v)} aria-expanded={conFiltros} aria-controls="filtros-alertas">
            <SlidersHorizontal aria-hidden="true" />
            Filtros
            {puestos.length > 0 && (
              <span className="tabular-nums text-muted-foreground">
                · {puestos.length}
                <span className="sr-only"> activos</span>
              </span>
            )}
          </Button>
        )}
      </div>

      {ahora && conFiltros && (
        <div id="filtros-alertas" role="group" aria-label="Filtros de las alertas" className="mt-4 grid grid-cols-2 gap-x-3 gap-y-4">
          <div className="col-span-2 min-w-0">
            <p id="filtro-zona" className="mb-2 text-[13px] font-medium leading-5">
              Zona
            </p>
            <Segmentado
              opciones={[
                ["mia", depto ?? "Mi zona"],
                ["pais", "Todo el país"],
              ]}
              valor={zona}
              onCambiar={setZona}
              aria-labelledby="filtro-zona"
              className="h-10"
            />
          </div>
          <Campo id="filtro-nivel" etiqueta="Nivel">
            <SelectNivel id="filtro-nivel" valor={nivel} onCambiar={setNivel} />
          </Campo>
          <Campo id="filtro-tipo" etiqueta="Tipo">
            <Select value={tipo} onValueChange={setTipo}>
              <SelectTrigger id="filtro-tipo" className="h-10">
                <SelectValue />
              </SelectTrigger>
              <SelectContent>
                {GRUPOS_TIPO.map((g) => (
                  <SelectItem key={g.id} value={g.id}>
                    {g.label}
                  </SelectItem>
                ))}
              </SelectContent>
            </Select>
          </Campo>
        </div>
      )}
      {ahora && !conFiltros && puestos.length > 0 && (
        <p className="mt-2 flex flex-wrap items-baseline gap-x-3 text-[13px] leading-5 text-muted-foreground">
          <span>{puestos.join(" · ")}</span>
          {/* el área de toque, más alta que el texto (como en AcudirCercanos) */}
          <button type="button" onClick={quitarFiltros} className="enlace relative before:absolute before:-inset-x-1 before:-inset-y-2.5 before:content-['']">
            Quitar filtros
          </button>
        </p>
      )}

      {pestana === "pasadas" ? (
        <div role="tabpanel" id="panel-pasadas" aria-labelledby="tab-pasadas">
          <Pasadas zona={zona} depto={depto} nivel={nivel} onNivel={setNivel} />
        </div>
      ) : (
        <div role="tabpanel" id="panel-ahora" aria-labelledby="tab-ahora" className="mt-4">
          {/* la frase de la zona (con todas sus alertas, también los avisos) solo con las alertas ya leídas:
              mientras carga, su lugar en gris; con error la dice el aviso de error (antes salía dos veces) */}
          {!soloAvisos && p.alertas != null && <p className="pb-4 text-sm leading-5">{p.local}</p>}
          {!soloAvisos && p.alertas == null && !errorAlertas && <EsqLinea ancho="85%" className="pb-4 text-sm leading-5" />}

          {!soloAvisos && (
            <Bloque id="alertas-lista" titulo={tituloLista}>
              <ContenidoConEstado
                cargando={p.alertas == null && !errorAlertas}
                hayDatos={p.alertas != null}
                error={errorAlertas && <ErrorCarga texto="No se pudo consultar las alertas. Revisa tu conexión." onReintentar={p.refresh} />}
                esqueleto={<EsqLista n={3} de={EsqAlerta} />}
              >
                {/* lo que SIFEC no pudo leer en las fuentes de la lista (worker caído, ANA atrasada...) */}
                <NotasFuente textos={notasLista} className="mb-3" />
                {lista.length === 0 && vacio.mostrar && (
                  <VacioLista titulo={vacio.titulo} texto={textoVacio} revisando={vacio.cargando}>
                    {zona === "mia" && p.cuantasFuera > 0 && (
                      <Button variant="outline" size="sm" className="mt-3 h-10 sm:h-8" onClick={() => setZona("pais")}>
                        {p.cuantasFuera === 1 ? "Ver la del resto del país" : `Ver las ${p.cuantasFuera} del resto del país`}
                      </Button>
                    )}
                  </VacioLista>
                )}
                {lista.length > 0 && (
                  <div className="space-y-2">
                    {lista.map((a) => (
                      <TarjetaAlerta key={a.clave} a={a} depto={zona === "mia" ? depto : null} />
                    ))}
                  </div>
                )}
                {/* en un corte largo de ANA, sin la hora de ANA: la nota o la lista vacía ya dicen desde cuándo no llegan */}
                <p className="mt-3 text-xs text-muted-foreground">
                  {sinHoraAna ? "Lluvia" : `Ríos (ANA): medición más nueva ${anaHora} · lluvia`} (SENAMHI): revisada {lluviaHora}. La lluvia
                  medida no cuenta en el contador de alertas: no es un aviso oficial.
                </p>
              </ContenidoConEstado>
            </Bloque>
          )}

          {verAvisos && (
            <AvisosSenamhi avisos={avisos} zona={zona} depto={depto} nivel={nivel} falla={fallaAvisos} lector={lectorAvisos} filas={filasAvisos} />
          )}
          {/* con "Avisos de SENAMHI", los hidrológicos (la sección de arriba no los tiene) y, si SIFEC no
              pudo leerlos, la nota: sin ella se callaría (los ríos vigilados no salen con este filtro) */}
          {soloAvisos && (lista.length > 0 || notasHidro.length > 0) && (
            <Bloque id="avisos-hidro" titulo="Avisos hidrológicos de SENAMHI">
              <NotasFuente textos={notasHidro} className={cn(lista.length > 0 && "mb-3")} />
              {lista.length > 0 && (
                <div className="space-y-2">
                  {lista.map((a) => (
                    <TarjetaAlerta key={a.clave} a={a} depto={zona === "mia" ? depto : null} />
                  ))}
                </div>
              )}
            </Bloque>
          )}
          {verAvisos && <ProximosDias p={p} zona={zona} depto={depto} nivel={nivel} />}
          {verVigilados && <RiosVigilados rios={rios} depto={depto} onVer={verRioEnMapa} notas={notasHidro} />}
        </div>
      )}
    </PanelPagina>
  );
}

// El "no hay" de la lista, dentro de su sección (no un bloque grande a media página: debajo siguen otras
// secciones con contenido). Mientras SIFEC todavía revisa sus fuentes, solo eso, en gris ("Revisando los
// ríos…"). `children`: la acción (ver las del resto del país).
function VacioLista({ titulo, texto, revisando = false, children }) {
  return (
    <div>
      <p role={revisando ? "status" : undefined} className={cn("text-sm leading-5", revisando && "text-muted-foreground")}>
        {titulo}
      </p>
      {texto && <p className="mt-1 text-[13px] leading-5 text-muted-foreground">{texto}</p>}
      {children}
    </div>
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
function AvisosSenamhi({ avisos, zona, depto, nivel, falla, lector, filas }) {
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
    <Bloque id="avisos-senamhi" titulo="Avisos de SENAMHI vigentes">
      <NotasFuente textos={falla ? [falla] : []} className="mb-3" />
      <ContenidoConEstado
        cargando={avisos.lista == null && !avisos.error}
        hayDatos={avisos.lista != null}
        error={avisos.error && <ErrorCarga texto="No se pudieron cargar los avisos de SENAMHI." onReintentar={() => aLoSumo(avisos.cargar())} />}
        esqueleto={<EsqLista n={1} de={EsqAlerta} etiqueta="Consultando los avisos de SENAMHI…" />}
      >
        {lista.length === 0 && lector === "ok" && (
          <p className="text-sm leading-5 text-muted-foreground">
            {zona === "mia"
              ? `No hay avisos de SENAMHI${deEseNivel} que cubran ${depto} ahora.`
              : `No hay avisos de SENAMHI${deEseNivel} vigentes ahora.`}
          </p>
        )}
        {lista.length === 0 && lector === "cargando" && (
          <p role="status" className="text-sm leading-5 text-muted-foreground">
            Comprobando la última lectura de los avisos de SENAMHI…
          </p>
        )}
        {lista.length === 0 && lector === "desconocido" && (
          <p className="text-sm leading-5 text-muted-foreground">
            {`No se ven avisos de SENAMHI${deEseNivel}${zona === "mia" ? ` que cubran ${depto}` : ""}, pero SIFEC no puede confirmar que los haya leído en su última revisión: puede haber avisos que no se muestran.`}
          </p>
        )}
        {lista.length > 0 && (
          <div className="space-y-2">
            {lista.map(({ g, aqui, n, alcance, cuenta }) => (
              <TarjetaAviso key={claveAviso(g)} g={g} aqui={aqui} n={n} alcance={alcance} cuenta={cuenta} depto={depto} hoy={hoy} />
            ))}
          </div>
        )}
      </ContenidoConEstado>
    </Bloque>
  );
}

// Un aviso de SENAMHI agrupado: el nivel que cuenta (cuadrito y palabra en su tinta, como TarjetaAlerta),
// si ya rige, el título, por qué cuenta menos que su color, los días, a qué departamentos llega, el texto
// del área y el enlace al aviso oficial.
function TarjetaAviso({ g, aqui, n, alcance, cuenta, depto, hoy }) {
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
  // el cuadrito y la palabra con el color del nivel que cuenta en el departamento
  const nn = parcial ? NUM_AVISO[cuenta] : n;
  return (
    <article className="rounded-xl border border-border bg-card p-4">
      <div className="flex items-start gap-x-3">
        <NivelBadge nivel={NIVEL_AVISO[nn]} etiqueta={encabezado} className="flex-1" />
        <span className="shrink-0 text-xs leading-5 text-muted-foreground">{g.en_curso ? "en curso" : "por empezar"}</span>
      </div>
      <h3 className="mt-2 text-sm font-semibold leading-5">{tituloAviso(g)}</h3>
      {parcial && <p className="mt-1 text-[13px] leading-5 text-foreground">{notaAlcance(alcance, { depto })}</p>}
      <p className="mt-1 text-xs text-muted-foreground">
        Días: {dias} · rige desde {momentoPeru(g.inicio)} hasta {momentoPeru(g.fin)}
      </p>
      {aqui?.otrasZonas && <p className="text-xs text-muted-foreground">En otras zonas llega a {aqui.otrasZonas}.</p>}
      {cubre && <p className="text-xs text-muted-foreground">{cubre}</p>}
      {texto && <p className="mt-2 text-sm leading-5">{texto}</p>}
      <p className="mt-2 text-xs text-muted-foreground">
        Fuente: SENAMHI (aviso oficial).
        {g.url && /^https:/.test(g.url) && (
          <>
            {" "}
            <a href={g.url} target="_blank" rel="noopener noreferrer" className="enlace whitespace-nowrap">
              Ver el aviso oficial
            </a>
          </>
        )}
      </p>
    </article>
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
    <Bloque id="proximos-dias" titulo="Próximos días">
      {fallo && <ErrorCarga compacto texto="No se pudo consultar los avisos de SENAMHI que empiezan en los próximos días." onReintentar={p.refresh} />}
      {aqui.length > 0 && (
        <>
          {pais && <h3 className="mb-2 text-xs font-medium text-muted-foreground">En {depto}</h3>}
          <ListaProximas tarjetas={aqui} depto={depto} />
        </>
      )}
      {verResto && (
        <>
          <h3 className={cn("mb-2 text-xs font-medium text-muted-foreground", aqui.length > 0 && "mt-4")}>En el resto del país</h3>
          <ListaProximas tarjetas={resto} />
        </>
      )}
      {(aqui.length > 0 || verResto) && (
        <p className="mt-3 text-xs text-muted-foreground">
          Todavía no rigen: el nivel de hoy no los cuenta. Fuente: SENAMHI (avisos oficiales).{" "}
          <a href={ENLACES_SENAMHI.avisos} target="_blank" rel="noopener noreferrer" className="enlace whitespace-nowrap">
            Ver los avisos
          </a>
        </p>
      )}
    </Bloque>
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
            <p className="mt-1 text-sm leading-5">{frasePrevista(t, depto)}.</p>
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
    <Bloque id="rios-vigilados" titulo="Ríos vigilados">
      <NotasFuente textos={notas} className="mb-3" />
      <ContenidoConEstado
        cargando={rios.cargando}
        hayDatos={rios.datos != null}
        error={rios.error && <ErrorCarga texto="No se pudo consultar los ríos vigilados." onReintentar={rios.reintentar} />}
        esqueleto={<EsqLista n={1} lineas={3} etiqueta="Consultando los ríos vigilados…" />}
      >
        {rios.datos?.length === 0 && (
          <p className="text-sm leading-5 text-muted-foreground">
            SIFEC no tiene todavía un río vigilado con mapa de zonas en {depto}. Por ahora vigila el río Mashcón (Cajamarca).
          </p>
        )}
        {rios.length > 0 && (
          <div className="space-y-2">
            {rios.map(({ rio, estado }) => (
              <TarjetaRio key={rio.id} rio={rio} estado={estado} onVer={onVer} />
            ))}
          </div>
        )}
      </ContenidoConEstado>
    </Bloque>
  );
}

// Un río vigilado: el cuadrito del color de su zona (el del mapa: azul de agua sin señales) y el estado
// en la tinta de su nivel; sin una medición de ANA que sirva, en gris y diciendo qué falta.
function TarjetaRio({ rio, estado, onVer }) {
  // sin señales pero sin una medición de ANA que sirva: no se dice "sin señales" (sonaría a tranquilo)
  const falta = estado.nivel === "sin_senales" ? faltaMedicionRio(estado) : null;
  // en un corte largo de ANA, con la fecha de la última lectura de su estación: "Estación Mashcón (ANA): sin
  // datos desde el 18 dic 18:00, así..."
  const f = falta
    ? { texto: `${falta.estacion ?? `${rio.nombre}: ${falta.falta}`}, así que SIFEC no puede decir si está crecido.`, accion: null }
    : fraseCorta(rio, estado);
  // señales y menciones (aviso de SENAMHI de mañana, web de SENAMHI sin responder...); "ANA no
  // tiene una medición" solo junto a otras señales: sin ellas ya lo dice la frase de arriba
  const lineas = [
    ...(estado.senales ?? []).slice(0, 3).map((s) => ({ clave: s.clave, texto: s.texto ?? s.titulo })),
    ...(estado.menciones ?? []).filter((m) => estado.senales?.length || m.clave !== "sin_ana").slice(0, 2),
  ];
  // la palabra del estado en tinta solo con señales; tranquilo o sin medición, en gris
  const tinta = !falta && estado.nivel !== "sin_senales" ? ZONA_OSCURO[estado.nivel] : null;
  return (
    <article className="rounded-xl border border-border bg-card p-4">
      <div className="flex items-start gap-2">
        <span className="mt-[5px] h-2.5 w-2.5 shrink-0 rounded-[3px]" style={{ background: falta ? SIN_DATO_HEX : ZONA_HEX[estado.nivel] }} aria-hidden="true" />
        <div className="flex min-w-0 flex-wrap items-baseline gap-x-2">
          <h3 className="text-sm font-semibold leading-5">{rio.nombre}</h3>
          <span className={cn("text-[13px] font-medium leading-5", !tinta && "text-muted-foreground")} style={tinta ? { color: tinta } : undefined}>
            {falta ? falta.etiqueta : TITULO_NIVEL[estado.nivel]}
          </span>
        </div>
      </div>
      <p className="mt-2 text-sm leading-5">
        {f.texto}
        {f.accion ? ` ${f.accion}` : ""}
      </p>
      {lineas.length > 0 && (
        <ul className="mt-2 list-disc space-y-1 pl-4 text-xs text-muted-foreground">
          {lineas.map((l) => (
            <li key={l.clave}>{l.texto}</li>
          ))}
        </ul>
      )}
      <p className="mt-2 text-xs text-muted-foreground">Fuentes: ANA (estación {rio.estacion_ana}) y avisos de SENAMHI.</p>
      <Button variant="outline" size="sm" className="mt-3 h-10 sm:h-8" onClick={() => onVer(rio)}>
        Ver en el mapa
      </Button>
    </article>
  );
}

// Pestaña "Por fechas": la tabla alerta (lectura pública) con filtro por fechas, zona y nivel. Hoy el
// worker reemplaza las alertas de cada fuente en cada revisión (no guarda historial), así que solo hay
// filas de la última revisión: la página lo dice en vez de prometer días anteriores.
function Pasadas({ zona, depto, nivel, onNivel }) {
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
  const CAMPO = "h-10 w-full min-w-0 rounded-lg border border-input bg-card px-3 text-sm text-foreground";

  return (
    <section aria-label="Alertas por fechas" className="mt-4">
      <p className="rounded-lg bg-muted px-3 py-2.5 text-[13px] leading-5 text-muted-foreground">
        Por ahora SIFEC no guarda el historial de alertas: cada revisión reemplaza a la anterior. Aquí aparecen solo las de la última
        revisión de cada fuente que caen en esas fechas.
      </p>
      <div className="mt-4 grid grid-cols-2 gap-x-3 gap-y-4">
        <Campo id="fechas-desde" etiqueta="Desde">
          <input id="fechas-desde" type="date" value={fechas.desde} max={fechas.hasta} onChange={(e) => cambiar("desde", e.target.value)} className={CAMPO} />
        </Campo>
        <Campo id="fechas-hasta" etiqueta="Hasta">
          <input id="fechas-hasta" type="date" value={fechas.hasta} max={hoy} onChange={(e) => cambiar("hasta", e.target.value)} className={CAMPO} />
        </Campo>
        <Campo id="fechas-zona" etiqueta="Zona">
          <Select value={zonaLista || TODO_EL_PAIS} onValueChange={(v) => setZonaLista(v === TODO_EL_PAIS ? "" : v)}>
            <SelectTrigger id="fechas-zona" className="h-10">
              <SelectValue />
            </SelectTrigger>
            <SelectContent>
              <SelectItem value={TODO_EL_PAIS}>Todo el país</SelectItem>
              {DEPTOS.map((d) => (
                <SelectItem key={d} value={d}>
                  {d}
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
        </Campo>
        <Campo id="fechas-nivel" etiqueta="Nivel">
          <SelectNivel id="fechas-nivel" valor={nivel} onCambiar={onNivel} />
        </Campo>
      </div>
      {fechas.aviso && (
        <p className="mt-3 flex items-start gap-2 text-[13px] leading-5 text-foreground">
          <CircleAlert className="mt-0.5 h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          {fechas.aviso}
        </p>
      )}

      <div className="mt-5 border-t border-border pt-5">
        {/* al cambiar las fechas, lo de antes se queda atenuado hasta que llega lo nuevo (no salta) */}
        <ContenidoConEstado
          cargando={estado.cargando}
          hayDatos={estado.filas != null}
          error={estado.error && <ErrorCarga texto="No se pudieron cargar las alertas de esas fechas." onReintentar={() => aLoSumo(cargar())} />}
          esqueleto={<EsqLista n={2} de={EsqAlerta} etiqueta="Buscando alertas en esas fechas…" />}
        >
          {lista.length === 0 && !estado.cargando && (
            <Vacio
              titulo="No hay alertas en esas fechas"
              texto="SIFEC todavía no guarda alertas de días anteriores: elige un rango que incluya hoy para ver las de la última revisión."
              className="py-8"
            />
          )}
          {lista.length > 0 && (
            <>
              <p className="mb-3 text-xs text-muted-foreground">
                <span className="tabular-nums">{lista.length}</span> {lista.length === 1 ? "registro" : "registros"} {cuandoRango}
                {estado.filas.length >= 500 ? " (se muestran los 500 más recientes)" : ""}.
              </p>
              <div className="space-y-2">
                {lista.map((a) => (
                  <TarjetaAlerta key={a.clave} a={a} depto={zonaLista || null} />
                ))}
              </div>
            </>
          )}
        </ContenidoConEstado>
      </div>
    </section>
  );
}
