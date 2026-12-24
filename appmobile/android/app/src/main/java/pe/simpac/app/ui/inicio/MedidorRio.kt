package pe.simpac.app.ui.inicio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import pe.simpac.app.data.CaudalActual
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.EstadoCauce
import pe.simpac.app.dominio.FuenteTelefonos
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.ui.Intents
import pe.simpac.app.ui.componentes.BotonEnlace
import pe.simpac.app.ui.componentes.Haptica
import pe.simpac.app.ui.componentes.LineaFuente
import pe.simpac.app.ui.componentes.temaOscuro

/** El nivel de peligro que dice una estacion (un rio muy bajo nunca pasa de "aviso", como en Alertas.nivelDe). */
internal fun nivelDeEstacion(estado: EstadoCauce, bajo: Boolean): Nivel = when (estado) {
    EstadoCauce.EMERGENCIA -> if (bajo) Nivel.AVISO else Nivel.EMERGENCIA
    EstadoCauce.ALERTA -> if (bajo) Nivel.AVISO else Nivel.ALERTA
    EstadoCauce.ATENTO -> Nivel.AVISO
    EstadoCauce.NORMAL -> Nivel.NORMAL
    EstadoCauce.SD -> Nivel.SIN_DATO
}

/** "Alerta si pasa 14 m³/s · emergencia si pasa 18 m³/s" (o "si baja de", para una estacion de nivel bajo); null sin umbral. */
internal fun textoUmbrales(m: MedidorInicio): String? {
    val t = m.texto ?: return null
    val ua = t.ua ?: return null
    val u = unidad(m.lectura?.unidad)
    val ue = t.ue
    return if (m.escala.modo == ModoMedidor.BAJO) {
        "Alerta si baja de ${Cauces.num(ua)} $u" + (ue?.let { " · emergencia si baja de ${Cauces.num(it)} $u" } ?: "")
    } else {
        "Alerta si pasa ${Cauces.num(ua)} $u" + (ue?.let { " · emergencia si pasa ${Cauces.num(it)} $u" } ?: "")
    }
}

/**
 * "Estación Mashcón (ANA) · medido hoy 18:00 · a 2,3 km" (la distancia como la escribe la web: DistanciasRio.textoMetros);
 * sin estacion conocida, "Medición de ANA" (MedidorCaudal.jsx). La lectura que confirmaron telefonos con la app lo dice:
 * "Estación Mashcón (ANA, desde teléfonos con la app SIFEC) · ...".
 */
internal fun textoEstacion(m: MedidorInicio): String = listOfNotNull(
    FuenteTelefonos.fuente(m.lectura).let { f -> m.estacion?.let { "Estación $it ($f)" } ?: "Medición de $f" },
    m.cuando?.let { "medido $it" },
    m.km?.let { "a ${DistanciasRio.textoMetros(it * 1000)}" },
).joinToString(" · ")

private fun unidad(u: String?): String = Cauces.unidadRio(u)

/** Una unidad de caudal lleva "/s" (medidor.js esNivel); compilada una vez. */
private val POR_SEGUNDO = Regex("/\\s*s\\b", RegexOption.IGNORE_CASE)

/** medidor.js esNivel: la estacion mide un nivel (m, m s. n. m.) y no un caudal. Sin unidad, caudal. */
private fun esNivel(u: String?): Boolean = !u.isNullOrEmpty() && !POR_SEGUNDO.containsMatchIn(u)

/**
 * El numero grande del medidor con decimales fijos, como MedidorCaudal.jsx (num(valor, decimales)): 2 en un nivel o bajo
 * 10, 1 bajo 100 y ninguno desde ahi: "2,50", "45,7", "150", "3812,46", "12.346". Los umbrales y las frases siguen con
 * Cauces.num (cifra, sin ceros de mas), como la web.
 */
internal fun numeroGrande(valor: Double, unidad: String?): String =
    Cauces.numFijo(valor, if (esNivel(unidad) || valor < 10) 2 else if (valor < 100) 1 else 0)

/** El numero grande con su unidad como la escriben los textos (Cauces.unidadRio): "2,50 m³/s"; null sin valor. */
internal fun valorGrande(l: CaudalActual): String? = l.valor?.let { "${numeroGrande(it, l.unidad)} ${unidad(l.unidad)}".trim() }

/** El numero grande sin una medicion al dia: una raya, sin unidad (MedidorCaudal.jsx: `numero ?? "—"`). */
internal const val SIN_NUMERO = "—"

/**
 * Lo que dice el numero grande del medidor. Al dia, el valor con su unidad (valorGrande: "2,50 m³/s"); sin valor, "Sin
 * valor". Sin medicion al dia, SIN_NUMERO sin unidad, como la web (MedidorCaudal.jsx deja el numero en null si la lectura
 * no es vigente): la ultima lectura la dice solo la frase de abajo, con su cifra (Cauces.num), y la tarjeta no escribe el
 * mismo numero de dos maneras ("0,30 m³/s" arriba y "0,3 m³/s" abajo).
 */
internal fun numeroMedidor(m: MedidorInicio): String = if (m.alDia) m.lectura?.let { valorGrande(it) } ?: "Sin valor" else SIN_NUMERO

/**
 * Las lineas de fuente bajo el medidor: la de su estacion ("Estación Mashcón (ANA) · medido hoy 18:00 · a 2,3 km") o, si
 * es de otro rio que el del chip de distancia, la que dice cual es y por que (zonaAhora.js lineaOtroRio) y, con la medicion
 * al dia, cuando se midio: "Medido: hoy 18:00 (ANA)" (la web: MedidorCaudal.jsx). Sin medicion al dia no hace falta: el
 * texto de sin medicion ya trae la fecha.
 */
internal fun lineasFuente(m: MedidorInicio, hoy: LocalDate = Tiempo.hoyPeru()): List<String> {
    val otro = m.otroRio ?: return listOf(textoEstacion(m))
    return listOfNotNull(otro, if (m.alDia) m.lectura?.let { Cauces.lecturaRio(it, hoy) }?.let { "Medido: $it" } else null)
}

/**
 * Medidor de la estacion de ANA del rio de la zona (la misma escala que el medidor de la web, en barra): el valor con
 * cifras tabulares, la barra con los tramos de nivel de peligro (normal, cerca, alerta, emergencia) y la marca de cada
 * umbral, la frase de ANA y cuando se midio. Una medicion de mas de 30 h va en gris, sin tramos ni marca: no dice como
 * esta el rio hoy, solo cual fue la ultima. TalkBack lee los textos (valor, umbrales, frase, estacion) una vez: la barra
 * es solo dibujo y no tiene etiqueta propia (antes repetia el valor y los umbrales).
 */
@Composable
internal fun MedidorRioVista(m: MedidorInicio, modifier: Modifier = Modifier) {
    val oscuro = temaOscuro()
    val t = m.texto
    val nivel = t?.let { nivelDeEstacion(it.estado, it.bajo) } ?: Nivel.SIN_DATO
    val alDia = m.alDia && t != null
    val valor = numeroMedidor(m)
    val conTramos = alDia && m.escala.tramos.isNotEmpty()
    val tnum = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum")
    Column(modifier.fillMaxWidth().testTag("medidor_rio"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(m.rio, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(
                if (alDia) t.etiqueta else "Sin medición reciente",
                style = MaterialTheme.typography.labelLarge,
                color = if (alDia && nivel != Nivel.SIN_DATO) tintaNivel(nivel, oscuro) else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            valor,
            style = tnum,
            fontWeight = FontWeight.SemiBold,
            color = if (alDia) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            // la raya no se lee en voz alta: "Sin medición reciente" y la frase ya dicen lo que falta
            modifier = if (alDia) Modifier else Modifier.clearAndSetSemantics { },
        )
        BarraMedidor(
            escala = m.escala,
            conTramos = conTramos,
            modifier = Modifier.fillMaxWidth().height(16.dp),
        )
        if (conTramos) textoUmbrales(m)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            if (alDia) t.frase else m.sinMedicion ?: Cauces.sinDatosEstacion(m.estacion, null, System.currentTimeMillis()),
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
        )
        // sin medicion al dia, su ultima lectura en una linea aparte, con la cifra de las frases (Cauces.num), no la del
        // numero grande (la web: MedidorCaudal.jsx lineaUltima); mientras llega del historial, nada
        if (!alDia) m.ultimaLinea?.let {
            Text(
                it, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("ultima_lectura_medidor"),
            )
        }
        // lo que pasa en su cuenca (zonaRio.js notaCuenca con conHidro): los avisos por lluvias, la lluvia medida, el aviso
        // hidrologico vigente de su rio y el que todavia no rige, con el enlace del primero que lo tiene (MedidorCaudal.jsx
        // "Ver el aviso de SENAMHI"): sin color, no cambia el del medidor
        m.cuenca?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("cuenca_medidor"))
            m.urlCuenca?.let { url ->
                val contexto = LocalContext.current
                val vista = LocalView.current
                BotonEnlace("Ver el aviso de SENAMHI", Modifier.testTag("enlace_cuenca_medidor")) {
                    Haptica.toque(vista)
                    Intents.abrirNavegador(contexto, url)
                }
            }
        }
        // de otro rio que el del chip de distancia: la linea que dice cual es y por que (zonaAhora.js lineaOtroRio), con la
        // hora de la medicion
        lineasFuente(m).forEach { LineaFuente(it) }
    }
}

/**
 * La barra: pista neutra, tramos de nivel recortados a una pastilla, marcas de umbral y el punto del valor. Invisible para
 * TalkBack (clearAndSetSemantics vacio): lo que dice ya esta en los textos del medidor.
 */
@Composable
private fun BarraMedidor(escala: EscalaMedidor, conTramos: Boolean, modifier: Modifier) {
    val pista = MaterialTheme.colorScheme.surfaceVariant
    val borde = MaterialTheme.colorScheme.outline
    val punto = MaterialTheme.colorScheme.onSurface
    val fondo = MaterialTheme.colorScheme.surface
    Canvas(modifier.clearAndSetSemantics {}) {
        val alto = size.height * 0.5f
        val arriba = (size.height - alto) / 2
        val radio = CornerRadius(alto / 2, alto / 2)
        val forma = Path().apply { addRoundRect(RoundRect(0f, arriba, size.width, arriba + alto, radio)) }
        drawRoundRect(pista, topLeft = Offset(0f, arriba), size = Size(size.width, alto), cornerRadius = radio)
        val max = escala.max
        if (!conTramos || max == null || max <= 0.0) return@Canvas
        clipPath(forma) {
            escala.tramos.forEach { t ->
                val x0 = (t.desde / max).toFloat().coerceIn(0f, 1f) * size.width
                val x1 = (t.hasta / max).toFloat().coerceIn(0f, 1f) * size.width
                if (x1 > x0) drawRect(Color(t.nivel.fondo), topLeft = Offset(x0, arriba), size = Size(x1 - x0, alto))
            }
        }
        escala.marcas.forEach { mk ->
            val x = mk.fraccion.toFloat().coerceIn(0f, 1f) * size.width
            drawLine(borde, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
        }
        val x = escala.fraccion.toFloat().coerceIn(0f, 1f) * size.width
        val r = size.height / 2
        drawCircle(fondo, radius = r, center = Offset(x.coerceIn(r, size.width - r), size.height / 2))
        drawCircle(punto, radius = r - 1.dp.toPx(), center = Offset(x.coerceIn(r, size.width - r), size.height / 2), style = Stroke(width = 2.dp.toPx()))
    }
}
