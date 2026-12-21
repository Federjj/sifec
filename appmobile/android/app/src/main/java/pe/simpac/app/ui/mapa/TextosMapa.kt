package pe.simpac.app.ui.mapa

import pe.simpac.app.data.CaudalActual
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Tiempo

/**
 * Textos del mapa que salen de los datos: el chip de tu zona, la nota y la fuente de la capa Rios y el chip de las
 * capas que no se pudieron cargar. Nunca presentan como calma un dato que falta o que esta viejo. Modulo puro.
 */
object TextosMapa {
    /**
     * El chip con el nivel de tu zona (android1): el nivel lo calcula Semaforo.zona, la misma funcion y los mismos datos
     * que el disco de Inicio (alertas oficiales, rios vigilados, rios con trazo cercanos, cobertura de ANA y de la lluvia,
     * latidos de los lectores). "Aviso en Cajamarca"; sin nivel conocido, "Sin datos de Cajamarca" con el motivo si se
     * sabe ("Sin datos de Cajamarca: ANA no envía mediciones desde ayer a las 08:00"), nunca "Normal" por algo no medido.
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
     * - Sin lecturas: ANA no envia mediciones; solo se dibujan los rios con aviso hidrologico de SENAMHI.
     * - Todas de mas de 24 h: desde cuando no llegan; un rio cuya ultima medicion era tranquila se ve en gris.
     * - Algunas viejas: cuantas, y la mas reciente.
     * - Todas al dia: cuantas estaciones y la medicion mas reciente.
     */
    fun notaRios(caudales: List<CaudalActual>, ahoraMs: Long = System.currentTimeMillis()): String {
        val conValor = caudales.filter { it.valor != null }
        if (conValor.isEmpty()) {
            return "ANA no está enviando mediciones de los ríos: sin ellas no se sabe cómo están. Solo se dibujan los ríos con aviso hidrológico de SENAMHI."
        }
        val alDia = conValor.count { Cauces.medicionAlDia(it, ahoraMs) }
        val cuando = ultimaMedicionMs(conValor)?.let { Tiempo.diaHora(it, ahoraMs) }
        val masReciente = cuando?.let { " Medición más reciente: $it." } ?: ""
        return when {
            alDia == 0 -> "ANA no envía mediciones de los ríos desde hace más de 24 horas.$masReciente Un río cuya última medición era tranquila se ve en gris: no se sabe cómo está hoy."
            alDia < conValor.size -> "${conValor.size - alDia} de ${conValor.size} estaciones de ANA no tienen medición de las últimas 24 horas; si su última medición era tranquila, su río se ve en gris.$masReciente"
            else -> "${conValor.size} ${if (conValor.size == 1) "estación de ANA con medición" else "estaciones de ANA con medición"} de las últimas 24 horas.$masReciente"
        }
    }

    /** La linea de la capa Rios en "Fuentes": cuando midio ANA por ultima vez (no cuando SIFEC leyo la tabla). */
    fun fuenteRios(caudales: List<CaudalActual>, ahoraMs: Long = System.currentTimeMillis()): String {
        val ultima = ultimaMedicionMs(caudales) ?: return "Niveles de ríos: ANA (no está enviando mediciones)"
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
