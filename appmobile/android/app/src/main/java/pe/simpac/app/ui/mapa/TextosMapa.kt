package pe.simpac.app.ui.mapa

import pe.simpac.app.data.CaudalActual
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.EstadoZona
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.Tiempo

/**
 * Textos del mapa que salen de los datos: el chip de tu zona, la nota y la fuente de la capa Rios y el chip de las
 * capas que no se pudieron cargar. Nunca presentan como calma un dato que falta o que esta viejo. Modulo puro.
 */
object TextosMapa {
    /**
     * Las menciones de la hoja del Mashcon en su orden: primero (`first`) lo que falta o esta viejo ("ANA no tiene una
     * medición reciente de la estación de este río: ..."), antes de la medicion; despues (`second`) el otro aviso
     * hidrologico ("SENAMHI emitió además un aviso hidrológico rojo para el río ...", EstadoZona.otroHidro), tras las
     * senales: va junto al aviso al que se suma, como en las hojas de las zonas (zonasRio.js popupZonaRio).
     */
    fun mencionesMashcon(e: EstadoZona): Pair<List<String>, List<String>> {
        val ademas = e.otroHidro?.texto ?: return e.menciones to emptyList()
        return e.menciones.partition { it != ademas }
    }

    /**
     * El chip con el nivel de tu zona (android1): el nivel lo calcula Semaforo.zona, la misma funcion y los mismos datos
     * que el disco de Inicio (alertas oficiales, rios vigilados, rios con trazo cercanos, cobertura de ANA y de la lluvia,
     * latidos de los lectores). "Aviso en Cajamarca"; sin nivel conocido, "Sin datos de Cajamarca" con el motivo si se
     * sabe ("Sin datos de Cajamarca: ANA no envía mediciones desde ayer a las 08:00"; en un corte largo de ANA, "Sin datos
     * de Junín: ríos sin datos de ANA desde el 19 dic"), nunca "Normal" por algo no medido.
     * Con un lector de SENAMHI caido, el nivel conocido lo dice: "Alerta en Cajamarca; avisos de SENAMHI sin leer desde
     * las 08:00" (Semaforo.motivoChip).
     */
    fun chipZona(nivel: Nivel, departamento: String, motivo: String? = null): ChipNivel = when {
        nivel == Nivel.SIN_DATO && motivo != null -> ChipNivel(nivel, "Sin datos de $departamento: $motivo")
        nivel == Nivel.SIN_DATO -> ChipNivel(nivel, "Sin datos de $departamento")
        motivo != null -> ChipNivel(nivel, "${nivel.etiqueta} en $departamento; $motivo")
        else -> ChipNivel(nivel, "${nivel.etiqueta} en $departamento")
    }

    /** Cuando midio ANA su lectura mas reciente (ms), entre las que traen valor; null si ninguna dice cuando. */
    fun ultimaMedicionMs(caudales: List<CaudalActual>): Long? =
        caudales.filter { it.valor != null }.mapNotNull { Cauces.lecturaMs(it) }.maxOrNull()

    /**
     * La nota de la capa Rios, bajo su interruptor: si los niveles de ANA estan al dia. caudal_actual guarda solo
     * ayer y hoy, asi que cuando ANA deja de enviar (como en el bloqueo del 2 al 17 de diciembre de 2026) llega vacia.
     * `notasAna` (Salud.notasRiosAna, la web: map/saludCapas.js fallasCapa): de quien es la falla de los rios de ANA,
     * "SIFEC no actualiza los ríos de ANA desde ..." o, en un corte largo, "Los caudales de ANA no llegan a SIFEC desde el
     * 19 dic." (una sola fecha); van primero. Sin ellas (sin latidos) no se culpa a nadie.
     * - Sin lecturas: no hay mediciones de ANA; solo se dibujan los rios con aviso hidrologico de SENAMHI.
     * - Todas de mas de 30 h: desde cuando no llegan; un rio cuya ultima medicion era tranquila se ve en gris.
     * - Algunas viejas: cuantas, y la mas reciente.
     * - Todas al dia: cuantas estaciones y la medicion mas reciente.
     */
    fun notaRios(caudales: List<CaudalActual>, ahoraMs: Long = System.currentTimeMillis(), notasAna: List<String> = emptyList()): String {
        val conValor = caudales.filter { it.valor != null }
        val horas = Salud.VENTANA_CON_DATO_H
        val notas = notasAna.joinToString(" ")
        if (conValor.isEmpty()) {
            // sin latidos no se sabe de quien es la falla: sin culpar a nadie
            val porque = notas.ifEmpty { "No hay mediciones recientes de ANA de los ríos: sin ellas no se sabe cómo están." }
            return "$porque Solo se dibujan los ríos con aviso hidrológico de SENAMHI."
        }
        val alDia = conValor.count { Cauces.medicionAlDia(it, ahoraMs) }
        val cuando = ultimaMedicionMs(conValor)?.let { Tiempo.diaHora(it, ahoraMs) }
        val masReciente = cuando?.let { " Medición más reciente: $it." } ?: ""
        val gris = "Un río cuya última medición era tranquila se ve en gris: no se sabe cómo está hoy."
        return when {
            alDia == 0 && notas.isNotEmpty() -> "$notas$masReciente $gris"
            alDia == 0 -> "Ninguna estación de ANA tiene medición de las últimas $horas horas.$masReciente $gris"
            alDia < conValor.size -> listOf(
                notas,
                "${conValor.size - alDia} de ${conValor.size} estaciones de ANA no tienen medición de las últimas $horas horas; si su última medición era tranquila, su río se ve en gris.$masReciente",
            ).filter { it.isNotEmpty() }.joinToString(" ")
            else -> listOf(
                notas,
                "${conValor.size} ${if (conValor.size == 1) "estación de ANA con medición" else "estaciones de ANA con medición"} de las últimas $horas horas.$masReciente",
            ).filter { it.isNotEmpty() }.joinToString(" ")
        }
    }

    /**
     * La linea de la capa Rios en "Fuentes": cuando midio ANA por ultima vez (no cuando SIFEC leyo la tabla). En un corte
     * largo, sin fecha ni culpa: la fecha del pais la dice una sola vez la nota de la capa.
     */
    fun fuenteRios(caudales: List<CaudalActual>, ahoraMs: Long = System.currentTimeMillis(), corteLargo: Boolean = false): String {
        val ultima = ultimaMedicionMs(caudales)
            ?: return if (corteLargo) "Niveles de ríos: ANA (sin caudales)" else "Niveles de ríos: ANA (no está enviando mediciones)"
        return "Niveles de ríos: ANA, medición más reciente ${Tiempo.diaHora(ultima, ahoraMs)}"
    }

    /**
     * El chip sobre el mapa cuando falla una capa prendida (android18): cuales, y que el detalle esta en Capas (la
     * nota bajo su interruptor). null si ninguna fallo.
     */
    fun chipFallo(capas: List<Capa>): String? = when (capas.size) {
        0 -> null
        1 -> "No se pudo cargar la capa ${capas[0].corta}: abre Capas para ver qué pasó."
        else -> "No se pudieron cargar las capas ${Cauces.lista(capas.map { it.corta }, 3)}: abre Capas para ver qué pasó."
    }
}
