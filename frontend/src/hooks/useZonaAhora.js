import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  getAvisosVigentes,
  getCaucesRios,
  getCaucesZonas,
  getCaudales,
  getEstaciones,
  getSenalesCauces,
  getTitular,
  getZonasRio,
} from "@/lib/queries";
import { CLAVE_HIDRO_SENAMHI, getHidroSenamhiActual } from "@/lib/hidroSenamhi";
import { ultimaLecturaCaudal, ultimasLecturasRio } from "@/lib/consultasRio";
import { olvidar } from "@/lib/consultaCache";
import { TOPE_BOTON_MS, aLoSumo } from "@/lib/redTope";
import { conSimulacion, simularCauce } from "@/lib/simulacion";
import { aligerar, emparejarCauces, zonasDeCauce } from "@/lib/cauces";
import { ETIQUETA_FALLO, botonPrincipal, calcularZona, candidatosZona, riosTrazados } from "@/lib/zonaAhora";
import { useConexion } from "@/hooks/useConexion";

const CADA_MS = 5 * 60_000;

// Cada consulta tiene tres estados: "cargando" (todavía no respondió nunca), "listo" o "error" (la
// última vez falló y no hay datos de antes). Con datos de antes y un refresco fallido se siguen
// mostrando esos datos: el aviso de conexión (AvisoConexion) dice de cuándo son.
const CONSULTAS = {
  caudales: { clave: "caudales", pedir: () => getCaudales() },
  cauces: { clave: "cauces_rios", pedir: () => getCaucesRios().then((c) => (c ? aligerar(c) : [])) }, // las geometrías quedan en GEOMETRIAS
  senales: { clave: "senales_cauces", pedir: () => getSenalesCauces() },
  zonas: { clave: "zonas_rio", pedir: () => getZonasRio() },
  avisos: { clave: "avisos", pedir: () => getAvisosVigentes() },
  // (lo que SENAMHI prevé para los días que vienen llega con usePanorama: p.proximas)
  // la red hidrométrica de SENAMHI: hace las veces de ANA en tu río cuando ANA no tiene una medición fresca
  hidroSenamhi: { clave: CLAVE_HIDRO_SENAMHI, pedir: () => getHidroSenamhiActual() },
};
// las que guardan null si no llegaron (no es lo mismo que "no hay")
const CON_NULL = new Set(["zonas", "avisos"]);

// las zonas de un río que no se pudieron consultar ({ error: true }) se vuelven a pedir en la vuelta
// siguiente (cada 5 min) o con "Reintentar"
const sinErrores = (prev) => {
  const malas = Object.keys(prev).filter((k) => prev[k]?.error);
  if (!malas.length) return prev;
  const out = { ...prev };
  for (const k of malas) delete out[k];
  return out;
};

// Si calcularZona fallara (un dato con una forma inesperada), la tarjeta dice que no pudo calcular el
// estado, con "Reintentar", en vez de dejar la pantalla en blanco o en un "Consultando" eterno.
function zonaFallida(origen, porGps) {
  const titular = { nivel: "sin_dato", etiqueta: ETIQUETA_FALLO, texto: "No se pudo calcular el estado de tu zona.", origen: "error", rio: null, instruccion: null };
  return {
    origen,
    porGps,
    nivel: "sin_dato",
    etiqueta: ETIQUETA_FALLO,
    titular,
    instruccion: null,
    chips: [],
    contexto: null,
    notas: [],
    notaAna: null,
    proxima: null,
    sinEstacion: null,
    senamhi: null,
    boton: botonPrincipal("sin_dato", { hayAcudir: Boolean(origen) }),
    fuentes: [],
    principal: null,
    cercano: null,
    verRio: null,
    d: null,
    medidor: null,
    caudal: null,
    ultimaLectura: null,
    zonas: null,
    zonasCargadas: false,
    resumenBd: null,
    hayRios: false,
    hayTrazadosDepto: false,
    fuerte: false,
    anaAtrasada: false,
    anaLarga: false,
    fallo: true,
  };
}

// Lo que la tarjeta "Tu zona ahora" necesita, calculado una vez por cambio de entrada (memo):
//   p         usePanorama(depto)         rios  useRiosVigilados(depto) ([{ rio, estado }])
//   origen    [lat, lon] desde donde se mide (App: lib/zonaAhora.js origenZona, el GPS solo con
//             porGps; si no, el centro de la ciudad elegida)   porGps  si la zona salió del GPS
//   ciudad    la ciudad elegida (data/cities)   depto  departamento de la zona
// Devuelve lo de lib/zonaAhora.js calcularZona (origen, porGps, nivel, etiqueta, titular,
// instruccion, chips, contexto, notas, notaAna, boton, fuentes, principal, cercano, verRio, d, medidor, caudal,
// ultimaLectura, zonas, zonasCargadas, resumenBd, hayRios, hayTrazadosDepto, fuerte, anaAtrasada, anaLarga,
// proxima, sinEstacion, senamhi) más:
//   cargando    true mientras el titular dice "Consultando…" (falta algo que puede cambiar el nivel):
//               la tarjeta muestra su esqueleto. Lo que ya se sabe (un aviso en el punto, un río en
//               alerta) se muestra aunque lo demás siga cargando.
//   error       null o qué no se pudo consultar o calcular ("alertas", "caudales", "cauces",
//               "rios_vigilados", "zona")
//   consultas   { caudales, cauces, senales, zonas, avisos, hidroSenamhi, estaciones, titular:
//               "cargando"|"listo"|"error" }
//   reintentar  () => vuelve a pedir todo (olvida la caché de esas consultas); devuelve una promesa
//               que termina cuando terminan (a lo sumo en TOPE_BOTON_MS): el botón dice "Reintentando…"
// El río más cercano se elige entre los vigilados del departamento a 30 km o menos y los ~100 ríos
// con trazo de ANA (también los que hoy no tienen lectura); sus zonas estimadas (rio_cauce_zona_mapa)
// se piden solo para ese río. La tabla de estaciones de SENAMHI (ubica los avisos hidrológicos) se
// pide solo si un río cercano tiene uno; mientras llega, la tarjeta no da ese aviso por lejano. El
// medidor usa la estación de ANA de tu tramo y, si hoy no tiene lectura, pide la última del historial
// (lib/consultasRio.js). El titular interpretado de la BD (titular_zona.titular_corto, <= 110) es
// opcional y solo reemplaza el TEXTO cuando es de este departamento, coincide en nivel y es fresco:
// el semáforo y la instrucción nunca dependen de él. Lo que falló se vuelve a pedir en la vuelta
// siguiente (cada 5 min) o con "Reintentar".
export function useZonaAhora({ p, rios, origen, porGps, ciudad, depto }) {
  const [datos, setDatos] = useState({
    caudales: undefined,
    cauces: undefined,
    senales: undefined,
    zonas: undefined,
    avisos: undefined,
    hidroSenamhi: undefined,
  });
  const [errores, setErrores] = useState({});
  const [estaciones, setEstaciones] = useState(undefined); // undefined sin pedir, null si falló
  const [zonasCauce, setZonasCauce] = useState({}); // rio_ana -> filas normalizadas ([] si no tiene) o { error: true }
  const [ultimas, setUltimas] = useState({}); // lecturas del historial de ANA (consultasRio)
  const [ultimasFallidas, setUltimasFallidas] = useState({}); // claves de ultimas cuya consulta falló
  const [titularBd, setTitularBd] = useState(null);
  const [estadoTitular, setEstadoTitular] = useState("cargando");
  const { enLinea } = useConexion();
  const vivo = useRef(true);

  const cargar = useCallback(() => {
    // lo que falló en la vuelta anterior se vuelve a pedir (los efectos de abajo lo piden)
    setEstaciones((e) => (e === null ? undefined : e));
    setZonasCauce(sinErrores);
    setUltimasFallidas((f) => (Object.keys(f).length ? {} : f));
    return Promise.allSettled(
      Object.entries(CONSULTAS).map(([k, { pedir }]) =>
        pedir()
          .then((v) => {
            if (!vivo.current) return;
            setDatos((prev) => ({ ...prev, [k]: v ?? (CON_NULL.has(k) ? null : []) }));
            setErrores((prev) => (prev[k] ? { ...prev, [k]: false } : prev));
          })
          .catch((e) => {
            console.error(k, e);
            if (vivo.current) setErrores((prev) => ({ ...prev, [k]: true }));
          })
      )
    );
  }, []);

  useEffect(() => {
    vivo.current = true;
    cargar();
    const id = setInterval(cargar, CADA_MS);
    return () => {
      vivo.current = false;
      clearInterval(id);
    };
  }, [cargar]);

  // titular interpretado del departamento: al cambiar de departamento se borra el anterior (si no,
  // se mostraba el de Cajamarca con la zona en Lima mientras llegaba el nuevo)
  useEffect(() => {
    let activo = true;
    setTitularBd(null);
    setEstadoTitular("cargando");
    const cargarTitular = () =>
      getTitular(depto)
        .then((t) => {
          if (!activo) return;
          setTitularBd(t);
          setEstadoTitular("listo");
        })
        .catch(() => {
          if (!activo) return;
          setTitularBd(null);
          setEstadoTitular("error");
        });
    cargarTitular();
    const id = setInterval(cargarTitular, CADA_MS);
    return () => {
      activo = false;
      clearInterval(id);
    };
  }, [depto]);

  const { caudales, cauces, senales } = datos;
  const vigiladosRio = useMemo(() => (Array.isArray(rios) ? rios.map((r) => r.rio) : []), [rios]);
  // los ríos del país con su estado de hoy (con los que hoy no tienen lectura: con ANA caída la
  // tarjeta igual nombra tu río) y la simulación de desarrollo, igual que las capas
  const trazados = useMemo(
    () =>
      cauces === undefined && !errores.cauces
        ? null
        : riosTrazados(cauces ?? [], caudales ?? [], senales ?? [], vigiladosRio, { simular: (e) => simularCauce(e), conSinLectura: true }),
    [cauces, caudales, senales, vigiladosRio, errores.cauces]
  );
  // estaciones de ANA sin trazo (el lago Titicaca): el medidor de Puno
  const sueltas = useMemo(
    () => (cauces && caudales ? emparejarCauces(cauces, caudales, vigiladosRio).sinTrazo : []),
    [cauces, caudales, vigiladosRio]
  );
  // lo pesado (metros a ~100 cauces) solo cuando cambian el origen o los ríos
  const cerca = useMemo(() => candidatosZona(Array.isArray(rios) ? rios : [], trazados ?? [], origen), [rios, trazados, origen]);

  // los avisos hidrológicos de los ríos cercanos se ubican por su estación (tabla estacion de
  // SENAMHI): se pide solo si hay alguno. Si falla, queda en null ("error": el aviso cuenta como
  // "atentos" y se dice que no se pudo ubicar) hasta la vuelta siguiente o "Reintentar".
  const hayHidro = cerca.trazados.some((r) => r.avisos_hidro?.length);
  useEffect(() => {
    if (!hayHidro || estaciones !== undefined) return;
    let activo = true;
    getEstaciones()
      .then((e) => activo && setEstaciones(e ?? []))
      .catch((e) => {
        console.error("estaciones", e);
        if (activo) setEstaciones(null);
      });
    return () => {
      activo = false;
    };
  }, [hayHidro, estaciones]);

  // zonas estimadas del río del país más cercano (una consulta por río, en caché 60 min). Si falla
  // queda { error: true }: la tarjeta dice que no se pudo consultar (no que el río no tiene mapa)
  const idCercano = cerca.cercano?.trazado ? cerca.cercano.rio.id : null;
  useEffect(() => {
    if (!idCercano || zonasCauce[idCercano]) return;
    let activo = true;
    getCaucesZonas([idCercano])
      .then((z) => activo && setZonasCauce((prev) => ({ ...prev, [idCercano]: zonasDeCauce(z ?? []) })))
      .catch((e) => {
        console.error("zonas del río", e);
        if (activo) setZonasCauce((prev) => ({ ...prev, [idCercano]: { error: true } }));
      });
    return () => {
      activo = false;
    };
  }, [idCercano, zonasCauce]);

  const consultas = useMemo(() => {
    const c = {};
    for (const k of Object.keys(CONSULTAS)) c[k] = datos[k] !== undefined ? "listo" : errores[k] ? "error" : "cargando";
    c.estaciones = estaciones === undefined ? (hayHidro ? "cargando" : "listo") : estaciones === null ? "error" : "listo";
    c.titular = estadoTitular;
    return c;
  }, [datos, errores, estaciones, hayHidro, estadoTitular]);

  const zona = useMemo(() => {
    try {
      return calcularZona({
        p,
        rios,
        trazados,
        sueltas,
        origen,
        porGps,
        ciudad: ciudad?.name ?? null,
        depto,
        // las zonas del vigilado: null mientras cargan o si fallaron (no se afirma "sin mapa")
        zonasVigilado: datos.zonas === undefined ? null : datos.zonas ?? [],
        zonasCauce,
        avisos: datos.avisos ?? null,
        estaciones: estaciones ?? null,
        caudales: caudales ?? [],
        simularCaudal: (rio, c0) => conSimulacion({ rio, caudal: c0, senal: null }).caudal ?? c0,
        ultimas,
        titularBd,
        hidroSenamhi: datos.hidroSenamhi ?? null,
        consultas,
        cerca,
        enLinea,
      });
    } catch (e) {
      console.error("tu zona", e);
      return zonaFallida(origen, porGps);
    }
  }, [
    p,
    rios,
    trazados,
    sueltas,
    origen,
    porGps,
    ciudad,
    depto,
    datos.zonas,
    datos.avisos,
    datos.hidroSenamhi,
    zonasCauce,
    estaciones,
    caudales,
    ultimas,
    titularBd,
    consultas,
    cerca,
    enLinea,
  ]);

  // sin lectura de hoy en el río principal: la última del historial (una consulta, en caché 30 min;
  // si falla, se vuelve a pedir en la vuelta siguiente o con "Reintentar")
  const pedir = zona.medidor?.pedir ?? null;
  const clavePedido = pedir ? (pedir.rio && !pedir.estacion ? `rio:${pedir.rio}` : `${pedir.estacion}|${pedir.rio ?? ""}`) : null;
  useEffect(() => {
    if (!pedir || !clavePedido || clavePedido in ultimas || ultimasFallidas[clavePedido]) return;
    let activo = true;
    const consulta = pedir.estacion ? ultimaLecturaCaudal(pedir.estacion, pedir.rio) : ultimasLecturasRio(pedir.rio, pedir.estaciones ?? []);
    consulta
      .then((v) => activo && setUltimas((prev) => ({ ...prev, [clavePedido]: v ?? null })))
      .catch((e) => {
        console.error("última lectura de ANA", e);
        if (activo) setUltimasFallidas((prev) => ({ ...prev, [clavePedido]: true }));
      });
    return () => {
      activo = false;
    };
    // pedir cambia de identidad en cada cálculo; clavePedido lo resume
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [clavePedido, ultimas, ultimasFallidas]);

  const reintentar = useCallback(() => {
    for (const { clave } of Object.values(CONSULTAS)) olvidar(clave);
    olvidar("estaciones");
    if (depto) olvidar(`titular:${depto}`);
    setErrores({});
    setUltimas({});
    // cargar() también vuelve a pedir las estaciones, las zonas del río y las lecturas que fallaron
    return aLoSumo(Promise.allSettled([cargar(), p?.refresh?.(), rios?.reintentar?.()]), TOPE_BOTON_MS);
  }, [cargar, depto, p, rios]);

  return useMemo(() => {
    const esencial = ["caudales", "cauces"];
    const cargando = zona.titular.origen === "cargando";
    const error = zona.fallo
      ? "zona"
      : p?.alertas == null && (p?.errores?.alertas || /^No se pudo/.test(p?.local ?? ""))
        ? "alertas"
        : esencial.find((k) => consultas[k] === "error") ?? (rios?.error ? "rios_vigilados" : null);
    return { ...zona, cargando, error, consultas, reintentar };
  }, [zona, p, consultas, rios, reintentar]);
}
