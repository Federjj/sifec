import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  getAlertasProximas,
  getAlertasVigentes,
  getCaudales,
  getComunicadoENFEN,
  getIndices,
  getLatido,
  getLluvia24h,
  getLluviaAhora,
  getUltimaLecturaCaudal,
} from "@/lib/queries";
import { frasesEstado, previsionDe } from "@/lib/nivel";
import { mismoDepto } from "@/lib/departamento";
import { referenciaLluvia, resumenLluvia, textoEnfen, textoMar, textoPacifico } from "@/lib/lenguaje";
import { horasDesde } from "@/lib/tiempo";
import {
  anaDelPais,
  anaEnCorteLargo,
  capturaMasNueva,
  coberturaRios,
  fallasDeSalud,
  frescura,
  lecturaMasNueva,
  lectorFalla,
  lectorSinConfirmar,
  momentoLectura,
  notaCaudalesComunidad,
  saludDeLatidos,
} from "@/lib/salud";
import { TOPE_BOTON_MS, aLoSumo } from "@/lib/redTope";

const CADA_MS = 10 * 60_000; // la ingesta es horaria: 10 min sobra
const MIN_ENTRE_CARGAS_MS = 60_000;
const DESACTUALIZADO_H = 3; // la ingesta corre cada hora: 3 h sin correr es que algo se cayó
const LLUVIA_DESACTUALIZADA_H = 1.5; // lluvia_nacional corre cada 30 min: tres vueltas sin correr

// Panorama para la zona del usuario (`depto`) y el país: alertas, El Niño en palabras, lluvia (la de
// la última hora con su referencia, y la de las últimas 24 h), ríos de ANA y la salud de las fuentes.
// Se recarga cada 10 min, al volver a la pestaña y al volver la conexión. Cada consulta se aplica
// apenas llega (una colgada no frena a las demás) y una que falla conserva lo que ya había. Mientras
// no hay datos (o si falla la consulta) no se afirma nada: el estado queda "Sin datos".
//
// Además de lo de siempre (frasesEstado de lib/nivel.js, alertas, enfen, icen, icenTmp, mar,
// pacifico, lluvia, avisos, actualizado, sinConexion, desactualizado, lluviaActualizada,
// lluviaDesactualizada), devuelve:
//   refresh        vuelve a pedir todo; la promesa termina cuando terminan todas las consultas o, a lo
//                  sumo, a los 20 s (lib/redTope.js TOPE_BOTON_MS): un botón "Reintentar" no queda
//                  ocupado aunque una consulta siga en camino (su resultado se aplica al llegar)
//   listos         { [consulta]: true } las que ya terminaron al menos una vez, bien o mal (indices,
//                  alertas, enfen, latido, caudales, lluvia, lluviaAhora, proximas): "en camino" es
//                  !listos[k]
// Las alertas siguen el contrato de niveles del titular y del push (lib/nivel.js nivelEfectivo: un aviso
// que llega a una parte del departamento cuenta como aviso). De frasesEstado, además de los niveles y
// las frases:
//   avisosAqui     los avisos de SENAMHI por lluvias de la zona, UNO por aviso: { referencia, nivel (el
//                  color oficial más alto), nivelEfectivo (el que cuenta), color, parcial, detalle,
//                  cobertura, enCapital, etiqueta ("Aviso rojo en parte"), texto (la frase del titular) }
//   hidroAqui      los avisos hidrológicos de SENAMHI de la zona, uno por aviso: { referencia, nivel,
//                  nivelEfectivo, color, parcial, rio, sinSentido, km, ciudad, detalle, etiqueta, texto }
//   riosAqui       los ríos de ANA de la zona en alerta o emergencia: { referencia, nivel (el de ANA),
//                  nivelEfectivo, parcial, detalle, valor, umbral, zona, lat, lon, enCapital } y, si su
//                  estación queda lejos de la ciudad de referencia, estacion, rio, km y ciudad
//   proximas       las filas de los avisos por lluvias que empiezan en los próximos 3 días (lib/queries.js
//                  getAlertasProximas: tipo, referencia, zona, nivel, detalle, desde, hasta, cobertura,
//                  en_capital), de todo el país; null mientras carga, si falló sin nada antes (ver
//                  errores.proximas) o si la base aún no tiene el modelo por zona; [] si no hay ninguno
//   prevision      lo que SENAMHI prevé para la zona en los días que vienen y sube su nivel (la frase
//                  del titular y del push: lib/nivel.js previsionDe, con nivelLocal): { clave, referencia,
//                  dia, diaTexto, nivel, nivelOficial, color, colorMax, parcial, texto, detalle } o null
//   anaAtrasada    ANA no está enviando datos (lib/salud.js anaAtrasada; false sin los caudales y, con
//                  caudal_actual sin lecturas, sin la fecha del historial: lib/salud.js anaDelPais)
//   anaLarga       ANA está en un corte largo que no es falla de SIFEC: su lectura más nueva del país tiene más
//                  de 30 h (lib/salud.js anaEnCorteLargo). Cada vista lo dice una sola vez, con esa fecha
//   avisosSinConfirmar  no se puede confirmar que SIFEC leyó los avisos de SENAMHI (su latido falló,
//                  falta o aún no llega: lib/salud.js lectorSinConfirmar): no se dice "no hay avisos"
//   salud          { [servicio]: { ts, ok, fallas, desde, viejo } } de cada fila de latido
//   frescura       { ana: { ultima, edadH, captura }, anaDepto: { ultima, edadH } }: la lectura de ANA más
//                  nueva (fecha + hora del dato, no el latido) del país y de la zona, de las estaciones con
//                  nivel de alerta (como titular.py SQL_ANA: lib/salud.js ultimaLecturaPais); `captura`, cuándo
//                  llegó lo último de ANA al país (ts_captura, lib/salud.js capturaMasNueva; null sin esa
//                  columna): desde ahí no actualiza los ríos un relevo detenido (titular.py ana_desde)
//   riosConocidos  estaciones de ANA con nivel de alerta de crecida en la zona, con o sin lectura (sin
//                  ninguna en caudal_actual pero con historial en lectura_caudal: 1, como mínimo conocido)
//   riosMedidos    las que tienen una lectura de las últimas 3 h
//   riosConDato    las que tienen una lectura que el semáforo usa (30 h; 3 h con ANA atrasada)
//   riosBajas      estaciones de nivel bajo (vaciante) medidas en esa ventana: no son cobertura (lib/salud.js
//                  coberturaRios); si solo midieron ellas, la zona no es "Normal" (lib/zonaAhora.js riosZona)
//   lluviaZona     { estaciones, revisada, cargando }: las estaciones de lluvia de SENAMHI de la zona que la
//                  regla puede revisar; sin estaciones de ANA, sostienen la calma (lib/zonaAhora.js)
//   fallasFuentes  [{ servicio, codigo, fuente, texto, ts, desde }]: qué no se pudo leer (lib/salud.js; los
//                  ríos de ANA con el relevo de ANA detenido: codigo 'relevo', con `comunidad` si era el relevo
//                  comunitario); `avisos` son sus textos menos los del pronóstico (los dice la franja)
//   notaComunidad  de dónde llegan los caudales de ANA mientras los trae el relevo comunitario (los teléfonos con
//                  la app SIFEC en el Perú): la nota de las fuentes (lib/salud.js notaCaudalesComunidad); null
//                  sin él, y entonces las notas de las fuentes dicen lo de siempre
//   errores        { [consulta]: true | false } de la última vez que se pidió cada una
//   ultimoOk       ISO de la última vez que llegaron las alertas
//   fallando       alguna consulta falló en su último intento
export function usePanorama(depto) {
  const [datos, setDatos] = useState({
    indices: [], alertas: null, enfen: null, latido: null, caudales: null, lluvia: { depto: null, filas: [] }, lluviaAhora: null,
    proximas: null,
  });
  const [errores, setErrores] = useState({});
  const [listos, setListos] = useState({});
  const [ultimoOk, setUltimoOk] = useState(null);
  // respaldo de caudal_actual (solo ayer y hoy): la última lectura del historial, del país y de la zona
  const [respaldoPais, setRespaldoPais] = useState(undefined);
  const [respaldoDepto, setRespaldoDepto] = useState({ depto: null, iso: undefined, error: false });
  const ultima = useRef(0);
  const turno = useRef(0);
  const deptoActual = useRef(depto);
  deptoActual.current = depto;

  const marcar = useCallback((k, fallo) => setErrores((e) => (Boolean(e[k]) === fallo ? e : { ...e, [k]: fallo })), []);
  const terminada = useCallback((k) => setListos((l) => (l[k] ? l : { ...l, [k]: true })), []);

  const cargar = useCallback(() => {
    ultima.current = Date.now();
    const t = ++turno.current;
    const pedidos = {
      indices: getIndices,
      alertas: getAlertasVigentes,
      enfen: getComunicadoENFEN,
      latido: getLatido,
      // sin ninguna lectura con nivel de alerta en caudal_actual (solo ayer y hoy: un corte de ANA), la última
      // del historial se pide antes de publicar los caudales y el efecto de abajo la toma de su caché: si no,
      // mientras llegaba, la tarjeta decía lo de un corte corto ("ANA no respondió...") antes del corte largo
      caudales: () =>
        getCaudales().then((c) =>
          Array.isArray(c) && !lecturaMasNueva(c, { conUmbral: true }) ? getUltimaLecturaCaudal().then(() => c, () => c) : c
        ),
      lluvia: () => (depto ? getLluvia24h(depto).then((filas) => ({ depto, filas })) : { depto, filas: [] }),
      lluviaAhora: getLluviaAhora, // la misma caché de 5 min que la capa del mapa
      proximas: getAlertasProximas, // los avisos que empiezan en los próximos 3 días (5 min de caché)
    };
    return Promise.allSettled(
      Object.entries(pedidos).map(([k, pedir]) =>
        Promise.resolve()
          .then(pedir)
          .then(
            (v) => {
              // una respuesta de una vuelta anterior o de otro departamento se descarta
              if (t !== turno.current || (k === "lluvia" && v.depto !== deptoActual.current)) return;
              setDatos((d) => ({ ...d, [k]: v }));
              marcar(k, false);
              terminada(k);
              if (k === "alertas") setUltimoOk(new Date().toISOString());
            },
            (e) => {
              if (t !== turno.current) return;
              console.error(k, e);
              marcar(k, true);
              terminada(k);
            }
          )
      )
    );
  }, [depto, marcar, terminada]);
  // para los botones: espera a las consultas, pero no más de TOPE_BOTON_MS
  const refresh = useCallback(() => aLoSumo(cargar(), TOPE_BOTON_MS), [cargar]);

  useEffect(() => {
    cargar();
    const id = setInterval(cargar, CADA_MS);
    const alVolver = () => {
      if (document.visibilityState === "visible" && Date.now() - ultima.current > MIN_ENTRE_CARGAS_MS) cargar();
    };
    document.addEventListener("visibilitychange", alVolver);
    window.addEventListener("online", cargar); // volvió la red: no esperar a la próxima vuelta
    return () => {
      clearInterval(id);
      document.removeEventListener("visibilitychange", alVolver);
      window.removeEventListener("online", cargar);
    };
  }, [cargar]);

  const { caudales } = datos;
  // caudal_actual solo guarda ayer y hoy: sin ninguna lectura con nivel de alerta (del país o de la zona,
  // como titular.py SQL_ANA) se busca la última en el historial, para decir desde cuándo no hay datos
  const sinLecturaPais = Array.isArray(caudales) && !lecturaMasNueva(caudales, { conUmbral: true });
  const sinLecturaDepto =
    Array.isArray(caudales) && Boolean(depto) && !caudales.some((c) => c.umbral_alerta != null && c.valor != null && mismoDepto(c.departamento, depto));

  useEffect(() => {
    if (!sinLecturaPais) {
      marcar("ultimaLectura", false); // ya no hace falta: su falla tampoco cuenta
      return undefined;
    }
    let vivo = true;
    getUltimaLecturaCaudal().then(
      (f) => {
        if (!vivo) return;
        setRespaldoPais(f ? momentoLectura(f) : null);
        marcar("ultimaLectura", false);
      },
      (e) => {
        console.error("última lectura de ANA", e);
        if (vivo) marcar("ultimaLectura", true);
      }
    );
    return () => {
      vivo = false;
    };
  }, [sinLecturaPais, caudales, marcar]);

  useEffect(() => {
    if (!sinLecturaDepto) {
      marcar("ultimaLecturaZona", false);
      return undefined;
    }
    let vivo = true;
    getUltimaLecturaCaudal(depto).then(
      (f) => {
        if (!vivo) return;
        setRespaldoDepto({ depto, iso: f ? momentoLectura(f) : null, error: false });
        marcar("ultimaLecturaZona", false);
      },
      (e) => {
        console.error("última lectura de ANA de la zona", e);
        if (!vivo) return;
        setRespaldoDepto((r) => (r.depto === depto && r.iso !== undefined ? r : { depto, iso: null, error: true }));
        marcar("ultimaLecturaZona", true);
      }
    );
    return () => {
      vivo = false;
    };
  }, [sinLecturaDepto, depto, caudales, marcar]);

  return useMemo(() => {
    const ahora = Date.now();
    const { indices, alertas, enfen, latido } = datos;
    // la lluvia solo cuenta si es del departamento que se está mirando
    const lluvia = datos.lluvia.depto === depto ? datos.lluvia.filas : [];
    const indice = (f) => indices.find((r) => r.fuente === f) ?? null;
    const ingesta = latido?.find((l) => l.servicio === "ingesta") ?? null;
    const actualizado = ingesta?.ts ?? null;
    const nacional = latido?.find((l) => l.servicio === "lluvia_nacional") ?? null;
    // solo el worker nuevo escribe 'alertas', y con número solo si en su última corrida evaluó
    // las estaciones: recién entonces cada lectura de lluvia_senamhi_actual pasó por la regla y
    // se puede decir "ninguna pasa". Con null (migración pendiente, capa caída, ninguna
    // evaluable) no se afirma: puede que esas lecturas nunca hayan pasado por la regla.
    const lluviaRevisada = nacional?.resumen?.alertas != null && Array.isArray(datos.lluviaAhora) && !errores.lluviaAhora;
    const lluviaCargando = (datos.lluviaAhora == null && !errores.lluviaAhora) || (latido == null && !errores.latido);

    // Salud de las fuentes y frescura de ANA: la hora del dato, no la del latido
    const salud = saludDeLatidos(latido ?? [], ahora);
    // de las estaciones con nivel de alerta (lib/salud.js ultimaLecturaPais): decide anaAtrasada y la calma.
    // Sin los caudales todavía no se sabe de cuándo es el dato: no se afirma que ANA esté atrasada; tampoco
    // mientras llega la fecha del historial con caudal_actual sin lecturas (`esperando`: se consulta, como
    // la de la zona) ni si esa consulta falló sin una fecha de antes (`error`) (lib/salud.js anaDelPais)
    const ana = anaDelPais(caudales, { respaldo: respaldoPais, errorRespaldo: Boolean(errores.ultimaLectura), ahora });
    const ultimaPais = ana.ultima;
    const atrasada = ana.atrasada;
    const rios = coberturaRios(caudales ?? [], depto, { ahora, atrasada });
    const respaldoListo = respaldoDepto.depto === depto && respaldoDepto.iso !== undefined;
    const ultimaDepto = rios.ultima ?? (sinLecturaDepto && respaldoListo ? respaldoDepto.iso : null);
    const riosConocidos = rios.conocidos || (ultimaDepto ? 1 : 0);
    // cuándo llegó lo último de ANA (la lectura de hace 2 h puede haber llegado hace 1 h)
    const capturaPais = capturaMasNueva(caudales ?? []);
    const fallasFuentes = fallasDeSalud(salud, { anaUltima: ultimaPais, anaCaptura: capturaPais, atrasada, conDia: true, ahora });
    // el corte largo de ANA (más de 30 h sin lecturas en el país, y no por una falla de SIFEC)
    const anaLarga = anaEnCorteLargo(salud, { ultimaPais, captura: capturaPais, atrasada, ahora });

    // Qué vigila SIFEC en la zona: ríos con nivel de alerta de ANA y estaciones de SENAMHI
    // con lluvia de la última hora y referencia (las que la regla puede revisar). `lluviaFuera`:
    // las mismas estaciones en el resto del país (en todo el país sin departamento).
    const cobertura = {
      rios: rios.conDato,
      riosConocidos,
      riosConDato: rios.conDato,
      // estaciones de nivel bajo medidas en la ventana: si solo midieron ellas, lib/nivel.js no dice "normal"
      riosBajas: rios.bajas,
      // y las de nivel bajo con o sin lectura: sin ninguna medida en la ventana, ANA no envía (no es una zona
      // sin ríos de ANA)
      riosBajasConocidas: rios.bajasConocidas,
      riosBajasUltima: rios.ultimaBajas,
      // sin caudales todavía, o sin saber aún desde cuándo no llegan (la fecha del historial, del país o de la zona)
      riosCargando: (caudales == null && !errores.caudales) || ana.esperando || (sinLecturaDepto && !respaldoListo),
      errorRios: (caudales == null && Boolean(errores.caudales)) || ana.error || (sinLecturaDepto && respaldoListo && respaldoDepto.error),
      anaUltima: ultimaDepto,
      anaAtrasada: atrasada,
      anaLarga,
      avisosCaidos: lectorFalla(salud, "avisos"),
      // sin latido de los avisos (aún no llega o no se pudo consultar) tampoco se afirma "no hay avisos"
      avisosSinConfirmar: lectorSinConfirmar(salud, "avisos"),
      lluvia: lluviaRevisada
        ? datos.lluviaAhora.filter((e) => mismoDepto(e.departamento, depto) && referenciaLluvia(e).evaluable).length
        : 0,
      lluviaFuera: lluviaRevisada
        ? datos.lluviaAhora.filter((e) => (!depto || !mismoDepto(e.departamento, depto)) && referenciaLluvia(e).evaluable).length
        : 0,
      lluviaRevisada,
      lluviaCargando,
    };

    const estado = frasesEstado(alertas, depto, cobertura, Boolean(errores.alertas), { ahora });
    return {
      ...estado,
      alertas,
      proximas: datos.proximas,
      prevision: previsionDe(datos.proximas, depto, estado.nivelLocal, ahora),
      enfen: textoEnfen(enfen),
      // valores crudos para el gráfico de El Niño
      icen: indice("ICEN"),
      icenTmp: indice("ICEN_TMP"),
      mar: textoMar(indice("ICEN"), indice("ICEN_TMP")),
      pacifico: textoPacifico(indice("RONI")),
      lluvia: resumenLluvia(lluvia, depto),
      // qué no se pudo leer, en palabras (el pronóstico lo dice su franja)
      avisos: fallasFuentes.filter((f) => f.servicio !== "pronostico").map((f) => f.texto),
      fallasFuentes,
      // los caudales de ANA llegan desde los teléfonos (relevo comunitario al día, o detenido cuando los traía)
      notaComunidad: notaCaudalesComunidad(salud, { llegoAna: capturaPais ?? ultimaPais, atrasada }),
      // latido de la ingesta: cuándo corrió por última vez (no de cuándo es el dato: ver frescura)
      actualizado,
      sinConexion: Boolean(errores.latido && errores.alertas),
      desactualizado: actualizado != null && horasDesde(actualizado) >= DESACTUALIZADO_H,
      // la lluvia de la última hora tiene su propia tarea (y su propio reloj)
      lluviaActualizada: nacional?.ts ?? null,
      lluviaDesactualizada: nacional?.ts != null && (ahora - Date.parse(nacional.ts)) / 3_600_000 >= LLUVIA_DESACTUALIZADA_H,
      salud,
      anaAtrasada: atrasada,
      anaLarga,
      avisosSinConfirmar: cobertura.avisosSinConfirmar,
      frescura: { ana: { ...frescura(ultimaPais, ahora), captura: capturaPais }, anaDepto: frescura(ultimaDepto, ahora) },
      riosConocidos,
      riosMedidos: rios.medidos,
      riosConDato: rios.conDato,
      riosBajas: rios.bajas,
      lluviaZona: { estaciones: cobertura.lluvia, revisada: lluviaRevisada, cargando: lluviaCargando },
      errores,
      listos,
      ultimoOk,
      fallando: Object.values(errores).some(Boolean),
      refresh,
    };
  }, [datos, errores, listos, ultimoOk, depto, caudales, sinLecturaDepto, respaldoPais, respaldoDepto, refresh]);
}
