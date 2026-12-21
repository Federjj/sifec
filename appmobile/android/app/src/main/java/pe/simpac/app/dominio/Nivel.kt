package pe.simpac.app.dominio

/**
 * Semaforo de SIFEC. Siempre se muestra color + etiqueta: nunca solo el color.
 * fondo = color del disco o la franja; tinta = texto sobre fondo claro; textoSobreFondo = texto encima del fondo.
 *
 * Los colores NO son todos los de la web (frontend/src/lib/zonaAhora.js TONOS): emergencia, alerta, aviso y
 * "sin datos" usan el mismo relleno, pero el "normal" de la app es un verde oscuro (#15803D) donde la web usa
 * #3BEB40, y la tinta de "sin datos" es #4B5563 (web #6B7280). Cual queda en las dos es una decision abierta:
 * aqui no se cambia ningun relleno.
 *
 * Contraste del texto sobre el relleno (WCAG, minimo 4,5:1): blanco sobre emergencia 5,2 y sobre normal 5,0;
 * sobre alerta (#F58E27) el blanco da 2,4 y sobre "sin datos" (#9CA3AF) 2,5, por eso ahi el texto es oscuro
 * (#431407: 6,5; #1F2937: 5,8), como el de aviso (#422006 sobre #EAB308: 7,6). La web todavia pone blanco
 * sobre alerta y sobre "sin datos". Las tintas sobre blanco: emergencia 6,5, alerta 5,2, aviso 4,9, normal
 * 5,0, sin datos 7,6.
 */
enum class Nivel(val clave: String, val etiqueta: String, val fondo: Long, val tinta: Long, val orden: Int) {
    EMERGENCIA("emergencia", "Emergencia", 0xFFDB0404, 0xFFB91C1C, 0),
    ALERTA("alerta", "Alerta", 0xFFF58E27, 0xFFC2410C, 1),
    AVISO("aviso", "Aviso", 0xFFEAB308, 0xFFA16207, 2),
    NORMAL("normal", "Normal", 0xFF15803D, 0xFF15803D, 3),
    SIN_DATO("sin_dato", "Sin datos", 0xFF9CA3AF, 0xFF4B5563, 4);

    /** El texto sobre el disco del semaforo: blanco sobre los rellenos oscuros, oscuro sobre amarillo, naranja y gris. */
    val textoSobreFondo: Long
        get() = when (this) {
            AVISO -> 0xFF422006
            ALERTA -> 0xFF431407
            SIN_DATO -> 0xFF1F2937
            else -> 0xFFFFFFFF
        }

    companion object {
        /** 'alerta' -> ALERTA; algo desconocido o nulo -> SIN_DATO (nunca "Normal" por algo no medido). */
        fun desde(texto: String?): Nivel = entries.firstOrNull { it.clave == texto?.trim()?.lowercase() } ?: SIN_DATO

        /**
         * El mas alto: EMERGENCIA > ALERTA > AVISO > NORMAL > SIN_DATO (lib/zonaAhora.js nivelMaximo). SIN_DATO
         * solo si no hay otro: un dato que falta no baja lo que si se sabe. Sin niveles, SIN_DATO.
         */
        fun maximo(niveles: Iterable<Nivel>): Nivel = niveles.minByOrNull { it.orden } ?: SIN_DATO

        fun maximo(vararg niveles: Nivel): Nivel = maximo(niveles.asIterable())

        /**
         * Nivel del semaforo de la zona de un rio (lib/zonaAhora.js DE_ZONA): atentos -> aviso, alerta -> alerta,
         * emergencia -> emergencia. "Sin senales" es NORMAL solo con una medicion de ANA al dia (`conMedicion`);
         * sin ella es SIN_DATO: no saber nada del rio no es calma (la web lo toma como normal; aqui no).
         */
        fun deZona(nivel: NivelZona, conMedicion: Boolean = true): Nivel = when (nivel) {
            NivelZona.EMERGENCIA -> EMERGENCIA
            NivelZona.ALERTA -> ALERTA
            NivelZona.ATENTOS -> AVISO
            NivelZona.SIN_SENALES -> if (conMedicion) NORMAL else SIN_DATO
        }
    }
}
