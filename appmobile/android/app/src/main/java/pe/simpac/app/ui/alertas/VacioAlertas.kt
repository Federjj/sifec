package pe.simpac.app.ui.alertas

import pe.simpac.app.data.CaudalActual
import pe.simpac.app.data.Latido
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Departamentos
import pe.simpac.app.dominio.EstadoLector
import pe.simpac.app.dominio.Rios
import pe.simpac.app.dominio.Salud
import pe.simpac.app.dominio.SaludServicio

/**
 * Lo que SIFEC pudo revisar de los rios de ANA antes de que Alertas diga "no hay alertas" (la web: lib/vacioAlertas.js
 * revisionRios). `revisados`: si no hay alertas de rios, no las hay. Si no: `notas`, lo que no se pudo leer (las de
 * Salud.notasRiosAna: "No llegan datos nuevos de ANA desde las 06:00.", "SIFEC no actualiza los ríos de ANA desde ...",
 * o la del corte), y en un corte largo de ANA (del pais o solo del departamento) `lista`, lo que dice la lista vacia ("No
 * se muestran alertas de ríos de ANA: sus caudales no llegan a SIFEC desde el 19 dic."), que ya dice la nota del corte:
 * no se repite. `sinRios`: en "Mi zona", el departamento no tiene rios con nivel de alerta de ANA que SIFEC conozca (el
 * Callao, Pasco): no hay alertas de rios posibles y un corte de ANA no se le atribuye.
 */
data class RevisionRios(
    val revisados: Boolean,
    val notas: List<String> = emptyList(),
    val lista: String? = null,
    val sinRios: Boolean = false,
)

/**
 * Lo que hace falta para revisar los rios de ANA (lo que trajo la carga de Alertas): caudal_actual (null si fallo), los
 * latidos (null si fallaron) con su hora, y la ultima lectura del historial del pais si caudal_actual no tiene ninguna
 * con nivel de alerta (`respaldoPaisLeido` false si hacia falta y su consulta fallo: no se sabe desde cuando no llegan
 * los caudales, salud.js anaDelPais `error`).
 */
data class FuentesRios(
    val caudales: List<CaudalActual>?,
    val latidos: List<Latido>?,
    val latidosEnMs: Long?,
    val respaldoPaisMs: Long?,
    val respaldoPaisLeido: Boolean = true,
)

/** Los textos de Alertas cuando faltan fuentes (modulo puro, como la web: lib/vacioAlertas.js). */
object VacioAlertas {
    /** La consulta de caudal_actual fallo y no hay ninguna lectura de antes. */
    const val TEXTO_CONSULTA_RIOS = "No se pudieron consultar las mediciones de ANA: no se sabe si están al día."

    /** Los rios aun no se revisaron (la web: vacioAlertas, "Revisando los ríos…"): no se afirma nada de ellos. */
    const val REVISANDO_RIOS = "Revisando los ríos…"

    private const val HORA_MS = 60 * 60_000L

    /**
     * Si los rios de ANA se pudieron revisar (la web: vacioAlertas.js revisionRios). En todo el pais (`departamento`
     * null): con ANA atrasada (la lectura mas nueva del pais con mas de 3 h, solo por la hora: tambien sin latidos) o con
     * una falla de ANA o del relevo no se afirma que no hay alertas de rios. En "Mi zona" (`departamento`), lo que
     * cuenta son las estaciones del departamento con nivel de alerta: con alguna medida en la ventana (30 h, o 3 h con ANA
     * atrasada), revisados; sin ninguna, no (en el corte de un solo departamento, con su fecha: "En Cajamarca, los
     * caudales de ANA no llegan a SIFEC desde el 17 dic."); sin ninguna que SIFEC conozca, `sinRios` (sin hablar de un
     * corte). `respaldoDeptoMs`: la ultima lectura del historial del departamento (Repositorio.ultimaLecturaCaudal), si
     * caudal_actual no tiene ninguna de sus estaciones; `respaldoDeptoLeido` false si hacia falta y no se pudo leer.
     */
    fun revisionRios(
        f: FuentesRios,
        ahoraMs: Long,
        departamento: String? = null,
        respaldoDeptoMs: Long? = null,
        respaldoDeptoLeido: Boolean = true,
    ): RevisionRios {
        val caudales = f.caudales
        val ultima = Salud.ultimaLecturaPais(caudales, f.respaldoPaisMs)
        if (caudales == null && ultima == null) return RevisionRios(false, listOf(TEXTO_CONSULTA_RIOS))
        // caudal_actual sin lecturas con nivel de alerta y la fecha del historial del pais sin leer: se dice que la consulta
        // fallo, nunca "No llegan datos nuevos de ANA" ni "ANA no envía... desde el 18 dic" (salud.js anaDelPais)
        if (caudales != null && f.respaldoPaisMs == null && !f.respaldoPaisLeido && Salud.sinLecturaConUmbral(caudales)) {
            return RevisionRios(false, listOf(TEXTO_CONSULTA_RIOS))
        }
        // sin latidos no se dice que un lector fallo, pero la hora de ANA cuenta igual (Salud.anaAtrasada)
        val salud: Map<String, SaludServicio>? = f.latidos?.let { Salud.deLatidos(it, f.latidosEnMs ?: ahoraMs) }
        val captura = Salud.capturaMasNueva(caudales)
        val atrasada = caudales != null && Salud.anaAtrasada(ultima, ahoraMs)
        val fallas = Salud.fallasAna(salud, ultima, captura, atrasada, ahoraMs)
        val notas = Salud.notasRiosAna(salud, ultima, captura, ahoraMs)
        val corte = Salud.anaEnCorteLargo(salud, ultima, captura, atrasada, ahoraMs)
        fun lista(desdeMs: Long?) = "No se muestran alertas de ríos de ANA: sus caudales no llegan a SIFEC${Salud.desdeElDia(desdeMs, ahoraMs)}."
        // sin revisar por un corte de ANA: la lista vacia lo dice con su fecha; arriba de una lista, la nota (una vez)
        fun porCorte(desdeMs: Long?, depto: String? = null): RevisionRios {
            val nota = Salud.textoCorteLargo(desdeMs, ahoraMs, depto)
            val conNota = if (depto == null) notas.ifEmpty { listOf(nota) } else (notas + nota).distinct()
            return RevisionRios(false, conNota, lista(desdeMs))
        }

        if (departamento != null) {
            if (caudales == null) return RevisionRios(false, (notas + TEXTO_CONSULTA_RIOS).distinct())
            val ventanaMs = (if (atrasada) Salud.VENTANA_MEDIDOS_H else Salud.VENTANA_CON_DATO_H) * HORA_MS
            val delDepto = caudales.filter { Departamentos.mismo(it.departamento, departamento) && it.umbral_alerta != null }
            // las de crecida medidas en la ventana (las de nivel bajo vigilan que el rio no baje: Rios.coberturaAna)
            if (Rios.coberturaAna(caudales, departamento, ahoraMs, ventanaMs) > 0) return RevisionRios(true)
            val ultimaDepto = delDepto.filter { it.valor != null }.mapNotNull { Cauces.lecturaMs(it) }.maxOrNull() ?: respaldoDeptoMs
            val conocidos = delDepto.isNotEmpty() || respaldoDeptoMs != null
            if (!conocidos) {
                // sin el historial del departamento no se sabe si tiene rios de ANA
                if (!respaldoDeptoLeido) return RevisionRios(false, (notas + TEXTO_CONSULTA_RIOS).distinct())
                return RevisionRios(true, sinRios = true)
            }
            if (corte) return porCorte(ultima)
            if (Salud.corteLargoZona(ultimaDepto, atrasada, ahoraMs)) return porCorte(ultimaDepto, departamento)
            // con alguna estacion medida pero solo de nivel bajo, o ninguna medida en la ventana: no se puede decir
            // que no haya alertas de rios (lo que falta lo dicen las notas; sin ellas, "SIFEC no pudo revisar...")
            return RevisionRios(false, notas)
        }

        val porFalla = fallas.any { it.codigo == "ana" || it.codigo == "relevo" }
        if (!porFalla && !atrasada) return RevisionRios(true)
        if (corte) return porCorte(ultima)
        return RevisionRios(false, notas)
    }

    /** La falla del lector de avisos de SENAMHI (Salud.textoFalla 'avisos'); null si leyo bien o no se sabe. */
    fun fallaAvisos(latidos: List<Latido>?, latidosEnMs: Long?, ahoraMs: Long): String? {
        val salud: Map<String, SaludServicio> = latidos?.let { Salud.deLatidos(it, latidosEnMs ?: ahoraMs) } ?: return null
        return Salud.textoFalla(salud, "avisos", ahoraMs)
    }

    /**
     * El lector de avisos de SENAMHI leyo todo en su ultima vuelta (latido 'avisos' al dia y sin fallas, como
     * ZonaAhora.avisosConfirmados): solo asi se dice "no hay avisos". Sin latidos (la consulta fallo) no se sabe.
     */
    fun avisosConfirmados(latidos: List<Latido>?, latidosEnMs: Long?, ahoraMs: Long): Boolean {
        val salud = latidos?.let { Salud.deLatidos(it, latidosEnMs ?: ahoraMs) } ?: return false
        return Salud.estadoLector(salud, "avisos") == EstadoLector.OK && salud["avisos"]?.ok == true
    }

    /**
     * Titulo y texto de la lista sin alertas oficiales. Con todo revisado, "No hay alertas ni avisos oficiales vigentes
     * en Cajamarca..."; si no, "Sin alertas registradas" y lo que no se pudo revisar: los avisos de SENAMHI (su lector
     * fallo, o no se sabe si leyo: la web, "No se ven avisos de SENAMHI..., pero SIFEC no puede confirmar que los haya
     * leído") o los rios de ANA (en un corte, `lista`, sin decir que SIFEC no pudo revisarlos: la falla no es suya). Un
     * departamento sin rios de ANA (`sinRios`) lo dice, sin culpar a nadie. Sin la revision de los rios (`rios` null:
     * todavia se revisan, por ejemplo los del departamento nuevo tras cambiar la zona) no se dice "no hay" de ellos:
     * "Revisando los ríos…" y lo que se sabe de los avisos (la web: vacioAlertas con los rios "cargando").
     */
    fun textos(miZona: Boolean, ambito: String, rios: RevisionRios?, fallaAvisos: String?, avisosConfirmados: Boolean = true): Pair<String, String> {
        val donde = if (miZona) "en tu zona" else "en el país"
        val avisos = fallaAvisos ?: if (avisosConfirmados) "No hay avisos oficiales de SENAMHI vigentes en $ambito."
        else "No se ven avisos de SENAMHI en $ambito, pero SIFEC no puede confirmar que los haya leído en su última revisión: puede haber avisos que no se muestran."
        if (rios == null) return REVISANDO_RIOS to avisos
        val riosOk = rios.revisados
        val sinRios = if (rios.sinRios) "SIFEC no tiene ríos con nivel de alerta de ANA en $ambito." else null
        if (riosOk && fallaAvisos == null && avisosConfirmados) {
            return "Sin alertas oficiales $donde" to
                if (miZona) listOfNotNull("No hay alertas ni avisos oficiales vigentes en $ambito.", sinRios, "Si SENAMHI o ANA publican uno, aparecerá aquí.").joinToString(" ")
                else "No hay alertas ni avisos oficiales vigentes en el país."
        }
        val partes = mutableListOf(avisos)
        if (!rios.revisados) {
            partes += rios.lista ?: (rios.notas + "SIFEC no pudo revisar los ríos: puede haber alertas de ríos que no se muestran.").joinToString(" ")
        } else if (sinRios != null) {
            partes += sinRios
        }
        return "Sin alertas registradas $donde" to partes.joinToString(" ")
    }

    /**
     * Las notas de los rios sobre una lista con alertas (la web las pone arriba de la lista): lo que no se pudo revisar,
     * una vez. Vacia si los rios se revisaron.
     */
    fun notasConLista(rios: RevisionRios?): List<String> = if (rios == null || rios.revisados) emptyList() else rios.notas
}
