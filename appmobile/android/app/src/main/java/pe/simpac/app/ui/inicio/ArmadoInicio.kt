package pe.simpac.app.ui.inicio

import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.ErrorConsulta
import pe.simpac.app.data.LluviaSenamhiActual
import pe.simpac.app.data.PronosticoVigente
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioVigiladoMapa
import pe.simpac.app.dominio.Alertas
import pe.simpac.app.dominio.AvisosMapa
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.Departamentos
import pe.simpac.app.dominio.EntradaZona
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.GeoJson
import pe.simpac.app.dominio.Geometria
import pe.simpac.app.dominio.Lluvia
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Pronostico
import pe.simpac.app.dominio.PronosticoMapa
import pe.simpac.app.dominio.RioResumen
import pe.simpac.app.dominio.Rios
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.Semaforo
import pe.simpac.app.dominio.Tiempo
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
 */
object ArmadoInicio {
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
        val z = Semaforo.zona(
            EntradaZona(
                departamento = depto, centro = d.centro, alertas = d.alertas.dato, caudales = caudales, vigilados = d.vigilados.dato,
                senalesVigilados = d.senalesVigilados.dato, rios = resumenes, senalesRios = d.senalesRios.dato, lluvia = d.lluvia.dato,
                latidos = d.latidos.dato, latidosEnMs = d.latidos.obtenidoEn, leyendo = copia, ahoraMs = ahoraMs,
            ),
        )
        val alertasZona = z.alertasZona
        val rios = z.rios
        val aporteVigilado = z.aporteVigilado
        val trazados = z.trazados
        val causas = z.causasVigilados + trazados.values.filter { it.nivel != null }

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
        val usable = Semaforo.titularUsable(titular, nivel, ahoraMs)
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
        val lineaRios = if (destacado == null && fallaRios == null) Rios.lineaSinDestacado(rios) else null
        val medidor = caudales?.let { c -> medidorZona(destacado, rios, vigDepto, resumenes, c, d.centro, ahoraMs) }
        val vigilado = vigDepto.firstOrNull()
        val distancias = vigilado?.let { v ->
            DistanciasRio.chips(
                v.nombre ?: v.id, d.centro.lat, d.centro.lon, GeoJson.parsear(v.cauce),
                d.zonasVigilado.dato?.filter { it.rio == v.id }?.mapNotNull { GeoJson.parsear(it.geojson) as? Geometria.Poligonos },
                aporteVigilado[v.id] ?: Nivel.SIN_DATO,
            )
        } ?: emptyList()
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
            val como = if (titular.origen == "llm") "redactado por un modelo de lenguaje y validado" else "por reglas"
            val porQue = when {
                usable -> ""
                Nivel.desde(titular.nivel) != nivel -> "; no se muestra porque dice otro nivel que las alertas y los ríos de ahora"
                else -> "; no se muestra porque ya no está al día"
            }
            fuentes += Fuente("Resumen de SIFEC ($como)", Tiempo.horaConHace(generadoMs, ahoraMs) + porQue)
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
                    ultima == null -> "ANA no envía mediciones de estos ríos"
                    ahoraMs - ultima > z.ventanaH * HORA_MS -> "ANA no envía mediciones desde el ${Tiempo.horaCorta(ultima)}"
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
        val todas = listOf(d.titular, d.alertas, d.caudales, d.vigilados, d.senalesVigilados, d.rios, d.senalesRios, d.zonasVigilado, d.pronostico, d.snapshot, d.lluvia, d.latidos)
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
            frase = frase,
            fraseDetalle = fraseDetalle,
            accion = accion,
            causaRio = causaRio,
            alertasZona = alertasZona ?: emptyList(),
            alertasLeidas = alertasZona != null,
            rios = rios,
            rioDestacado = destacado,
            detalleDestacado = destacado?.let { trazados[it.rioAna]?.detalle },
            metaDestacado = destacado?.let { metaRio(it, ahoraMs) },
            atrasoDestacado = destacado?.let { it.fuente != "SENAMHI" && it.lecturaMs != null && !it.sinMedicion && Tiempo.desactualizado(it.lecturaMs, ahoraMs) } == true,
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
            obtenidoEn = guardado ?: listOfNotNull(d.titular.obtenidoEn, d.alertas.obtenidoEn).minOrNull(),
            deCache = principales.isNotEmpty(),
            banner = banner,
            copiaGuardada = copia,
            servidorCaido = servidor,
            conexionLenta = lenta,
            copiaVieja = copiaVieja,
            avisosSinLeer = avisosSinLeer,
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
     * "Medido hoy 18:00 · estación a 2.3 km" para el chip del rio; null si no se sabe cuando se midio o si el chip dice un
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
    ): MedidorInicio? {
        destacado?.let { r -> medidorDe(r, vigDepto, resumenes, caudales, centro, ahoraMs)?.let { return it } }
        return rios.asSequence()
            .filter { it != destacado }
            .mapNotNull { medidorDe(it, vigDepto, resumenes, caudales, centro, ahoraMs) }
            .firstOrNull { it.lectura.umbral_alerta != null }
    }

    /**
     * El medidor de un rio: su estacion de ANA mas cercana al centro con nivel de alerta (Cauces.lecturaParaOrigen), entre
     * las que midieron en las ultimas 24 h (si ninguna, la ultima medicion conocida, que se pinta en gris). null sin valor.
     */
    private fun medidorDe(r: RioResumen, vigDepto: List<RioVigiladoMapa>, resumenes: List<RioCauceResumen>?, caudales: List<CaudalActual>, centro: Coord, ahoraMs: Long): MedidorInicio? {
        val lecturas: List<CaudalActual> = if (r.vigilado) {
            vigDepto.firstOrNull { it.id == r.rioAna }?.let { listOfNotNull(Cauces.caudalDelRio(it, caudales)) } ?: emptyList()
        } else {
            resumenes?.firstOrNull { it.rio_ana == r.rioAna }?.let { Cauces.lecturasDelCauce(it.rio, it.estaciones, caudales) } ?: emptyList()
        }.filter { it.valor != null }
        if (lecturas.isEmpty()) return null
        val base = lecturas.filter { Cauces.medicionAlDia(it, ahoraMs) }.ifEmpty { lecturas }
        val cercana = Cauces.lecturaParaOrigen(base, centro.lat, centro.lon)
        val c = cercana?.lectura ?: base.firstOrNull { it.umbral_alerta != null } ?: base.first()
        return MedidorInicio(
            rio = nombreRio(r.nombre),
            estacion = c.estacion,
            lectura = c,
            texto = Cauces.textoRio(c),
            escala = EscalaMedidor.de(c),
            alDia = Cauces.medicionAlDia(c, ahoraMs),
            km = cercana?.km,
            cuando = Cauces.lecturaMs(c)?.let { Tiempo.diaHora(it, ahoraMs) },
            atrasada = Cauces.medicionAlDia(c, ahoraMs) && Tiempo.desactualizado(Cauces.lecturaMs(c), ahoraMs),
        )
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
