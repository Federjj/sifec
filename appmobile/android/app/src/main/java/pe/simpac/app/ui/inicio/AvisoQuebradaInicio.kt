package pe.simpac.app.ui.inicio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import pe.simpac.app.dominio.CasoQuebrada
import pe.simpac.app.dominio.Lluvia
import pe.simpac.app.dominio.Quebrada
import pe.simpac.app.dominio.TextoQuebrada
import pe.simpac.app.ui.componentes.BotonEnlace
import pe.simpac.app.ui.componentes.EsqueletoTexto
import pe.simpac.app.ui.componentes.Haptica
import pe.simpac.app.ui.componentes.LineaFuente
import pe.simpac.app.ui.componentes.bordeTarjeta
import pe.simpac.app.ui.componentes.temaOscuro

/*
 * El aviso oficial de SENAMHI de posibles huaicos (activacion de quebradas) en Inicio, como
 * frontend/src/components/AvisoQuebrada.jsx: va aparte del nivel de la zona (no cambia el semaforo ni manda avisos)
 * y se dibuja en dos lugares, cada uno con lo suyo:
 *  - AvisoQuebradaDestacado, bajo la tarjeta de la zona: dentro de una zona del aviso o a 1 km o menos. El color del
 *    aviso va solo en el icono y en la franja del borde (el texto, en el color de siempre), con que hacer, el distrito
 *    de la zona y que no cambia el nivel de tu zona.
 *  - AvisoQuebradaLinea, despues del pronostico: lo demas en una linea discreta (zonas a mas de 1 km, aviso sin zonas,
 *    todavia no sale, no se pudo leer), en gris cuando no hay aviso que leer; nunca verde ni "sin peligro". Mientras se
 *    consulta, su esqueleto quieto; si la consulta fallo en este telefono, "No pudimos leer..." con "Reintentar".
 * Con datos del aviso van su numero, de cuando a cuando rige, cuando se leyo (resaltado y con su edad si tiene mas de
 * 90 min) y la leyenda literal de SENAMHI. Con una ubicacion de margen grande, el texto lo dice. Si la funcion no existe
 * en la BD (oculto), nada.
 *
 * Lo que dice el bloque (`t`, QuebradaInicio.texto) lo arma una vez ContenidoInicio, con la hora de ese momento, y lo
 * vuelve a armar cuando cambia el bloque o cuando vence el aviso que rige: los dos lugares dicen lo mismo.
 */

/** Dentro de una zona del aviso o a 1 km o menos: bajo la tarjeta de la zona, con el color del aviso en el borde y el icono. */
@Composable
internal fun AvisoQuebradaDestacado(q: QuebradaInicio?, t: TextoQuebrada?, modifier: Modifier = Modifier) {
    if (q == null || q.oculto || t == null) return
    val tono = t.tono
    if (!t.destacado || tono == null) return
    val esquema = MaterialTheme.colorScheme
    val franja = Color(tono.fondo)
    val tinta = tintaNivel(tono, temaOscuro())
    Card(
        modifier = modifier.fillMaxWidth().testTag("quebrada_destacado"),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = esquema.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = bordeTarjeta(),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                // la franja del color del aviso en el borde izquierdo (la tarjeta la recorta con sus esquinas)
                .drawBehind { drawRect(franja, size = Size(4.dp.toPx(), size.height)) }
                .padding(start = 20.dp, top = 16.dp, end = 16.dp, bottom = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(IconoQuebrada, contentDescription = null, tint = tinta, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(Quebrada.TITULO, style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(8.dp))
            Text(t.frase, style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("quebrada_frase"))
            t.accion?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
            t.lugar?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, color = esquema.onSurfaceVariant)
            }
            t.margen?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, color = esquema.onSurfaceVariant, modifier = Modifier.testTag("quebrada_margen"))
            }
            t.aparte?.let {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Outlined.Info, contentDescription = null, tint = esquema.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp).size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).testTag("quebrada_aparte"))
                }
            }
            PieQuebrada(t)
        }
    }
}

/**
 * Lo demas, despues del pronostico: una linea discreta con el titulo. Sin pedir todavia (la copia del arranque), su
 * esqueleto mientras carga Inicio; con el aviso destacado arriba, nada aqui.
 */
@Composable
internal fun AvisoQuebradaLinea(
    q: QuebradaInicio?,
    t: TextoQuebrada?,
    cargando: Boolean,
    onReintentar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (q?.oculto == true || (q == null && !cargando)) return
    if (t?.destacado == true) return
    val esquema = MaterialTheme.colorScheme
    val vista = LocalView.current
    Column(modifier.fillMaxWidth().testTag("quebrada")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(IconoQuebrada, contentDescription = null, tint = esquema.onSurfaceVariant, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(Quebrada.TITULO, style = MaterialTheme.typography.labelLarge)
        }
        Spacer(Modifier.height(4.dp))
        when {
            // la consulta de esta carga aun no llega (y no hay fila del mismo origen que mostrar mientras) o "Reintentar"
            q == null || q.sinFilaTodavia -> EsqueletoQuebrada()
            // la consulta fallo en este telefono (o no trajo fila): se dice, en gris y sin calma, con "Reintentar"
            t == null -> {
                Text(Quebrada.SIN_LECTURA, style = MaterialTheme.typography.bodyMedium, color = esquema.onSurfaceVariant, modifier = Modifier.testTag("quebrada_texto"))
                // con TalkBack se distingue del "Reintentar" de la zona: este solo vuelve a pedir el aviso de huaicos
                BotonEnlace(
                    "Reintentar",
                    modifier = Modifier.testTag("quebrada_reintentar").semantics { contentDescription = Quebrada.REINTENTAR },
                ) { Haptica.toque(vista); onReintentar() }
            }
            else -> {
                // sin aviso que leer (todavia no sale o no se pudo leer), en gris; zonas lejos o sin zonas, en el color de siempre
                val gris = t.caso == CasoQuebrada.PENDIENTE || t.caso == CasoQuebrada.SIN_LECTURA
                Text(
                    listOfNotNull(t.frase, t.nota, t.margen).joinToString(" "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (gris) esquema.onSurfaceVariant else esquema.onSurface,
                    modifier = Modifier.testTag("quebrada_texto"),
                )
                PieQuebrada(t)
            }
        }
    }
}

/**
 * Numero y vigencia del aviso, cuando se leyo y la leyenda de SENAMHI. Una lectura de mas de 90 min va aparte, con el
 * reloj y en el color del texto, como las demas horas atrasadas.
 */
@Composable
private fun PieQuebrada(t: TextoQuebrada) {
    if (t.datos == null && t.lectura == null) return
    val esquema = MaterialTheme.colorScheme
    val cifras = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
    val alDia = t.lectura?.takeIf { !t.lecturaVieja }
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val linea = listOfNotNull(t.datos, alDia).joinToString(" ")
        if (linea.isNotEmpty()) Text(linea, style = cifras, color = esquema.onSurfaceVariant, modifier = Modifier.testTag("quebrada_datos"))
        if (t.lectura != null && t.lecturaVieja) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(IconoReloj, contentDescription = null, tint = esquema.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(t.lectura, style = cifras, fontWeight = FontWeight.Medium, color = esquema.onSurface, modifier = Modifier.testTag("quebrada_lectura_vieja"))
            }
        }
        if (t.conFuente) LineaFuente(Lluvia.ATRIBUCION_SENAMHI)
    }
}

/**
 * La linea mientras se consulta, quieta y con el alto del caso mas comun (zonas, ninguna a 1 km o menos), como
 * EsqQuebrada de la web: la frase con su nota (cuatro lineas), los datos del aviso (dos) y la leyenda de SENAMHI (tres).
 */
@Composable
private fun EsqueletoQuebrada() {
    val tipos = MaterialTheme.typography
    Column(
        Modifier.fillMaxWidth().testTag("quebrada_cargando").clearAndSetSemantics { contentDescription = Quebrada.CONSULTANDO },
    ) {
        EsqueletoTexto(tipos.bodyMedium)
        EsqueletoTexto(tipos.bodyMedium, anchoFraccion = 0.85f)
        EsqueletoTexto(tipos.bodyMedium)
        EsqueletoTexto(tipos.bodyMedium, anchoFraccion = 0.35f)
        Spacer(Modifier.height(8.dp))
        EsqueletoTexto(tipos.bodySmall)
        EsqueletoTexto(tipos.bodySmall, anchoFraccion = 0.7f)
        Spacer(Modifier.height(4.dp))
        EsqueletoTexto(tipos.bodySmall)
        EsqueletoTexto(tipos.bodySmall, anchoFraccion = 0.85f)
        EsqueletoTexto(tipos.bodySmall, anchoFraccion = 0.35f)
    }
}

/** Un icono de 24 dp con un trazo de Material (la app trae solo los iconos basicos, sin estos dos). */
private fun icono(nombre: String, trazo: String): ImageVector =
    ImageVector.Builder(name = nombre, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(pathData = addPathNodes(trazo), fill = SolidColor(Color.Black))
        .build()

/** Montanas ("terrain" de Material, delineado): el aviso de huaicos. */
private val IconoQuebrada: ImageVector =
    icono("Outlined.Terrain", "M14 6l-4.22 5.63 1.25 1.67L14 9.33 19 16h-8.46l-4.01-5.37L1 18h22L14 6zM5 16l1.52-2.03L8.04 16H5z")

/** Reloj ("schedule" de Material): una lectura atrasada. */
private val IconoReloj: ImageVector =
    icono("Outlined.Schedule", "M11.99 2C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8zm.5-13H11v6l5.25 3.15.75-1.23-4.5-2.67z")
