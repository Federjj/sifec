package pe.simpac.app.ui.alertas

import pe.simpac.app.data.AlertaActual
import pe.simpac.app.dominio.Alertas
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Departamentos
import pe.simpac.app.dominio.GrupoAlerta
import pe.simpac.app.dominio.Lluvia
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Senamhi
import pe.simpac.app.dominio.Tiempo

/**
 * Un nivel de un aviso de SENAMHI dentro de su tarjeta: el nivel, los departamentos que cubre con ese nivel y
 * lo que dice SENAMHI para ellos (el aviso de lluvia de 24 h trae un texto por nivel).
 */
data class TramoAviso(val nivel: Nivel, val zonas: List<String>, val detalle: String?) {
    /** "Lambayeque, Piura y Tumbes". */
    val zonasTexto: String get() = Cauces.lista(zonas)

    /** "Rojo (nivel 4 de 4)": el color y el numero que SENAMHI da al nivel. */
    val nombre: String get() = TarjetasAlertas.nombreNivel(nivel)
}

/** El enlace de una tarjeta a su fuente: texto del boton y direccion (siempre la pagina actual de la fuente). */
data class EnlaceFuente(val texto: String, val url: String)

/**
 * Lo que pinta una tarjeta de la pestana Alertas.
 * - `alerta`: la fila del grupo con la hora mas reciente (tipo, referencia y hora de la linea de fuente).
 * - `nivel`: el de la etiqueta. En "Mi zona" es el de tu departamento (el aviso de 24 h trae un nivel por
 *   departamento); en "Todo el pais", el mas alto del aviso.
 * - `zonas`: los departamentos que cubre (en "Mi zona", solo el tuyo).
 * - `lineaZona`: la linea con el icono de lugar: los departamentos o, para un aviso en "Mi zona", "Aviso amarillo en
 *   Cajamarca (nivel 2 de 4)"; vacia cuando la tarjeta lista los niveles (`tramos`).
 * - `tramos`: en "Todo el pais", cada nivel de un aviso de SENAMHI con sus departamentos (solo si tiene mas de uno).
 * - `detalle`: el texto de la fuente; si los tramos dicen cosas distintas, va en cada tramo y aqui queda null.
 * - `masAltoEnOtrasZonas`: en "Mi zona", el nivel mas alto del mismo aviso en otros departamentos, si pasa al tuyo.
 */
data class TarjetaAlertaVista(
    val clave: String,
    val alerta: AlertaActual,
    val nivel: Nivel,
    val oficial: Boolean,
    val tipoTexto: String,
    val titulo: String,
    val zonas: List<String>,
    val lineaZona: String,
    val tramos: List<TramoAviso>,
    val detalle: String?,
    val masAltoEnOtrasZonas: TramoAviso?,
    val enlace: EnlaceFuente?,
)

/**
 * Las tarjetas de la pestana Alertas a partir de alerta_actual (alertas14, android8 y alertas6).
 *
 * alerta_actual trae un aviso de SENAMHI una vez por departamento, con el nivel de ese departamento (el aviso de
 * lluvia de 24 h del 18-12-2026 eran 19 filas: 3 rojas, 6 naranjas y 10 amarillas). Sobre Alertas.agrupar (un
 * grupo por referencia y nivel, como la web) los niveles de un mismo aviso se juntan en UNA tarjeta:
 * - "Todo el pais": la etiqueta lleva el nivel mas alto y la tarjeta lista cada nivel con sus departamentos
 *   ("Rojo (nivel 4 de 4): Lambayeque, Piura y Tumbes") y su texto.
 * - "Mi zona": la etiqueta y el texto son los de TU departamento ("Aviso amarillo en Cajamarca (nivel 2 de 4)",
 *   aunque el aviso sea rojo en Piura) y, si en otras zonas llega mas alto, se dice aparte con esas zonas
 *   ("En otras zonas llega a rojo (nivel 4 de 4): ..."), como la web (alertas6).
 * Asi un aviso es una tarjeta y cuenta uno: el numero del encabezado es el de las tarjetas oficiales que se ven y
 * coincide con Alertas.contar (cada aviso una vez, cada estacion una vez). Las demas alertas (una por estacion)
 * son una tarjeta cada una. Modulo puro.
 */
object TarjetasAlertas {
    /** Observatorio del SNIRH de ANA (la web enlaza el mismo: lib/alertas.js fuenteAlerta). */
    const val OBSERVATORIO_ANA = "https://snirh.ana.gob.pe/observatorioSNIRH/"

    /** Referencia con que el worker guarda el aviso de lluvia de 24 h (backend/ingesta/avisos.py). */
    const val REFERENCIA_LLUVIA_24H = "SENAMHI lluvia 24h"

    /** El color con que SENAMHI nombra el nivel de un aviso: "rojo", "naranja" o "amarillo"; null para otro nivel. */
    fun colorNivel(nivel: Nivel): String? = when (nivel) {
        Nivel.EMERGENCIA -> "rojo"
        Nivel.ALERTA -> "naranja"
        Nivel.AVISO -> "amarillo"
        else -> null
    }

    /** El numero del nivel en la escala de 4 de SENAMHI (el 1, verde, no se publica como aviso); null para otro nivel. */
    fun numeroNivel(nivel: Nivel): Int? = when (nivel) {
        Nivel.EMERGENCIA -> 4
        Nivel.ALERTA -> 3
        Nivel.AVISO -> 2
        else -> null
    }

    /** "Rojo (nivel 4 de 4)"; para un nivel fuera de la escala de SENAMHI, su etiqueta. */
    fun nombreNivel(nivel: Nivel): String {
        val color = colorNivel(nivel) ?: return nivel.etiqueta
        return "${color.replaceFirstChar { it.uppercase() }} (nivel ${numeroNivel(nivel)} de 4)"
    }

    /** "Aviso amarillo en Cajamarca (nivel 2 de 4)" (la etiqueta de la web para un aviso en "Mi zona"). */
    fun avisoEnZona(nivel: Nivel, departamento: String): String {
        val color = colorNivel(nivel) ?: return "${nivel.etiqueta} en $departamento"
        return "Aviso $color en $departamento (nivel ${numeroNivel(nivel)} de 4)"
    }

    /** "En otras zonas llega a rojo (nivel 4 de 4): Lambayeque, Piura y Tumbes." */
    fun textoOtrasZonas(t: TramoAviso): String {
        val color = colorNivel(t.nivel)
        val nivel = if (color != null) "$color (nivel ${numeroNivel(t.nivel)} de 4)" else t.nivel.etiqueta.lowercase()
        return "En otras zonas llega a $nivel: ${t.zonasTexto}."
    }

    /**
     * Las tarjetas, ya ordenadas: emergencia > alerta > aviso; oficiales primero; la mas reciente primero.
     * `departamento` null o en blanco = "Todo el pais"; si no, "Mi zona": solo lo que cubre ese departamento
     * (comparado sin tildes ni mayusculas y con alias: Departamentos.mismo).
     */
    fun tarjetas(alertas: List<AlertaActual>, departamento: String?): List<TarjetaAlertaVista> {
        val miZona = departamento?.takeIf { it.isNotBlank() }
        val grupos = Alertas.agrupar(alertas)
        val porReferencia = LinkedHashMap<String, MutableList<GrupoAlerta>>()
        val tarjetas = mutableListOf<TarjetaAlertaVista>()
        for (g in grupos) {
            if (g.alerta.tipo == "aviso") porReferencia.getOrPut(g.alerta.referencia?.trim().orEmpty()) { mutableListOf() } += g
        }
        for ((referencia, gs) in porReferencia) tarjetaAviso(referencia, gs, miZona)?.let { tarjetas += it }
        for (g in grupos) {
            if (g.alerta.tipo == "aviso") continue
            if (miZona != null && g.zonas.none { Departamentos.mismo(it, miZona) }) continue
            tarjetas += tarjetaEstacion(g, miZona)
        }
        return ordenar(tarjetas)
    }

    /** Cuantas tarjetas oficiales hay (la lluvia medida no es un aviso oficial y no cuenta). */
    fun cuantasOficiales(tarjetas: List<TarjetaAlertaVista>): Int = tarjetas.count { it.oficial }

    /** "Sin alertas ni avisos oficiales en Piura", "1 alerta o aviso oficial en ..." o "3 alertas y avisos oficiales en ...". */
    fun resumen(oficiales: Int, ambito: String): String = when (oficiales) {
        0 -> "Sin alertas ni avisos oficiales en $ambito"
        1 -> "1 alerta o aviso oficial en $ambito"
        else -> "$oficiales alertas y avisos oficiales en $ambito"
    }

    // compiladas una vez: titulo corre por cada tarjeta, tambien las de "Próximos días"
    private val NUMERO = Regex("\\d+")
    private val NUMERO_HIDRO = Regex("N\\s*\\.?\\s*[º°]\\s*(\\d+)", RegexOption.IGNORE_CASE)
    /** "Chilete (Jequetepeque)": la estacion y su rio. */
    private val ESTACION_RIO = Regex("^(.*?)\\s*\\((.*)\\)\\s*$")

    /**
     * Titulo en lenguaje claro (lib/alertas.js tituloAlerta): "Aviso de SENAMHI por lluvia en las próximas 24 horas",
     * "Aviso N.º 522 de SENAMHI", "Aviso hidrológico N.º 1935 de SENAMHI · río Pachitea" (la referencia del worker es
     * "SENAMHI hidro N.º 1935"), "Río Ucayali · estación Pucallpa" y, para la lluvia medida, "Estación Cañaveral" (sin
     * las coordenadas con que el worker arma la referencia: "CAÑAVERAL@-3.93911,-80.65058").
     */
    fun titulo(a: AlertaActual): String {
        val ref = a.referencia?.trim().orEmpty()
        return when (a.tipo) {
            "aviso" -> when {
                ref == REFERENCIA_LLUVIA_24H -> "Aviso de SENAMHI por lluvia en las próximas 24 horas"
                else -> NUMERO.find(ref)?.let { "Aviso N.º ${it.value} de SENAMHI" } ?: "Aviso de SENAMHI"
            }
            "aviso_hidro" -> {
                val numero = NUMERO_HIDRO.find(ref)?.groupValues?.get(1) ?: NUMERO.find(ref)?.value
                val base = if (numero != null) "Aviso hidrológico N.º $numero de SENAMHI" else "Aviso hidrológico de SENAMHI"
                Alertas.rioDeHidro(a)?.let { "$base · río $it" } ?: base
            }
            "lluvia" -> Lluvia.nombre(ref.substringBefore('@')).let { if (it.isBlank()) "Estación de SENAMHI" else "Estación $it" }
            else -> {
                val m = ESTACION_RIO.find(ref)
                when {
                    m == null -> ref.ifBlank { "Alerta" }
                    m.groupValues[2].trim() == "Titicaca" -> "Lago Titicaca · estación ${m.groupValues[1].trim()}"
                    else -> "Río ${m.groupValues[2].trim()} · estación ${m.groupValues[1].trim()}"
                }
            }
        }
    }

    /**
     * El enlace para verificar en la fuente (android15), siempre a la pagina actual: los avisos de SENAMHI van a su
     * lista en el observatorio (el de 24 h a la suya; el detalle de un aviso numerado usa un id que no se deduce del
     * numero), las alertas de ANA al observatorio del SNIRH y la lluvia medida a la red de estaciones de SENAMHI (no
     * es un aviso: el boton no dice "oficial"). Son las mismas paginas a las que Senamhi.urlActual lleva los enlaces
     * viejos de la web (?p=aviso-24H, ?p=aviso-meteorologico, ?p=estaciones). Otro tipo, sin enlace.
     */
    fun enlace(a: AlertaActual): EnlaceFuente? = when (a.tipo) {
        "aviso" -> EnlaceFuente(
            "Ver el aviso oficial",
            if (a.referencia?.trim() == REFERENCIA_LLUVIA_24H) Senamhi.AVISO_LLUVIAS_24H else Senamhi.AVISOS_METEOROLOGICOS,
        )
        "aviso_hidro" -> EnlaceFuente("Ver el aviso oficial", Senamhi.AVISOS_HIDROLOGICOS)
        "caudal", "nivel_bajo" -> EnlaceFuente("Ver el observatorio de ANA", OBSERVATORIO_ANA)
        "lluvia" -> EnlaceFuente("Ver la red de estaciones de SENAMHI", Senamhi.RED_ESTACIONES)
        else -> null
    }

    private fun ordenar(tarjetas: List<TarjetaAlertaVista>): List<TarjetaAlertaVista> =
        tarjetas.sortedWith(
            compareBy<TarjetaAlertaVista> { it.nivel.orden }
                .thenBy { if (it.oficial) 0 else 1 }
                .thenByDescending { Tiempo.parsearMs(it.alerta.ts) ?: 0L }
        )

    /** Los nombres sin repetir (dos formas de escribir el mismo departamento cuentan una vez), en orden alfabetico. */
    private fun sinRepetir(zonas: List<String>): List<String> {
        val unicas = mutableListOf<String>()
        for (z in zonas) if (z.isNotBlank() && unicas.none { Departamentos.mismo(it, z) }) unicas += z
        return unicas.sortedBy { Departamentos.clave(it) }
    }

    /** Un aviso de SENAMHI con todos sus niveles; null en "Mi zona" si no cubre el departamento. */
    private fun tarjetaAviso(referencia: String, grupos: List<GrupoAlerta>, miZona: String?): TarjetaAlertaVista? {
        // un tramo por nivel, del mas alto al mas bajo (dos filas con el mismo nivel escrito distinto van juntas)
        val tramos = grupos.groupBy { it.nivel }.map { (nivel, gs) ->
            TramoAviso(nivel, sinRepetir(gs.flatMap { it.zonas }), gs.firstNotNullOfOrNull { g -> g.alerta.detalle?.trim()?.takeIf { it.isNotEmpty() } })
        }.sortedBy { it.nivel.orden }
        val alerta = grupos.maxByOrNull { Tiempo.parsearMs(it.alerta.ts) ?: Long.MIN_VALUE }?.alerta ?: return null
        val comun = { nivel: Nivel, zonas: List<String>, lineaZona: String, tramosVisibles: List<TramoAviso>, detalle: String?, masAlto: TramoAviso? ->
            TarjetaAlertaVista(
                clave = "aviso:$referencia", alerta = alerta, nivel = nivel, oficial = true, tipoTexto = Alertas.tipoTexto(alerta),
                titulo = titulo(alerta), zonas = zonas, lineaZona = lineaZona, tramos = tramosVisibles, detalle = detalle,
                masAltoEnOtrasZonas = masAlto, enlace = enlace(alerta),
            )
        }
        if (miZona == null) {
            val textos = tramos.mapNotNull { it.detalle }.distinct()
            val unSoloTexto = textos.size <= 1
            val zonas = sinRepetir(tramos.flatMap { it.zonas })
            val varios = tramos.size > 1
            return comun(
                tramos.first().nivel,
                zonas,
                if (varios) "" else Cauces.lista(zonas),
                if (varios) (if (unSoloTexto) tramos.map { it.copy(detalle = null) } else tramos) else emptyList(),
                if (unSoloTexto) textos.firstOrNull() else null,
                null,
            )
        }
        val tuyo = tramos.firstOrNull { t -> t.zonas.any { Departamentos.mismo(it, miZona) } } ?: return null
        val zonaTuya = tuyo.zonas.first { Departamentos.mismo(it, miZona) }
        val masAlto = tramos.firstOrNull { it.nivel.orden < tuyo.nivel.orden }
        return comun(tuyo.nivel, listOf(zonaTuya), avisoEnZona(tuyo.nivel, zonaTuya), emptyList(), tuyo.detalle, masAlto)
    }

    /** Una alerta de una estacion (rio de ANA o lluvia medida): su tarjeta tal cual. */
    private fun tarjetaEstacion(g: GrupoAlerta, miZona: String?): TarjetaAlertaVista {
        val a = g.alerta
        val zonas = if (miZona == null) g.zonas else g.zonas.filter { Departamentos.mismo(it, miZona) }.ifEmpty { g.zonas }
        return TarjetaAlertaVista(
            clave = "${a.tipo}:${a.referencia}:${Departamentos.clave(a.zona)}",
            alerta = a,
            nivel = g.nivel,
            oficial = g.oficial,
            tipoTexto = if (g.oficial) Alertas.tipoTexto(a) else "No oficial",
            titulo = titulo(a),
            zonas = zonas,
            lineaZona = Cauces.lista(zonas),
            tramos = emptyList(),
            detalle = a.detalle?.trim()?.takeIf { it.isNotEmpty() },
            masAltoEnOtrasZonas = null,
            enlace = enlace(a),
        )
    }
}
