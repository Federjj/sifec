package pe.simpac.app.dominio

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.Latido
import pe.simpac.app.data.Resultado

/**
 * Lo que dice el latido de una tarea del worker (tabla latido) en su ultima vuelta.
 *  - `ok`: sin fallas y con el latido al dia.
 *  - `viejo`: el latido tiene mas de VUELTAS vueltas sin llegar (la tarea dejo de correr) o no dice cuando corrio.
 *  - `desdeMs`: desde cuando falla, si se sabe (resumen.fallando_desde; con el latido viejo, su ultima vuelta).
 *  - `fuente`: resumen.fuente; FUENTE_COMUNIDAD en el latido 'ana' del relevo comunitario (Salud.relevoComunidad).
 *  - `alDiaMs`: en ese latido, resumen.al_dia_en: lo ultimo que mandaron dos redes distintas. Desde ahi se mide si esta
 *    viejo, no desde su corrida (Salud.tsRelevo).
 * Y, solo en el latido de la tarea de los telefonos ('ana_comunidad'):
 *  - `sinTelefonos`: hoy no bastan los telefonos que mandan el reporte (Salud.faltanTelefonos).
 *  - `hoyVacio`: el reporte de hoy mas reciente vino vacio (Salud.hoyVacio).
 *  - `umbrales`: las estaciones ("Biavo (Biavo)") a las que les llegan otros niveles de alerta (Salud.umbralesPorRevisar).
 */
data class SaludServicio(
    val servicio: String,
    val tsMs: Long?,
    val ok: Boolean,
    val fallas: List<String>,
    val desdeMs: Long?,
    val viejo: Boolean,
    val fuente: String? = null,
    val alDiaMs: Long? = null,
    val sinTelefonos: Boolean = false,
    val hoyVacio: Boolean = false,
    val umbrales: List<String> = emptyList(),
)

/** Lo que se sabe del lector de una fuente: leyo lo principal (OK), fallo o dejo de correr (FALLA), o no se sabe. */
enum class EstadoLector { OK, FALLA, DESCONOCIDO }

/**
 * Una falla de una fuente en palabras (salud.js fallasDeSalud): `codigo` dice de quien es ('ana', 'relevo', 'sifec'...).
 * `comunidad`: la 'relevo' de cuando los telefonos dejaron de confirmar los caudales (Salud.faltanTelefonos).
 */
data class FallaFuente(val servicio: String, val codigo: String, val texto: String, val larga: Boolean = false, val comunidad: Boolean = false)

/**
 * Salud de las fuentes (puerto de frontend/src/lib/salud.js). El latido de cada tarea dice si SIFEC pudo leer la
 * fuente en su ultima vuelta; se escribe en cada vuelta, aunque la fuente fallara. La lectura mas nueva de ANA
 * (fecha + hora de caudal_actual) dice de cuando es el dato: son dos relojes distintos.
 */
object Salud {
    /**
     * Cada cuanto corre cada tarea (backend/celery_app.py), en minutos. 'ana' es el relevo de ANA (el worker de Railway,
     * fuera del Peru, no llega a ANA): un equipo en el Peru que la lee cada hora o, con fuente 'comunidad', los telefonos
     * con la app (RelevoAna), que confirma la tarea 'ana_comunidad'.
     */
    val CADENCIA_MIN: Map<String, Int> = mapOf(
        "ingesta" to 60, "avisos" to 60, "pronostico" to 60, "rios" to 60, "hidrometria" to 60,
        "lluvia_nacional" to 30, "titular" to 30, "nowcast" to 5, "push" to 5, "enfen" to 360, "ana" to 60,
        "ana_comunidad" to 10,
    )

    /** resumen.fuente del latido 'ana' que escribe la tarea de los telefonos (relevo_comunidad.py FUENTE). */
    const val FUENTE_COMUNIDAD = "comunidad"

    /**
     * El relevo comunitario detenido porque faltan telefonos (salud.js SIN_TELEFONOS; titular.py SIN_TELEFONOS), en minuscula:
     * va despues de dos puntos o con la hora detras. El corto, para un chip (la web: lineaEstado.js).
     */
    const val SIN_TELEFONOS = "ningún teléfono con la app SIFEC confirma los caudales de ANA"
    const val SIN_TELEFONOS_CORTO = "ningún teléfono confirma los caudales de ANA"

    /** De donde llegan los caudales de ANA con el relevo comunitario: la nota de las fuentes (notaCaudalesComunidad). */
    const val NOTA_COMUNIDAD = "Los caudales de ANA llegan desde teléfonos con la app SIFEC en el Perú: cada lectura se usa solo " +
        "si llega igual desde al menos dos redes de internet distintas."

    /** Un latido con mas de 3 vueltas sin llegar esta viejo: la tarea se cayo (el del relevo de ANA, con mas de RELEVO_VIEJO_H). */
    const val VUELTAS = 3

    /**
     * Ventanas de las lecturas de ANA (salud.js): con ANA atrasada solo vale una lectura de las ultimas 3 h, como el
     * titular (titular.py FRESCO_H): un dato de ayer no dice como esta el rio hoy. Si no, 30 h (VENTANA_CON_DATO_H,
     * titular.py DIARIA_H = Cauces.MEDICION_VIEJA_MS): una estacion que reporta una vez al dia sigue valiendo.
     */
    const val VENTANA_MEDIDOS_H = 3
    const val VENTANA_CON_DATO_H = 30

    /** Con la lectura mas nueva de ANA del pais mas vieja que esto, ANA esta atrasada (titular.py FRESCO_H y ana_caida). */
    const val ANA_ATRASADA_H = 3

    /**
     * El relevo de ANA (titular.py LATIDO_VIEJO_H): su latido esta viejo pasado esto y, detenido, todavia era el que
     * leia ANA si su ultima vuelta no es mas de esto anterior a lo ultimo que llego de ANA.
     */
    const val RELEVO_VIEJO_H = 2

    /**
     * Fallas que dicen que SIFEC no pudo leer lo principal de la fuente (no una parte menor). 'migracion' (falta la
     * tabla) tambien: el lector no pudo guardar nada (backend/ingesta/titular.py FALLAS_AVISOS y FALLAS_HIDRO).
     */
    val CRITICAS: Map<String, List<String>> = mapOf(
        "avisos" to listOf("tabla", "tabla incompleta", "migracion"),
        "pronostico" to listOf("pagina", "catalogo"),
        "rios" to listOf("lista", "lista_rara", "vigentes_ilegibles", "migracion"),
        "lluvia_nacional" to listOf("umbrales"),
        "hidrometria" to listOf("migracion", "estaciones"),
    )

    /**
     * Los latidos con que Inicio, el mapa y Alertas deciden lo que pueden afirmar de la zona: los avisos de SENAMHI, la
     * ingesta, el relevo de ANA ('ana') y la tarea de los telefonos ('ana_comunidad': si faltan, si el reporte de hoy vino
     * vacio), el pronostico (Inicio no culpa a SENAMHI de un pronostico viejo si el que fallo fue el lector de SIFEC) y los
     * avisos hidrologicos. Salen de la consulta de todos (LATIDOS) con latidosDe.
     */
    val SERVICIOS: List<String> = listOf("ana", "ana_comunidad", "avisos", "ingesta", "pronostico", "rios")

    /**
     * Todos los latidos que lee la app, en una sola consulta y con una sola clave de copia (Repositorio.latidos y
     * CopiaInicio.Claves.latidos): los de la zona (SERVICIOS) y los de la nota de la capa «Estaciones de SENAMHI (ríos)»
     * del mapa (HidroSenamhi.LATIDOS). Inicio, Alertas y el mapa piden lo mismo y cada uno se queda con los suyos
     * (latidosDe): la zona nunca ve latidos que Inicio no lee.
     */
    val LATIDOS: List<String> = (SERVICIOS + HidroSenamhi.LATIDOS).distinct()

    /** De los latidos leidos (Repositorio.latidos), solo los de `servicios`, con la hora en que se leyeron y su origen. */
    fun latidosDe(r: Resultado<List<Latido>>, servicios: List<String>): Resultado<List<Latido>> =
        r.copy(dato = r.dato.filter { it.servicio in servicios })

    /** Las tareas cuyo latido viejo dice que se cayo el worker entero si son dos o mas (salud.js NUCLEO). */
    private val NUCLEO = listOf("ingesta", "lluvia_nacional", "avisos", "rios", "pronostico")

    /**
     * Lo que dice que un texto ya habla de un corte de ANA (la web: zonaAhora.js CORTE_ANA): con el, la nota del corte
     * largo no se repite.
     */
    val CORTE_ANA = Regex(
        "caudales de ANA no llegan a SIFEC|\\bANA no respond|\\bANA no publica datos|\\bANA no envía|no llegan (?:datos nuevos|mediciones(?: recientes)?) de ANA|sin datos de ANA",
        RegexOption.IGNORE_CASE,
    )

    private const val HORA_MS = 60 * 60_000L

    /** El final de un ISO con zona horaria (Z o +hh:mm): sin ella no se sabe a que hora se refiere (salud.js conZona). */
    private val CON_ZONA = Regex("(?:Z|[+-]\\d{2}:?\\d{2})$", RegexOption.IGNORE_CASE)

    /** La salud de cada tarea a partir de las filas de latido, medida en `ahoraMs` (la hora en que se leyeron). */
    fun deLatidos(latidos: List<Latido>?, ahoraMs: Long): Map<String, SaludServicio> {
        val salud = LinkedHashMap<String, SaludServicio>()
        for (l in latidos.orEmpty()) {
            if (l.servicio.isBlank()) continue
            val resumen = l.resumen as? JsonObject
            val fallas = (resumen?.get("fallas") as? JsonArray)?.mapNotNull { texto(it) } ?: emptyList()
            val fuente = cadena(resumen?.get("fuente"))?.takeIf { it.isNotEmpty() }
            val alDia = if (l.servicio == "ana" && fuente == FUENTE_COMUNIDAD) {
                cadena(resumen?.get("al_dia_en"))?.trim()?.takeIf { CON_ZONA.containsMatchIn(it) }?.let { Tiempo.parsearMs(it) }
            } else null
            val ts = Tiempo.parsearMs(l.ts)
            val t = alDia ?: ts
            val limite = if (l.servicio == "ana") RELEVO_VIEJO_H * HORA_MS else VUELTAS * (CADENCIA_MIN[l.servicio] ?: 60) * 60_000L
            val viejo = t == null || ahoraMs - t > limite
            val ok = fallas.isEmpty() && !viejo
            val desde = if (ok) null else fechaMinima(resumen?.get("fallando_desde")) ?: (if (viejo) t else null)
            val telefonos = resumen?.takeIf { l.servicio == "ana_comunidad" }
            salud[l.servicio] = SaludServicio(
                l.servicio, ts, ok, fallas, desde, viejo, fuente, alDia,
                sinTelefonos = esVerdadero(telefonos?.get("sin_telefonos")),
                hoyVacio = esVerdadero(telefonos?.get("hoy_vacio")),
                umbrales = (telefonos?.get("umbrales") as? JsonArray)?.mapNotNull { cadena(it) } ?: emptyList(),
            )
        }
        return salud
    }

    /**
     * Si el lector de `servicio` fallo en su ultima vuelta (una falla CRITICAS) o dejo de correr. false sin latido: sirve
     * para decir "no se pudo leer", nunca para afirmar que se leyo bien (para eso, estadoLector).
     */
    fun lectorFalla(salud: Map<String, SaludServicio>?, servicio: String): Boolean {
        val s = salud?.get(servicio) ?: return false
        return s.viejo || s.fallas.any { it in CRITICAS[servicio].orEmpty() }
    }

    fun estadoLector(salud: Map<String, SaludServicio>?, servicio: String): EstadoLector = when {
        lectorFalla(salud, servicio) -> EstadoLector.FALLA
        salud?.get(servicio) != null -> EstadoLector.OK
        else -> EstadoLector.DESCONOCIDO
    }

    /** No se puede confirmar que el lector leyo bien (fallo o no se sabe): no se afirma "no hay avisos". */
    fun lectorSinConfirmar(salud: Map<String, SaludServicio>?, servicio: String): Boolean =
        estadoLector(salud, servicio) != EstadoLector.OK

    /**
     * Los datos de ANA no estan llegando: la lectura mas nueva del pais (ultimaLecturaPais) tiene mas de 3 h o no hay
     * ninguna. Solo por la hora, como titular.py ana_caida y la web (salud.js anaAtrasada): sin latido de la ingesta ni
     * del relevo (la consulta fallo o no hay copia) una lectura de 7 h sigue sin decir como esta el rio ahora. De quien
     * es la falla lo dicen lectorSinAna y fallasAna; sin esa anotacion los textos no culpan a nadie.
     */
    fun anaAtrasada(ultimaPaisMs: Long?, ahoraMs: Long): Boolean =
        ultimaPaisMs == null || ahoraMs - ultimaPaisMs > ANA_ATRASADA_H * HORA_MS

    /**
     * Quien anoto que ANA no respondio en su ultima vuelta (el relevo al dia o la ingesta al dia, con una falla "ana:..."),
     * o null; tambien null si el relevo al dia la leyo sin fallas (la ingesta de Railway que la consulta igual no llega a
     * ANA), con el relevo comunitario al dia, con fallas o sin ellas (las suyas son fechas que no mandaron bastantes
     * telefonos), con el reporte de hoy vacio (hoyVacio) o si no hay latidos (salud.js lectorSinAna). Es el "ANA no
     * responde" de titular.py _motivo_ana: sin esa anotacion los textos de ANA atrasada no la culpan ("no llegan datos
     * nuevos de ANA").
     */
    fun lectorSinAna(salud: Map<String, SaludServicio>?): SaludServicio? {
        if (salud == null || hoyVacio(salud)) return null
        val relevo = salud["ana"]?.takeIf { relevoAlDia(salud) }
        if (relevo != null && (relevoComunidad(salud) || relevo.fallas.isEmpty())) return null
        return listOfNotNull(relevo, salud["ingesta"]?.takeIf { !it.viejo }).firstOrNull { l -> l.fallas.any { it.startsWith("ana:") } }
    }

    /**
     * Un corte largo de un solo departamento (salud.js corteLargoZona): ANA llega al resto del pais (no esta atrasada),
     * pero las estaciones del departamento no publican hace mas de VENTANA_CON_DATO_H horas (`desdeMs`: su lectura mas
     * nueva). titular.py lo dice como el corte largo, con esa fecha (_falta_larga). Sin fecha no es largo.
     */
    fun corteLargoZona(desdeMs: Long?, atrasada: Boolean, ahoraMs: Long): Boolean = !atrasada && anaCorteLargo(desdeMs, ahoraMs)

    /**
     * Un corte largo de ANA (titular.py ana_larga): la lectura mas nueva del pais tiene mas de VENTANA_CON_DATO_H horas.
     * Ya no es una vuelta que fallo: son dias sin datos. Sin ninguna lectura no se sabe desde cuando: no es largo.
     */
    fun anaCorteLargo(ultimaPaisMs: Long?, ahoraMs: Long): Boolean =
        ultimaPaisMs != null && ahoraMs - ultimaPaisMs > VENTANA_CON_DATO_H * HORA_MS

    /**
     * El corte largo que se dice como tal (salud.js anaEnCorteLargo): ANA atrasada, la lectura mas nueva del pais con mas
     * de VENTANA_CON_DATO_H horas y sin el relevo de ANA ni la ingesta detenidos (ahi la falla es de SIFEC y se dice
     * "SIFEC no actualiza los ríos de ANA..."). `capturaMs`: cuando llego lo ultimo de ANA (capturaMasNueva).
     */
    fun anaEnCorteLargo(salud: Map<String, SaludServicio>?, ultimaPaisMs: Long?, capturaMs: Long?, atrasada: Boolean, ahoraMs: Long): Boolean {
        if (!atrasada || !anaCorteLargo(ultimaPaisMs, ahoraMs)) return false
        val ingestaParada = salud?.get("ingesta")?.viejo == true && !relevoAlDia(salud)
        return !ingestaParada && !relevoDetenido(salud, capturaMs ?: ultimaPaisMs)
    }

    /**
     * La lectura de ANA mas nueva del pais (fecha + hora de Lima), como titular.py SQL_ANA: solo de estaciones con valor
     * y nivel de alerta (una sin el, medida hace 1 h, no dice que lleguen las que usa el semaforo). caudal_actual trae
     * solo ayer y hoy: sin ninguna, `respaldoMs`, la ultima del historial (Repositorio.ultimaLecturaCaudal). Un respaldo
     * no anterior a todo lo de caudal_actual no se usa (salud.js ultimaLecturaPais). null si no hay ninguna.
     */
    fun ultimaLecturaPais(caudales: List<CaudalActual>?, respaldoMs: Long? = null): Long? {
        val conUmbral = caudales.orEmpty().filter { it.valor != null && it.umbral_alerta != null }.mapNotNull { Cauces.lecturaMs(it) }.maxOrNull()
        if (conUmbral != null || respaldoMs == null) return conUmbral
        val cualquiera = caudales.orEmpty().filter { it.valor != null }.mapNotNull { Cauces.lecturaMs(it) }.maxOrNull()
        return if (cualquiera != null && respaldoMs >= cualquiera) null else respaldoMs
    }

    /** caudal_actual no tiene ninguna lectura con valor y nivel de alerta (del pais o de `departamento`): hace falta el respaldo. */
    fun sinLecturaConUmbral(caudales: List<CaudalActual>, departamento: String? = null): Boolean = caudales.none {
        it.valor != null && it.umbral_alerta != null && (departamento == null || Departamentos.mismo(it.departamento, departamento))
    }

    /**
     * Cuando llego a SIFEC la lectura de ANA mas nueva (ts_captura de las estaciones con valor y nivel de alerta, como
     * titular.py ana_desde); null si las filas no la traen.
     */
    fun capturaMasNueva(caudales: List<CaudalActual>?): Long? =
        caudales.orEmpty().filter { it.valor != null && it.umbral_alerta != null }.mapNotNull { Tiempo.parsearMs(it.ts_captura) }.maxOrNull()

    /**
     * El relevo de ANA (latido 'ana', el de un equipo en el Peru o el de los telefonos) la lee mientras esta al dia: la
     * ingesta de Railway no la consulta.
     */
    fun relevoAlDia(salud: Map<String, SaludServicio>?): Boolean = salud?.get("ana")?.viejo == false

    /** El latido 'ana' es del relevo comunitario: sus caudales los confirmaron telefonos con la app (salud.js relevoComunidad). */
    fun relevoComunidad(salud: Map<String, SaludServicio>?): Boolean = salud?.get("ana")?.fuente == FUENTE_COMUNIDAD

    /**
     * Desde cuando vale el latido 'ana': con el relevo comunitario, lo ultimo que mandaron dos redes distintas (alDiaMs); si
     * no, su corrida (salud.js tsRelevo; titular.py _ts_relevo). null sin latido 'ana'.
     */
    fun tsRelevo(salud: Map<String, SaludServicio>?): Long? = salud?.get("ana")?.let { it.alDiaMs ?: it.tsMs }

    /**
     * El relevo comunitario se detuvo porque hoy no bastan los telefonos que mandan el reporte: lo dice su tarea en un latido
     * al dia (salud.js faltanTelefonos). Solo entonces se dice SIN_TELEFONOS; parado por otra cosa (la tarea no corre, los
     * telefonos no coinciden) la falla es nuestra: "SIFEC no actualiza los ríos de ANA".
     */
    fun faltanTelefonos(salud: Map<String, SaludServicio>?): Boolean = relevoComunidad(salud) && tareaTelefonos(salud)?.sinTelefonos == true

    /**
     * El reporte de hoy mas reciente que mandaron los telefonos vino vacio (de madrugada ANA todavia no trae nada de hoy) y su
     * tarea lo dijo en un latido al dia: que el relevo comunitario no este al dia no es una falla de nadie (salud.js
     * hoyVacio). No es un relevo detenido ni ANA que no respondio.
     */
    fun hoyVacio(salud: Map<String, SaludServicio>?): Boolean = relevoComunidad(salud) && tareaTelefonos(salud)?.hoyVacio == true

    /**
     * Las estaciones a las que les llegan otros niveles de alerta que los que SIFEC conoce: la tarea de los telefonos las
     * deja sin dato hasta revisarlas (salud.js umbralesPorRevisar). Ninguna sin ese latido o con el viejo.
     */
    fun umbralesPorRevisar(salud: Map<String, SaludServicio>?): List<String> = tareaTelefonos(salud)?.umbrales ?: emptyList()

    /** El latido de la tarea que junta lo que mandan los telefonos, si esta al dia. */
    private fun tareaTelefonos(salud: Map<String, SaludServicio>?): SaludServicio? = salud?.get("ana_comunidad")?.takeIf { !it.viejo }

    /** "Biavo (Biavo)" -> ("Biavo", "Biavo"): la estacion y su rio en una referencia de la base. */
    private val ESTACION_RIO = Regex("^\\s*(.+?)\\s*\\(([^()]+)\\)\\s*$")

    /**
     * "No sabemos cómo está la estación Biavo (río Biavo): llegan otros niveles de alerta que los que SIFEC conoce y hay que
     * revisarlos." (salud.js textoUmbrales; titular.py _falta_umbrales). No dice que ANA los cambio: SIFEC no lo comprobo.
     */
    fun textoUmbrales(referencias: List<String>): String {
        val nombres = referencias.map { r ->
            ESTACION_RIO.find(r)?.let { "${it.groupValues[1]} (río ${it.groupValues[2].trim()})" } ?: r.trim()
        }
        val que = if (nombres.size == 1) "está la estación ${nombres[0]}" else "están las estaciones ${Cauces.lista(nombres)}"
        return "No sabemos cómo $que: llegan otros niveles de alerta que los que SIFEC conoce y hay que revisarlos."
    }

    /**
     * El relevo de ANA dejo de escribir cuando todavia era el que la leia: su latido esta viejo y su ultima vuelta no es
     * mas de RELEVO_VIEJO_H anterior a lo ultimo que llego de ANA (`ultimaPaisMs`: la captura mas nueva, o la lectura mas
     * nueva; sin ninguna, tambien). La falla es de SIFEC, no de ANA (titular.py _motivo_ana). Un relevo que se dejo de
     * usar hace tiempo no cuenta. Con el relevo comunitario, la misma regla desde lo ultimo que mandaron los telefonos
     * (tsRelevo); con el reporte de hoy vacio (hoyVacio) no esta detenido.
     */
    fun relevoDetenido(salud: Map<String, SaludServicio>?, ultimaPaisMs: Long?): Boolean {
        val r = salud?.get("ana") ?: return false
        val t = tsRelevo(salud)
        if (!r.viejo || t == null || hoyVacio(salud)) return false
        return ultimaPaisMs == null || t >= ultimaPaisMs - RELEVO_VIEJO_H * HORA_MS
    }

    /**
     * La nota de las fuentes con el relevo comunitario (salud.js notaCaudalesComunidad): NOTA_COMUNIDAD mientras esta al dia
     * o, con ANA atrasada, si se detuvo cuando todavia traia los caudales (`llegoAnaMs`: la captura o la lectura mas nueva
     * del pais). null sin su latido o si ya no es el que los trae: entonces las notas dicen lo de siempre.
     */
    fun notaCaudalesComunidad(salud: Map<String, SaludServicio>?, llegoAnaMs: Long?, atrasada: Boolean): String? = when {
        !relevoComunidad(salud) -> null
        relevoAlDia(salud) || (atrasada && relevoDetenido(salud, llegoAnaMs)) -> NOTA_COMUNIDAD
        else -> null
    }

    /** " desde el 19 dic" (o "" sin fecha): desde cuando no llegan los caudales de ANA (salud.js desdeElDia). */
    fun desdeElDia(ms: Long?, ahoraMs: Long): String = ms?.let { " desde ${Tiempo.elDia(it, ahoraMs)}" } ?: ""

    /**
     * "los caudales de ANA no llegan a SIFEC desde el 19 dic": el corte largo sin decir de quien es la falla, con la
     * fecha de la lectura mas nueva del pais (la misma frase de titular.py _falta_larga y de la web).
     */
    fun caudalesNoLlegan(ultimaMs: Long?, ahoraMs: Long): String = "los caudales de ANA no llegan a SIFEC${desdeElDia(ultimaMs, ahoraMs)}"

    /**
     * "Los caudales de ANA no llegan a SIFEC desde el 19 dic.": la nota del corte largo, una sola vez en cada pantalla.
     * Con `departamento`, la de un corte de un solo departamento (corteLargoZona), con la fecha de sus estaciones: "En
     * Cajamarca, los caudales de ANA no llegan a SIFEC desde el 18 dic." (salud.js textoCorteLargo).
     */
    fun textoCorteLargo(ultimaMs: Long?, ahoraMs: Long, departamento: String? = null): String {
        val t = caudalesNoLlegan(ultimaMs, ahoraMs)
        return if (departamento != null) "En $departamento, $t." else t.replaceFirstChar { it.uppercase() } + "."
    }

    /** El texto ya habla de un corte de ANA (CORTE_ANA): la nota del corte largo no se repite. */
    fun diceCorteAna(texto: String?): Boolean = texto != null && CORTE_ANA.containsMatchIn(texto)

    /**
     * Las fallas de los rios de ANA en palabras (salud.js fallasDeSalud, la parte de 'ingesta' y del relevo), lo mas grave
     * primero:
     *  - 'sifec': dos o mas tareas sin latido, el worker entero: "SIFEC no actualiza sus datos desde ...";
     *  - 'lluvia24h': la ingesta detenida con el relevo leyendo ANA: lo que deja de llegar es la lluvia de 24 h;
     *  - 'viejo': la ingesta detenida sin relevo: "SIFEC no actualiza los ríos de ANA desde ...";
     *  - 'relevo': el relevo de ANA se detuvo cuando la leia: "SIFEC no actualiza los ríos de ANA desde <lo ultimo que llego>.";
     *    si era el comunitario y faltan telefonos (`comunidad`), "Ningún teléfono con la app SIFEC confirma los caudales de ANA
     *    desde ...";
     *  - 'ana': ANA no respondio a quien la leyo (el relevo al dia o la ingesta): en un corte largo, textoCorteLargo;
     *  - 'umbrales': las estaciones a las que les llegan otros niveles de alerta (textoUmbrales).
     * `anaUltimaMs`: la lectura de ANA mas nueva del pais; `anaCapturaMs`: cuando llego (capturaMasNueva).
     */
    fun fallasAna(salud: Map<String, SaludServicio>?, anaUltimaMs: Long?, anaCapturaMs: Long?, atrasada: Boolean, ahoraMs: Long): List<FallaFuente> {
        if (salud == null) return emptyList()
        val out = mutableListOf<FallaFuente>()
        val llegoAna = anaCapturaMs ?: anaUltimaMs
        val relevoParado = relevoDetenido(salud, llegoAna)
        val conRelevo = relevoAlDia(salud) || relevoParado
        val viejos = NUCLEO.filter { salud[it]?.viejo == true }
        val ingesta = salud["ingesta"]
        if (viejos.size >= 2) {
            val ultimo = viejos.mapNotNull { salud[it]?.tsMs }.maxOrNull()
            out += FallaFuente(
                "worker", "sifec",
                ultimo?.let { "SIFEC no actualiza sus datos ${Tiempo.desdeCuando(it, ahoraMs)}: lo que ves puede estar atrasado." }
                    ?: "SIFEC no está actualizando sus datos: lo que ves puede estar atrasado.",
            )
        } else if (viejos == listOf("ingesta") && conRelevo) {
            out += FallaFuente("ingesta", "lluvia24h", "SIFEC no actualiza la lluvia de las últimas 24 h${ingesta?.tsMs?.let { " ${Tiempo.desdeCuando(it, ahoraMs)}" } ?: ""}.")
        } else if (viejos == listOf("ingesta")) {
            out += FallaFuente("ingesta", "viejo", "SIFEC no actualiza los ríos de ANA${ingesta?.tsMs?.let { " ${Tiempo.desdeCuando(it, ahoraMs)}" } ?: ""}.")
        }
        val lectorAna = lectorSinAna(salud)
        if (atrasada && relevoParado) {
            val desde = llegoAna ?: tsRelevo(salud)
            val comunidad = faltanTelefonos(salud)
            val quien = if (comunidad) SIN_TELEFONOS.replaceFirstChar { it.uppercase() } else "SIFEC no actualiza los ríos de ANA"
            out += FallaFuente("ingesta", "relevo", "$quien${desde?.let { " ${Tiempo.desdeCuando(it, ahoraMs)}" } ?: ""}.", comunidad = comunidad)
        } else if (atrasada && lectorAna != null) {
            val larga = anaCorteLargo(anaUltimaMs, ahoraMs)
            out += FallaFuente(
                "ingesta", "ana",
                when {
                    larga -> textoCorteLargo(anaUltimaMs, ahoraMs)
                    anaUltimaMs != null -> "ANA no respondió en la última actualización: la medición más nueva de sus ríos es ${Tiempo.deCuando(anaUltimaMs, ahoraMs)}."
                    else -> "ANA no respondió en la última actualización: los ríos pueden estar atrasados."
                },
                larga,
            )
        }
        // las estaciones de ANA a las que les llegan otros niveles de alerta: sin dato hasta revisarlas
        umbralesPorRevisar(salud).takeIf { it.isNotEmpty() }?.let { out += FallaFuente("ana_comunidad", "umbrales", textoUmbrales(it)) }
        return out
    }

    /**
     * Lo que se dice de los rios de ANA en las notas de las capas del mapa y de Alertas (map/saludCapas.js fallasCapa
     * con la capa de rios): las fallasAna que tocan a los rios y, con ANA atrasada sin una falla que lo diga y sin culpa
     * de SIFEC (la ingesta detenida sin el relevo al dia), "No llegan datos nuevos de ANA desde ..." o, en un corte
     * largo, textoCorteLargo. Nunca queda "sin señales" con ANA atrasada.
     */
    fun notasRiosAna(salud0: Map<String, SaludServicio>?, anaUltimaMs: Long?, anaCapturaMs: Long?, ahoraMs: Long): List<String> {
        // sin latidos no se dice que un lector fallo, pero la hora de ANA cuenta igual (map/saludCapas.js fallasCapa)
        val salud = salud0.orEmpty()
        val atrasada = anaAtrasada(anaUltimaMs, ahoraMs)
        val todas = fallasAna(salud, anaUltimaMs, anaCapturaMs, atrasada, ahoraMs)
        val caida = salud["ingesta"]?.viejo == true
        val out = mutableListOf<String>()
        for (f in todas) {
            val toca = f.codigo == "ana" || f.codigo == "relevo" || (f.codigo == "viejo" && f.servicio == "ingesta") || (f.codigo == "sifec" && caida)
            if (toca && f.texto !in out) out += f.texto
        }
        val sifecAna = salud["ingesta"]?.viejo == true && !relevoAlDia(salud)
        if (atrasada && !sifecAna && todas.none { it.codigo == "ana" || it.codigo == "relevo" }) {
            val larga = anaEnCorteLargo(salud, anaUltimaMs, anaCapturaMs, atrasada, ahoraMs)
            out += if (larga) textoCorteLargo(anaUltimaMs, ahoraMs)
            else "No llegan datos nuevos de ANA${anaUltimaMs?.let { " ${Tiempo.desdeCuando(it, ahoraMs)}" } ?: ""}."
        }
        return out
    }

    /**
     * Lo que no se pudo leer para la capa Zonas (map/saludCapas.js fallasCapa con la capa "zona"): las senales de una zona
     * salen de los avisos hidrologicos de SENAMHI (latido 'rios'), de sus avisos por lluvias ('avisos') y de ANA (la ingesta
     * o el relevo). Lo de los rios de ANA de notasRiosAna (de quien es la falla, ANA atrasada, el corte largo) y la falla
     * de los lectores de avisos: detenido ("SIFEC no revisa los avisos hidrológicos de SENAMHI desde ...") o sin poder leer
     * lo principal (Salud.CRITICAS). Con el worker entero caido va un solo texto. [] si todo anda bien; sin latidos no se
     * dice que un lector fallo (la hora de ANA cuenta igual). `anaLeida` en false: caudal_actual no se pudo leer, asi que
     * no se sabe de cuando es lo ultimo de ANA (no se dice "No llegan datos nuevos de ANA": eso lo dice quien llama).
     */
    fun fallasZonas(salud0: Map<String, SaludServicio>?, anaUltimaMs: Long?, anaCapturaMs: Long?, ahoraMs: Long, anaLeida: Boolean = true): List<String> {
        val salud = salud0.orEmpty()
        val out = (if (anaLeida) notasRiosAna(salud, anaUltimaMs, anaCapturaMs, ahoraMs) else emptyList()).toMutableList()
        val viejos = NUCLEO.filter { salud[it]?.viejo == true }
        // el worker entero caido: su texto ya va (notasRiosAna lo pone si la ingesta esta entre las tareas detenidas)
        if (viejos.size >= 2) {
            val worker = fallasAna(salud, anaUltimaMs, anaCapturaMs, anaAtrasada(anaUltimaMs, ahoraMs), ahoraMs).firstOrNull { it.codigo == "sifec" }
            if (worker != null && worker.texto !in out && listOf("rios", "avisos", "ingesta").any { salud[it]?.viejo == true }) out.add(0, worker.texto)
        }
        for (servicio in listOf("avisos", "rios")) {
            val s = salud[servicio] ?: continue
            // un lector detenido solo se dice aparte si es el unico; con el worker caido ya lo dice su texto
            if (s.viejo && viejos.size >= 2) continue
            textoFalla(salud, servicio, ahoraMs)?.let { if (it !in out) out += it }
        }
        return out
    }

    /**
     * La falla de un lector en palabras (salud.js fallasDeSalud): "SIFEC no pudo leer los avisos de SENAMHI desde las
     * 08:00: puede haber avisos nuevos que no se muestran." Con la tarea detenida dice "no revisa"; sin saber desde
     * cuando, "en su última revisión (hoy 19:48)". null si el lector no falla.
     */
    fun textoFalla(salud: Map<String, SaludServicio>?, servicio: String, ahoraMs: Long): String? {
        if (!lectorFalla(salud, servicio)) return null
        val s = salud?.get(servicio) ?: return null
        val (que, cola) = QUE_LEE[servicio] ?: (servicio to null)
        val verbo = if (s.viejo) "no revisa" else "no pudo leer"
        val base = "SIFEC $verbo $que ${cuando(s, ahoraMs)}"
        return if (cola != null) "$base: $cola." else "$base."
    }

    /** La misma falla, corta (para un chip): "avisos de SENAMHI sin leer desde las 08:00". null si no falla. */
    fun textoFallaCorto(salud: Map<String, SaludServicio>?, servicio: String, ahoraMs: Long): String? {
        if (!lectorFalla(salud, servicio)) return null
        val s = salud?.get(servicio) ?: return null
        val que = QUE_CORTO[servicio] ?: servicio
        return "$que ${if (s.viejo) "sin revisar" else "sin leer"} ${cuando(s, ahoraMs)}"
    }

    private val QUE_LEE: Map<String, Pair<String, String?>> = mapOf(
        "ingesta" to ("los ríos de ANA" to null),
        "hidrometria" to ("la red hidrométrica de SENAMHI" to "las lecturas pueden estar atrasadas"),
        "avisos" to ("los avisos de SENAMHI" to "puede haber avisos nuevos que no se muestran"),
        "rios" to ("los avisos hidrológicos de SENAMHI" to "puede haber avisos de crecida que no se muestran"),
        "pronostico" to ("el pronóstico de SENAMHI" to null),
    )

    private val QUE_CORTO: Map<String, String> = mapOf(
        "ingesta" to "ríos de ANA",
        "hidrometria" to "red hidrométrica de SENAMHI",
        "avisos" to "avisos de SENAMHI",
        "rios" to "avisos hidrológicos de SENAMHI",
        "pronostico" to "pronóstico de SENAMHI",
    )

    /** "desde las 14:05" si se sabe desde cuando falla; si no, "en su última revisión (hoy 19:48)". */
    private fun cuando(s: SaludServicio, ahoraMs: Long): String = when {
        s.desdeMs != null -> Tiempo.desdeCuando(s.desdeMs, ahoraMs)
        s.tsMs != null -> "en su última revisión (${Tiempo.diaHora(s.tsMs, ahoraMs)})"
        else -> "en su última revisión"
    }

    private fun texto(e: JsonElement): String? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    /** Solo un texto JSON (ni un numero ni un objeto) y solo un `true` JSON: lo que no viene como se espera no cuenta. */
    private fun cadena(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun esVerdadero(e: JsonElement?): Boolean = (e as? JsonPrimitive)?.let { !it.isString && it.content == "true" } == true

    /** fallando_desde: un ISO o, si el worker lo guarda por parte, un objeto de ISO (se toma el mas viejo). */
    private fun fechaMinima(e: JsonElement?): Long? = when (e) {
        null, is JsonNull -> null
        is JsonPrimitive -> Tiempo.parsearMs(e.content)
        is JsonObject -> e.values.mapNotNull { fechaMinima(it) }.minOrNull()
        is JsonArray -> e.mapNotNull { fechaMinima(it) }.minOrNull()
    }
}
