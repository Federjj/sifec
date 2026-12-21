package pe.simpac.app.dominio

import pe.simpac.app.data.AlertaActual

/**
 * Una tarjeta de la lista de alertas: un aviso de SENAMHI (que llega una vez por departamento que cubre) con
 * todos sus departamentos en `zonas`, o una alerta de una estacion. `alerta.ts` es la hora mas reciente del
 * grupo (lib/alertas.js agruparAlertas).
 */
data class GrupoAlerta(val alerta: AlertaActual, val zonas: List<String>) {
    val nivel: Nivel get() = Alertas.nivelDe(alerta)
    val oficial: Boolean get() = Alertas.esOficial(alerta)

    /** "Cajamarca, La Libertad y Piura" (o "" sin departamento). */
    val zonasTexto: String get() = Cauces.lista(zonas)
}

/**
 * Reglas de la lista de alertas (las mismas de frontend/src/lib/alertas.js y lib/nivel.js):
 * - la lluvia medida (tipo 'lluvia') NO es oficial y siempre vale "aviso", venga como venga;
 * - un rio muy bajo (tipo 'nivel_bajo') tambien es como mucho "aviso" (en la web, nivel.js nivelEfectivo);
 * - un aviso hidrologico de SENAMHI (tipo 'aviso_hidro', desde el 18-12-2026: backend/ingesta/rios.py) llega
 *   en el departamento de su estacion; si esa estacion queda lejos de la ciudad de referencia (en_capital =
 *   false) cuenta como "aviso" para el departamento (nivelEnZona), como en el titular y el push;
 * - orden: emergencia > alerta > aviso; dentro del nivel, oficiales primero; despues la mas reciente;
 * - un aviso de SENAMHI llega una vez por departamento: en la lista se junta en una tarjeta (agrupar) y en
 *   los conteos se cuenta una vez (contar).
 */
object Alertas {
    private val COLOR_AVISO = mapOf("aviso" to "amarillo", "alerta" to "naranja", "emergencia" to "rojo")
    private val ORDEN_COLOR = listOf("amarillo", "naranja", "rojo")

    /** Un aviso que cubre al menos esta fraccion de las estaciones del departamento cuenta entero (backend/ingesta/titular.py). */
    const val COBERTURA_ENTERA = 0.25

    /** Lo que backend/ingesta/rios.py pone en el detalle de un aviso hidrologico naranja o rojo que no dice el sentido. */
    const val SIN_SENTIDO = "no indica si es crecida o descenso"
    private val COLOR_DETALLE = Regex("aviso hidrol[oó]gico (amarillo|naranja|rojo)\\b", RegexOption.IGNORE_CASE)

    fun esOficial(a: AlertaActual): Boolean = a.tipo != "lluvia"

    /** El nivel de la fila tal como la publica la fuente (la etiqueta de su tarjeta), con la lluvia medida y el rio muy bajo como mucho "aviso". */
    fun nivelDe(a: AlertaActual): Nivel = when (a.tipo) {
        "lluvia", "nivel_bajo" -> Nivel.AVISO
        else -> when (val n = Nivel.desde(a.nivel)) {
            Nivel.EMERGENCIA, Nivel.ALERTA, Nivel.AVISO -> n
            else -> Nivel.AVISO
        }
    }

    /**
     * Si la fila cuenta con su nivel entero en todo el departamento (titular.py _llega_entero): llega a la ciudad de
     * referencia (en_capital), es un aviso que cubre al menos COBERTURA_ENTERA del departamento, o no se sabe ninguna
     * de las dos cosas (filas de un worker de antes de esas columnas: como antes).
     */
    fun llegaEntero(a: AlertaActual): Boolean {
        if (a.en_capital == true) return true
        val cobertura = a.cobertura
        if (a.tipo == "aviso" && cobertura != null && cobertura >= COBERTURA_ENTERA) return true
        return a.en_capital == null && cobertura == null
    }

    /**
     * Lo que la fila suma al semaforo del departamento: nivelDe, salvo un aviso hidrologico en alerta o emergencia
     * cuya estacion no llega a la ciudad de referencia, que cuenta como "aviso" (un rio de otra provincia no vuelve
     * EMERGENCIA todo el departamento; Inicio sube la zona con la distancia real a la estacion cuando la conoce).
     * Los avisos por lluvias y las alertas de ANA siguen con su nivel entero, como en la web.
     */
    fun nivelEnZona(a: AlertaActual): Nivel {
        val n = nivelDe(a)
        return if (a.tipo == "aviso_hidro" && (n == Nivel.ALERTA || n == Nivel.EMERGENCIA) && !llegaEntero(a)) Nivel.AVISO else n
    }

    /**
     * Nivel de una zona por sus alertas vigentes (lib/nivel.js nivelDeAlertas): el mas alto que cuenta en el
     * departamento (nivelEnZona), con la lluvia medida y el rio muy bajo como mucho "aviso"; sin alertas, NORMAL.
     * Ojo: NORMAL aqui solo dice que no hay alertas; si la zona tiene algo que revisar lo decide Semaforo.nivelZona
     * (sin cobertura, "sin datos").
     */
    fun nivelDeAlertas(alertas: List<AlertaActual>): Nivel =
        if (alertas.isEmpty()) Nivel.NORMAL else Nivel.maximo(alertas.map { nivelEnZona(it) })

    /**
     * El color oficial de un aviso hidrologico: el de su detalle ("SENAMHI emitió un aviso hidrológico rojo ..."), porque
     * rios.py guarda con nivel 'aviso' los naranja y rojo que no dicen si el rio crece o baja; sin color en el
     * detalle, el de su nivel (titular.py _color_hidro).
     */
    fun colorHidro(a: AlertaActual): String =
        COLOR_DETALLE.find(a.detalle.orEmpty())?.groupValues?.get(1)?.lowercase() ?: a.nivel?.let { COLOR_AVISO[it] } ?: "amarillo"

    /** El aviso hidrologico no dice si el rio crece o baja (rios.py lo deja como "aviso" aunque sea naranja o rojo). */
    fun hidroSinSentido(a: AlertaActual): Boolean = a.detalle.orEmpty().contains(SIN_SENTIDO, ignoreCase = true)

    /** Clave de una alerta de estacion (todo lo que no es un aviso por lluvias): la misma en agrupar y en contar. */
    private fun claveEstacion(a: AlertaActual): String = "${a.tipo}:${a.referencia?.trim().orEmpty()}:${Departamentos.clave(a.zona)}"

    fun ordenar(alertas: List<AlertaActual>): List<AlertaActual> =
        alertas.sortedWith(
            compareBy<AlertaActual> { nivelDe(it).orden }
                .thenBy { if (esOficial(it)) 0 else 1 }
                .thenByDescending { Tiempo.parsearMs(it.ts) ?: 0L }
        )

    /** Las del departamento (se compara el nombre canonico: sin tildes, mayusculas ni puntuacion, con alias). */
    fun deZona(alertas: List<AlertaActual>, departamento: String): List<AlertaActual> =
        alertas.filter { Departamentos.mismo(it.zona, departamento) }

    /** Cuantas oficiales hay (nunca cuenta la lluvia medida). Cuenta filas: para el total que se muestra, contar(). */
    fun cuantasOficiales(alertas: List<AlertaActual>): Int = alertas.count { esOficial(it) }

    /**
     * Cuantas alertas y avisos oficiales hay (lib/nivel.js contar): cada aviso de SENAMHI una sola vez aunque cubra
     * 19 departamentos (por su referencia, sin espacios de mas) y cada alerta de estacion una vez por tipo, referencia
     * y departamento (la clave de agrupar: dos filas de la misma estacion son una tarjeta y cuentan una). La lluvia
     * medida no cuenta: no es un aviso oficial.
     */
    fun contar(alertas: List<AlertaActual>): Int =
        alertas.filter { it.tipo != "aviso" && it.tipo != "lluvia" }.map { claveEstacion(it) }.toSet().size +
            alertas.filter { it.tipo == "aviso" }.map { it.referencia?.trim().orEmpty() }.toSet().size

    /**
     * Junta las filas en tarjetas (lib/alertas.js agruparAlertas): un aviso de SENAMHI por referencia y nivel, con
     * todos sus departamentos; las demas (una por estacion y departamento) quedan como estan. Conserva el orden de
     * llegada; la hora del grupo es la mas reciente.
     */
    fun agrupar(alertas: List<AlertaActual>): List<GrupoAlerta> {
        val porClave = LinkedHashMap<String, Pair<AlertaActual, MutableList<String>>>()
        for (a in alertas) {
            val clave = if (a.tipo == "aviso") "aviso:${a.referencia?.trim().orEmpty()}:${a.nivel}" else claveEstacion(a)
            val previa = porClave[clave]
            if (previa == null) {
                porClave[clave] = a to (a.zona?.takeIf { it.isNotBlank() }?.let { mutableListOf(it) } ?: mutableListOf())
            } else {
                val (p, zonas) = previa
                val z = a.zona
                if (!z.isNullOrBlank() && zonas.none { Departamentos.mismo(it, z) }) zonas += z
                val ms = Tiempo.parsearMs(a.ts)
                val msPrevia = Tiempo.parsearMs(p.ts)
                if (ms != null && (msPrevia == null || ms > msPrevia)) porClave[clave] = p.copy(ts = a.ts) to zonas
            }
        }
        return porClave.values.map { (a, zonas) -> GrupoAlerta(a, zonas.toList()) }
    }

    /** Las tarjetas en orden: emergencia > alerta > aviso; oficiales primero; la mas reciente primero. */
    fun ordenarGrupos(grupos: List<GrupoAlerta>): List<GrupoAlerta> =
        grupos.sortedWith(
            compareBy<GrupoAlerta> { it.nivel.orden }
                .thenBy { if (it.oficial) 0 else 1 }
                .thenByDescending { Tiempo.parsearMs(it.alerta.ts) ?: 0L }
        )

    /**
     * La lista para pintar (lib/alertas.js prepararAlertas): agrupada, filtrada por departamento si se pide ("Mi
     * zona": las tarjetas que cubren el departamento, mirando todas sus zonas) y ordenada.
     */
    fun preparar(alertas: List<AlertaActual>, departamento: String? = null): List<GrupoAlerta> {
        val grupos = agrupar(alertas)
        val filtrados = if (departamento.isNullOrBlank()) grupos else grupos.filter { g -> g.zonas.any { Departamentos.mismo(it, departamento) } }
        return ordenarGrupos(filtrados)
    }

    private fun n(k: Int, uno: String, varios: String) = "$k ${if (k == 1) uno else varios}"

    // el rio que nombra un aviso hidrologico (titular.py _RIO): "... por crecida del río Pachitea (estación ..."
    private val RIO = Regex("\\bR[IÍ]O\\s+(\\p{L}.*?)(?:\\s+[-–—]|\\s*[,;:()]|\\s+EN\\s|\\s+ESTACI|\\s+HASTA\\s|\\.\\s|\\.$|$)", RegexOption.IGNORE_CASE)
    private val PALABRAS_MENORES = setOf("de", "del", "la", "las", "los", "el", "y")

    /**
     * El rio de un aviso hidrologico, de su detalle o su referencia, como nombre propio ("SANTA EULALIA DE LA SIERRA" ->
     * "Santa Eulalia de la Sierra", "CHANCAY-HUARAL" -> "Chancay-Huaral"); null si no lo nombra.
     */
    fun rioDeHidro(a: AlertaActual): String? {
        for (texto in listOf(a.detalle, a.referencia)) {
            val nombre = RIO.find(texto.orEmpty())?.groupValues?.get(1)?.trim() ?: continue
            if (nombre.length in 2..40) {
                return nombre.lowercase().split(Regex("\\s+"))
                    .mapIndexed { k, p ->
                        if (k > 0 && p in PALABRAS_MENORES) p
                        else p.split('-').joinToString("-") { s -> s.replaceFirstChar { it.uppercase() } }
                    }
                    .joinToString(" ")
            }
        }
        return null
    }

    /**
     * Los avisos hidrologicos en la frase de la zona (titular.py _texto_hidro), con su color oficial: "aviso
     * hidrológico naranja de SENAMHI por el río Pachitea" (o "por un río"), mas ", que no dice si el río crece o baja"
     * si SENAMHI no lo dice y ", en otra parte del departamento" si su estacion no llega a la ciudad de referencia (por
     * eso cuenta como aviso); varios: "2 avisos hidrológicos de SENAMHI por ríos (el más alto, rojo)".
     */
    private fun textoHidro(hidro: List<AlertaActual>): String {
        val porAviso = hidro.groupBy { it.referencia?.trim().orEmpty() }.values
            .map { filas -> filas.maxBy { ORDEN_COLOR.indexOf(colorHidro(it)) } }
        val parcial = { a: AlertaActual -> nivelEnZona(a).orden > nivelDe(a).orden }
        if (porAviso.size == 1) {
            val a = porAviso.first()
            var texto = "aviso hidrológico ${colorHidro(a)} de SENAMHI " + (rioDeHidro(a)?.let { "por el río $it" } ?: "por un río")
            if (hidroSinSentido(a)) texto += ", que no dice si el río crece o baja"
            if (parcial(a)) texto += ", en otra parte del departamento"
            return texto
        }
        val peor = porAviso.map { colorHidro(it) }.maxBy { ORDEN_COLOR.indexOf(it) }
        val deEse = porAviso.filter { colorHidro(it) == peor }
        val nota = when {
            deEse.all { parcial(it) } -> ", en otra parte del departamento"
            deEse.all { hidroSinSentido(it) } -> ", sin decir si el río crece o baja"
            else -> ""
        }
        return "${porAviso.size} avisos hidrológicos de SENAMHI por ríos (el más alto, $peor$nota)"
    }

    /**
     * Lo que dicen las alertas en una frase (lib/nivel.js describir): "aviso naranja de SENAMHI por lluvias,
     * vigente o por empezar, aviso hidrológico rojo de SENAMHI por el río Pachitea y 1 río en alerta". null sin alertas.
     */
    fun describir(alertas: List<AlertaActual>): String? {
        val partes = mutableListOf<String>()
        val avisos = alertas.filter { it.tipo == "aviso" }
        if (avisos.isNotEmpty()) {
            val cuantos = avisos.map { it.referencia?.trim().orEmpty() }.toSet().size
            val peor = listOf("emergencia", "alerta", "aviso").firstOrNull { nv -> avisos.any { it.nivel == nv } }?.let { COLOR_AVISO[it] }
            partes += if (cuantos == 1) {
                "aviso ${peor?.let { "$it " } ?: ""}de SENAMHI por lluvias, vigente o por empezar"
            } else {
                "$cuantos avisos de SENAMHI por lluvias, vigentes o por empezar" + (peor?.let { " (el más alto, $it)" } ?: "")
            }
        }
        val hidro = alertas.filter { it.tipo == "aviso_hidro" }
        if (hidro.isNotEmpty()) partes += textoHidro(hidro)
        for (nivel in listOf("emergencia", "alerta")) {
            val rios = alertas.count { it.tipo == "caudal" && it.nivel == nivel }
            if (rios > 0) partes += "${n(rios, "río", "ríos")} en $nivel"
        }
        val bajos = alertas.count { it.tipo == "nivel_bajo" }
        if (bajos > 0) partes += n(bajos, "río muy bajo", "ríos muy bajos")
        val lluvia = alertas.filter { it.tipo == "lluvia" }.map { it.referencia }.toSet().size
        if (lluvia > 0) partes += "lluvia por encima de la referencia de SENAMHI en ${n(lluvia, "estación", "estaciones")}"
        val otras = alertas.count { it.tipo !in setOf("aviso", "aviso_hidro", "caudal", "nivel_bajo", "lluvia") }
        if (otras > 0) partes += n(otras, "alerta de otro tipo", "alertas de otro tipo")
        return when (partes.size) {
            0 -> null
            1 -> partes[0]
            else -> partes.dropLast(1).joinToString(", ") + " y " + partes.last()
        }
    }

    /** Que tipo de cosa es, en lenguaje claro (un tipo nuevo del backend nunca se muestra con su nombre interno). */
    fun tipoTexto(a: AlertaActual): String = when (a.tipo) {
        "aviso" -> "Aviso de SENAMHI"
        "aviso_hidro" -> "Aviso hidrológico de SENAMHI"
        "caudal" -> "Río sobre su nivel (ANA)"
        "nivel_bajo" -> "Río muy bajo (ANA)"
        "lluvia" -> "Lluvia medida (no es un aviso oficial)"
        else -> "Alerta oficial"
    }

    /** De donde sale el dato. */
    fun fuenteTexto(a: AlertaActual): String = when (a.tipo) {
        "aviso", "aviso_hidro" -> "SENAMHI"
        "caudal", "nivel_bajo" -> "ANA"
        "lluvia" -> "estación de SENAMHI, comparada con su referencia por SIFEC"
        else -> "fuente oficial"
    }
}
