package pe.simpac.app.dominio

import java.text.Collator
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import pe.simpac.app.data.AlertaActual

/**
 * Lo que SENAMHI preve en un departamento para los dias que vienen (lib/nivel.js previsionDe, la misma frase del titular y
 * del push): el dia de un aviso por lluvias que todavia no empieza y que sube el nivel.
 * - `dia`: el dia de Peru en que empieza (AAAA-MM-DD); `diaTexto`: "jueves 24".
 * - `nivel`: con el que contara en el departamento ese dia (el efectivo mas alto del aviso ese dia: Alertas.nivelEnZona);
 *   `nivelOficial`: su color oficial mas alto ese dia; `parcial`: el oficial es mayor (llega solo a una parte).
 * - `texto`: "SENAMHI prevé lluvias de nivel naranja el jueves 24 (rojo en parte de Cajamarca)", sin punto final.
 * - `detalle`: lo que dice SENAMHI en la fila de su color mas alto, a lo mas 200 caracteres; null si no dice nada.
 */
data class Prevision(
    val clave: String,
    val referencia: String,
    val dia: String,
    val diaTexto: String,
    val nivel: Nivel,
    val nivelOficial: Nivel,
    val parcial: Boolean,
    val texto: String,
    val detalle: String?,
)

/** Hasta donde llega un aviso que viene en uno de sus departamentos (lib/alertas.js agruparAlertas, porZona). */
data class ZonaProxima(val zona: String?, val cobertura: Double?, val enCapital: Boolean?)

/**
 * Una tarjeta de "Próximos días" (lib/alertas.js agruparAlertas con las filas que todavia no empiezan): un aviso por lluvias
 * en un dia de Peru con un mismo nivel oficial (`nivelOficial`, su color) y el mismo nivel con el que cuenta (`nivel`), con
 * todos sus departamentos (`zonas` y `porZona`, en el orden en que llegan). `alerta`: la fila de su primer departamento con
 * el detalle, la cobertura y en_capital de su color mas alto (de ella salen el titulo y la referencia). `parcial`: el color
 * oficial es mayor que el nivel con el que cuenta (llega solo a una parte del departamento). `desdeMs`: cuando empieza.
 */
data class TarjetaProxima(
    val clave: String,
    val alerta: AlertaActual,
    val dia: String,
    val desdeMs: Long,
    val nivelOficial: Nivel,
    val nivel: Nivel,
    val parcial: Boolean,
    val zonas: List<String>,
    val porZona: List<ZonaProxima>,
)

/** Las tarjetas de los proximos dias (lib/alertas.js prepararProximas): las del departamento y las del resto del pais. */
data class ListasProximas(val aqui: List<TarjetaProxima>, val resto: List<TarjetaProxima>)

/**
 * Los avisos de SENAMHI por lluvias que empiezan en los proximos dias (Repositorio.alertasProximas, las filas de la tabla
 * alerta con `desde` en los proximos 3 dias: lib/queries.js getAlertasProximas), como la web:
 * - Inicio dice en la tarjeta de la zona lo que SENAMHI preve (zona: lib/zonaAhora.js proximaZona), solo si sube el nivel
 *   de la tarjeta;
 * - Alertas los lista en "Próximos días" (preparar, etiqueta, frasePrevista, cuotaColor y textoZonas: lib/alertas.js y
 *   pages/Alertas.jsx ListaProximas).
 * Nada de esto sube el nivel de hoy ni cuenta en el chip de alertas de Inicio ni en "N alertas y avisos oficiales": todavia
 * no rige. Solo cuentan las filas de tipo 'aviso' con nivel de aviso, alerta o emergencia que empiezan despues de `ahoraMs`
 * (lo que ya empezo esta en alerta_actual; quien las muestra junto a las alertas da la hora de esa lectura: corte). Modulo
 * puro.
 */
object Proximas {
    /** Cuantos dias adelante mira la consulta (lib/queries.js DIAS_PROXIMAS). */
    const val DIAS = 3

    /** Pasado esto, una lectura de las alertas ya no dice que lo que viene no empezo (los 90 min de la copia vieja de Inicio). */
    private const val CORTE_MAX_MS = 90 * 60_000L

    /**
     * La hora que separa lo que viene de lo que ya empezo: la de la lectura de las alertas (`leidasEn`) y no la de ahora. Un
     * aviso que empezo despues de esa lectura todavia no esta entre las alertas (alerta_actual no trae lo que no rige): sigue
     * siendo lo que viene hasta que una recarga lo pase a ellas, a lo mas 90 min, y nunca falta en los dos lados. La web corta
     * igual, con la hora de su ultimo calculo. Sin esa hora, `ahoraMs`.
     */
    fun corte(leidasEn: Long?, ahoraMs: Long): Long = (leidasEn ?: ahoraMs).coerceIn(ahoraMs - CORTE_MAX_MS, ahoraMs)

    private val DIAS_SEMANA = listOf("lunes", "martes", "miércoles", "jueves", "viernes", "sábado", "domingo")

    /** El nivel como lo cuenta la web (lib/nivel.js ordenNivel): sin datos 0, normal 1, aviso 2, alerta 3, emergencia 4. */
    private fun rango(n: Nivel): Int = when (n) {
        Nivel.SIN_DATO -> 0
        Nivel.NORMAL -> 1
        Nivel.AVISO -> 2
        Nivel.ALERTA -> 3
        Nivel.EMERGENCIA -> 4
    }

    /** El color con que SENAMHI nombra un nivel de aviso (lib/nivel.js COLOR_AVISO): "amarillo", "naranja" o "rojo". */
    private fun color(n: Nivel): String = when (n) {
        Nivel.AVISO -> "amarillo"
        Nivel.ALERTA -> "naranja"
        Nivel.EMERGENCIA -> "rojo"
        else -> n.clave
    }

    /** El nivel oficial de una fila de aviso por lluvias; null si no es aviso, alerta ni emergencia. */
    private fun nivelAviso(a: AlertaActual): Nivel? =
        Nivel.desde(a.nivel).takeIf { it == Nivel.AVISO || it == Nivel.ALERTA || it == Nivel.EMERGENCIA }

    /** El dia de Peru (AAAA-MM-DD) de un instante. */
    private fun diaPeru(ms: Long): String = Instant.ofEpochMilli(ms).atZone(Tiempo.ZONA_PERU).toLocalDate().toString()

    /** "jueves 24" de un dia "AAAA-MM-DD" de Peru (lib/nivel.js textoDia). */
    fun textoDia(dia: String): String {
        val f = runCatching { LocalDate.parse(dia.take(10)) }.getOrNull() ?: return dia
        return "${DIAS_SEMANA[f.dayOfWeek.value - 1]} ${f.dayOfMonth}"
    }

    /**
     * La frase de un dia que viene (lib/nivel.js frasePrevision): `efectivo` es el nivel con el que cuenta en `donde` ese
     * dia y `oficial` su color oficial mas alto. "SENAMHI prevé lluvias de nivel rojo el domingo 20", "... de nivel rojo el
     * domingo 20 en parte de Cajamarca" o "... de nivel naranja el domingo 20 (rojo en parte de Cajamarca)". `donde` puede
     * ser "Piura y Tumbes".
     */
    fun frase(efectivo: Nivel, oficial: Nivel, dia: String, donde: String): String {
        val elDia = textoDia(dia)
        return when {
            rango(oficial) <= rango(efectivo) -> "SENAMHI prevé lluvias de nivel ${color(efectivo)} el $elDia"
            efectivo == Nivel.AVISO -> "SENAMHI prevé lluvias de nivel ${color(oficial)} el $elDia en parte de $donde"
            else -> "SENAMHI prevé lluvias de nivel ${color(efectivo)} el $elDia (${color(oficial)} en parte de $donde)"
        }
    }

    /** Un aviso en un dia, mientras se juntan sus filas del departamento (previsionDe). */
    private class GrupoDia(val referencia: String, val dia: String, var desde: Long, var oficial: Nivel, var efectivo: Nivel, var detalle: String?)

    /**
     * Lo que SENAMHI preve para `departamento` (lib/nivel.js previsionDe): entre las filas que todavia no empiezan se junta
     * un grupo por aviso y dia de Peru (el nivel oficial mas alto, con su detalle, y el efectivo mas alto) y se elige uno
     * cuyo nivel efectivo es mayor que `nivelActual`: el mas alto y, a igual nivel, el que empieza antes, el de color
     * oficial mas alto y la referencia mayor. null si ninguno sube el nivel.
     */
    fun prevision(filas: List<AlertaActual>?, departamento: String?, nivelActual: Nivel, ahoraMs: Long): Prevision? {
        val k = Departamentos.claveDepto(departamento) ?: return null
        if (filas == null) return null
        val grupos = LinkedHashMap<String, GrupoDia>()
        for (a in filas) {
            if (a.tipo != "aviso" || Departamentos.claveDepto(a.zona) != k) continue
            val oficial = nivelAviso(a) ?: continue
            val desde = Tiempo.parsearMs(a.desde) ?: continue
            if (desde <= ahoraMs) continue
            val ref = a.referencia ?: ""
            val dia = diaPeru(desde)
            val efectivo = Alertas.nivelEnZona(a)
            val g = grupos["$ref|$dia"]
            if (g == null) {
                grupos["$ref|$dia"] = GrupoDia(ref, dia, desde, oficial, efectivo, a.detalle)
                continue
            }
            g.desde = minOf(g.desde, desde)
            if (rango(oficial) > rango(g.oficial)) {
                g.oficial = oficial
                g.detalle = a.detalle
            }
            if (rango(efectivo) > rango(g.efectivo)) g.efectivo = efectivo
        }
        val candidatos = grupos.values.filter { rango(it.efectivo) > rango(nivelActual) }
        if (candidatos.isEmpty()) return null
        val g = candidatos.reduce { m, x -> if (gana(x, m)) x else m }
        val detalle = g.detalle.orEmpty().trim()
        return Prevision(
            clave = "${g.referencia}|${g.dia}|${g.efectivo.clave}",
            referencia = g.referencia,
            dia = g.dia,
            diaTexto = textoDia(g.dia),
            nivel = g.efectivo,
            nivelOficial = g.oficial,
            parcial = rango(g.oficial) > rango(g.efectivo),
            texto = frase(g.efectivo, g.oficial, g.dia, departamento.orEmpty()),
            detalle = if (detalle.isEmpty()) null else acortar(detalle, 200),
        )
    }

    /** `x` gana a `m` (el reduce de previsionDe): mas alto, despues el mas cercano, el de color mas alto y la referencia mayor. */
    private fun gana(x: GrupoDia, m: GrupoDia): Boolean = when {
        x.efectivo != m.efectivo -> rango(x.efectivo) > rango(m.efectivo)
        x.desde != m.desde -> x.desde < m.desde
        x.oficial != m.oficial -> rango(x.oficial) > rango(m.oficial)
        else -> x.referencia > m.referencia
    }

    /** "texto largo…" en `maximo` caracteres, cortado en un espacio (lib/nivel.js acortar, titular.py _acortar). */
    private fun acortar(texto: String, maximo: Int): String {
        if (texto.length <= maximo) return texto
        val corte = texto.substring(0, maximo - 1)
        val k = corte.lastIndexOf(' ')
        return (if (k >= 0) corte.substring(0, k) else corte).trimEnd(' ', ',', ';', ':') + "…"
    }

    /**
     * La linea de lo que viene en la tarjeta de la zona (lib/zonaAhora.js proximaZona con las filas de los proximos dias):
     * prevision con el nivel de la tarjeta (sin datos cuenta como normal); null si nada sube ese nivel. Sin filas (null: la
     * consulta fallo o aun no llega; vacia: no hay avisos por lluvias que empiecen en todo el pais), null: la web prueba
     * entonces con la prevision del panorama, la del titular y las areas de aviso_vigente que vienen, que Inicio no tiene.
     */
    fun zona(filas: List<AlertaActual>?, departamento: String?, nivel: Nivel, ahoraMs: Long): Prevision? {
        if (filas.isNullOrEmpty() || departamento.isNullOrBlank()) return null
        return prevision(filas, departamento, if (nivel == Nivel.SIN_DATO) Nivel.NORMAL else nivel, ahoraMs)
    }

    /** Las filas de un aviso en un departamento y un dia, mientras se juntan (agruparAlertas, primer paso). */
    private class GrupoZona(var fila: AlertaActual, val dia: String, var oficial: Nivel, var efectivo: Nivel, var desde: Long)

    /**
     * Las tarjetas de lib/alertas.js agruparAlertas para los avisos por lluvias: 1. las filas de un aviso en un departamento
     * y un dia van juntas (el nivel oficial mas alto con su detalle, su cobertura y su en_capital; el efectivo mas alto; la
     * hora mas temprana); 2. un mismo aviso y dia con el mismo nivel oficial y efectivo en varios departamentos va en una
     * sola tarjeta con todas sus zonas.
     */
    private fun agrupar(filas: List<AlertaActual>): List<TarjetaProxima> {
        val porZona = LinkedHashMap<String, GrupoZona>()
        for (a in filas) {
            val oficial = nivelAviso(a) ?: continue
            val desde = Tiempo.parsearMs(a.desde) ?: continue
            val dia = diaPeru(desde)
            val efectivo = Alertas.nivelEnZona(a)
            val clave = "${a.tipo}|${a.referencia}|${Departamentos.claveDepto(a.zona)}|$dia"
            val g = porZona[clave]
            if (g == null) {
                porZona[clave] = GrupoZona(a, dia, oficial, efectivo, desde)
                continue
            }
            if (rango(oficial) > rango(g.oficial)) {
                g.oficial = oficial
                g.fila = g.fila.copy(
                    nivel = a.nivel, detalle = a.detalle, cobertura = a.cobertura, en_capital = a.en_capital, lat = a.lat, lon = a.lon,
                    valor = a.valor, umbral = a.umbral,
                )
            }
            if (rango(efectivo) > rango(g.efectivo)) g.efectivo = efectivo
            g.desde = minOf(g.desde, desde)
        }
        val tarjetas = LinkedHashMap<String, TarjetaProxima>()
        for (g in porZona.values) {
            val zona = ZonaProxima(g.fila.zona, g.fila.cobertura?.takeIf { it.isFinite() }, g.fila.en_capital)
            val clave = "${g.fila.tipo}|${g.fila.referencia}|${g.dia}|${g.oficial.clave}|${g.efectivo.clave}"
            val t = tarjetas[clave]
            if (t == null) {
                tarjetas[clave] = TarjetaProxima(
                    clave = clave, alerta = g.fila, dia = g.dia, desdeMs = g.desde, nivelOficial = g.oficial, nivel = g.efectivo,
                    parcial = rango(g.oficial) > rango(g.efectivo), zonas = listOfNotNull(g.fila.zona?.takeIf { it.isNotEmpty() }),
                    porZona = listOf(zona),
                )
                continue
            }
            val nombre = g.fila.zona
            val conZona = if (!nombre.isNullOrEmpty() && nombre !in t.zonas) t.copy(zonas = t.zonas + nombre, porZona = t.porZona + zona) else t
            tarjetas[clave] = conZona.copy(desdeMs = minOf(conZona.desdeMs, g.desde))
        }
        return tarjetas.values.toList()
    }

    /**
     * Los avisos por lluvias que empiezan despues de `ahoraMs` en tarjetas (lib/alertas.js prepararProximas): del dia mas
     * cercano al mas lejano y, el mismo dia, del nivel con el que cuentan mas alto al mas bajo, del color oficial mas alto
     * al mas bajo y por referencia. `aqui`: las de `departamento` (ninguna sin departamento); `resto`: las de los demas.
     * `nivel`: el filtro de nivel de la web (el nivel con el que cuentan); null, todos.
     */
    fun preparar(filas: List<AlertaActual>?, departamento: String?, ahoraMs: Long, nivel: Nivel? = null): ListasProximas {
        val k = Departamentos.claveDepto(departamento)
        val futuras = filas.orEmpty().filter { a -> a.tipo == "aviso" && (Tiempo.parsearMs(a.desde) ?: Long.MIN_VALUE) > ahoraMs }
        val cotejo = Collator.getInstance(Locale.forLanguageTag("es"))
        val orden = compareBy<TarjetaProxima> { it.desdeMs }
            .thenBy { it.nivel.orden }
            .thenByDescending { rango(it.nivelOficial) }
            .thenComparator { a, b -> cotejo.compare(a.alerta.referencia.toString(), b.alerta.referencia.toString()) }
        fun listas(xs: List<AlertaActual>) = agrupar(xs).filter { nivel == null || it.nivel == nivel }.sortedWith(orden)
        return ListasProximas(
            aqui = if (k != null) listas(futuras.filter { Departamentos.claveDepto(it.zona) == k }) else emptyList(),
            resto = listas(if (k != null) futuras.filter { Departamentos.claveDepto(it.zona) != k } else futuras),
        )
    }

    /**
     * El rotulo de una tarjeta (lib/nivel.js etiquetaAviso): "Aviso rojo"; "Aviso naranja en parte" si llega solo a una
     * parte y alli cuenta como aviso; "Aviso naranja" si el rojo llega a una parte y el naranja a todo el departamento.
     */
    fun etiqueta(t: TarjetaProxima): String = when {
        !t.parcial -> "Aviso ${color(t.nivelOficial)}"
        t.nivel == Nivel.AVISO -> "Aviso ${color(t.nivelOficial)} en parte"
        else -> "Aviso ${color(t.nivel)}"
    }

    /**
     * La frase de una tarjeta (lib/alertas.js frasePrevista): con "Mi zona", la del departamento; si no, la de sus zonas
     * ("Piura y Tumbes", "4 departamentos"). Sin punto final.
     */
    fun frasePrevista(t: TarjetaProxima, departamento: String? = null): String {
        val donde = departamento?.takeIf { it.isNotEmpty() }
            ?: if (t.zonas.size <= 2) listaY(t.zonas) else "${t.zonas.size} departamentos"
        return frase(t.nivel, t.nivelOficial, t.dia, donde)
    }

    /**
     * "24 %", "menos del 1 %" o "100 %" de una cobertura de 0 a 1 (lib/alertas.js textoPorcentaje): hacia abajo, para que
     * una parte (menos de un cuarto) nunca salga como "25 %"; null sin cobertura o con 0 (un area sin estaciones de lluvia).
     */
    fun textoPorcentaje(c: Double?): String? {
        if (c == null || !c.isFinite() || c <= 0.0) return null
        if (c < 0.01) return "menos del 1 %"
        // Math.round de Java redondea las mitades hacia arriba, como el de JavaScript
        return "${Math.round(c * 1000) / 10} %"
    }

    /**
     * "Rojo: 12 % de sus estaciones de lluvia" (lib/alertas.js cuotaColor): la parte de `departamento` a la que llega el
     * color oficial de una tarjeta que llega solo a una parte (la frase ya dice "en parte de"). null si llega entera o no
     * se sabe.
     */
    fun cuotaColor(t: TarjetaProxima, departamento: String?): String? {
        if (t.alerta.tipo != "aviso" || !t.parcial) return null
        val k = Departamentos.claveDepto(departamento)
        val z = t.porZona.firstOrNull { k != null && Departamentos.claveDepto(it.zona) == k } ?: t.porZona.singleOrNull()
        val pct = textoPorcentaje(z?.cobertura) ?: return null
        return "${color(t.nivelOficial).replaceFirstChar { it.uppercase() }}: $pct de sus estaciones de lluvia"
    }

    /**
     * "Cajamarca", "Cajamarca y La Libertad", "Cajamarca, Piura y Tumbes" o "Cajamarca, Piura y 3 más" (lib/alertas.js
     * textoZonas). `primero`: el departamento que va adelante, si esta; los demas quedan en su orden.
     */
    fun textoZonas(lista: List<String>, primero: String? = null): String {
        val k = Departamentos.claveDepto(primero)
        val zonas = if (k != null) lista.sortedByDescending { Departamentos.claveDepto(it) == k } else lista
        return when (zonas.size) {
            0 -> ""
            1 -> zonas[0]
            2 -> "${zonas[0]} y ${zonas[1]}"
            3 -> "${zonas[0]}, ${zonas[1]} y ${zonas[2]}"
            else -> "${zonas[0]}, ${zonas[1]} y ${zonas.size - 2} más"
        }
    }

    /** "A", "A y B", "A, B y C". */
    private fun listaY(xs: List<String>): String =
        if (xs.size > 1) xs.dropLast(1).joinToString(", ") + " y " + xs.last() else xs.firstOrNull().orEmpty()
}
