import { useEffect, useMemo, useRef, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { CircleAlert, Download, MapPin } from "lucide-react";
import PanelPagina from "@/components/PanelPagina";
import GraficoSerie from "@/components/GraficoSerie";
import { ErrorCarga, Vacio } from "@/components/EstadoCarga";
import { EsqBloque, EsqLinea, EsqTarjeta } from "@/components/Esqueleto";
import { Button } from "@/components/ui/button";
import { getCaudales, getEstaciones, getHistoricoCaudal, getHistoricoLluvia, getPrimeraLecturaCaudal, getPrimeraLecturaLluvia } from "@/lib/queries";
import { aLoSumo } from "@/lib/redTope";
import {
  RANGOS,
  aCsv,
  desdeRango,
  estacionConocida,
  fechaLargaConAnio,
  formasConsulta,
  instanteCaudal,
  momentoCorto,
  nombreCsv,
  primeraLectura,
  resumenCaudal,
  serieCaudal,
  serieLluvia,
  tituloHistorico,
  unirLecturas,
  validarParametros,
} from "@/lib/historico";
import { estadoConFrase, nombreEstacion, textoRio } from "@/lib/lenguaje";
import { cifra } from "@/lib/formato";
import { cn } from "@/lib/utils";

// números de las lecturas con el formato de toda la web (lib/formato.js: coma decimal, hasta 2)
const num = (v) => (v == null ? "" : cifra(v, 2));
const FILAS_VISTA = 120;
const ALTO_GRAFICO = 260; // GraficoSerie: viewBox de 260 de alto a 1 px por unidad
const nombreRango = (id) => RANGOS.find((r) => r.id === id)?.label;

// Histórico de una estación (/historico?tipo=rio|lluvia&id=...&rio=...&rango=24h|7d|30d): gráfico
// SVG propio, tabla y CSV. Río: lectura_caudal (ANA) con los umbrales de caudal_actual. Lluvia:
// lectura_lluvia (SENAMHI), mm por hora y temperatura si hay.
// La estación y el río de una dirección escrita a mano no tienen que llevar las tildes de ANA: se
// consultan como los escribe caudal_actual y como vinieron (lib/historico.js formasConsulta; ANA
// guarda la estación "Mashcón" del río "Mashcon"). Solo lecturas.
// Cada pedido lleva su turno: si se cambia de rango (o se abre otra estación desde el mapa) antes de
// que llegue, lo viejo no pisa a lo nuevo. Al cambiar solo el rango, el gráfico de antes se queda
// atenuado hasta que llega el nuevo (no se vacía la página); los datos guardan el rango con el que se
// pidieron, así lo atenuado sigue siendo coherente.
export default function Historico() {
  const [params, setParams] = useSearchParams();
  const q = useMemo(() => validarParametros(params.toString()), [params]);
  const [estado, setEstado] = useState({ datos: null, error: false, primera: undefined, meta: null, vista: null, cargando: true });
  const [verTodo, setVerTodo] = useState(false);
  const ahora = useMemo(() => Date.now(), [q.tipo, q.id, q.rio, q.rango]); // eslint-disable-line react-hooks/exhaustive-deps
  const desde = useMemo(() => desdeRango(q.rango, ahora), [q.rango, ahora]);

  const turno = useRef(0);
  const estacion = `${q.tipo}|${q.id}|${q.rio ?? ""}`;
  const estacionPrevia = useRef(estacion);
  const cargar = () => {
    if (!q.ok) return Promise.resolve();
    const t = ++turno.current;
    const misma = estacionPrevia.current === estacion;
    estacionPrevia.current = estacion;
    setEstado((s) => (misma && s.datos ? { ...s, error: false, cargando: true } : { datos: null, error: false, primera: undefined, meta: null, vista: null, cargando: true }));
    const vista = { rango: q.rango, desde, ahora };
    const pedido =
      q.tipo === "rio"
        ? getCaudales()
            .catch(() => [])
            .then(async (caudales) => {
              const formas = formasConsulta({ id: q.id, rio: q.rio }, caudales);
              const filas = unirLecturas(await Promise.all(formas.map((f) => getHistoricoCaudal({ ...f, desde: desde.fecha }))));
              const actual = estacionConocida({ id: q.id, rio: q.rio }, caudales);
              const primera = filas.length ? null : primeraLectura(await Promise.all(formas.map((f) => getPrimeraLecturaCaudal(f).catch(() => null))));
              return { datos: filas, meta: { actual }, primera };
            })
        : Promise.all([getHistoricoLluvia({ cod: q.id, desdeIso: desde.iso }), getEstaciones().catch(() => [])]).then(async ([filas, estaciones]) => {
            const est = estaciones.find((e) => e.cod === q.id) ?? null;
            const primera = filas.length ? null : await getPrimeraLecturaLluvia(q.id).catch(() => null);
            return { datos: filas, meta: { est }, primera };
          });
    return pedido.then(
      (r) => {
        if (t !== turno.current) return;
        setEstado({ ...r, vista, error: false, cargando: false });
        setVerTodo(false);
      },
      (e) => {
        console.error("histórico", e);
        if (t === turno.current) setEstado({ datos: null, error: true, primera: undefined, meta: null, vista: null, cargando: false });
      }
    );
  };
  useEffect(() => {
    cargar();
  }, [q.ok, q.tipo, q.id, q.rio, q.rango]); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(
    () => () => {
      turno.current += 1;
    },
    []
  );

  const cambiarRango = (r) => {
    const n = new URLSearchParams(params);
    n.set("rango", r);
    setParams(n, { replace: true });
  };

  const titulo = tituloHistorico(q, estado.meta?.est ? nombreEstacion(estado.meta.est.nombre) : null);
  const subtitulo = q.tipo === "rio" ? `Estación ${q.id} (ANA)` : `Estación ${q.id} (SENAMHI)${estado.meta?.est?.departamento ? ` · ${estado.meta.est.departamento}` : ""}`;

  // series para el gráfico y la tabla, con el rango con el que se pidieron los datos
  const vista = estado.vista;
  const rio = q.tipo === "rio" && estado.datos && vista ? serieCaudal(estado.datos, { desdeMs: vista.desde.ms, actual: estado.meta?.actual }) : null;
  const lluvia = q.tipo === "lluvia" && estado.datos && vista ? serieLluvia(estado.datos, { desdeMs: vista.desde.ms }) : null;
  const vacio = estado.datos != null && (rio ? rio.puntos.length === 0 : lluvia ? lluvia.puntos.length === 0 : false);
  const res = rio ? resumenCaudal(rio.puntos) : null;
  const t = rio && estado.meta?.actual ? textoRio(estado.meta.actual) : null;
  const atenuado = estado.cargando && estado.datos != null;

  const descargar = () => {
    if (!vista) return;
    const csv =
      q.tipo === "rio"
        ? aCsv(
            [
              { titulo: "fecha", valor: "fecha" },
              { titulo: "hora", valor: "hora" },
              { titulo: "valor", valor: "valor" },
              { titulo: "unidad", valor: "unidad" },
              { titulo: "umbral_alerta", valor: "umbral_alerta" },
              { titulo: "umbral_emergencia", valor: "umbral_emergencia" },
              { titulo: "tendencia", valor: "tendencia" },
              { titulo: "estado", valor: "estado" },
              { titulo: "fuente", valor: () => "ANA" },
            ],
            estado.datos.filter((f) => instanteCaudal(f) >= vista.desde.ms)
          )
        : aCsv(
            [
              { titulo: "hora_peru", valor: "ts" },
              { titulo: "medido_en", valor: "medido_en" },
              { titulo: "precip_mm", valor: "precip_mm" },
              { titulo: "temp_c", valor: "temp_c" },
              { titulo: "fuente", valor: () => "SENAMHI" },
            ],
            estado.datos.filter((f) => Date.parse(f.medido_en) >= vista.desde.ms)
          );
    const blob = new Blob([csv], { type: "text/csv;charset=utf-8" });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = nombreCsv(q.tipo, q.rio ? `${q.rio}_${q.id}` : q.id, vista.rango);
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  };

  // sin parámetros, una sola indicación; con parámetros que no sirven, qué falta (sin repetirlo en el título)
  if (!q.ok) {
    return (
      <PanelPagina titulo={titulo}>
        {q.vacio ? (
          <Vacio icono={MapPin} titulo="Elige una estación en el mapa" texto="Toca una estación de río o de lluvia y elige «Ver histórico»." />
        ) : (
          <Vacio titulo="No se puede mostrar este histórico">
            <ul className="mt-2 list-disc pl-5 text-left text-sm text-muted-foreground">
              {q.errores.map((e) => (
                <li key={e}>{e}</li>
              ))}
            </ul>
            <p className="mt-2 text-sm text-muted-foreground">Entra desde el mapa: toca una estación de río o de lluvia y elige «Ver histórico».</p>
          </Vacio>
        )}
      </PanelPagina>
    );
  }

  const filasTabla = rio ? [...rio.puntos].reverse() : lluvia ? [...lluvia.puntos].reverse() : [];
  const visibles = verTodo ? filasTabla : filasTabla.slice(0, FILAS_VISTA);

  return (
    <PanelPagina titulo={titulo} subtitulo={subtitulo}>
      <div role="group" aria-label="Rango" className="mb-3 inline-flex rounded-xl border border-border bg-card p-1">
        {RANGOS.map((r) => (
          <button
            key={r.id}
            type="button"
            aria-pressed={q.rango === r.id}
            onClick={() => cambiarRango(r.id)}
            className={cn("rounded-lg px-3 py-1.5 text-sm font-semibold transition-colors", q.rango === r.id ? "bg-foreground text-background" : "text-muted-foreground hover:text-foreground")}
          >
            {r.label}
          </button>
        ))}
      </div>
      {q.avisos.map((a) => (
        <p key={a} className="mb-2 flex items-start gap-1.5 text-xs text-foreground">
          <CircleAlert className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
          {a}
        </p>
      ))}
      {estado.datos == null && !estado.error && (
        <EsqTarjeta etiqueta="Cargando el histórico…">
          <EsqLinea ancho="70%" className="mb-2 text-sm" />
          <EsqBloque alto={ALTO_GRAFICO} redondeo={8} className="block w-full" />
        </EsqTarjeta>
      )}
      {estado.error && <ErrorCarga texto="No se pudo cargar el histórico." onReintentar={() => aLoSumo(cargar())} />}
      <div className={cn("transition-opacity duration-rapida", atenuado && "opacity-60")} aria-busy={atenuado || undefined}>
        {vacio && (
          <Vacio
            titulo={`No hay lecturas en ${nombreRango(vista?.rango) ?? "ese rango"}`}
            texto={
              estado.primera
                ? `Hay datos desde el ${fechaLargaConAnio(estado.primera.fecha ?? estado.primera.medido_en)}; prueba con un rango más largo o una fecha más reciente.`
                : "SIFEC todavía no tiene lecturas guardadas de esta estación."
            }
          />
        )}
        {!vacio && rio && (
          <>
            <p className="mb-2 text-sm">
              {t ? (
                estadoConFrase(t)
              ) : (
                <>
                  Último valor: <span className="tabular-nums">{num(res.ultimo.v)}</span> {rio.unidad ?? ""} (<span className="tabular-nums">{momentoCorto(res.ultimo.t)}</span>).
                </>
              )}
            </p>
            <GraficoSerie
              tipo="rio"
              puntos={rio.puntos}
              umbralAlerta={rio.umbralAlerta}
              umbralEmergencia={rio.umbralEmergencia}
              unidad={rio.unidad ?? ""}
              desdeMs={vista.desde.ms}
              hastaMs={vista.ahora}
              rango={vista.rango}
              resumen={`Caudal de la estación ${q.id}: último ${num(res.ultimo.v)}, máximo ${num(res.max.v)}, mínimo ${num(res.min.v)} ${rio.unidad ?? ""} en ${nombreRango(vista.rango)}.`}
            />
            <p className="mt-1 text-xs tabular-nums text-muted-foreground">
              Máximo {num(res.max.v)} ({momentoCorto(res.max.t)}) · mínimo {num(res.min.v)} ({momentoCorto(res.min.t)}) · {rio.puntos.length} {rio.puntos.length === 1 ? "lectura" : "lecturas"}.
              {rio.umbralAlerta == null && " ANA no publica nivel de alerta para esta estación."}
            </p>
          </>
        )}
        {!vacio && lluvia && (
          <>
            <p className="mb-2 text-sm">
              En {nombreRango(vista.rango)} cayeron <span className="tabular-nums">{num(Math.round(lluvia.totalMm * 10) / 10)}</span> mm en total; la hora con más lluvia
              tuvo <span className="tabular-nums">{num(lluvia.maxMm)}</span> mm.
              {lluvia.horasConDato < lluvia.puntos.length && ` ${lluvia.puntos.length - lluvia.horasConDato} horas sin dato de lluvia.`}
            </p>
            <GraficoSerie
              tipo="lluvia"
              puntos={lluvia.puntos}
              desdeMs={vista.desde.ms}
              hastaMs={vista.ahora}
              rango={vista.rango}
              resumen={`Lluvia por hora de la estación ${q.id}: ${num(lluvia.totalMm)} mm en total, máximo ${num(lluvia.maxMm)} mm en una hora.`}
            />
          </>
        )}
        {!vacio && estado.datos != null && (
          <>
            <div className="mt-3 flex flex-wrap items-center gap-2">
              <Button variant="outline" size="sm" onClick={descargar} disabled={estado.cargando}>
                <Download aria-hidden="true" />
                Descargar CSV
              </Button>
              <span className="text-xs text-muted-foreground">Fuente: {q.tipo === "rio" ? "ANA" : "SENAMHI"} · horas de Perú · guardado por SIFEC.</span>
            </div>
            <table className="mt-3 w-full text-left text-xs">
              <caption className="sr-only">Lecturas del rango elegido, de la más nueva a la más vieja</caption>
              <thead className="text-muted-foreground">
                <tr className="border-b border-border">
                  <th className="py-1 pr-2 font-medium">Hora</th>
                  {rio ? (
                    <>
                      <th className="py-1 pr-2 font-medium">{rio.unidad ?? "Valor"}</th>
                      <th className="py-1 font-medium">Estado</th>
                    </>
                  ) : (
                    <>
                      <th className="py-1 pr-2 font-medium">mm</th>
                      <th className="py-1 font-medium">°C</th>
                    </>
                  )}
                </tr>
              </thead>
              <tbody>
                {visibles.map((p) => (
                  <tr key={p.t} className="border-b border-border/60">
                    <td className="whitespace-nowrap py-1 pr-2 tabular-nums">{momentoCorto(p.t)}</td>
                    {rio ? (
                      <>
                        <td className="py-1 pr-2 tabular-nums">{num(p.v)}</td>
                        <td className="py-1 text-muted-foreground">{p.estado ?? ""}</td>
                      </>
                    ) : (
                      <>
                        <td className="py-1 pr-2 tabular-nums">{p.mm == null ? "sin dato" : num(p.mm)}</td>
                        <td className="py-1 tabular-nums">{p.temp == null ? "" : num(p.temp)}</td>
                      </>
                    )}
                  </tr>
                ))}
              </tbody>
            </table>
            {filasTabla.length > FILAS_VISTA && !verTodo && (
              <Button variant="ghost" size="sm" className="mt-2" onClick={() => setVerTodo(true)}>
                Mostrar las <span className="tabular-nums">{filasTabla.length}</span> lecturas
              </Button>
            )}
          </>
        )}
      </div>
    </PanelPagina>
  );
}
