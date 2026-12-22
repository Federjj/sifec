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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.EstadoCauce
import pe.simpac.app.dominio.Geo
import pe.simpac.app.dominio.Nivel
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
    val ua = m.texto.ua ?: return null
    val u = unidad(m.lectura.unidad)
    val ue = m.texto.ue
    return if (m.escala.modo == ModoMedidor.BAJO) {
        "Alerta si baja de ${Cauces.num(ua)} $u" + (ue?.let { " · emergencia si baja de ${Cauces.num(it)} $u" } ?: "")
    } else {
        "Alerta si pasa ${Cauces.num(ua)} $u" + (ue?.let { " · emergencia si pasa ${Cauces.num(it)} $u" } ?: "")
    }
}

/** "Estación Mashcón (ANA) · medido hoy 18:00 · a 2.3 km". */
internal fun textoEstacion(m: MedidorInicio): String = listOfNotNull(
    "Estación ${m.estacion} (ANA)",
    m.cuando?.let { "medido $it" },
    m.km?.let { "a ${Geo.distanciaTexto(it)}" },
).joinToString(" · ")

private fun unidad(u: String?): String = if (u == "m3/s") "m³/s" else u ?: ""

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
    val nivel = nivelDeEstacion(m.texto.estado, m.texto.bajo)
    val valor = m.lectura.valor?.let { "${Cauces.num(it)} ${unidad(m.lectura.unidad)}".trim() } ?: "Sin valor"
    val conTramos = m.alDia && m.escala.tramos.isNotEmpty()
    val tnum = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum")
    Column(modifier.fillMaxWidth().testTag("medidor_rio"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(m.rio, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(
                if (m.alDia) m.texto.etiqueta else "Sin medición reciente",
                style = MaterialTheme.typography.labelLarge,
                color = if (m.alDia && nivel != Nivel.SIN_DATO) tintaNivel(nivel, oscuro) else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            valor,
            style = tnum,
            fontWeight = FontWeight.SemiBold,
            color = if (m.alDia) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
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
            if (m.alDia) m.texto.frase
            else m.sinMedicion ?: ArmadoInicio.sinMedicionReciente(
                m.estacion, Cauces.lecturaMs(m.lectura), m.lectura.valor?.let { valor }, System.currentTimeMillis(),
            ),
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
        )
        LineaFuente(textoEstacion(m))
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
