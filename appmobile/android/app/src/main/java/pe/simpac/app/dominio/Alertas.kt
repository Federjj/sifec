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
 * - un aviso de SENAMHI por lluvias, un aviso hidrologico (tipo 'aviso_hidro', desde el 18-12-2026:
 *   backend/ingesta/rios.py) o un rio de ANA (tipo 'caudal') en alerta o emergencia que no llega entero al
 *   departamento (llegaEntero: ni a la ciudad de referencia ni, un aviso por lluvias, a un cuarto de sus estaciones)
 *   cuenta como "aviso" para el departamento (nivelEnZona), como nivel.js nivelEfectivo, el titular y el push;
 * - orden: emergencia > alerta > aviso; dentro del nivel, oficiales primero; despues la mas reciente;
 * - un aviso de SENAMHI llega una vez por departamento: en la lista se junta en una tarjeta (agrupar) y en
 *   los conteos se cuenta una vez (contar).
 */
object Alertas {
    private val COLOR_AVISO = mapOf("aviso" to "amarillo", "alerta" to "naranja", "emergencia" to "rojo")
    private val ORDEN_COLOR = listOf("amarillo", "naranja", "rojo")
    private val ORDEN_NIVEL = listOf("aviso", "alerta", "emergencia")

    /** Los tipos que cuentan como "aviso" en el departamento si no llegan enteros (nivel.js nivelEfectivo). */
    private val PARCIALES = setOf("aviso", "aviso_hidro", "caudal")
    private val TIPOS_CONOCIDOS = setOf("aviso", "aviso_hidro", "caudal", "nivel_bajo", "lluvia")

    /** Un aviso que cubre al menos esta fraccion de las estaciones del departamento cuenta entero (backend/ingesta/titular.py). */
    const val COBERTURA_ENTERA = 0.25

    /**
     * Lo que backend/ingesta/rios.py (detalle_alerta) pone en el detalle de un aviso hidrologico que no dice el sentido, de
     * cualquier color: desde el 22-12-2026 el amarillo tambien crea su alerta, como el naranja y el rojo (_con_alerta).
     */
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
     * Lo que la fila suma al semaforo del departamento (nivel.js nivelEfectivo y titular.py _efectivo): nivelDe, salvo
     * un aviso por lluvias, un aviso hidrologico o un rio de ANA en alerta o emergencia que no llega entero al
     * departamento (llegaEntero), que cuenta como "aviso": un aviso naranja que cubre el 10 % de Lima y no su capital,
     * o un rio de otra provincia, no vuelven ALERTA o EMERGENCIA todo el departamento (Inicio sube la zona con la
     * distancia real a la estacion cuando la conoce).
     */
    fun nivelEnZona(a: AlertaActual): Nivel {
        val n = nivelDe(a)
        return if (a.tipo in PARCIALES && (n == Nivel.ALERTA || n == Nivel.EMERGENCIA) && !llegaEntero(a)) Nivel.AVISO else n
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
     * rios.py guarda con nivel 'aviso' los que no dicen si el rio crece o baja, de cualquier color (amarillo, naranja o
     * rojo); sin color en el detalle, el de su nivel (titular.py _color_hidro).
     */
    fun colorHidro(a: AlertaActual): String =
        COLOR_DETALLE.find(a.detalle.orEmpty())?.groupValues?.get(1)?.lowercase() ?: a.nivel?.let { COLOR_AVISO[it] } ?: "amarillo"

    /** El aviso hidrologico no dice si el rio crece o baja (rios.py lo deja como "aviso", sea amarillo, naranja o rojo). */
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

    // ---- las alertas de un departamento en palabras (nivel.js describir; titular.py _describir) ----

    private fun ordenNivel(n: String?): Int = ORDEN_NIVEL.indexOf(n)

    /** "amarillo", "naranja" o "rojo" de un nivel de alerta_actual; null si no es uno de ellos. */
    private fun colorDe(n: String?): String? = n?.let { COLOR_AVISO[it] }

    private fun nivelTexto(n: Nivel): String = when (n) {
        Nivel.EMERGENCIA -> "emergencia"
        Nivel.ALERTA -> "alerta"
        else -> "aviso"
    }

    /**
     * Un aviso de SENAMHI (por lluvias o hidrologico) agrupado por referencia en un departamento (nivel.js
     * agruparAvisos): `nivel`, el oficial mas alto (con su fila); `efectivo`, el mas alto con el que cuenta
     * (nivelEnZona); `parcial`, el oficial es mayor que el que cuenta (llega solo a una parte del departamento).
     */
    private class AvisoAgrupado(
        val nivel: String?,
        val efectivo: Nivel,
        val fila: AlertaActual,
        val zonas: List<String>,
        val zonasPico: List<String>,
    ) {
        val parcial: Boolean get() = ordenNivel(nivel) > ordenNivel(nivelTexto(efectivo))
    }

    private fun agruparAvisos(alertas: List<AlertaActual>, tipo: String): List<AvisoAgrupado> {
        val grupos = LinkedHashMap<String, MutableList<AlertaActual>>()
        for (a in alertas) if (a.tipo == tipo) grupos.getOrPut(a.referencia ?: "") { mutableListOf() } += a
        fun zonas(filas: List<AlertaActual>) = filas.mapNotNull { it.zona?.takeIf { z -> z.isNotBlank() } }.distinct()
        return grupos.keys.sorted().map { ref ->
            val filas = grupos.getValue(ref)
            var fila = filas.first()
            for (a in filas.drop(1)) if (ordenNivel(a.nivel) > ordenNivel(fila.nivel)) fila = a
            AvisoAgrupado(
                nivel = fila.nivel,
                efectivo = Nivel.maximo(filas.map { nivelEnZona(it) }),
                fila = fila,
                zonas = zonas(filas),
                zonasPico = zonas(filas.filter { it.nivel == fila.nivel }),
            )
        }
    }

    /**
     * "a 120 km de Pucallpa": de la fila (con punto) a la ciudad de referencia de su departamento (nivel.js lejos y
     * distanciaCiudad); sin punto, "en otra parte de Ucayali".
     */
    private fun lejos(a: AlertaActual, donde: String): String {
        val c = Departamentos.porNombre(a.zona)
        val lat = a.lat
        val lon = a.lon
        if (c == null || lat == null || lon == null) return "en otra parte de $donde"
        return "a ${Math.round(Geo.distanciaKm(lat, lon, c.lat, c.lon))} km de ${c.capital}"
    }

    /** El departamento de la frase o, sin el, los de lo que se describe ("Cajamarca y Piura", "3 departamentos"). */
    private fun donde(departamento: String?, zonas: List<String>): String = departamento ?: when {
        zonas.isEmpty() -> "su departamento"
        zonas.size <= 2 -> Cauces.lista(zonas)
        else -> "${zonas.size} departamentos"
    }

    /**
     * Los avisos de SENAMHI por lluvias (nivel.js textoAvisos; titular.py _texto_avisos): "aviso naranja de SENAMHI por
     * lluvias", "aviso naranja de SENAMHI por lluvias en parte de Lima" (cuenta como aviso), "aviso naranja de SENAMHI
     * por lluvias (rojo en parte de Cajamarca)" o "2 avisos de SENAMHI por lluvias (el más alto, naranja, en parte de
     * Lima)".
     */
    private fun textoAvisos(avisos: List<AvisoAgrupado>, departamento: String?): String {
        if (avisos.size == 1) {
            val a = avisos.first()
            val color = colorDe(a.nivel) ?: a.nivel ?: "amarillo"
            val d = donde(departamento, a.zonasPico.ifEmpty { a.zonas })
            return when {
                !a.parcial -> "aviso $color de SENAMHI por lluvias"
                a.efectivo == Nivel.AVISO -> "aviso $color de SENAMHI por lluvias en parte de $d"
                else -> "aviso ${colorDe(nivelTexto(a.efectivo))} de SENAMHI por lluvias ($color en parte de $d)"
            }
        }
        val peor = avisos.map { it.nivel }.maxBy { ordenNivel(it) }
        val pico = avisos.filter { it.nivel == peor }
        val enParte = pico.all { it.parcial }
        val nota = if (enParte) ", en parte de ${donde(departamento, pico.flatMap { it.zonasPico.ifEmpty { it.zonas } }.distinct())})" else ")"
        return "${avisos.size} avisos de SENAMHI por lluvias (el más alto, ${colorDe(peor) ?: peor}$nota"
    }

    /**
     * Los avisos hidrologicos (nivel.js textoHidro; titular.py _texto_hidro), con su color oficial: "aviso hidrológico
     * naranja de SENAMHI por el río Pachitea", mas ", que no dice si el río crece o baja" si SENAMHI no lo dice y ", a
     * 120 km de Pucallpa" si llega solo a una parte del departamento (por eso cuenta como aviso); varios: "2 avisos
     * hidrológicos de SENAMHI (el más alto, rojo)", con la nota que compartan los del color mas alto.
     */
    private fun textoHidro(hidro: List<AvisoAgrupado>, departamento: String?): String {
        if (hidro.size == 1) {
            val h = hidro.first()
            var texto = "aviso hidrológico ${colorHidro(h.fila)} de SENAMHI" + (rioDeHidro(h.fila)?.let { " por el río $it" } ?: "")
            if (hidroSinSentido(h.fila)) texto += ", que no dice si el río crece o baja"
            if (h.parcial) texto += ", ${lejos(h.fila, donde(departamento, h.zonas))}"
            return texto
        }
        val peor = hidro.map { colorHidro(it.fila) }.maxBy { ORDEN_COLOR.indexOf(it) }
        val deEse = hidro.filter { colorHidro(it.fila) == peor }
        val nota = when {
            deEse.all { it.parcial } -> ", en parte de ${donde(departamento, deEse.flatMap { it.zonas }.distinct())}"
            deEse.all { hidroSinSentido(it.fila) } -> ", sin decir si el río crece o baja"
            else -> ""
        }
        return "${hidro.size} avisos hidrológicos de SENAMHI (el más alto, $peor$nota)"
    }

    /** "Chilete (Jequetepeque)" -> ("Chilete", "Jequetepeque"); sin parentesis, (referencia, null) (nivel.js estacionRio). */
    private val ESTACION_RIO = Regex("^\\s*(.+?)\\s*\\(([^()]+)\\)\\s*$")

    /**
     * Los rios de ANA en crecida (nivel.js textosRios; titular.py _textos_rios): por nivel, "2 ríos en emergencia según
     * ANA" si llegan enteros, y los lejanos aparte (cuentan como aviso): "río Ucayali en alerta según ANA en Requena, a
     * 412 km de Pucallpa" o "3 ríos en alerta según ANA en otras partes de Ucayali". Llega entero el que cuenta con su nivel
     * para `enZona`. Los que confirmaron telefonos con la app, "1 río en alerta según lo que teléfonos con la app SIFEC
     * leyeron de ANA"; los lejanos, con la fuente al final ("río Ucayali en alerta en Requena, a 412 km de Pucallpa, según lo
     * que teléfonos ..."): delante de la estacion se leeria que los telefonos estaban ahi.
     */
    private fun textosRios(alertas: List<AlertaActual>, departamento: String?, enZona: (AlertaActual) -> Nivel): List<String> {
        val rios = alertas.filter { it.tipo == "caudal" }
        val partes = mutableListOf<String>()
        for (nivel in listOf("emergencia", "alerta")) {
            val delNivel = rios.filter { it.nivel == nivel }
            val (lejanos, enteros) = delNivel.partition { nivelTexto(enZona(it)) != nivel }
            if (enteros.isNotEmpty()) partes += "${n(enteros.size, "río", "ríos")} en $nivel ${segun(enteros)}"
            val d = donde(departamento, lejanos.mapNotNull { it.zona?.takeIf { z -> z.isNotBlank() } }.distinct())
            val fuente = segun(lejanos)
            val deAna = fuente == FuenteTelefonos.SEGUN_ANA
            if (lejanos.size == 1) {
                val r = lejanos.first()
                val m = ESTACION_RIO.find(r.referencia.orEmpty())
                val estacion = m?.groupValues?.get(1) ?: r.referencia.orEmpty().trim()
                val rio = m?.groupValues?.get(2)?.trim()?.let { "río $it" } ?: "un río"
                val enEstacion = "en ${estacion.ifBlank { r.referencia.orEmpty() }}, ${lejos(r, d)}"
                partes += if (deAna) "$rio en $nivel $fuente $enEstacion" else "$rio en $nivel $enEstacion, $fuente"
            } else if (lejanos.isNotEmpty()) {
                partes += if (deAna) "${lejanos.size} ríos en $nivel $fuente en otras partes de $d" else "${lejanos.size} ríos en $nivel en otras partes de $d, $fuente"
            }
        }
        return partes
    }

    /**
     * "según ANA" o, si alguna de las filas la confirmaron telefonos con la app, quien leyo la lectura (nivel.js segun;
     * titular.py _segun): en la duda no se dice que SIFEC la leyo de ANA.
     */
    private fun segun(filas: List<AlertaActual>): String = FuenteTelefonos.segun(filas.any { FuenteTelefonos.es(it) })

    /**
     * Lo que dicen las alertas de `departamento` en una frase (nivel.js describir; titular.py _describir): "aviso amarillo
     * de SENAMHI por lluvias, aviso hidrológico rojo de SENAMHI por el río Pachitea, 1 río en emergencia según ANA, 2 ríos
     * muy bajos según ANA y lluvia por encima de la referencia de SENAMHI en 3 estaciones". Lo que llega solo a una
     * parte del departamento lo dice ("en parte de Lima", "a 120 km de Pucallpa"). Sin `departamento`, "en parte de"
     * nombra los departamentos de cada caso. `enZona`: lo que cada rio de ANA pone en la zona (ZonaAhora.nivelEnZona, por la
     * distancia a su estacion: uno a pocos km de ti cuenta entero aunque no llegue a la capital); sin el, la regla del
     * departamento. null sin alertas.
     */
    fun describir(alertas: List<AlertaActual>, departamento: String? = null, enZona: (AlertaActual) -> Nivel = ::nivelEnZona): String? {
        val partes = mutableListOf<String>()
        val avisos = agruparAvisos(alertas, "aviso")
        if (avisos.isNotEmpty()) partes += textoAvisos(avisos, departamento)
        val hidro = agruparAvisos(alertas, "aviso_hidro")
        if (hidro.isNotEmpty()) partes += textoHidro(hidro, departamento)
        partes += textosRios(alertas, departamento, enZona)
        val bajos = alertas.filter { it.tipo == "nivel_bajo" }
        if (bajos.isNotEmpty()) partes += "${n(bajos.size, "río muy bajo", "ríos muy bajos")} ${segun(bajos)}"
        val lluvia = alertas.filter { it.tipo == "lluvia" }.map { it.referencia }.toSet().size
        if (lluvia > 0) partes += "lluvia por encima de la referencia de SENAMHI en ${n(lluvia, "estación", "estaciones")}"
        val otras = alertas.count { it.tipo !in TIPOS_CONOCIDOS }
        if (otras > 0) partes += n(otras, "alerta de otro tipo", "alertas de otro tipo")
        return when (partes.size) {
            0 -> null
            1 -> partes[0]
            else -> partes.dropLast(1).joinToString(", ") + " y " + partes.last()
        }
    }

    /**
     * Que tipo de cosa es, en lenguaje claro (un tipo nuevo del backend nunca se muestra con su nombre interno). La alerta de
     * rio que confirmaron telefonos con la app no dice "(ANA)" a secas: de donde llego lo dicen su detalle y su fuente.
     */
    fun tipoTexto(a: AlertaActual): String = when (a.tipo) {
        "aviso" -> "Aviso de SENAMHI"
        "aviso_hidro" -> "Aviso hidrológico de SENAMHI"
        "caudal" -> if (FuenteTelefonos.es(a)) "Río sobre su nivel" else "Río sobre su nivel (ANA)"
        "nivel_bajo" -> if (FuenteTelefonos.es(a)) "Río muy bajo" else "Río muy bajo (ANA)"
        "lluvia" -> "Lluvia medida (no es un aviso oficial)"
        else -> "Alerta oficial"
    }

    /** De donde sale el dato: de un rio, "ANA" o "ANA, desde teléfonos con la app SIFEC" (lib/alertas.js fuenteAlerta). */
    fun fuenteTexto(a: AlertaActual): String = when (a.tipo) {
        "aviso", "aviso_hidro" -> "SENAMHI"
        "caudal", "nivel_bajo" -> FuenteTelefonos.fuente(FuenteTelefonos.es(a))
        "lluvia" -> "estación de SENAMHI, comparada con su referencia por SIFEC"
        else -> "fuente oficial"
    }
}
