package pe.simpac.app.dominio

import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.LecturaRio
import pe.simpac.app.data.RioCauceResumen
import pe.simpac.app.data.RioCauceSenal
import pe.simpac.app.data.RioSenal
import pe.simpac.app.data.RioVigiladoMapa

/** Si la medicion de ANA de un rio dice como esta hoy. */
enum class MedicionAna {
    /** Hay una lectura de las ultimas 30 h: lo que dice el rio vale para hoy. */
    AL_DIA,
    /** Hay lecturas, pero la mas nueva tiene mas de 30 h (o no dice cuando se midio). */
    VIEJA,
    /** Ninguna estacion de ANA del rio envio lecturas (caudal_actual guarda solo ayer y hoy). */
    SIN_LECTURAS,
    /** El rio no tiene estaciones de ANA (rio_cauce_mapa.estaciones vacio). */
    SIN_ESTACION,
}

/**
 * Un rio del departamento con el estado que dicen sus senales de hoy. `nivel` y `texto` son la medicion
 * de ANA o el aviso hidrologico que manda; `medicion` es la de ANA con su estacion ("Estación Mashcón
 * (ANA): tranquila (0.13 m³/s)") y `cuenca`, si la hay, la senal de lluvia sobre la cuenca. Las dos
 * cosas son ciertas a la vez: el rio esta como lo mide su estacion y ademas puede subir.
 *
 * `medicionAna` dice si la medicion vale para hoy (sinMedicion si no); `lecturaMs`, cuando se midio lo que
 * se muestra (o, sin medicion al dia, la lectura mas nueva). `km`: del origen (GPS o ciudad) a la estacion
 * que se muestra. `otraEstacion`: otra estacion del mismo rio en alerta o emergencia a 150 km o menos
 * ("En Picota (a 120 km) el río Huallaga está en alerta (ANA)."). `vigilado`: rio vigilado de la zona (el
 * Mashcon). `urlAvisoHidro`: el aviso hidrologico vigente de SENAMHI para el rio, si hay.
 */
/**
 * Por que faltan las mediciones de ANA, para los textos de los rios (lo decide Semaforo.zona, como la web:
 * zonaAhora.js riosZona sifecDetenido y salud.js anaEnCorteLargo).
 */
enum class FaltaAna {
    /** Quien lee ANA anoto que no respondio (Salud.lectorSinAna), o el rio solo no publica: "ANA no envía mediciones (última: ...)". */
    ANA,
    /**
     * ANA atrasada sin que quien la lee haya anotado que no respondio (la web: zonaAhora.js rz.sinLector): no se culpa
     * a nadie, "sin medición reciente de ANA desde las 08:00".
     */
    SIN_LECTOR,
    /**
     * Un corte largo de ANA: cada estacion dice desde cuando no tiene datos, sin culpar a nadie; la nota del pais ("Los
     * caudales de ANA no llegan a SIFEC desde el 19 dic.") va una sola vez en la pantalla.
     */
    CORTE_LARGO,
    /** Se detuvo el relevo de ANA o la ingesta de SIFEC: la falla es de SIFEC, nunca "ANA no envía". */
    SIFEC,
}

data class RioResumen(
    val rioAna: String,
    val nombre: String,
    val nivel: Nivel,
    val texto: String,
    val fuente: String,
    val medicion: String? = null,
    val cuenca: SenalCuenca? = null,
    val medicionAna: MedicionAna = MedicionAna.SIN_LECTURAS,
    val lecturaMs: Long? = null,
    val km: Double? = null,
    val otraEstacion: String? = null,
    val vigilado: Boolean = false,
    val urlAvisoHidro: String? = null,
) {
    /** ANA no tiene una medicion de hoy de este rio: nada de lo que se diga de el es "tranquilo". */
    val sinMedicion: Boolean get() = medicionAna != MedicionAna.AL_DIA

    /**
     * Con que nivel se elige el rio a destacar: una senal de cuenca, o una estacion cercana del rio en alerta,
     * sobre un rio tranquilo cuenta como "aviso" (atentos, como la zona en la web).
     */
    val nivelDestacar: Nivel get() = if ((cuenca != null || otraEstacion != null) && nivel.orden > Nivel.AVISO.orden) Nivel.AVISO else nivel
}

/**
 * La senal de la cuenca de un rio (aviso de lluvias de SENAMHI en curso o lluvia medida sobre la referencia)
 * y la linea que la explica junto a la medicion: "Cuenca: aviso naranja de SENAMHI por lluvias vigente hoy;
 * el caudal puede subir." `detalle` trae las estaciones de la lluvia medida; `url`, el aviso oficial.
 */
data class SenalCuenca(val clave: String, val linea: String, val detalle: String?, val url: String?, val nivel: NivelZona)

/**
 * Estado de un rio con trazo a partir de rio_cauce_senal: la estacion de ANA que corresponde (con origen, la
 * mas cercana con nivel de alerta: Cauces.lecturaParaOrigen; sin origen, la peor) o el aviso hidrologico
 * vigente de SENAMHI si es mas alto (Cauces.hidroVigente, la misma regla que el mapa). Un rio en nivel bajo
 * (vaciante) es como mucho "aviso". Sin una medicion de las ultimas 30 h no hay "normal": se dice que ANA no
 * envia mediciones, con la hora de la ultima, y el nivel queda SIN_DATO (una alerta vieja si se dice, con su
 * hora). La senal de la cuenca (aviso de lluvias o lluvia medida) no cambia ese nivel: se dice aparte.
 */
object Rios {
    const val PUEDE_SUBIR = "el caudal puede subir"
    private const val SUFIJO_CUENCA = " sobre la cuenca"

    private fun esBajo(l: LecturaRio): Boolean {
        val ua = l.umbral_alerta
        val ue = l.umbral_emergencia
        return ua != null && ue != null && ue < ua
    }

    private fun unidad(u: String?): String = if (u == "m3/s") "m³/s" else u ?: ""

    /** Cuando midio ANA esa lectura (fecha + hora de Lima); null si no lo dice. */
    fun lecturaMs(l: LecturaRio): Long? = Tiempo.fechaHoraMs(l.fecha, l.hora)

    /** La lectura tiene valor y se midio hace `ventanaMs` o menos (30 h, Cauces.MEDICION_VIEJA_MS; 3 h con ANA atrasada). */
    fun alDia(l: LecturaRio, ahoraMs: Long = System.currentTimeMillis(), ventanaMs: Long = Cauces.MEDICION_VIEJA_MS): Boolean {
        if (l.valor == null) return false
        val ms = lecturaMs(l) ?: return false
        return ahoraMs - ms <= ventanaMs
    }

    /** Nivel del semaforo que dice una lectura: la crecida con su nivel, el nivel bajo como mucho "aviso". */
    private fun nivelLectura(l: LecturaRio): Nivel {
        val estado = l.estado?.lowercase()
        return when {
            estado == "emergencia" || estado == "alerta" -> if (esBajo(l)) Nivel.AVISO else Nivel.desde(estado)
            estado == "normal" -> Nivel.NORMAL
            else -> Nivel.SIN_DATO
        }
    }

    /** "tranquila", "atenta", "en alerta", "río muy bajo": la etiqueta del estado dicha de la estacion. */
    fun etiquetaEstacion(etiqueta: String): String = when (val e = etiqueta.trim().lowercase()) {
        "tranquilo", "normal" -> "tranquila"
        "atento" -> "atenta"
        else -> e
    }

    /**
     * "Estación Mashcón (ANA): tranquila (0.13 m³/s)": la medicion con su estacion, para el chip de Inicio. Sin `valor`
     * queda "Estación Mashcón (ANA): tranquila": las hojas del mapa, cuyo titulo ya dice el valor.
     */
    fun medicion(estacion: String?, etiqueta: String, valor: String? = null): String =
        "Estación ${estacion?.takeIf { it.isNotBlank() } ?: "de ANA"} (ANA): ${etiquetaEstacion(etiqueta)}" +
            (valor?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "")

    /**
     * La senal de la cuenca entre las de la zona (Cauces.estadoZona, la misma regla que lib/zonaRio.js): el
     * aviso de lluvias de SENAMHI en curso (naranja o rojo) o, si no hay, la lluvia medida sobre la referencia.
     * Null si la cuenca no tiene senal. No repite la regla: solo redacta la linea a partir de la senal.
     */
    fun cuenca(senales: List<SenalZona>): SenalCuenca? {
        val s = senales.firstOrNull { it.clave == "aviso_lluvia" } ?: senales.firstOrNull { it.clave == "lluvia_medida" } ?: return null
        return if (s.clave == "aviso_lluvia") {
            // titulo "Aviso naranja de SENAMHI por lluvias sobre la cuenca"; texto "Vigente hoy." o "Vigente hasta el 23 nov 23:59."
            val que = s.titulo.removeSuffix(SUFIJO_CUENCA).replaceFirstChar { it.lowercase() }
            val vigencia = s.texto.trim().removeSuffix(".").replaceFirstChar { it.lowercase() }
            SenalCuenca(s.clave, "Cuenca: $que $vigencia; $PUEDE_SUBIR.", null, s.url, s.nivel)
        } else {
            SenalCuenca(s.clave, "Cuenca: lluvia fuerte medida por SENAMHI, por encima de su referencia (no es un aviso oficial); $PUEDE_SUBIR.", s.texto, s.url, s.nivel)
        }
    }

    fun cuenca(zona: EstadoZona): SenalCuenca? = cuenca(zona.senales)

    /** La senal de la cuenca a partir de las senales crudas de un rio (Inicio): pasa por Cauces.estadoZona, sin la medicion. */
    fun cuenca(senal: RioCauceSenal, ahoraMs: Long = System.currentTimeMillis()): SenalCuenca? =
        if (senal.avisos_lluvia.isEmpty() && senal.lluvia_cuenca.isEmpty()) null
        else cuenca(Cauces.estadoZona(null, emptyList(), senal.avisos_lluvia, senal.lluvia_cuenca, ahoraMs))

    /** La fila de caudal_actual (con lat y lon) de una lectura: misma estacion y, si se sabe, mismo rio. */
    private fun posicion(l: LecturaRio, rio: String?, caudales: List<CaudalActual>): CaudalActual? =
        caudales.firstOrNull { c ->
            c.lat != null && c.lon != null && Cauces.sinTildes(c.estacion) == Cauces.sinTildes(l.estacion) &&
                (rio == null || Cauces.sinTildes(c.rio) == Cauces.sinTildes(rio))
        }

    /**
     * Resume un rio. Con `origen` (GPS o centro de la ciudad elegida) y `caudales` (caudal_actual, que trae la
     * posicion de cada estacion) se muestra la estacion mas cercana con nivel de alerta y se avisa si otra del
     * mismo rio, a 150 km o menos, esta en alerta; sin ellos, la peor estacion (en empate, la primera). `rio`:
     * el nombre del rio en ANA (rio_cauce_mapa.rio) para no confundir estaciones homonimas de otros rios.
     * `sinEstacion`: el rio no tiene estaciones de ANA (rio_cauce_mapa.estaciones vacio). `ventanaMs`: cuanto vale una
     * medicion (30 h; con ANA atrasada, 3 h, la ventana de la zona: Semaforo.zona), para que la lista no diga "tranquilo"
     * con una lectura que la zona ya no cuenta.
     */
    fun resumir(
        senal: RioCauceSenal,
        nombre: String,
        ahoraMs: Long = System.currentTimeMillis(),
        origen: Coord? = null,
        caudales: List<CaudalActual> = emptyList(),
        rio: String? = null,
        sinEstacion: Boolean = false,
        falta: FaltaAna = FaltaAna.ANA,
        ventanaMs: Long = Cauces.MEDICION_VIEJA_MS,
    ): RioResumen {
        val lecturas = senal.lecturas
        val vigentes = lecturas.filter { alDia(it, ahoraMs, ventanaMs) }
        val filas: Map<LecturaRio, CaudalActual> =
            if (origen == null) emptyMap() else lecturas.mapNotNull { l -> posicion(l, rio, caudales)?.let { l to it } }.toMap()

        var nivel = Nivel.SIN_DATO
        val texto: String
        var fuente = "ANA"
        var medicion: String? = null
        var lecturaMs: Long? = null
        var km: Double? = null
        var otra: String? = null
        val estadoMedicion: MedicionAna

        if (vigentes.isNotEmpty()) {
            estadoMedicion = MedicionAna.AL_DIA
            // con origen: la mas cercana con nivel de alerta (rios1); sin origen o sin posiciones: la peor
            val cercana = origen?.let { o ->
                val conFila = vigentes.mapNotNull { l -> filas[l]?.let { c -> c to l } }
                Cauces.lecturaParaOrigen(conFila.map { it.first }, o.lat, o.lon)?.let { lc ->
                    conFila.first { it.first == lc.lectura }.second to lc.km
                }
            }
            val l = cercana?.first ?: vigentes.minByOrNull { nivelLectura(it).orden }!!
            km = cercana?.second
            nivel = nivelLectura(l)
            lecturaMs = lecturaMs(l)
            val estado = l.estado?.lowercase()
            val valor = l.valor?.let { v -> (String.format(java.util.Locale.US, "%.2f", v) + " " + unidad(l.unidad)).trim() }
            val entreParentesis = valor?.let { " ($it)" } ?: ""
            val bajo = esBajo(l) && (estado == "alerta" || estado == "emergencia")
            texto = when {
                bajo -> "muy bajo en ${l.estacion}$entreParentesis"
                nivel == Nivel.NORMAL -> "tranquilo en ${l.estacion}$entreParentesis"
                nivel == Nivel.SIN_DATO -> "sin estado en ${l.estacion}"
                else -> "${nivel.etiqueta.lowercase()} en ${l.estacion}$entreParentesis"
            }
            val etiqueta = when {
                bajo -> "río muy bajo"
                nivel == Nivel.NORMAL -> "tranquila"
                nivel == Nivel.SIN_DATO -> "sin estado"
                else -> "en ${nivel.etiqueta.lowercase()}"
            }
            medicion = medicion(l.estacion, etiqueta, valor)
            if (origen != null) {
                otra = Cauces.otraEnAlerta(vigentes.mapNotNull { filas[it] }, filas[l], origen.lat, origen.lon, ahoraMs)
                    ?.let { Cauces.textoOtraEnAlerta(it, nombre) }
            }
        } else if (lecturas.isNotEmpty()) {
            // hay lecturas pero ninguna en la ventana: no prueban calma; una alerta de crecida se dice con su hora
            estadoMedicion = MedicionAna.VIEJA
            val ultima = lecturas.maxByOrNull { lecturaMs(it) ?: Long.MIN_VALUE }!!
            val ultimaMs = lecturaMs(ultima)
            val peor = lecturas.minByOrNull { nivelLectura(it).orden }!!
            val nivelPeor = nivelLectura(peor)
            val crecida = (nivelPeor == Nivel.ALERTA || nivelPeor == Nivel.EMERGENCIA) && !esBajo(peor)
            if (crecida) {
                nivel = nivelPeor
                lecturaMs = lecturaMs(peor)
                val cuando = lecturaMs?.let { " (${Tiempo.horaCorta(it)})" } ?: ""
                texto = "${nivelPeor.etiqueta.lowercase()} en ${peor.estacion} en su última medición$cuando"
                medicion = medicion(peor.estacion, "en ${nivelPeor.etiqueta.lowercase()}") + ", última medición$cuando"
            } else {
                lecturaMs = ultimaMs
                val estacion = ultima.estacion?.takeIf { it.isNotBlank() }
                val cuando = ultimaMs?.let { " (última: ${Tiempo.horaCorta(it)})" } ?: ""
                if (falta == FaltaAna.CORTE_LARGO) {
                    // la estacion con la fecha de su propia ultima lectura (la del pais la dice la nota del corte, una vez)
                    texto = "sin datos de ANA" + (ultimaMs?.let { " ${Tiempo.desdeLectura(it, ahoraMs)}" } ?: "")
                    medicion = Cauces.sinDatosEstacion(estacion ?: "de ANA", ultimaMs, ahoraMs).removeSuffix(".")
                } else {
                    texto = when (falta) {
                        // sin culpar a nadie, con desde cuando (la web: SIN_LECTOR y fraseCorta "sin medición reciente de ANA")
                        FaltaAna.SIN_LECTOR -> "sin medición reciente de ANA" + (ultimaMs?.let { " ${Tiempo.desdeCuando(it, ahoraMs)}" } ?: "")
                        FaltaAna.SIFEC -> "sin medición reciente de ANA$cuando"
                        else -> "ANA no envía mediciones$cuando"
                    }
                    medicion = "Estación ${estacion ?: "de ANA"} (ANA): " +
                        (ultimaMs?.let { "sin medición desde el ${Tiempo.horaCorta(it)}" } ?: "sin fecha de medición")
                }
            }
        } else {
            estadoMedicion = if (sinEstacion) MedicionAna.SIN_ESTACION else MedicionAna.SIN_LECTURAS
            texto = when {
                sinEstacion -> "ANA no tiene estaciones en este río"
                falta == FaltaAna.CORTE_LARGO -> "sin caudales de ANA"
                falta == FaltaAna.SIFEC || falta == FaltaAna.SIN_LECTOR -> "sin medición reciente de ANA"
                else -> "ANA no envía mediciones de este río"
            }
        }

        // el aviso hidrologico vigente de SENAMHI manda si es mas alto (la misma regla que el mapa)
        val hidro = Cauces.hidroVigente(senal.avisos_hidro, ahoraMs)
        var textoFinal = texto
        if (hidro != null) {
            val nivelHidro = Nivel.deZona(hidro.nivel)
            if (nivelHidro.orden < nivel.orden) {
                nivel = nivelHidro
                textoFinal = "aviso hidrológico ${Cauces.colorAviso(hidro.aviso.nivel)} de SENAMHI" +
                    (hidro.aviso.numero?.let { " N.º $it" } ?: "") +
                    (if (hidro.indeterminado) "; no indica si es crecida o descenso" else "")
                fuente = "SENAMHI"
            }
        }
        return RioResumen(
            rioAna = senal.rio_ana, nombre = nombre, nivel = nivel, texto = textoFinal, fuente = fuente,
            medicion = medicion, cuenca = cuenca(senal, ahoraMs), medicionAna = estadoMedicion, lecturaMs = lecturaMs,
            km = km, otraEstacion = otra, urlAvisoHidro = hidro?.aviso?.url,
        )
    }

    /**
     * El rio que conviene destacar en el chip: el de peor nivel con senales (una senal de cuenca o una estacion
     * cercana en alerta cuentan); null si ninguno tiene. En empate manda el que tiene senal de cuenca: un rio
     * tranquilo con aviso de lluvias en curso (el que nombra el titular) antes que uno "muy bajo" (vaciante),
     * que tambien cuenta como "aviso". Null tambien cuando ningun rio tiene medicion al dia ni aviso: entonces
     * la linea es [lineaSinDestacado], nunca "sin senales".
     */
    fun destacado(rios: List<RioResumen>): RioResumen? =
        rios.filter { it.nivelDestacar != Nivel.SIN_DATO }
            .minWithOrNull(compareBy({ it.nivelDestacar.orden }, { if (it.cuenca != null) 0 else if (it.otraEstacion != null) 1 else 2 }))

    /**
     * La linea del chip de rios cuando ninguno se destaca (destacado == null), en lugar de "N ríos con estación, sin
     * señales hoy", que se mostraba aunque ANA no hubiera enviado nada en dias: "ANA no envía mediciones de estos
     * ríos (última: 1 dic, 18:00)", "ANA no tiene estaciones en este río", "1 río medido por ANA, sin nivel de alerta
     * publicado; ANA no envía mediciones de los otros 2 (última: ...)". Nunca afirma calma. Null si no hay rios.
     * `falta` (FaltaAna): en un corte largo de ANA, "Sin caudales de ANA de estos ríos" (sin fecha: la del pais la dice
     * la nota del corte); con el relevo o la ingesta detenidos, "Sin medición reciente de ANA de estos ríos (...)".
     */
    fun lineaSinDestacado(rios: List<RioResumen>, falta: FaltaAna = FaltaAna.ANA): String? {
        if (rios.isEmpty()) return null
        val sinMedicion = rios.filter { it.sinMedicion }
        val ultima = if (falta == FaltaAna.CORTE_LARGO) "" else ultimaLectura(sinMedicion)?.let { " (última: ${Tiempo.horaCorta(it)})" } ?: ""
        if (rios.all { it.medicionAna == MedicionAna.SIN_ESTACION }) {
            return if (rios.size == 1) "ANA no tiene estaciones en este río" else "ANA no tiene estaciones en estos ríos"
        }
        val sinDatos = when (falta) {
            FaltaAna.ANA -> "ANA no envía mediciones"
            FaltaAna.CORTE_LARGO -> "sin caudales de ANA"
            FaltaAna.SIFEC, FaltaAna.SIN_LECTOR -> "sin medición reciente de ANA"
        }
        if (sinMedicion.size == rios.size) {
            return sinDatos.replaceFirstChar { it.uppercase() } + (if (rios.size == 1) " de este río" else " de estos ríos") + ultima
        }
        // los medidos hoy no tienen nivel de alerta publicado (si no, alguno se destacaria): se dice sin afirmar calma
        val medidos = rios.size - sinMedicion.size
        val base = if (medidos == 1) "1 río medido por ANA, sin nivel de alerta publicado" else "$medidos ríos medidos por ANA, sin nivel de alerta publicado"
        return when (sinMedicion.size) {
            0 -> base
            1 -> "$base; $sinDatos del otro$ultima"
            else -> "$base; $sinDatos de los otros ${sinMedicion.size}$ultima"
        }
    }

    /** La lectura de ANA mas reciente entre los rios (para "Fuentes": cuando midio ANA, no cuando leyo la app). */
    fun ultimaLectura(rios: List<RioResumen>): Long? = rios.mapNotNull { it.lecturaMs }.maxOrNull()

    /** "hoy 18:00", "ayer 18:00" o "1 dic, 18:00": cuando se midio lo que dice el rio; null sin hora. */
    fun cuandoMedido(r: RioResumen, ahoraMs: Long = System.currentTimeMillis()): String? =
        r.lecturaMs?.let { Tiempo.diaHora(it, ahoraMs) }

    /** Los rios vigilados (rio_vigilado) de un departamento (mismo departamento sin tildes, mayusculas ni alias). */
    fun vigiladosDe(vigilados: List<RioVigiladoMapa>, departamento: String): List<RioVigiladoMapa> =
        vigilados.filter { Departamentos.mismo(it.departamento, departamento) }

    /**
     * Los rios con trazo de un departamento: rio_cauce_mapa.departamento trae la lista de los que cruza
     * ("Huánuco, Loreto, San Martín"); se compara nombre por nombre y sin tildes. Antes se pedia con ilike, que
     * en Postgres distingue tildes (Huánuco, Junín, Áncash, Apurímac y San Martín no encontraban nada) y busca
     * por pedazos ("Ica" encontraba los de Huancavelica).
     */
    fun delDepartamento(rios: List<RioCauceResumen>, departamento: String): List<RioCauceResumen> =
        rios.filter { Departamentos.enLista(it.departamento, departamento) }

    /**
     * Cuantas estaciones de ANA del departamento tienen nivel de alerta de crecida y una medicion de las ultimas
     * `ventanaMs` (30 h; 3 h con ANA atrasada: Salud.anaAtrasada): lo que SIFEC puede revisar alli (la
     * cobertura de usePanorama en la web, con la medicion al dia). Una estacion de nivel bajo (vaciante: su nivel de
     * emergencia queda por debajo del de alerta) no cuenta: vigila que el rio no baje, no dice nada de una crecida
     * (Enapu en Loreto). Con 0 no se puede decir "normal" sin alertas: la zona queda "sin datos" (Semaforo.zona).
     */
    fun coberturaAna(
        caudales: List<CaudalActual>,
        departamento: String,
        ahoraMs: Long = System.currentTimeMillis(),
        ventanaMs: Long = Cauces.MEDICION_VIEJA_MS,
    ): Int = caudales.count {
        Departamentos.mismo(it.departamento, departamento) && it.umbral_alerta != null && !deNivelBajo(it) && medidaEn(it, ahoraMs, ventanaMs)
    }

    /** Estacion de nivel bajo (vaciante): su nivel de emergencia queda por debajo del de alerta. */
    fun deNivelBajo(c: CaudalActual): Boolean {
        val ua = c.umbral_alerta
        val ue = c.umbral_emergencia
        return ua != null && ue != null && ue < ua
    }

    /** La lectura tiene valor y se midio hace `ventanaMs` o menos (Cauces.medicionAlDia con otra ventana). */
    fun medidaEn(c: CaudalActual, ahoraMs: Long, ventanaMs: Long): Boolean {
        if (c.valor == null) return false
        val ms = Cauces.lecturaMs(c) ?: return false
        return ahoraMs - ms <= ventanaMs
    }

    /**
     * Un rio vigilado (el Mashcon) como RioCauceSenal, para resumirlo igual que un rio con trazo: la lectura de su
     * estacion de ANA sale de caudal_actual (Cauces.caudalDelRio) y las senales de hoy (avisos hidrologicos, avisos
     * de lluvias y lluvia medida sobre la cuenca) de su fila de rio_senal (rio_senal.rio = rio_vigilado.id). Hace
     * falta porque el vigilado no tiene fila en rio_cauce (su trazo es el de OSM revisado a mano y el cargador lo
     * salta): sin esto la senal de la cuenca nunca llega a Inicio.
     */
    fun deVigilado(rio: RioVigiladoMapa, senal: RioSenal?, caudales: List<CaudalActual>): RioCauceSenal {
        val c = Cauces.caudalDelRio(rio, caudales)
        val lectura = c?.let {
            LecturaRio(estacion = it.estacion, departamento = it.departamento, valor = it.valor, unidad = it.unidad,
                umbral_alerta = it.umbral_alerta, umbral_emergencia = it.umbral_emergencia, estado = it.estado,
                tendencia = it.tendencia, fecha = it.fecha, hora = it.hora)
        }
        return RioCauceSenal(rio.id, listOfNotNull(lectura), senal?.avisos_hidro ?: emptyList(), senal?.avisos_lluvia ?: emptyList(), senal?.lluvia_cuenca ?: emptyList())
    }

    /**
     * Los rios de la zona para Inicio: primero los vigilados del departamento (con las senales de su cuenca) y
     * despues los rios con trazo (rio_cauce_senal) con su nombre de rio_cauce_mapa, sin repetir un rio que ya
     * entro como vigilado (misma clave, misma clave de ANA o misma estacion). Con `origen` cada rio muestra su
     * estacion mas cercana (rios1); `resumenes` (rio_cauce_mapa sin geometria) dice el nombre del rio en ANA y si
     * tiene estaciones.
     */
    fun resumirZona(
        departamento: String,
        vigilados: List<RioVigiladoMapa>,
        senalesVigilados: List<RioSenal>,
        caudales: List<CaudalActual>,
        cauces: List<RioCauceSenal>,
        nombres: Map<String, String>,
        ahoraMs: Long = System.currentTimeMillis(),
        origen: Coord? = null,
        resumenes: List<RioCauceResumen> = emptyList(),
        falta: FaltaAna = FaltaAna.ANA,
        ventanaMs: Long = Cauces.MEDICION_VIEJA_MS,
    ): List<RioResumen> {
        val deZona = vigiladosDe(vigilados, departamento)
        val propios = deZona.map { v ->
            resumir(
                deVigilado(v, senalesVigilados.firstOrNull { it.rio == v.id }, caudales), v.nombre ?: v.id, ahoraMs,
                origen, caudales, v.rio_ana, sinEstacion = v.estacion_ana.isNullOrBlank(), falta = falta, ventanaMs = ventanaMs,
            ).copy(vigilado = true)
        }
        val repetido = { c: RioCauceSenal ->
            deZona.any { v ->
                v.id == c.rio_ana || Cauces.sinTildes(v.rio_ana) == Cauces.sinTildes(c.rio_ana) ||
                    (v.estacion_ana != null && c.lecturas.any { Cauces.sinTildes(it.estacion) == Cauces.sinTildes(v.estacion_ana) })
            }
        }
        val porId = resumenes.associateBy { it.rio_ana }
        return propios + cauces.filterNot(repetido).map { c ->
            val info = porId[c.rio_ana]
            resumir(c, nombres[c.rio_ana] ?: info?.nombre ?: c.rio_ana, ahoraMs, origen, caudales, info?.rio,
                sinEstacion = info != null && info.estaciones.isEmpty(), falta = falta, ventanaMs = ventanaMs)
        }
    }
}
