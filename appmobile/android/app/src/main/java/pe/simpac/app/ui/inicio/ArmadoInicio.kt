package pe.simpac.app.ui.inicio

import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.HidroSenamhiActual
import pe.simpac.app.data.LluviaSenamhiActual
import pe.simpac.app.data.PronosticoVigente
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.dominio.Alertas
import pe.simpac.app.dominio.AnaDirecta
import pe.simpac.app.dominio.AvisosMapa
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Departamentos
import pe.simpac.app.dominio.EntradaZona
import pe.simpac.app.dominio.EstadoTabla
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.GeoJson
import pe.simpac.app.dominio.Geometria
import pe.simpac.app.dominio.HidroSenamhi
import pe.simpac.app.dominio.Lluvia
import pe.simpac.app.dominio.MedicionAna
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Pronostico
import pe.simpac.app.dominio.PronosticoMapa
import pe.simpac.app.dominio.ProximoHidro
import pe.simpac.app.dominio.RioResumen
import pe.simpac.app.dominio.Rios
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.Semaforo
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.dominio.TrazoRio
import java.time.LocalDate

/**
 * Arma lo que dice Inicio a partir de lo que llego de cada consulta (DatosInicio). Modulo puro: lo usan el ViewModel
 * (con la red y con la copia guardada del arranque) y las pruebas JVM.
 *
 * Reglas (las de la web, frontend/src/lib/zonaAhora.js, con las del dominio):
 *  - El semaforo se calcula con Semaforo.zona, nunca con titular_zona.nivel: la misma funcion que usa el chip del mapa
 *    (MapaViewModel), con las alertas oficiales del departamento, la zona de sus rios vigilados, lo que pasa cerca en sus
 *    rios con trazo (a Semaforo.RADIO_LOCAL_KM o menos del centro), la cobertura de ANA y de la lluvia, y los latidos de
 *    los lectores de SENAMHI y ANA.
 *  - El titular de la BD solo pone el texto, si es fresco y dice el mismo nivel (Semaforo.titularUsable); si no, una
 *    frase de reglas: la del rio si un rio sube el nivel por encima de las alertas, y si no Semaforo.fraseZona.
 *  - Nada que falte (una consulta caida, ANA sin medir, un lector de SENAMHI caido, una copia guardada vieja) se dice
 *    como calma.
 *  - El aviso de huaicos de SENAMHI (quebrada_en) va aparte (QuebradaInicio): no cambia el nivel ni la frase.
 */
object ArmadoInicio {
    /**
     * El chip de alertas sin alertas oficiales en la zona pero con el aviso de huaicos de SENAMHI destacado (dentro de una
     * de sus zonas o a 1 km o menos): no calma.
     */
    const val SIN_OTRAS_ALERTAS = "Sin otras alertas oficiales; hay aviso de huaicos"

    /**
     * El chip de alertas de la zona con `oficiales` alertas oficiales: con el lector de avisos de SENAMHI caido, eso (puede
     * haber avisos que no se leyeron); con el aviso de huaicos destacado (`huaicos`), que lo hay (es oficial aunque no sea
     * una alerta de la zona: el chip va sin color, el del aviso esta en su bloque); si no, cuantas.
     */
    fun textoChipAlertas(oficiales: Int, avisosSinLeer: String?, huaicos: Boolean): String = when {
        oficiales == 0 && avisosSinLeer != null -> avisosSinLeer
        oficiales == 0 && huaicos -> SIN_OTRAS_ALERTAS
        oficiales == 0 -> "Sin alertas oficiales vigentes"
        oficiales == 1 -> "1 alerta oficial"
        else -> "$oficiales alertas oficiales"
    }

    /** La estacion de lluvia de SENAMHI mas cercana se muestra si queda a esto o menos. */
    const val LLUVIA_CERCA_KM = 30.0
    /** Un aviso hidrologico de un rio con trazo sube tu zona si su estacion queda a esto o menos (Semaforo.RADIO_LOCAL_KM). */
    const val RADIO_LOCAL_KM = Semaforo.RADIO_LOCAL_KM
    /**
     * Una copia guardada con mas de esto (tres vueltas del titular) no dice como esta la zona ahora: el aviso va fuerte
     * con su hora y la zona no se dice "Normal".
     */
    const val COPIA_VIEJA_MS = 90 * 60_000L
    private const val HORA_MS = 60 * 60_000L
    private val DIAS = listOf("lunes", "martes", "miércoles", "jueves", "viernes", "sábado", "domingo")

    /**
     * `hayInternet`: el telefono tiene una red con internet comprobado (null si no se sabe): sin ella el aviso de la copia
     * dice "Sin conexión"; con ella, solo un 5xx culpa a SIFEC (quienFallo). `copia`: todo viene de la copia guardada y
     * la carga sigue (arranque en frio): el aviso dice "Actualizando…" y no se ponen notas por seccion; con mas de 90 min
     * (COPIA_VIEJA_MS) el aviso va fuerte y la zona no se dice "Normal".
     */
    fun armar(d: DatosInicio, ahoraMs: Long = System.currentTimeMillis(), hayInternet: Boolean? = null, copia: Boolean = false): EstadoInicio {
        val depto = d.departamento
        val caudales = d.caudales.dato
        val resumenes = d.rios.dato
        val vigDepto = d.vigilados.dato?.let { Rios.vigiladosDe(it, depto) } ?: emptyList()

        // ---- el semaforo: el mismo calculo que el chip del mapa (Semaforo.zona) ----
        // la ultima lectura del historial solo cuenta si caudal_actual (ayer y hoy) no tiene ninguna con nivel de alerta
        val respaldoPais = caudales?.takeIf { Salud.sinLecturaConUmbral(it) }?.let { d.ultimaPais.dato?.let { f -> Tiempo.fechaHoraMs(f.fecha, f.hora) } }
        val faltaRespaldoDepto = caudales != null && Salud.sinLecturaConUmbral(caudales, depto)
        val respaldoDepto = if (faltaRespaldoDepto) d.ultimaDepto.dato?.let { f -> Tiempo.fechaHoraMs(f.fecha, f.hora) } else null
        // con los caudales de ANA que leyo el telefono (d.caudales ya es la union: AnaDirecta.unir), sus alertas de rio entran
        // como las del servidor y el telefono hace de relevo de ANA en los latidos: las mismas reglas con lo que se ve
        val ana = d.anaDirecta
        val z = Semaforo.zona(
            EntradaZona(
                departamento = depto, centro = d.centro, alertas = AnaDirecta.alertasCon(d.alertas.dato, ana, resumenes, d.trazos.dato),
                caudales = caudales, vigilados = d.vigilados.dato,
                senalesVigilados = d.senalesVigilados.dato, rios = resumenes, senalesRios = d.senalesRios.dato, lluvia = d.lluvia.dato,
                latidos = AnaDirecta.latidosCon(d.latidos.dato, d.latidos.obtenidoEn, ana), latidosEnMs = d.latidos.obtenidoEn, hidro = d.hidroSenamhi.dato,
                respaldoPaisMs = respaldoPais, respaldoDeptoMs = respaldoDepto, respaldoDeptoLeido = !faltaRespaldoDepto || d.ultimaDepto is Consulta.Bien,
                // con caudal_actual sin lecturas con nivel de alerta, sin la fecha del historial del pais (fallo o aun no
                // llega) no se dice que ANA este atrasada (salud.js anaDelPais)
                respaldoPaisLeido = d.ultimaPais is Consulta.Bien,
                leyendo = copia, ahoraMs = ahoraMs,
                // los trazos de sus rios: con ellos se mide cuanto queda la zona de cada uno (null: no se pudieron leer; con
                // trazosPendientes, aun no llegan)
                trazos = d.trazos.dato, trazosPendientes = d.trazosPendientes,
                // la tabla de estaciones de SENAMHI que ubica la estacion de cada aviso hidrologico
                estaciones = d.estaciones.dato, estadoEstaciones = estadoEstaciones(d, copia),
            ),
        )
        val alertasZona = z.alertasZona
        val rios = z.rios
        val aporteVigilado = z.aporteVigilado
        val trazados = z.trazados
        // lo que sube la zona: los vigilados, los rios con trazo del departamento y los de otro que pasan cerca
        val causas = z.causasVigilados + trazados.values.filter { it.nivel != null } + z.trazadosFuera.values.filter { it.nivel != null }

        // alertas guardadas hace mas de 90 min (la copia del arranque, o la copia en disco porque la red fallo) no dicen como
        // esta ahora: nunca "Normal" (un nivel mas alto se mantiene, con la hora de la copia en el aviso: es prudente, no calma)
        val principales = listOf(d.titular, d.alertas).filter { it.deCache }
        val guardado = principales.mapNotNull { it.obtenidoEn }.minOrNull()
        val alertasGuardadas = d.alertas.takeIf { it.deCache }?.obtenidoEn
        val copiaVieja = alertasGuardadas != null && ahoraMs - alertasGuardadas > COPIA_VIEJA_MS
        val calmaVieja = copiaVieja && z.nivel == Nivel.NORMAL
        val nivel = if (calmaVieja) Nivel.SIN_DATO else z.nivel

        // ---- el texto: el titular si sirve; si no, la frase de reglas (con el rio, si un rio sube el nivel) ----
        val titular = d.titular.dato
        val generadoMs = Tiempo.parsearMs(titular?.generado_en)
        val revisadoMs = Tiempo.parsearMs(titular?.revisado_en) ?: generadoMs
        // el servidor arma su resumen sin ANA (no la recibe): con lo que se ve de ANA leido por el telefono, ninguna frase suya
        // va en la tarjeta (podria decir que no llegan los caudales o calmar con lo que no midio); va la frase de reglas
        val resumenSinAna = titular != null && ana?.enUso == true
        val usable = !resumenSinAna && Semaforo.titularUsable(titular, nivel, ahoraMs)
        val nivelAlertas = alertasZona?.takeIf { it.isNotEmpty() }?.let { Alertas.nivelDeAlertas(it) }
        val peorRio = causas.minByOrNull { it.nivel?.orden ?: Int.MAX_VALUE }
        val nivelRio = peorRio?.nivel
        val fraseRio = peorRio?.frase
        // Alertas.describir ya nombra los avisos hidrologicos (con su color oficial, que el detalle trae aunque la fila
        // diga "aviso", y si su estacion queda en otra parte del departamento)
        val local = Semaforo.fraseZona(z)
        val rioManda = nivelRio != null && (nivelAlertas == null || nivelRio.orden < nivelAlertas.orden)
        val frase = when {
            calmaVieja -> "Estos datos de $depto se guardaron ${cuandoGuardado(alertasGuardadas, ahoraMs)}: no dicen cómo está ahora."
            rioManda && fraseRio != null -> fraseRio
            else -> local
        }
        val fraseDetalle = when {
            calmaVieja -> null
            rioManda -> local
            else -> fraseRio
        }

        // ---- que hacer en alerta o emergencia (la frase del rio si la causa es un rio; la del aviso si no) ----
        val fuerte = nivel == Nivel.ALERTA || nivel == Nivel.EMERGENCIA
        val causaRio = fuerte && (nivelRio == nivel ||
            alertasZona.orEmpty().any { (it.tipo == "caudal" || it.tipo == "aviso_hidro") && Alertas.nivelEnZona(it) == nivel })
        val accion = when {
            !fuerte -> null
            causaRio -> if (nivel == Nivel.EMERGENCIA) Cauces.ACCION_EMERGENCIA else Cauces.ACCION_ALERTA
            else -> AvisosMapa.accion(if (nivel == Nivel.EMERGENCIA) 4 else 3)
        }

        // ---- los rios en pantalla ----
        val destacado = Rios.destacado(rios)
        val fallaRios = d.rios.fallo ?: d.senalesRios.fallo ?: d.caudales.fallo ?: d.vigilados.fallo
            ?: (if (vigDepto.isNotEmpty()) d.senalesVigilados.fallo else null)
        val avisoRios = fallaRios?.let { ErrorConsulta.paraPersona(it, "No se pudieron leer todos los ríos de $depto") }
        val lineaRios = if (destacado == null && fallaRios == null) Rios.lineaSinDestacado(rios, z.faltaAna) else null
        // "Hace más de 3 h" (la hora del rio en rojo) solo si los rios de ANA no se actualizan por SIFEC: la ingesta detenida
        // sin el relevo de ANA al dia, o el worker entero (zonaAhora.js riosDesactualizados)
        val riosDesactualizados = (z.salud?.get("ingesta")?.viejo == true && !Salud.relevoAlDia(z.salud)) ||
            Salud.fallasAna(z.salud, z.anaUltimaPaisMs, null, z.anaAtrasada, ahoraMs).any { it.codigo == "sifec" }
        // el medidor con la ventana de la zona (con ANA atrasada, 3 h: una lectura de las 08:00 va en gris a las 15:00) y,
        // en un corte largo (del pais o solo del departamento), la estacion con la fecha de su propia ultima lectura
        val medidorRio = caudales?.let { c ->
            medidorZona(destacado, rios, vigDepto, resumenes, c, d.centro, ahoraMs, z.corteLargo || z.deptoSinDatos, z.ventanaH * HORA_MS, d.trazos.dato.orEmpty())
        }
        val vigilado = vigDepto.firstOrNull()
        val cauceVigilado = vigilado?.let { GeoJson.parsear(it.cauce) }
        val distancias = vigilado?.let { v ->
            DistanciasRio.chips(
                v.nombre ?: v.id, d.centro.lat, d.centro.lon, cauceVigilado,
                d.zonasVigilado.dato?.filter { it.rio == v.id }?.mapNotNull { GeoJson.parsear(it.geojson) as? Geometria.Poligonos },
                aporteVigilado[v.id] ?: Nivel.SIN_DATO,
            )
        } ?: emptyList()
        // el medidor de otro rio que el del chip de distancia: una linea dice cual es y por que, en lugar de la de la
        // estacion (zonaAhora.js lineaOtroRio). No cambia que rio se mide
        val otroRio = if (vigilado == null || distancias.isEmpty()) null else medidorRio?.let { (r, m) ->
            otroRioDe(r, m, vigilado, DistanciasRio.metrosAlCauce(d.centro.lat, d.centro.lon, cauceVigilado), rios)
        }
        // la linea "Cuenca:" del medidor dice el aviso hidrologico de su rio que todavia no rige (zonaRio.js notaCuenca). Si
        // su rio es el destacado y ya tiene su linea "Cuenca:" (un aviso de lluvias o la lluvia medida), el que viene va como
        // otra oracion de esa linea: la web dice una sola
        val proximoMedidor = medidorRio?.first?.proximoHidro
        val cuencaDestacado = destacado?.cuenca
        val juntas = destacado != null && cuencaDestacado != null && proximoMedidor != null && medidorRio?.first == destacado
        val rioDestacado = if (juntas && destacado != null && cuencaDestacado != null && proximoMedidor != null) {
            destacado.copy(cuenca = cuencaDestacado.copy(linea = "${cuencaDestacado.linea} ${oracionProximo(proximoMedidor)}"))
        } else destacado
        val medidor = medidorRio?.second
            ?.let { m -> if (m.atrasada && !riosDesactualizados) m.copy(atrasada = false) else m }
            ?.copy(otroRio = otroRio, cuenca = if (juntas) null else proximoMedidor?.let { lineaCuencaProximo(it) })
        // el aviso hidrologico de tu rio que todavia no rige: un chip punteado, sin color (no sube ningun nivel)
        val proximo = z.proximoTuRio
        val origenDistancias = when {
            distancias.isEmpty() -> null
            d.gps == EstadoGps.UBICADO -> "Distancias desde tu ubicación (GPS)."   // la copia del arranque no tiene la posicion: mide desde la capital
            else -> "Distancias desde el centro de ${Departamentos.porNombre(depto)?.capital ?: depto}."
        }
        val lluvia = d.lluvia.dato?.let { lluviaCerca(it, d.centro, ahoraMs) }

        // ---- el pronostico: emision, atraso y los dias que faltan ----
        val hoy = Tiempo.hoyPeru(ahoraMs)
        val vigentes = d.pronostico.dato?.filter { f -> fecha(f.fecha)?.let { !it.isBefore(hoy) } == true }
        val codigo = vigentes?.let { Pronostico.localidadCercana(it, d.centro.lat, d.centro.lon) }
        val franja = vigentes?.let { Pronostico.franja(it, codigo) } ?: emptyList()
        val emision = franja.mapNotNull { it.emision?.take(10)?.takeIf { e -> e.length == 10 } }.maxOrNull()   // "2026-12-16" (o el inicio de un timestamp)
        val emitido = PronosticoMapa.emitidoTexto(emision, hoy).takeIf { it.isNotBlank() }
        // el lector de pronosticos de SIFEC (latido 'pronostico'): si fallo, se dice desde cuando y no se culpa a SENAMHI; el
        // "no lo actualiza los fines de semana" solo si el lector leyo sin fallas (o no se sabe), como la web
        val saludPronostico = z.salud?.get("pronostico")
        val atraso = Salud.textoFalla(z.salud, "pronostico", ahoraMs) ?: if (emision != null && PronosticoMapa.atrasado(emision, hoy)) {
            if (saludPronostico == null || saludPronostico.ok) {
                "SENAMHI no publica un pronóstico más nuevo desde el ${diaMes(emision, hoy)} (no lo actualiza los fines de semana ni feriados)."
            } else {
                "No hay un pronóstico de SENAMHI más nuevo desde el ${diaMes(emision, hoy)}."
            }
        } else null
        val falta = if (franja.isNotEmpty()) diasQueFaltan(franja, hoy) else null
        val errorPronostico = d.pronostico.fallo?.let { ErrorConsulta.paraPersona(it, "No se pudo leer el pronóstico de SENAMHI") }

        // ---- El Nino ----
        val snapshot = d.snapshot.dato
        val errorApi = d.snapshot.fallo?.let { ErrorConsulta.paraPersona(it, "Sin contexto El Niño por ahora") }

        // ---- fuentes y hora ----
        val fuentes = mutableListOf<Fuente>()
        if (titular != null) {
            val porQue = when {
                usable -> ""
                resumenSinAna -> "; no se muestra porque no incluye los caudales de ANA que leyó tu teléfono"
                Nivel.desde(titular.nivel) != nivel -> "; no se muestra porque dice otro nivel que las alertas y los ríos de ahora"
                else -> "; no se muestra porque ya no está al día"
            }
            fuentes += Fuente("Resumen ${origenResumen(titular.origen)}", Tiempo.horaConHace(generadoMs, ahoraMs) + porQue)
        }
        val avisosSinLeer = Semaforo.avisosSinLeer(z)
        if (alertasZona != null) {
            val reciente = alertasZona.mapNotNull { Tiempo.parsearMs(it.ts) }.maxOrNull()
            val falla = avisosSinLeer?.replaceFirstChar { it.lowercase() }
            fuentes += Fuente(
                "Alertas oficiales (SENAMHI y ANA)",
                when {
                    reciente != null -> Tiempo.horaConHace(reciente, ahoraMs) + (falla?.let { "; $it" } ?: "")
                    falla != null -> "ninguna registrada; $falla"
                    z.avisosConfirmados -> "ninguna vigente; SIFEC revisó los avisos de SENAMHI ${Tiempo.diaHora(z.avisosRevisadosMs, ahoraMs)}"
                    else -> "ninguna registrada; leídas ${Tiempo.diaHora(d.alertas.obtenidoEn, ahoraMs)}"
                },
            )
        }
        if (rios.isNotEmpty()) {
            val ultima = Rios.ultimaLectura(rios)
            // el lector de avisos hidrologicos caido (latido 'rios'): puede haber avisos de crecida que no se muestran
            val fallaHidro = if (z.conRios) Salud.textoFallaCorto(z.salud, "rios", ahoraMs) else null
            fuentes += Fuente(
                "Ríos (ANA)",
                when {
                    // en un corte largo (del pais, o de las estaciones del departamento hace mas de 30 h), sin fecha ni
                    // culpa: la fecha la dice una sola vez la frase o la nota del corte
                    z.corteLargo || z.deptoSinDatos -> "sin caudales de ANA"
                    z.sifecDetenido -> "SIFEC no actualiza los ríos de ANA${z.sifecDesdeMs?.let { " ${Tiempo.desdeCuando(it, ahoraMs)}" } ?: ""}"
                    // sin que quien lee ANA anotara que no respondio, sin culparla (Semaforo: sinLector); sin "de sus ríos",
                    // como las otras ramas: el rotulo "Ríos (ANA)" ya dice de que rios habla
                    ultima == null -> if (z.sinLector) "no llegan mediciones de ANA" else "ANA no envía mediciones"
                    ahoraMs - ultima > z.ventanaH * HORA_MS ->
                        (if (z.sinLector) "no llegan datos nuevos de ANA" else "ANA no envía mediciones") + " ${Tiempo.desdeCuando(ultima, ahoraMs)}"
                    else -> "ANA midió ${Tiempo.diaHora(ultima, ahoraMs)}"
                } + (fallaHidro?.let { "; $it" } ?: ""),
            )
        }
        if (franja.isNotEmpty()) {
            fuentes += Fuente("Pronóstico de SENAMHI, localidad ${franja.first().nombre ?: codigo}", emitido?.replaceFirstChar { it.lowercase() } ?: "sin fecha de emisión")
        }
        snapshot?.enfen?.let { fuentes += Fuente("ENFEN, comunicado ${it.numero}-${it.anio}", Tiempo.fechaLarga(it.fecha)) }

        // ---- lo que fallo y no se dice en su seccion ----
        val avisos = mutableListOf<String>()
        if (d.titular is Consulta.Fallo && d.alertas.leida) avisos += ErrorConsulta.paraPersona(d.titular.error, "No se pudo leer el resumen de SIFEC para $depto")
        if (d.alertas is Consulta.Fallo && d.titular.leida) avisos += ErrorConsulta.paraPersona(d.alertas.error, "No se pudieron leer las alertas oficiales")
        d.lluvia.fallo?.let { avisos += ErrorConsulta.paraPersona(it, "No se pudo leer la lluvia de SENAMHI") }
        if (vigilado != null) d.zonasVigilado.fallo?.let { avisos += ErrorConsulta.paraPersona(it, "No se pudo leer el mapa de la zona que podría inundarse") }

        // ---- la copia en disco: el aviso principal (solo resumen y alertas) y una nota en cada seccion ----
        val todas = listOf(
            d.titular, d.alertas, d.caudales, d.vigilados, d.senalesVigilados, d.rios, d.senalesRios, d.trazos, d.estaciones, d.zonasVigilado,
            d.pronostico, d.snapshot, d.lluvia, d.latidos,
        )
        // solo un 5xx dice que quien no responde es SIFEC (venga como error o como la causa de una copia guardada): con la red
        // del telefono validada, un tiempo agotado puede ser la red lenta o un portal cautivo, no SIFEC
        val servidor = todas.any { porMotivo(it, ErrorConsulta.Motivo.SERVIDOR) }
        val lenta = !servidor && todas.any { porMotivo(it, ErrorConsulta.Motivo.TIEMPO) }
        val banner = when {
            copia && copiaVieja && guardado != null -> "Datos guardados ${cuandoGuardado(guardado, ahoraMs)}, que pueden no estar al día. Actualizando…"
            copia -> guardado?.let { "Datos guardados ${cuandoGuardado(it, ahoraMs)}. Actualizando…" } ?: "Actualizando…"
            guardado != null -> "${quienFallo(servidor, hayInternet, lenta)}: datos guardados ${cuandoGuardado(guardado, ahoraMs)}."
            else -> null
        }
        fun nota(prefijo: String, vararg cs: Consulta<*>): String? =
            if (copia) null else cs.filter { it.deCache }.mapNotNull { it.obtenidoEn }.minOrNull()?.let { "$prefijo ${cuandoGuardado(it, ahoraMs)}." }

        // lo que se ve de entrada como texto de la zona: el titular corto de la BD si sirve (su detalle va plegado y puede
        // no verse); si no, la frase de reglas (zonaAhora.js compara con titular.texto)
        val textos = if (usable) listOf(titular?.titular_corto ?: titular?.titular) else listOf(frase, fraseDetalle)
        // la nota del corte largo de ANA (o del de un solo departamento), una sola vez: no si el texto ya lo dice
        // (zonaAhora.js notaAna)
        val notaAna = if (calmaVieja) null else Semaforo.notaCorte(z, *textos.toTypedArray())
        // lo que marca la red hidrometrica de SENAMHI, salvo que el texto visible ya diga, sin distinguir mayusculas, la
        // misma estacion con el mismo color en su forma larga o corta (zonaAhora.js marcaDicha; titular.py _con_marca): con
        // otro color, o en otro rio (la hidrometria cambio despues), si se muestra. Nunca sube el nivel
        val formas = formasMarca(d.hidroSenamhi.dato, depto, ahoraMs).map { it.lowercase() }
        val dicho = textos.filterNotNull().joinToString(" ").lowercase()
        val marcaSenamhi = z.marcaSenamhi?.takeIf { formas.none { f -> dicho.contains(f) } }
        // el detalle del titular, sin lo que la tarjeta ya dice: su titular, el chip del rio y el de lo que marca SENAMHI, las
        // lineas de los rios y la nota del corte de ANA; en un corte largo, tampoco la oracion que lo dice con otras palabras
        // (zonaAhora.js resumenServidor: "SENAMHI marca en naranja su estación Huallape..." iba en el chip y en el detalle)
        val chipRio = destacado?.let { r -> if (r.cuenca != null && r.medicion != null) "${nombreRio(r.nombre)} · ${r.medicion}" else "${nombreRio(r.nombre)}: ${r.texto}" }
        val detalleResumen = if (!usable) null else ResumenSifec.sinRepetir(
            titular?.detalle,
            listOf(titular?.titular_corto ?: titular?.titular, chipRio, marcaSenamhi, notaAna, lineaRios, avisoRios),
            // en el corte largo o en el de la zona sola la tarjeta ya dice el corte (zonaAhora.js zona.anaLarga)
        omitirCorte = z.corteLargo || z.deptoSinDatos,
        )

        val ambasFallaron = d.titular is Consulta.Fallo && d.alertas is Consulta.Fallo
        return EstadoInicio(
            cargando = false,
            error = if (ambasFallaron) {
                val e = d.alertas.fallo
                val base = if (esDelServidor(e)) "SIFEC no responde: no se pudieron leer las alertas ni el resumen de $depto"
                else "No se pudieron leer las alertas ni el resumen de $depto"
                ErrorConsulta.paraPersona(e, base)
            } else null,
            departamento = depto,
            porGps = d.porGps,
            ubicacionApagada = d.gps == EstadoGps.UBICACION_APAGADA,
            nivel = nivel,
            titular = titular,
            titularGeneradoMs = generadoMs,
            titularRevisadoMs = revisadoMs,
            titularUsable = usable,
            resumenSinAna = resumenSinAna,
            detalleResumen = detalleResumen,
            frase = frase,
            fraseDetalle = fraseDetalle,
            accion = accion,
            causaRio = causaRio,
            alertasZona = alertasZona ?: emptyList(),
            alertasLeidas = alertasZona != null,
            rios = rios,
            rioDestacado = rioDestacado,
            detalleDestacado = destacado?.let { trazados[it.rioAna]?.detalle },
            metaDestacado = destacado?.let { metaRio(it, ahoraMs) },
            atrasoDestacado = riosDesactualizados &&
                destacado?.let { it.fuente != "SENAMHI" && it.lecturaMs != null && !it.sinMedicion && Tiempo.desactualizado(it.lecturaMs, ahoraMs) } == true,
            otraEstacion = z.otraEstacion,
            proximoHidro = proximo?.let { (rio, p) -> chipProximo(rio, p) },
            urlProximoHidro = proximo?.proximo?.url?.takeIf { it.startsWith("https://") },
            lineaRios = lineaRios,
            avisoRios = avisoRios,
            riosLeidos = d.rios.leida && d.caudales.leida,
            medidor = medidor,
            distancias = distancias,
            origenDistancias = origenDistancias,
            lluvia = lluvia,
            enfen = snapshot?.enfen,
            errorApi = errorApi,
            ninoLeido = d.snapshot.leida,
            pronostico = franja,
            localidad = franja.firstOrNull()?.nombre,
            pronosticoLeido = d.pronostico.leida,
            pronosticoEmitido = emitido,
            pronosticoAtraso = atraso,
            pronosticoFalta = falta,
            errorPronostico = errorPronostico,
            fuentes = fuentes,
            // la fecha del servidor: su lectura mas nueva o, sin ninguna en caudal_actual, la de su historial (d.ultimaPais)
            anaTelefono = ana?.let { a ->
                AnaDirecta.lineaFuente(a, Salud.ultimaLecturaPais(a.servidor, d.ultimaPais.dato?.let { f -> Tiempo.fechaHoraMs(f.fecha, f.hora) }), ahoraMs)
            },
            obtenidoEn = guardado ?: listOfNotNull(d.titular.obtenidoEn, d.alertas.obtenidoEn).minOrNull(),
            deCache = principales.isNotEmpty(),
            banner = banner,
            copiaGuardada = copia,
            servidorCaido = servidor,
            conexionLenta = lenta,
            copiaVieja = copiaVieja,
            avisosSinLeer = avisosSinLeer,
            marcaSenamhi = marcaSenamhi,
            notaAna = notaAna,
            // el aviso de huaicos va aparte: no entra en el nivel ni en la frase de la zona (Semaforo no lo lee)
            quebrada = QuebradaInicio.desde(
                d.quebrada, d.puntoQuebrada, d.porGps, Departamentos.porNombre(depto)?.capital ?: depto, ahoraMs,
                margenM = d.margenQuebradaM, pendiente = d.quebradaPendiente,
            ),
            notaRios = nota("Ríos: datos guardados", d.caudales, d.vigilados, d.senalesVigilados, d.rios, d.senalesRios),
            notaNino = nota("Contexto El Niño guardado", d.snapshot),
            notaPronostico = nota("Pronóstico guardado", d.pronostico),
            notaLluvia = nota("Lluvia: datos guardados", d.lluvia),
            desactualizado = titular != null && !d.titular.deCache && !copia && Tiempo.desactualizado(revisadoMs, ahoraMs),
            gps = d.gps,
            avisoGps = avisoGps(d.gps, depto, d.gpsDeUltimaVez),
            avisos = avisos,
            centroLat = d.centro.lat,
            centroLon = d.centro.lon,
        )
    }

    /**
     * Quien no respondio, para el aviso de la copia guardada: SIFEC (solo con un 5xx, como error o como motivo de la
     * copia), la red del telefono (sin internet comprobado), una conexion lenta (un tiempo agotado) o no se sabe. Que el
     * telefono tenga internet comprobado no culpa a SIFEC: un tiempo agotado o un portal cautivo tambien pasan con red.
     */
    fun quienFallo(servidor: Boolean, hayInternet: Boolean?, lenta: Boolean = false): String = when {
        servidor -> "SIFEC no responde"
        hayInternet == false -> "Sin conexión"
        lenta -> "La conexión está lenta"
        else -> "No se pudo actualizar"
    }

    /** El fallo es del servicio (5xx: Supabase pausado o caido, la API de SIFEC caida), no de la red del telefono. */
    private fun esDelServidor(e: Throwable?): Boolean = (e as? ErrorConsulta)?.motivo == ErrorConsulta.Motivo.SERVIDOR

    /** La consulta fallo por `motivo`, o devolvio la copia en disco por ese motivo (Resultado.motivoCopia). */
    private fun porMotivo(c: Consulta<*>, motivo: ErrorConsulta.Motivo): Boolean =
        (c.fallo as? ErrorConsulta)?.motivo == motivo || (c as? Consulta.Bien<*>)?.resultado?.motivoCopia == motivo

    // ---- rios ----

    /**
     * "Medido hoy 18:00 · estación a 2,3 km" para el chip del rio; null si no se sabe cuando se midio o si el chip dice un
     * aviso hidrologico de SENAMHI (la hora de ANA no es la del aviso: donde queda su estacion lo dice detalleDestacado).
     */
    fun metaRio(r: RioResumen, ahoraMs: Long): String? {
        if (r.fuente == "SENAMHI") return null
        val cuando = Rios.cuandoMedido(r, ahoraMs)?.takeIf { it.isNotBlank() } ?: return null
        val donde = r.km?.let { " · estación a ${Geo.distanciaTexto(it)}" } ?: ""
        val fuente = if (r.sinMedicion) "Última medición de ANA" else "Medido"
        return "$fuente $cuando$donde"
    }

    /** "Río Mashcón" (sin duplicar "Río"; "Quebrada Ingenio" queda igual): Semaforo.nombreRio. */
    fun nombreRio(nombre: String): String = Semaforo.nombreRio(nombre)

    /**
     * Como esta la tabla de estaciones de SENAMHI que ubica los avisos hidrologicos: aun no llega (la carga sigue sin
     * ella, o la copia del arranque no la tiene), se leyo (de la red o de su copia) o no se pudo leer. Sin pedirla en una
     * carga en vivo no hacia falta (ningun rio que cuenta tiene avisos: Semaforo.pideEstaciones); si aun asi un aviso no se
     * pudiera ubicar, cuenta como si no se hubiera podido leer: puede ser de tu tramo (nunca "otro tramo" sin la tabla).
     */
    internal fun estadoEstaciones(d: DatosInicio, copia: Boolean): EstadoTabla = when {
        d.estacionesPendientes -> EstadoTabla.CARGANDO
        d.estaciones is Consulta.Bien -> EstadoTabla.LISTA
        d.estaciones is Consulta.Fallo -> EstadoTabla.ERROR
        copia -> EstadoTabla.CARGANDO
        else -> EstadoTabla.ERROR
    }

    /**
     * El chip del aviso hidrologico de tu rio que todavia no rige (zonaAhora.js, chip "hidro_proximo"): "Aviso hidrológico
     * naranja de SENAMHI para el río Mashcón desde las 18:00" (con " (no indica si es crecida o descenso)" si no lo dice).
     */
    fun chipProximo(rio: String, p: ProximoHidro): String =
        "Aviso hidrológico ${p.color} de SENAMHI para ${Semaforo.elRio(rio)} ${p.cuando}${if (p.indeterminado) SIN_SENTIDO else ""}"

    /**
     * La linea "Cuenca:" del medidor con el aviso hidrologico de su rio que todavia no rige (zonaRio.js notaCuenca, la
     * oracion del que viene): "Cuenca: desde las 18:00, aviso hidrológico naranja de SENAMHI para el río."
     */
    fun lineaCuencaProximo(p: ProximoHidro): String = "Cuenca: ${oracionProximo(p).replaceFirstChar { it.lowercase() }}"

    /**
     * La oracion del aviso hidrologico que viene, para sumarla a una linea "Cuenca:" (zonaRio.js notaCuenca): "Desde las
     * 18:00, aviso hidrológico naranja de SENAMHI para el río."
     */
    fun oracionProximo(p: ProximoHidro): String =
        "${p.cuando.replaceFirstChar { it.uppercase() }}, aviso hidrológico ${p.color} de SENAMHI para el río${if (p.indeterminado) SIN_SENTIDO else ""}."

    private const val SIN_SENTIDO = " (no indica si es crecida o descenso)"

    /**
     * El medidor de la zona: el del rio del chip (su estacion de ANA mas cercana al centro con nivel de alerta) o, sin
     * rio destacado, el del primer rio con una estacion con nivel de alerta (el vigilado va primero). null si no hay.
     */
    private fun medidorZona(
        destacado: RioResumen?,
        rios: List<RioResumen>,
        vigDepto: List<RioVigiladoMapa>,
        resumenes: List<RioCauceResumen>?,
        caudales: List<CaudalActual>,
        centro: Coord,
        ahoraMs: Long,
        corteLargo: Boolean = false,
        ventanaMs: Long = Cauces.MEDICION_VIEJA_MS,
        trazos: Map<String, TrazoRio> = emptyMap(),
    ): Pair<RioResumen, MedidorInicio>? {
        destacado?.let { r -> medidorDe(r, vigDepto, resumenes, caudales, centro, ahoraMs, corteLargo, ventanaMs, trazos)?.let { return r to it } }
        return rios.asSequence()
            .filter { it != destacado }
            .mapNotNull { r -> medidorDe(r, vigDepto, resumenes, caudales, centro, ahoraMs, corteLargo, ventanaMs, trazos)?.let { r to it } }
            .firstOrNull { it.second.lectura.umbral_alerta != null }
    }

    /**
     * La linea del medidor cuando es de otro rio que el del chip de distancia, el vigilado (OtroRio.linea): con el rio
     * del medidor, el vigilado y los rios del departamento que se pueden medir (con alguna lectura de ANA) a LEJOS_M o
     * menos. Del vigilado se mide hasta su trazo (lo que dice su chip); de un rio con trazo, hasta su estacion de ANA mas
     * cercana (RioResumen.km, la distancia de la fila de la lista; su trazo, que Inicio tambien tiene, lo usa Semaforo.zona
     * para elegir tu rio). Su nivel es el que lo destaca (una senal de cuenca cuenta como aviso, como la
     * zona en la web). Todos los rios de la zona, con o sin estacion y a cualquier distancia, van como `otros`: si alguno
     * esta mas alto que el del medidor, no se dice "el nivel más alto". null si el medidor es del vigilado.
     */
    internal fun otroRioDe(r: RioResumen, m: MedidorInicio, vigilado: RioVigiladoMapa, metrosVigilado: Double?, rios: List<RioResumen>): String? {
        fun linea(x: RioResumen) = RioLinea(
            id = x.rioAna,
            nombre = x.nombre,
            metros = if (x.vigilado) metrosVigilado.takeIf { x.rioAna == vigilado.id } else x.km?.let { it * 1000 },
            trazado = !x.vigilado,
            nivel = x.nivelDestacar,
            conEstacion = x.medicionAna != MedicionAna.SIN_ESTACION,
            // un aviso hidrologico de SENAMHI vigente o el que todavia no rige (zonaAhora.js lineaOtroRio)
            conAviso = x.urlAvisoHidro != null || x.proximoHidro != null,
        )
        val principal = linea(r)
        val candidatos = rios.filter { it.medicionAna == MedicionAna.AL_DIA || it.medicionAna == MedicionAna.VIEJA }
            .map { if (it.rioAna == r.rioAna) principal else linea(it) }
            .filter { it.metros != null && it.metros <= DistanciasRio.LEJOS_M }
        val cercano = RioLinea(vigilado.id, vigilado.nombre ?: vigilado.id, metrosVigilado)
        val otros = rios.map { if (it.rioAna == r.rioAna) principal else linea(it) }
        return OtroRio.linea(cercano, principal, candidatos, m.estacion, m.km, fresca = m.alDia, otros = otros)
    }

    /**
     * Las dos formas en que el titular del servidor nombra la estacion que mas marca en la red hidrometrica de SENAMHI del
     * departamento (titular.py _marca_senamhi; zonaAhora.js marcaSenamhi, larga y corta): "SENAMHI marca en rojo su
     * estación Requena, del río Ucayali" y "SENAMHI marca en rojo el río Ucayali" ("... su estación Requena" sin rio). La
     * misma estacion que HidroSenamhi.marcaDepto (la de color mas alto y, a igual color, por nombre). Vacia si ninguna marca.
     */
    internal fun formasMarca(filas: List<HidroSenamhiActual>?, departamento: String, ahoraMs: Long): List<String> {
        val marcan = HidroSenamhi.frescasConNivel(filas.orEmpty(), departamento, ahoraMs).filter { HidroSenamhi.nivel(it) != "normal" }
            .sortedWith(
                compareByDescending<HidroSenamhiActual> { HidroSenamhi.NIVELES.indexOf(HidroSenamhi.nivel(it)) }
                    .thenBy { Cauces.sinTildes(HidroSenamhi.nombreEstacion(it.estacion)) },
            )
        val peor = marcan.firstOrNull() ?: return emptyList()
        val n = HidroSenamhi.nivel(peor) ?: return emptyList()
        val rio = peor.rio?.trim().orEmpty()
        val nombre = HidroSenamhi.nombreEstacion(peor.estacion)
        val corta = "SENAMHI marca en $n " + when {
            rio.isNotEmpty() -> "el río $rio"
            nombre.isNotBlank() -> "su estación $nombre"
            else -> "una estación"
        }
        return listOf(HidroSenamhi.textoMarca(peor, n), corta)
    }

    /**
     * El medidor de un rio: su estacion de ANA mas cercana al centro con nivel de alerta (Cauces.lecturaParaOrigen), entre
     * las que midieron en la ventana de la zona (`ventanaMs`: 30 h, o 3 h con ANA atrasada; si ninguna, la ultima medicion
     * conocida, que se pinta en gris). null sin valor. Sin medicion al dia, `sinMedicion` lo dice como la web
     * (lenguaje.js textosSinMedicion): en un corte largo de ANA, la estacion con la fecha de su propia ultima lectura y
     * cuanto marco ("Estación Mashcón (ANA): sin datos desde el 18 dic 18:00. Última lectura: 0,34 m³/s."); si no,
     * "Estación Mashcón (ANA): sin medición reciente. Última lectura: ayer 00:00 (hace 39 h) · 0,34 m³/s".
     */
    private fun medidorDe(
        r: RioResumen, vigDepto: List<RioVigiladoMapa>, resumenes: List<RioCauceResumen>?, caudales: List<CaudalActual>, centro: Coord, ahoraMs: Long,
        corteLargo: Boolean = false,
        ventanaMs: Long = Cauces.MEDICION_VIEJA_MS,
        trazos: Map<String, TrazoRio> = emptyMap(),
    ): MedidorInicio? {
        // las estaciones del rio con la regla del mapa (su lista y, con su trazo, las de su rio junto a el)
        val lecturas: List<CaudalActual> = if (r.vigilado) {
            vigDepto.firstOrNull { it.id == r.rioAna }?.let { listOfNotNull(Cauces.caudalDelRio(it, caudales)) } ?: emptyList()
        } else {
            resumenes?.firstOrNull { it.rio_ana == r.rioAna }?.let { Cauces.lecturasDelCauce(it.rio, it.estaciones, caudales, trazos[it.rio_ana]) } ?: emptyList()
        }.filter { it.valor != null }
        if (lecturas.isEmpty()) return null
        val base = lecturas.filter { Cauces.medicionAlDia(it, ahoraMs, ventanaMs) }.ifEmpty { lecturas }
        val cercana = Cauces.lecturaParaOrigen(base, centro.lat, centro.lon)
        val c = cercana?.lectura ?: base.firstOrNull { it.umbral_alerta != null } ?: base.first()
        val alDia = Cauces.medicionAlDia(c, ahoraMs, ventanaMs)
        val lecturaMs = Cauces.lecturaMs(c)
        val valor = c.valor?.let { "${Cauces.num(it)} ${Cauces.unidadRio(c.unidad)}".trim() }
        val sinMedicion = when {
            alDia -> null
            corteLargo -> "${Cauces.sinDatosEstacion(c.estacion, lecturaMs, ahoraMs)}" + (valor?.let { " " + Cauces.conPunto("Última lectura: $it") } ?: "")
            else -> sinMedicionReciente(c.estacion, lecturaMs, valor, ahoraMs)
        }
        return MedidorInicio(
            rio = nombreRio(r.nombre),
            estacion = c.estacion,
            lectura = c,
            texto = Cauces.textoRio(c),
            escala = EscalaMedidor.de(c),
            alDia = alDia,
            km = cercana?.km,
            cuando = Cauces.lecturaMs(c)?.let { Tiempo.diaHora(it, ahoraMs) },
            atrasada = alDia && Tiempo.desactualizado(Cauces.lecturaMs(c), ahoraMs),
            sinMedicion = sinMedicion,
        )
    }

    /**
     * Una estacion sin medicion que valga hoy (fuera de un corte largo), como la web (lenguaje.js textosSinMedicion y
     * zonaAhora.js textoUltimaLectura): "Estación Mashcón (ANA): sin medición reciente. Última lectura: ayer 00:00 (hace
     * 39 h) · 0,34 m³/s". Sin fecha, solo lo primero.
     */
    fun sinMedicionReciente(estacion: String?, lecturaMs: Long?, valor: String?, ahoraMs: Long): String {
        val cabeza = estacion?.takeIf { it.isNotBlank() }?.let { "Estación $it (ANA): sin medición reciente." }
            ?: "ANA no tiene una medición reciente de esta estación."
        val ultima = lecturaMs?.let { Tiempo.ultimaLectura(it, ahoraMs) + (valor?.let { v -> " · $v" } ?: "") }
        return listOfNotNull(cabeza, ultima).joinToString(" ")
    }

    /** Como se redacto un resumen del servidor con origen "llm", el mismo texto que la web (TuZona.jsx y PanelZona.jsx). */
    const val REDACTADO_AUTOMATICO = "redactado automáticamente con las cifras oficiales"

    /** Un resumen con cualquier otro origen, como lo dice la web (TuZona.jsx y PanelZona.jsx): nunca "por reglas". */
    const val DEL_SERVIDOR = "del servidor de SIFEC"

    /** Quien calcula el nivel, lo redacte quien lo redacte (TuZona.jsx). */
    const val NIVEL_DE_SIFEC = "el nivel lo calcula SIFEC con los datos de ANA y SENAMHI"

    /** "redactado automáticamente con las cifras oficiales" (origen "llm") o "del servidor de SIFEC" (cualquier otro). */
    fun origenResumen(origen: String?): String = if (origen == "llm") REDACTADO_AUTOMATICO else DEL_SERVIDOR

    /**
     * La firma del resumen en "Tu zona ahora", con las palabras de la web (TuZona.jsx: "Resumen del servidor de SIFEC; el
     * nivel lo calcula SIFEC con los datos de ANA y SENAMHI.") y cuando se reviso: "Resumen redactado automáticamente con
     * las cifras oficiales, revisado hoy 14:30 (hace 30 min); el nivel lo calcula SIFEC con los datos de ANA y SENAMHI."
     * Sin hora de revision, sin esa parte.
     */
    fun firmaResumen(origen: String?, revisadoMs: Long?, ahoraMs: Long): String {
        val revisado = revisadoMs?.let { ", revisado ${Tiempo.diaHora(it, ahoraMs)} (${Tiempo.haceTexto(it, ahoraMs)})" } ?: ""
        return "Resumen ${origenResumen(origen)}$revisado; $NIVEL_DE_SIFEC."
    }

    /** La frase de reglas cuando el titular de la BD no se muestra (o no hay): de donde sale y por que no va el resumen. */
    const val FRASE_DE_SIFEC = "Frase de SIFEC con las alertas y los ríos de ahora"

    /**
     * La linea bajo la frase de reglas en "Tu zona ahora" (con el titular de la BD que no se muestra, por que): sin frase,
     * que no hay resumen; con los caudales de ANA leidos por el telefono, que el resumen del servidor no los incluye; si no,
     * que dice otro nivel o que ya no esta al dia.
     */
    fun fuenteFrase(e: EstadoInicio): String {
        val t = e.titular
        return when {
            e.frase == null -> "Sin resumen de SIFEC para esta zona."
            t == null -> "$FRASE_DE_SIFEC."
            e.resumenSinAna -> "$FRASE_DE_SIFEC: el resumen del servidor no incluye los caudales de ANA que leyó tu teléfono."
            Nivel.desde(t.nivel) != e.nivel -> "$FRASE_DE_SIFEC: el resumen guardado dice otro nivel."
            else -> "$FRASE_DE_SIFEC: el resumen guardado ya no está al día."
        }
    }

    // ---- lluvia ----

    /** La estacion de lluvia de SENAMHI mas cercana (a LLUVIA_CERCA_KM o menos) con lo que midio, en palabras. */
    fun lluviaCerca(estaciones: List<LluviaSenamhiActual>, centro: Coord, ahoraMs: Long): LluviaCerca? {
        val (e, km) = estaciones
            .filter { it.lat != null && it.lon != null && (it.pp_1h != null || it.pp_6h != null) }
            .map { it to Geo.distanciaKm(centro.lat, centro.lon, it.lat!!, it.lon!!) }
            .filter { it.second <= LLUVIA_CERCA_KM }
            .minByOrNull { it.second } ?: return null
        val nombre = Lluvia.nombre(e.nombre).ifBlank { "sin nombre" }
        val hora = e.pp_1h?.let { mm ->
            if (mm <= 0.0) "sin lluvia en la última hora"
            else "${Lluvia.num(mm)} mm en la última hora" + (Lluvia.intensidad(mm)?.takeIf { it != "sin lluvia" }?.let { " (lluvia $it)" } ?: "")
        }
        val seis = e.pp_6h?.let { "${Lluvia.num(it)} mm en 6 horas" }
        val texto = "Estación $nombre (SENAMHI), a ${Geo.distanciaTexto(km)}: ${listOfNotNull(hora, seis).joinToString("; ")}."
        val referencia = if (Lluvia.referencia(e).pasa) "Pasó la referencia de lluvia de SENAMHI para esta estación (no es un aviso oficial)." else null
        val cuando = Tiempo.parsearMs(e.medido_en)?.let { "Medido ${Tiempo.diaHora(it, ahoraMs)}." }
        return LluviaCerca(texto, referencia, cuando)
    }

    // ---- pronostico ----

    private fun fecha(texto: String?): LocalDate? = texto?.take(10)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    /** "16 dic" (o "28 dic 2025" si es de otro anio). */
    private fun diaMes(emision: String, hoy: LocalDate): String {
        val larga = Tiempo.fechaLarga(emision)
        return if (fecha(emision)?.year == hoy.year) larga.substringBeforeLast(' ') else larga
    }

    /** "SENAMHI no publicó pronóstico para el domingo 20." con los de hoy, mañana y pasado que faltan; null si estan los 3. */
    fun diasQueFaltan(franja: List<PronosticoVigente>, hoy: LocalDate): String? {
        val presentes = franja.mapNotNull { fecha(it.fecha) }.toSet()
        val faltan = (0L..2L).map { hoy.plusDays(it) }.filter { it !in presentes }
        if (faltan.isEmpty()) return null
        val nombres = faltan.map { f ->
            when (f.toEpochDay() - hoy.toEpochDay()) {
                0L -> "hoy"
                1L -> "mañana"
                else -> "el ${DIAS[f.dayOfWeek.value - 1]} ${f.dayOfMonth}"
            }
        }
        return "SENAMHI no publicó pronóstico para ${nombres.joinToString(" ni ")}."
    }

    // ---- cuando vence lo que dice la zona ----

    /**
     * Cuando vence, despues de `desdeMs`, lo proximo que sostiene lo que dice la zona (la calma sobre todo): una lectura de
     * la red hidrometrica de SENAMHI deja de ser fresca a las 3 h (HidroSenamhi.FRESCO_H); una de ANA sale de su ventana (30
     * h, o 3 h con ANA atrasada) y ANA pasa a atrasada 3 h despues de su lectura mas nueva (Salud.ANA_ATRASADA_H); una
     * medicion de lluvia deja de contar a las 3 h (Semaforo.LLUVIA_VIGENTE_MS); una alerta o un aviso hidrologico empieza o
     * termina; las alertas de la copia en disco dejan de valer para la calma a los 90 min (COPIA_VIEJA_MS); el titular deja
     * de usarse a los 90 min (Semaforo.TITULAR_FRESCO_MS) y pasa a desactualizado a las 3 h (Tiempo.DESACTUALIZADO_MS).
     * null si no vence nada. Sin red, Inicio se vuelve a armar a esa hora con lo ya leido (InicioViewModel): un "Tranquilo"
     * pasa a "sin datos" a tiempo aunque la red no responda.
     */
    fun proximoVencimiento(d: DatosInicio, desdeMs: Long): Long? = vencimientos(d).firstOrNull { it > desdeMs }

    /**
     * Todas esas horas (proximoVencimiento), ordenadas y sin repetir: recorren todas las lecturas del pais, asi que se
     * calculan una vez por cada cosa publicada y no en cada vuelta.
     */
    fun vencimientos(d: DatosInicio): LongArray {
        val bordes = HashSet<Long>()
        d.hidroSenamhi.dato?.forEach { f -> Tiempo.parsearMs(f.fecha_hora)?.let { bordes += it + HidroSenamhi.FRESCO_H * HORA_MS } }
        // las lecturas de ANA (caudal_actual, las de los rios con trazo y la ultima del historial), cada una una vez
        val ana = HashSet<Long>()
        d.caudales.dato?.forEach { c -> Cauces.lecturaMs(c)?.let { ana += it } }
        d.senalesRios.dato?.forEach { s -> s.lecturas.forEach { l -> Rios.lecturaMs(l)?.let { ana += it } } }
        listOfNotNull(d.ultimaPais.dato, d.ultimaDepto.dato).forEach { f -> Tiempo.fechaHoraMs(f.fecha, f.hora)?.let { ana += it } }
        for (ms in ana) for (h in VENTANAS_ANA_H) bordes += ms + h * HORA_MS
        d.lluvia.dato?.forEach { l -> Tiempo.parsearMs(l.medido_en)?.let { bordes += it + Semaforo.LLUVIA_VIGENTE_MS } }
        d.alertas.dato?.forEach { a -> Tiempo.parsearMs(a.hasta)?.let { bordes += it } }
        // las alertas de rio de lo que leyo el telefono valen 7 h desde que se leyo (AnaDirecta.hastaMs, como alerta_actual)
        d.anaDirecta?.takeIf { it.enUso }?.conAlertas?.forEach { c ->
            if (c.estado == "alerta" || c.estado == "emergencia") AnaDirecta.hastaMs(c)?.let { bordes += it }
        }
        // los avisos hidrologicos de los rios: cuando empiezan y cuando terminan (Cauces.hidroVigente)
        val hidro = d.senalesRios.dato.orEmpty().flatMap { it.avisos_hidro } + d.senalesVigilados.dato.orEmpty().flatMap { it.avisos_hidro }
        for (h in hidro) listOf(h.inicio, h.fin).forEach { t -> Tiempo.parsearMs(t)?.let { bordes += it } }
        if (d.alertas.deCache) d.alertas.obtenidoEn?.let { bordes += it + COPIA_VIEJA_MS }
        d.titular.dato?.let { t ->
            (Tiempo.parsearMs(t.revisado_en) ?: Tiempo.parsearMs(t.generado_en))?.let { bordes += it + Semaforo.TITULAR_FRESCO_MS; bordes += it + Tiempo.DESACTUALIZADO_MS }
        }
        // un poco despues del borde: las comparaciones son con <, <= o > segun la regla
        return LongArray(bordes.size).also { arr ->
            var i = 0
            for (b in bordes) arr[i++] = b + MARGEN_VENCE_MS
            arr.sort()
        }
    }

    /** Las ventanas de una lectura de ANA: 3 h con ANA atrasada (y ANA pasa a atrasada), 30 h si no (y el corte largo). */
    private val VENTANAS_ANA_H = listOf(Salud.VENTANA_MEDIDOS_H, Salud.ANA_ATRASADA_H, Salud.VENTANA_CON_DATO_H).distinct()

    /** Cuanto despues del borde de una ventana se vuelve a armar. */
    internal const val MARGEN_VENCE_MS = 1_000L

    // ---- avisos de la pantalla ----

    /** "hoy a las 14:05", "ayer a las 9:30" o "el 18 dic a las 14:05" (hora del Peru). */
    fun cuandoGuardado(ms: Long, ahoraMs: Long): String {
        val dh = Tiempo.diaHora(ms, ahoraMs)
        fun aLas(h: String) = if (h.startsWith("01:")) "a la $h" else "a las $h"
        return when {
            dh.startsWith("hoy ") -> "hoy ${aLas(dh.removePrefix("hoy "))}"
            dh.startsWith("ayer ") -> "ayer ${aLas(dh.removePrefix("ayer "))}"
            else -> {
                val partes = dh.split(", ", limit = 2)
                if (partes.size == 2) "el ${partes[0]} ${aLas(partes[1])}" else "el $dh"
            }
        }
    }

    /**
     * Por que no se ve la zona del GPS y cual se ve: la que el GPS dio la ultima vez (la que siguen las notificaciones) o
     * el departamento guardado. null si no hay nada que decir.
     */
    fun avisoGps(gps: EstadoGps, departamento: String, deUltimaVez: Boolean): String? {
        val muestra = if (deUltimaVez) "se muestra $departamento, donde te ubicó el GPS la última vez" else "se muestra $departamento, tu departamento guardado"
        return when (gps) {
            EstadoGps.SIN_PERMISO -> "SIFEC no tiene permiso para usar tu ubicación: $muestra."
            EstadoGps.UBICACION_APAGADA -> "La ubicación del teléfono está apagada: $muestra. Actívala para ver la zona donde estás."
            EstadoGps.SIN_SENAL -> "No se pudo leer tu ubicación a tiempo: $muestra."
            EstadoGps.FUERA_DEL_PERU -> "Tu ubicación queda fuera del Perú: $muestra."
            EstadoGps.SIN_USAR, EstadoGps.UBICADO -> null
        }
    }
}
