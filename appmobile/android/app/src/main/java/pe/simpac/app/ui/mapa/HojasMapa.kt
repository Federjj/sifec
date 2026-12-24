package pe.simpac.app.ui.mapa

import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import pe.simpac.app.data.EstacionSenamhi
import pe.simpac.app.data.PuntoAcudir
import pe.simpac.app.data.ReporteVigente
import pe.simpac.app.dominio.Acudir
import pe.simpac.app.dominio.AvisosMapa
import pe.simpac.app.dominio.Cauces
import pe.simpac.app.dominio.Cauces.LeyendaZonas
import pe.simpac.app.dominio.Coord
import pe.simpac.app.dominio.GeoJson
import pe.simpac.app.dominio.EstadoCauce
import pe.simpac.app.dominio.Fen
import pe.simpac.app.dominio.FuenteTelefonos
import pe.simpac.app.dominio.HidroSenamhi
import pe.simpac.app.dominio.Incidentes
import pe.simpac.app.dominio.Lluvia
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.NivelZona
import pe.simpac.app.dominio.Nowcast
import pe.simpac.app.dominio.Paleta
import pe.simpac.app.dominio.PronosticoMapa
import pe.simpac.app.dominio.Reportes
import pe.simpac.app.dominio.Rios
import pe.simpac.app.dominio.TonoZona
import pe.simpac.app.dominio.SenalCuenca
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.ui.Intents
import pe.simpac.app.ui.componentes.Haptica
import pe.simpac.app.ui.componentes.LineaFuente
import pe.simpac.app.ui.componentes.PieReferencial
import pe.simpac.app.ui.componentes.Transiciones
import pe.simpac.app.ui.componentes.presionable
import pe.simpac.app.ui.componentes.temaOscuro

/**
 * Hojas inferiores del mapa: texto en lenguaje claro, fuente con hora, sin HTML. Jerarquia fija:
 * titulo (titleLarge), pastilla de estado, subtitulo (titleMedium), cuerpo (bodyMedium) y lineas de
 * fuente con hora (bodySmall). Los botones llevan pulsado animado y respuesta tactil.
 */

@Composable
private fun Hoja(contenido: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        contenido()
        PieReferencial()
    }
}

@Composable
private fun Pastilla(texto: String, color: Long) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.background(Color(color).copy(alpha = 0.16f), RoundedCornerShape(999.dp)).padding(horizontal = 12.dp, vertical = 4.dp)) {
        Box(Modifier.size(8.dp).background(Color(color), CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(texto, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
    }
}

/** Linea chica con cifras (umbrales, horas de medicion): como LineaFuente, con cifras tabulares. */
@Composable
private fun LineaCifras(texto: String) =
    Text(texto, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Titulo(texto: String) = Text(texto, style = MaterialTheme.typography.titleLarge)

@Composable
private fun Parrafo(texto: String) = Text(texto, style = MaterialTheme.typography.bodyMedium)

/** Boton de una hoja (abrir el aviso, llamar, como llegar): se encoge al pulsar y vibra corto. */
@Composable
private fun BotonHoja(texto: String, secundario: Boolean = false, onClick: () -> Unit) {
    val vista = LocalView.current
    val fuente = remember { MutableInteractionSource() }
    val accion = { Haptica.toque(vista); onClick() }
    if (secundario) OutlinedButton(onClick = accion, interactionSource = fuente, modifier = Modifier.presionable(fuente)) { Text(texto) }
    else Button(onClick = accion, interactionSource = fuente, modifier = Modifier.presionable(fuente)) { Text(texto) }
}

/** Boton de texto de una hoja (por ejemplo "Restablecer"), con el mismo pulsado. */
@Composable
private fun BotonTextoHoja(texto: String, enabled: Boolean = true, onClick: () -> Unit) {
    val vista = LocalView.current
    val fuente = remember { MutableInteractionSource() }
    TextButton(onClick = { Haptica.toque(vista); onClick() }, enabled = enabled, interactionSource = fuente, modifier = Modifier.presionable(fuente)) { Text(texto) }
}

/**
 * La version de ahora de lo que muestra la hoja abierta (MapaScreen, tras cada carga, refresco o rearmado del mapa): la
 * misma zona (por su clave sin el "#i" del pedazo y el punto tocado: el pedazo que lo tiene, aunque la zona se parta o se
 * junte distinto), el mismo rio, estacion de ANA, Mashcon, franja o avisos en el estado nuevo, con su texto de ahora; el
 * pie dice la hora de lo que se muestra. null si ya no esta: la hoja se cierra, como el popup de la web al redibujar la
 * capa. Antes la hoja seguia con el texto del toque y la hora del estado nuevo (una calma vieja con una hora reciente).
 * La mancha del nowcasting se vuelve a buscar en la lectura nueva (manchaVigente) y la estacion de la red hidrometrica de
 * SENAMHI, en la red recien leida (estacionHidroVigente). Lo que la carga del mapa no arma (estaciones meteorologicas de
 * SENAMHI, pronostico, lluvia, reportes...) queda como se toco.
 */
internal fun seleccionVigente(sel: Seleccion, e: EstadoMapa): Seleccion? = when (sel) {
    is Seleccion.Zona -> zonaVigente(sel, e)
    is Seleccion.Rio -> e.rios.firstOrNull { it.rioAna == sel.rio.rioAna }?.let { sel.copy(rio = it) }
    is Seleccion.Mashcon -> e.mashcon?.takeIf { it.rio.id == sel.mashcon.rio.id }?.let { Seleccion.Mashcon(it) }
    is Seleccion.EstacionRio -> sel.estacion.caudal.let { c ->
        e.estacionesRio.firstOrNull { it.caudal.estacion == c.estacion && it.caudal.rio == c.rio && it.caudal.departamento == c.departamento }
    }?.let { Seleccion.EstacionRio(it) }
    is Seleccion.Franja -> e.franjas.firstOrNull { it.rio.rioAna == sel.franja.rio.rioAna }?.let { Seleccion.Franja(it) }
    is Seleccion.Avisos -> sel.avisos.mapTo(HashSet()) { it.aviso.id }.let { ids ->
        e.avisos.filter { it.aviso.id in ids }.takeIf { it.isNotEmpty() }?.let { Seleccion.Avisos(it) }
    }
    is Seleccion.ManchaNowcast -> manchaVigente(sel, e)
    is Seleccion.EstacionHidro -> estacionHidroVigente(sel, e)
    else -> sel
}

/**
 * La estacion de la red hidrometrica de SENAMHI tocada, en la red de la carga nueva: la del mismo codigo o, sin codigo, la
 * del mismo nombre en el mismo punto, con su estado de ahora (una lectura que envejecio pasa a gris). null si la red ya no
 * la trae: la hoja se cierra.
 */
private fun estacionHidroVigente(sel: Seleccion.EstacionHidro, e: EstadoMapa): Seleccion.EstacionHidro? {
    val d = sel.estacion
    val codigo = d.fila.codigo?.takeIf { it.isNotBlank() }
    val nueva = (
        if (codigo != null) e.hidroSenamhi.firstOrNull { it.fila.codigo == codigo }
        else e.hidroSenamhi.firstOrNull { it.fila.codigo.isNullOrBlank() && it.fila.estacion == d.fila.estacion && it.lat == d.lat && it.lon == d.lon }
        ) ?: return null
    return if (nueva === d) sel else Seleccion.EstacionHidro(nueva)
}

/**
 * El aviso que abre "Ver el aviso de SENAMHI" en la hoja del Mashcon, como la hoja de un rio: el que pinta el cauce (de
 * crecida o, mas alto, uno que no dice si es crecida o descenso: pinta como mucho en "atento") o, si no pinta (ANA esta
 * igual o mas alto), el que rige la zona y, sin el, el de crecida. null sin aviso o sin un enlace https.
 */
internal fun urlAvisoMashcon(m: MashconDibujo): String? =
    (m.cauceEstado.aviso?.takeIf { m.cauceEstado.porAviso } ?: m.estado.hidro?.aviso ?: m.estado.avisoHidro)
        ?.url?.takeIf { it.startsWith("https://") }

/**
 * La mancha del nowcasting tocada en el estado nuevo: el mismo horizonte, con la nota fresca (si no, ya no se dibuja) y
 * el pedazo de nivel mas alto que tiene el punto tocado; null si ya no hay ninguno alli. Asi la hoja dice el nivel y la
 * hora de la emision de ahora, no las de la mancha del toque con la hora de lectura nueva.
 */
private fun manchaVigente(sel: Seleccion.ManchaNowcast, e: EstadoMapa): Seleccion.ManchaNowcast? {
    val n = e.nowcast ?: return null
    if (n.horizonte != sel.horizonte || n.nota.estado != Nowcast.EstadoNota.FRESCO) return null
    val p = Coord(sel.lat, sel.lon)
    val nueva = n.manchas.filter { GeoJson.dentro(p, it.caja) && GeoJson.contiene(it.poligonos, sel.lat, sel.lon) }.maxByOrNull { it.nivel }
        ?: return null
    return if (nueva === sel.mancha) sel else sel.copy(mancha = nueva)
}

/**
 * La zona tocada en el estado nuevo: entre los pedazos de la misma zona (su clave sin el "#i"), el que tiene el punto
 * tocado; sin el punto, el de la misma clave o el unico. null si la zona ya no esta.
 */
private fun zonaVigente(sel: Seleccion.Zona, e: EstadoMapa): Seleccion.Zona? {
    val z = sel.zona
    val base = z.clave.substringBefore('#')
    val pedazos = e.zonas.filter { it.esMashcon == z.esMashcon && it.rioAna == z.rioAna && it.clave.substringBefore('#') == base }
    if (pedazos.isEmpty()) return null
    val lat = sel.lat
    val lon = sel.lon
    val nueva = (if (lat != null && lon != null) pedazos.firstOrNull { GeoJson.dentro(Coord(lat, lon), it.caja) && GeoJson.contiene(it.poligonos, lat, lon) } else null)
        ?: pedazos.firstOrNull { it.clave == z.clave }
        ?: pedazos.singleOrNull()
        ?: return null
    return if (nueva === z) sel else sel.copy(zona = nueva)
}

@Composable
fun HojaSeleccion(sel: Seleccion, estado: EstadoMapa) {
    when (sel) {
        is Seleccion.Avisos -> HojaAvisos(sel.avisos, estado.obtenidoAvisosEn)
        is Seleccion.Rio -> HojaRio(sel, estado)
        is Seleccion.Mashcon -> HojaMashcon(sel.mashcon, estado.obtenidoEn)
        is Seleccion.EstacionRio -> HojaEstacionRio(sel.estacion, estado)
        is Seleccion.Zona -> HojaZona(sel.zona, estado.obtenidoEn)
        is Seleccion.Estacion -> HojaEstacion(sel.estacion, estado.obtenidoEstacionesEn)
        is Seleccion.EstacionHidro -> HojaHidroSenamhi(sel.estacion, estado.obtenidoHidroEn)
        is Seleccion.Acudir -> HojaAcudir(sel.punto, estado.obtenidoAcudirEn)
        is Seleccion.Localidad -> HojaLocalidad(sel, estado.obtenidoPronosticoEn)
        is Seleccion.ManchaNowcast -> HojaNowcast(sel, estado)
        is Seleccion.LluviaEstacion -> HojaLluviaEstacion(sel.lluvia, estado.obtenidoLluviaEn)
        is Seleccion.PoligonoFen -> HojaFen(sel)
        is Seleccion.Incidentes -> HojaIncidentes(sel, estado.obtenidoIncidentesEn)
        is Seleccion.Reporte -> HojaReporte(sel.reporte, estado.obtenidoReportesEn)
        is Seleccion.Franja -> HojaFranja(sel.franja, estado.obtenidoEn)
    }
}

@Composable
private fun HojaAvisos(avisos: List<AvisoDibujo>, obtenidoEn: Long?) {
    val contexto = LocalContext.current
    Hoja {
        val lista = AvisosMapa.unoPorAviso(avisos.map { it.aviso })
        if (lista.size > 1) Text("${lista.size} avisos de SENAMHI en este punto", style = MaterialTheme.typography.labelLarge)
        lista.forEachIndexed { i, a ->
            if (i > 0) HorizontalDivider()
            Titulo(AvisosMapa.titulo(a))
            Pastilla(AvisosMapa.ETIQUETA_NIVEL[a.nivel] ?: "Nivel no indicado", Paleta.aviso(a.nivel))
            a.titulo?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
            Parrafo(AvisosMapa.resumen(a))
            (a.texto_dia ?: a.descripcion)?.let { Parrafo(it) }
            AvisosMapa.accion(a.nivel)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold) }
            AvisosMapa.vigencia(a)?.let { LineaFuente(it) }
            if (a.departamentos.isNotEmpty()) LineaFuente("Departamentos: ${a.departamentos.joinToString(", ")}")
            if (a.tipo == "lluvia24h") LineaFuente("Aviso de lluvia acumulada en 24 h: puede llover en algún momento, no todo el día.")
            a.url?.takeIf { it.startsWith("https://") }?.let { url ->
                BotonHoja("Ver el aviso oficial") { Intents.abrirNavegador(contexto, url) }
            }
        }
        LineaFuente("Fuente: SENAMHI, aviso ${lista.joinToString(" y ") { "N.º ${it.numero ?: "?"}-${it.anio ?: ""}" }}. ${AvisosMapa.FIRMA} Leído el ${Tiempo.horaCorta(obtenidoEn)}.")
    }
}

@Composable
private fun FilasAna(t: pe.simpac.app.dominio.TextoRio, unidad: String?) {
    val u = Cauces.unidadRio(unidad)
    val sufijo = if (t.bajo) " por nivel bajo" else ""
    LineaCifras("Nivel de alerta$sufijo: ${t.ua?.let { "${Cauces.num(it)} $u" } ?: "no publicado"}")
    LineaCifras("Nivel de emergencia$sufijo: ${t.ue?.let { "${Cauces.num(it)} $u" } ?: "no publicado"}")
}

/**
 * La senal de la cuenca junto a la medicion (Rios.cuenca): punto del color del nivel de la zona y la
 * linea "Cuenca: aviso naranja de SENAMHI por lluvias vigente hoy; el caudal puede subir."; el color
 * nunca va solo. Debajo, si la hay, la lluvia medida estacion por estacion.
 */
@Composable
private fun LineaCuenca(cuenca: SenalCuenca) {
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 6.dp).size(8.dp).background(Color(Paleta.zona(cuenca.nivel)), CircleShape))
        Spacer(Modifier.width(8.dp))
        Column {
            Text(cuenca.linea, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            cuenca.detalle?.let { LineaFuente(it) }
        }
    }
}

/**
 * Hoja de una estacion de ANA. La senal de la cuenca (aviso de lluvias o lluvia medida) es de la zona del
 * rio al que pertenece la estacion (el Mashcon o un rio del pais): se busca en el estado del mapa, asi la
 * hoja dice la medicion de la estacion y, aparte, que el caudal puede subir.
 */
@Composable
private fun HojaEstacionRio(e: EstacionRioDibujo, estado: EstadoMapa) {
    val contexto = LocalContext.current
    val obtenidoEn = estado.obtenidoEn
    val zona = estado.mashcon?.takeIf { it.caudal == e.caudal }?.estado
        ?: estado.rios.firstOrNull { r -> e.caudal in r.lecturas }?.estado?.zona
    val cuenca = zona?.let { Rios.cuenca(it) }
    // una medicion de mas de 30 h no prueba calma: el disco va en gris y la hoja dice desde cuando no llegan
    val sinMedicion = !e.porAviso && !e.alDia && e.estado == EstadoCauce.SD
    val vieja = if (e.alDia) null else HojaRioDatos.medicionVieja(e.caudal, corteLargo = estado.corteAna)
    // el aviso que pinta el disco (de crecida o uno que no dice si es crecida o descenso: eso se dice, como la web)
    val cauceAviso = if (e.porAviso) pe.simpac.app.dominio.EstadoCauceRio(e.estado, true, e.colorAviso, e.indeterminado, e.aviso) else null
    Hoja {
        Titulo(
            if (sinMedicion) "${e.nombreRio} - sin medición reciente de ANA"
            else Cauces.resumenEstacion(e.nombreRio, e.caudal, e.t, cauceAviso),
        )
        Pastilla(if (cauceAviso != null) Cauces.etiquetaAviso(cauceAviso) else if (sinMedicion) "Sin medición reciente" else e.t.etiqueta, Paleta.rio(e.estado))
        LineaFuente("Estación ${e.caudal.estacion} (${FuenteTelefonos.fuente(e.caudal)})${e.caudal.departamento?.let { ", $it" } ?: ""}")
        val nota = cauceAviso?.let { Cauces.notaAviso(it) }
        if (nota != null) {
            // la fecha como la web (map/layers/rios.js notaAviso, lib/zonaRio.js diaHora): "15 oct 23:59", sin coma
            Parrafo(nota)
            vieja?.let { Parrafo(it) }
            Parrafo("Última medición de ANA${FuenteTelefonos.entreParentesis(e.caudal)}: ${e.t.frase}")
        } else if (vieja != null) {
            Parrafo(vieja)
            if (e.caudal.valor != null) Parrafo("Su última medición: ${e.t.frase}")
        } else {
            // con una senal en la cuenca, la medicion va con su estacion: lo que mide ANA y lo que puede pasar son dos
            // cosas; el valor no se repite porque el titulo ya lo dice
            if (cuenca != null) Text(Rios.medicion(e.caudal.estacion, e.t.etiqueta, fuente = FuenteTelefonos.fuente(e.caudal)), style = MaterialTheme.typography.titleMedium)
            Parrafo(e.t.frase)
        }
        e.t.accion?.let { Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold) }
        if (cuenca != null) LineaCuenca(cuenca)
        FilasAna(e.t, e.caudal.unidad)
        LineaCifras("Medido: ${Cauces.lecturaRio(e.caudal) ?: "sin fecha"}")
        if (e.porAviso) e.aviso?.url?.takeIf { it.startsWith("https://") }?.let { url ->
            BotonHoja("Ver el aviso de SENAMHI") { Intents.abrirNavegador(contexto, url) }
        }
        cuenca?.url?.takeIf { it.startsWith("https://") }?.let { url ->
            BotonHoja("Ver el aviso oficial de lluvias", secundario = e.porAviso) { Intents.abrirNavegador(contexto, url) }
        }
        LineaFuente("Fuente: niveles y umbrales de ANA, consultados por SIFEC el ${Tiempo.horaCorta(obtenidoEn)}${e.fuenteTrazo?.let { "; trazo del río: $it" } ?: ""}.")
    }
}

/**
 * Hoja de un rio del pais (rios1). Muestra la estacion de ANA mas cercana a donde se toco el trazo (o a ti), con
 * su distancia, y no la peor del rio: tocar el Huallaga en Huanuco ya no muestra Lagunas, en Loreto. Si la que da
 * el color al trazo (la peor) esta en alerta y es otra, lo dice aparte con su distancia. Una medicion de mas de
 * 30 h no se presenta como calma: la hoja dice desde cuando no hay una medicion reciente de ANA. Sin ninguna lectura,
 * que las estaciones de su trazo no tienen una medicion reciente (no "Sin estación de ANA" si las tiene). Lo que dice
 * lo decide HojaRioDatos.vista (logica pura, con su prueba en la JVM).
 */
@Composable
private fun HojaRio(sel: Seleccion.Rio, estado: EstadoMapa) {
    val contexto = LocalContext.current
    val r = sel.rio
    val est = r.estado
    // el aviso que pinta el trazo: de crecida o uno que no dice si es crecida o descenso (este, como mucho "atento")
    val aviso = if (est.cauce.porAviso) est.cauce.aviso else null
    val cuenca = Rios.cuenca(est.zona)
    val ubicacion = estado.ubicacion
    // la estacion que se muestra se elige una vez por toque; si su medicion vale se decide con la hora de cada vez que se
    // pinta la hoja (una hoja abierta no sigue diciendo "al dia" de una lectura que ya vencio)
    val elegidas = remember(r, sel.lat, sel.lon, ubicacion) {
        val toque = if (sel.lat != null && sel.lon != null) Coord(sel.lat, sel.lon) else null
        HojaRioDatos.estaciones(r, toque, ubicacion?.let { Coord(it.lat, it.lon) })
    }
    val ahora = System.currentTimeMillis()
    val v = HojaRioDatos.vista(r, elegidas, ahora, estado.corteAna)
    val datos = v.datos
    val mostrada = datos.mostrada
    val c = mostrada?.lectura
    val t = v.t
    val vieja = v.vieja
    // el aviso hidrologico vigente aunque no pinte el trazo: lo que mide ANA esta igual o mas alto (uno que no dice si es
    // crecida o descenso pinta como mucho en "atento", y su senal lo dice; uno de descenso no pinta). Como la web
    // (rios.js popupCauce), la hoja del rio dice el que manda; otro vigente que no se calla lo dicen sus zonas
    val senalHidro = if (aviso == null) est.zona.senales.firstOrNull { it.clave == "hidro" } else null
    val urlAviso = (aviso ?: est.zona.hidro?.aviso)?.url?.takeIf { it.startsWith("https://") }
    Hoja {
        Titulo(v.titulo)
        Pastilla(v.pastilla, Paleta.cauce(v.estadoPastilla))
        v.meta?.let { LineaFuente(it) }
        if (aviso != null) {
            // sin ninguna lectura de ANA, no "aunque la última medición de ANA diga otra cosa" (map/layers/rios.js popupCauce)
            Cauces.notaAviso(est.cauce, sinAna = c == null, ahoraMs = ahora)?.let { Parrafo(it) }
            Parrafo(Cauces.trazoDelAviso(est.cauce))
            v.sinLectura?.let { Parrafo(it) }
            vieja?.let { Parrafo(it) }
            if (c != null && t != null) Parrafo("Última medición de ANA en ${c.estacion}${FuenteTelefonos.entreParentesis(c)}: ${t.frase}")
        } else {
            senalHidro?.let { s ->
                Text(s.titulo, style = MaterialTheme.typography.titleMedium)
                Parrafo(s.texto)
            }
            when {
                c == null || t == null -> v.sinLectura?.let { Parrafo(it) }
                vieja != null -> {
                    Parrafo(vieja)
                    if (c.valor != null) Parrafo("Su última medición: ${t.frase}")
                }
                else -> {
                    // con una senal en la cuenca, la medicion va con su estacion: lo que mide ANA y lo que puede pasar son
                    // dos cosas; el valor no se repite porque el titulo ya lo dice
                    if (cuenca != null || senalHidro != null) {
                        Text(Rios.medicion(c.estacion, t.etiqueta, fuente = FuenteTelefonos.fuente(c)), style = MaterialTheme.typography.titleMedium)
                    }
                    Parrafo(t.frase)
                }
            }
        }
        t?.accion?.let { Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold) }
        if (cuenca != null) LineaCuenca(cuenca)
        datos.peorEnAlerta?.let { p -> Text(HojaRioDatos.textoPeor(p, r, ahora), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold) }
        if (mostrada != null && c != null && t != null) {
            LineaFuente(listOfNotNull("Estación ${c.estacion} (${FuenteTelefonos.fuente(c)})", mostrada.distancia).joinToString(", "))
            FilasAna(t, c.unidad)
            LineaCifras("Medido: ${Cauces.lecturaRio(c) ?: "sin fecha"}")
        }
        if (r.lecturas.size > 1) {
            LineaFuente("Este río tiene ${r.lecturas.size} estaciones de ANA (${Cauces.lista(r.lecturas.map { it.estacion }, 4)}); el trazo toma el estado de la peor.")
        }
        Parrafo("Si SIFEC estimó zonas que este río podría afectar (con el relieve; no es un mapa oficial) se ven en la capa «Zonas que un río podría afectar» al acercarse; la franja punteada junto al cauce, solo en alerta o emergencia, es referencial.")
        urlAviso?.let { url ->
            BotonHoja("Ver el aviso de SENAMHI") { Intents.abrirNavegador(contexto, url) }
        }
        cuenca?.url?.takeIf { it.startsWith("https://") }?.let { url ->
            BotonHoja("Ver el aviso oficial de lluvias", secundario = urlAviso != null) { Intents.abrirNavegador(contexto, url) }
        }
        LineaFuente("Trazo del río: ${r.fuente ?: "ANA - GeoSNIRH"}${r.licencia?.let { " (${Cauces.licenciaCorta(it)})" } ?: ""}${r.km?.let { "; ${Cauces.num(it)} km" } ?: ""}.")
        LineaFuente("Niveles de ANA consultados por SIFEC el ${Tiempo.horaCorta(estado.obtenidoEn)}.")
    }
}

@Composable
private fun HojaMashcon(m: MashconDibujo, obtenidoEn: Long?) {
    val contexto = LocalContext.current
    Hoja {
        val c = m.caudal
        val t = m.estado.t
        val alDia = m.estado.medicionAlDia
        // sin medicion de ANA al dia, "sin senales" no es calma: gris y "sin medicion reciente" (Nivel.deZona)
        val sinMedicion = !alDia && m.estado.nivel == NivelZona.SIN_SENALES
        Titulo(
            when {
                sinMedicion && !m.cauceEstado.porAviso -> "${m.nombre} - sin medición reciente de ANA"
                c != null && t != null -> Cauces.resumenEstacion(m.nombre, c, t, m.cauceEstado)
                else -> m.nombre
            },
        )
        Pastilla(if (sinMedicion) "Sin medición reciente de ANA" else m.estado.nivel.titulo, if (sinMedicion) Paleta.SIN_DATO else Paleta.zona(m.estado.nivel))
        m.rio.departamento?.let { LineaFuente(it) }
        // lo que falta o esta viejo va primero ("ANA no tiene una medición reciente de la estación de este río: la última
        // es ..."; en un corte largo de ANA, "Estación Mashcón (ANA): sin datos desde el 18 dic 18:00."); el otro aviso
        // hidrologico ("SENAMHI emitió además ..."), despues del aviso al que se suma
        val (menciones, ademas) = TextosMapa.mencionesMashcon(m.estado)
        menciones.forEach { Parrafo(it) }
        val cuenca = Rios.cuenca(m.estado)
        // la medicion de ANA siempre, con su estacion si hay otras senales ("Estación Mashcón (ANA): tranquila", sin
        // el valor: ya lo dice el titulo); la senal "ana" ya la dicen la frase y la accion, y la de la cuenca va en su linea
        val yaDichas = setOf("ana", cuenca?.clave)
        if (c != null && t != null) {
            if (alDia) {
                if (m.estado.senales.isNotEmpty()) {
                    Text(Rios.medicion(c.estacion, t.etiqueta, fuente = FuenteTelefonos.fuente(c)), style = MaterialTheme.typography.titleMedium)
                }
                Parrafo(t.frase)
            } else if (c.valor != null) {
                Parrafo("Su última medición: ${t.frase}")
            }
            t.accion?.let { Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold) }
        }
        if (cuenca != null) LineaCuenca(cuenca)
        m.estado.senales.filter { it.clave !in yaDichas }.forEach { s ->
            Text(s.titulo, style = MaterialTheme.typography.titleMedium)
            Parrafo(s.texto)
        }
        ademas.forEach { Parrafo(it) }
        if (c != null && t != null) { FilasAna(t, c.unidad); LineaCifras("Medido: ${Cauces.lecturaRio(c) ?: "sin fecha"}") }
        Parrafo("Las franjas junto al río marcan la zona que podría afectar si se desborda (capa «Zonas que un río podría afectar»).")
        val urlAviso = urlAvisoMashcon(m)
        urlAviso?.let { url ->
            BotonHoja("Ver el aviso de SENAMHI") { Intents.abrirNavegador(contexto, url) }
        }
        cuenca?.url?.takeIf { it.startsWith("https://") }?.let { url ->
            BotonHoja("Ver el aviso oficial de lluvias", secundario = urlAviso != null) { Intents.abrirNavegador(contexto, url) }
        }
        LineaFuente("Fuente: ANA (nivel) y SENAMHI (avisos), leídos el ${Tiempo.horaCorta(obtenidoEn)}. Trazo del río: ${m.fuenteCauce}.")
    }
}

/**
 * La hoja de una zona (map/layers/zonasRio.js popupZonaPais; la del Mashcon, map/popups.js popupZonaRio): los textos los
 * arma el dominio (Cauces.hojaZonaPais y Cauces.hojaZonaRio). La barra de color solo con el rio atento, en alerta o en
 * emergencia (zonasRio.js ACENTO); en gris o en azul, sin barra. Interna para su prueba de Compose (androidTest HojaZonaTest).
 */
@Composable
internal fun HojaZona(z: ZonaDibujo, obtenidoEn: Long?) {
    val contexto = LocalContext.current
    val h = z.hoja ?: return
    Hoja {
        if (z.tono == TonoZona.ATENTOS || z.tono == TonoZona.ALERTA || z.tono == TonoZona.EMERGENCIA) {
            Box(Modifier.fillMaxWidth().height(4.dp).background(Color(Paleta.zonaTono(z.tono)), RoundedCornerShape(2.dp)))
        }
        Titulo(h.titulo)
        if (h.meta.isNotEmpty()) LineaFuente(h.meta.joinToString(" · "))
        // el nivel del rio vigilado con el cuadrito del tono de su zona (gris, nunca "Sin señales ahora", sin una medicion) y,
        // en el mismo parrafo, la accion en negrita (map/popups.js popupZonaRio): un solo texto que se parte a lo ancho, para
        // que la accion se lea entera con cualquier tamano de letra; el cuadrito queda arriba, junto al primer renglon
        h.nivel?.let { nivel ->
            Row(verticalAlignment = Alignment.Top) {
                Box(Modifier.padding(top = 4.dp).size(12.dp).background(Color(Paleta.zonaTono(z.tono)), RoundedCornerShape(2.dp)))
                Spacer(Modifier.width(8.dp))
                Text(nivelConAccion(nivel, h.accion), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            }
        }
        h.resumen?.let { Parrafo(it) }
        if (h.porQue.isNotEmpty()) {
            Text("Por qué", style = MaterialTheme.typography.titleSmall)
            h.porQue.forEach { s ->
                Text(s.titulo, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Parrafo(s.texto)
            }
        }
        h.notas.forEach { Parrafo(it) }
        h.menciones.forEach { LineaFuente(it) }
        h.estimacion.forEach { LineaFuente(it) }
        h.url?.takeIf { it.startsWith("https://") }?.let { url ->
            BotonHoja("Ver el aviso de SENAMHI") { Intents.abrirNavegador(contexto, url) }
        }
        h.fuenteUrl?.takeIf { it.startsWith("https://") }?.let { url ->
            BotonHoja("Ver la fuente", secundario = true) { Intents.abrirNavegador(contexto, url) }
        }
        LineaFuente("Señales de ANA y SENAMHI leídas el ${Tiempo.horaCorta(obtenidoEn)}.")
        ComoSeLee(Cauces.PARRAFO_ZONAS)
    }
}

/**
 * "El río pasó su nivel de emergencia. **Aléjate de la orilla, ...**": el nivel de la zona del rio vigilado y su accion en
 * negrita, en un solo parrafo (map/popups.js popupZonaRio: `${nombreNivel}. <b>${accion}</b>`); sin accion, solo el nivel.
 */
internal fun nivelConAccion(nivel: String, accion: String?): AnnotatedString = buildAnnotatedString {
    if (accion.isNullOrBlank()) {
        append(nivel)
    } else {
        append("$nivel. ")
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(accion) }
    }
}

/** Lo que TalkBack dice del plegable "Cómo se lee esto" (la web: aria-expanded en components/PanelZona.jsx). */
internal fun estadoPlegable(abierto: Boolean): String = if (abierto) "Desplegado" else "Plegado"

/**
 * "Cómo se lee esto" plegado (components/PanelZona.jsx): el parrafo que explica los colores de las zonas. TalkBack lee el
 * boton con su estado ("Desplegado" o "Plegado"); la flecha es solo dibujo (sin descripcion), como en DetalleDesplegable.
 * Interna para su prueba de Compose (androidTest HojaZonaTest).
 */
@Composable
internal fun ComoSeLee(texto: String) {
    var abierto by rememberSaveable { mutableStateOf(false) }
    val vista = LocalView.current
    val giro by animateFloatAsState(if (abierto) 180f else 0f, tween(Transiciones.APARECER_MS, easing = FastOutSlowInEasing), label = "giroComoSeLee")
    Column(Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
                .clickable(role = Role.Button) { Haptica.toque(vista); abierto = !abierto }
                .semantics { stateDescription = estadoPlegable(abierto) }
                .padding(vertical = 6.dp),
        ) {
            Text("Cómo se lee esto", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = giro })
        }
        AnimatedVisibility(visible = abierto) { Parrafo(texto) }
    }
}

@Composable
private fun HojaEstacion(e: EstacionSenamhi, obtenidoEn: Long?) {
    Hoja {
        Titulo(e.nombre ?: e.cod)
        Pastilla(when (e.tipo) { "M" -> "Estación meteorológica"; "H" -> "Estación hidrológica"; else -> "Estación" }, Paleta.ESTACION[e.tipo] ?: Paleta.SIN_DATO)
        e.departamento?.let { Parrafo("Departamento: $it") }
        e.estado?.let { LineaFuente("Tipo según SENAMHI: ${it.lowercase()}") }
        LineaFuente("Código ${e.cod}. Fuente: SENAMHI, red de estaciones; leída el ${Tiempo.horaCorta(obtenidoEn)}.")
    }
}

/**
 * La ficha de una estacion de la red hidrometrica de SENAMHI (map/layers/hidroSenamhi.js, su popup con
 * hidroSenamhi.js fichaHidroSenamhi): el estado y la ficha con la hora de abrirla, como la web; el color es el que le da
 * SENAMHI, nunca una alerta de SIFEC. Con cada carga la hoja abierta toma la lectura nueva (seleccionVigente).
 */
@Composable
private fun HojaHidroSenamhi(d: HidroSenamhi.EnMapa, obtenidoEn: Long?) {
    val contexto = LocalContext.current
    val ahora = remember(d) { System.currentTimeMillis() }
    val ficha = remember(d, ahora) { HidroSenamhi.ficha(d.fila, ahora) }
    // como el popup de la web: titulo, meta, resumen, filas, notas y enlace, sin pastilla (repetia el resumen palabra por
    // palabra: "Nivel normal según SENAMHI" y, dos renglones abajo, "Nivel normal según SENAMHI.")
    Hoja {
        Titulo(ficha.titulo)
        if (ficha.meta.isNotEmpty()) LineaFuente(ficha.meta.joinToString(" · "))
        Parrafo(ficha.resumen)
        for ((etiqueta, valor) in ficha.filas) LineaCifras("$etiqueta: $valor")
        for (n in ficha.notas) LineaFuente(n)
        BotonHoja(ficha.enlace.texto, secundario = true) { Intents.abrirNavegador(contexto, ficha.enlace.url) }
        if (obtenidoEn != null) LineaFuente("Leído el ${Tiempo.horaCorta(obtenidoEn)}.")
    }
}

@Composable
private fun HojaAcudir(p: PuntoAcudir, obtenidoEn: Long?) {
    val contexto = LocalContext.current
    Hoja {
        Titulo(p.nombre)
        Pastilla(Acudir.etiquetaTipo(p.tipo), Paleta.acudir(p.tipo))
        p.categoria?.takeIf { it != Acudir.etiquetaTipo(p.tipo) }?.let { Parrafo(it) }
        if (p.atiende_24h == true) Text("Atiende las 24 horas, según la fuente.", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        val donde = listOfNotNull(p.direccion, p.distrito?.takeIf { it != p.direccion }).joinToString(", ")
        if (donde.isNotBlank()) Parrafo("Dónde: $donde")
        // los dos botones uno al lado del otro si caben; si no (letra grande, telefono largo), el segundo baja de renglon en
        // vez de quedar apretado o cortado
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!p.telefono.isNullOrBlank()) BotonHoja("Llamar ${p.telefono}") { Intents.marcar(contexto, p.telefono) }
            if (p.lat != null && p.lon != null) BotonHoja("Cómo llegar", secundario = true) { Intents.comoLlegar(contexto, p.lat, p.lon, p.nombre) }
        }
        if (p.telefono.isNullOrBlank()) LineaFuente("Sin teléfono en la fuente: si es urgente llama al 105 o al 116.")
        val fecha = p.actualizado?.let { " (${Tiempo.fechaLarga(it)})" } ?: ""
        LineaFuente(when (p.tipo) {
            "comisaria" -> "Fuente: MININTER, padrón de comisarías de noviembre de 2019 vía CENEPRED; puede haber cambios."
            "bomberos" -> "Fuente: CGBVP$fecha; ubicación de CENEPRED/COEN."
            "salud" -> "Fuente: SUSALUD, RENIPRESS$fecha."
            else -> "Fuente: ${p.fuente ?: "no indicada"}$fecha."
        })
        LineaFuente("Leído el ${Tiempo.horaCorta(obtenidoEn)}.")
    }
}


// ---------------------------------------------------------------------------
// Capas nuevas: pronostico por localidad, nowcasting, lluvia de la hora, El Nino, desbordes,
// reportes de la comunidad y franja de atencion (textos de las capas de la web).
// ---------------------------------------------------------------------------

@Composable
private fun GlifoTiempo(glifo: String, tamano: Int = 28) {
    val res = LocalContext.current.resources
    val bmp = remember(glifo) { IconosMapa.glifoLeyenda(res, glifo).bitmap.asImageBitmap() }
    Image(bmp, contentDescription = null, modifier = Modifier.size(tamano.dp))
}

@Composable
private fun HojaLocalidad(sel: Seleccion.Localidad, obtenidoEn: Long?) {
    val contexto = LocalContext.current
    val f = sel.fila
    val a = PronosticoMapa.aspecto(f)
    val hoy = Tiempo.hoyPeru()
    Hoja {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GlifoTiempo(a.glifo, 40)
            Column {
                Titulo(f.nombre ?: f.codigo)
                LineaFuente("Pronóstico de SENAMHI${f.emision?.let { " · ${PronosticoMapa.emitidoTexto(it, hoy).lowercase()}" } ?: ""}${if (sel.tuya) " · tu localidad" else ""}")
            }
        }
        Text("${PronosticoMapa.diaConFecha(f.fecha ?: "", hoy)}: ${a.corto}${a.extra?.let { " ($it)" } ?: ""}", style = MaterialTheme.typography.titleMedium)
        val t = listOfNotNull(f.tmax?.let { "Máxima $it °C" }, f.tmin?.let { "Mínima $it °C" })
        if (t.isNotEmpty()) Parrafo(t.joinToString(" · "))
        f.texto?.takeIf { it.isNotBlank() }?.let { Text("«$it» — Texto de SENAMHI para esta localidad", style = MaterialTheme.typography.bodyMedium, fontStyle = FontStyle.Italic) }
        if (f.posible && f.por != "icono") LineaFuente("SENAMHI escribe «tendencia a»: es posible, no seguro.")
        if (f.por == "icono" && f.tipo == "tormenta") LineaFuente("SENAMHI usa su ícono de tormenta; su texto solo dice lluvia.")
        if (f.por == "icono" && f.tipo == "lluvia") LineaFuente("SENAMHI usa su ícono de lluvia; su texto no la menciona.")
        // los 3 dias (hoy, manana y pasado)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            for ((fecha, fila) in PronosticoMapa.franja(sel.propias, f.codigo, hoy)) {
                val elegido = fecha == f.fecha
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.background(if (elegido) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent, RoundedCornerShape(10.dp)).padding(8.dp),
                ) {
                    Text(Tiempo.etiquetaDia(fecha, hoy), style = MaterialTheme.typography.labelMedium)
                    if (fila != null) GlifoTiempo(PronosticoMapa.aspecto(fila).glifo) else Text("?", style = MaterialTheme.typography.titleLarge)
                    Text(PronosticoMapa.temps(fila), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        LineaFuente("Vale para esta localidad; a pocos kilómetros puede ser distinto.")
        (f.url ?: PronosticoMapa.urlLocalidad(f.codigo)).takeIf { it.startsWith("https://") }?.let { url ->
            BotonHoja("Ver el pronóstico en SENAMHI") { Intents.abrirNavegador(contexto, url) }
        }
        LineaFuente("Ícono y resumen de SIFEC, basados en el texto de SENAMHI. Leído el ${Tiempo.horaCorta(obtenidoEn)}.")
    }
}

@Composable
private fun HojaNowcast(sel: Seleccion.ManchaNowcast, estado: EstadoMapa) {
    val contexto = LocalContext.current
    val m = sel.mancha
    val h = Nowcast.horizonte(sel.horizonte)
    val cerca = Nowcast.cercaDe(sel.lat, sel.lon, estado.pronostico)
    val cuando = Nowcast.lapso(m.mancha.valido_desde, m.mancha.valido_hasta)
    Hoja {
        Titulo("Lluvia ${Nowcast.NOMBRE[m.nivel] ?: ""} ${h.largo}".trim())
        Pastilla("Experimental", Nowcast.COLOR[m.nivel] ?: Nowcast.COLOR.getValue(1))
        Parrafo(if (cerca != null) "$cerca, $cuando." else cuando.replaceFirstChar { it.uppercase() } + ".")
        Parrafo(Nowcast.ACLARA)
        val emision = Tiempo.parsearMs(m.mancha.emision)
        LineaFuente("Emitido ${Nowcast.hhmm(m.mancha.emision)}${emision?.let { " (${Nowcast.textoHace(System.currentTimeMillis() - it)})" } ?: ""}")
        BotonHoja("Ver el nowcasting en SENAMHI") { Intents.abrirNavegador(contexto, Nowcast.URL_VISOR) }
        LineaFuente("Basado en el nowcasting de SENAMHI; colores de SIFEC. Leído el ${Tiempo.horaCorta(estado.nowcast?.obtenidoEn)}.")
    }
}

@Composable
private fun HojaLluviaEstacion(l: LluviaDibujo, obtenidoEn: Long?) {
    val e = l.e
    val pp = e.pp_1h ?: 0.0
    val hora = Tiempo.parsearMs(e.medido_en)?.let { Tiempo.horaCorta(it) } ?: "hora desconocida"
    Hoja {
        Titulo(Lluvia.nombre(e.nombre))
        Pastilla(if (pp > 0) "Lluvia ${l.intensidad}" else "Sin lluvia en la última hora", Lluvia.color(l.intensidad))
        listOfNotNull(e.distrito, e.provincia, e.departamento).takeIf { it.isNotEmpty() }?.let { LineaFuente(it.joinToString(", ")) }
        Parrafo(if (pp > 0) "En la hora que terminó a las $hora llovió ${Lluvia.num(pp)} mm (lluvia ${l.intensidad})." else "No llovió en la hora que terminó a las $hora.")
        e.pp_6h?.let { LineaFuente("Últimas 6 h: ${Lluvia.num(it)} mm") }
        e.umbral_1h?.let { LineaFuente("Referencia de SENAMHI: ${Lluvia.num(it)} mm en 1 h${e.umbral_6h?.let { u -> " · ${Lluvia.num(u)} mm en 6 h" } ?: ""}") }
        when {
            l.ref.pasa1 -> Text("Pasó la referencia de SENAMHI para esta estación en la última hora. ${Lluvia.NO_OFICIAL}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            l.ref.pasa6 -> Text("Pasó la referencia de SENAMHI para esta estación sumando las últimas 6 horas. ${Lluvia.NO_OFICIAL}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            else -> LineaFuente("Fuente: SENAMHI.")
        }
        LineaFuente("Estación automática de SENAMHI; escala de intensidad orientativa (AEMET). Leído el ${Tiempo.horaCorta(obtenidoEn)}.")
    }
}

@Composable
private fun HojaFen(sel: Seleccion.PoligonoFen) {
    val p = sel.poligono
    val f = sel.fen
    Hoja {
        Titulo(Fen.etiqueta(f.periodo, f.trimestre))
        Pastilla(p.clase?.etiqueta ?: "Sin clase", p.clase?.color ?: Fen.COLOR_SIN_CLASE)
        Parrafo(if (!f.meses.isNullOrBlank()) "De ${f.meses}, aquí llovió ${Fen.frase(p.rango)}." else "Aquí llovió ${Fen.frase(p.rango)}.")
        LineaFuente("Rango de SENAMHI: ${p.rango ?: "no indicado"} mm frente a lo normal del trimestre.")
        LineaFuente("Fuente: SENAMHI (IDESEP). Lluvia de un trimestre del evento frente a lo normal; cada evento y cada trimestre fue distinto.")
    }
}

@Composable
private fun HojaIncidentes(sel: Seleccion.Incidentes, obtenidoEn: Long?) {
    val contexto = LocalContext.current
    val lista = sel.grupo.incidentes
    val primero = lista.first()
    val unLugar = lista.all { it.lugar == primero.lugar }
    Hoja {
        Titulo(if (lista.size == 1) primero.titulo else "${lista.size} incidentes ${if (unLugar) "en este lugar" else "en este tramo del río"}")
        Pastilla(Incidentes.TIPO[primero.tipo] ?: "Incidente documentado", Incidentes.COLOR_ROMBO)
        LineaFuente(listOfNotNull(sel.nombreRio ?: "Río", if (unLugar) primero.lugar else null).joinToString(" · "))
        lista.forEachIndexed { i, inc ->
            if (i > 0) HorizontalDivider()
            Text("${inc.fecha_texto ?: ""} · ${inc.titulo}", style = MaterialTheme.typography.titleSmall)
            if (!unLugar) LineaFuente("Lugar: ${inc.lugar ?: ""}")
            inc.detalle?.let { Parrafo(it) }
            inc.precision_texto?.let { LineaFuente("Ubicación: $it") }
            val otras = (inc.otras_fuentes as? JsonArray)?.mapNotNull { o ->
                val obj = o as? JsonObject ?: return@mapNotNull null
                val fuente = (obj["fuente"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                fuente to (obj["url"] as? JsonPrimitive)?.content
            } ?: emptyList()
            LineaFuente("Fuente: ${inc.fuente ?: "no indicada"}${if (otras.isNotEmpty()) " · También: ${otras.joinToString(" · ") { it.first }}" else ""}")
            inc.fuente_url?.takeIf { it.startsWith("https://") }?.let { url ->
                BotonHoja("Ver la fuente", secundario = true) { Intents.abrirNavegador(contexto, url) }
            }
        }
        Parrafo("Aquí el río ya causó daños: es una zona de peligro cuando el río crece. Que haya pasado antes no significa que esté pasando hoy; mira el color de la zona y los avisos de hoy.")
        LineaFuente("Solo incidentes que nombran al río en su fuente (ANA, INDECI, SENAMHI, municipio, prensa, tesis). Leído el ${Tiempo.horaCorta(obtenidoEn)}.")
    }
}

@Composable
private fun HojaReporte(r: ReporteVigente, obtenidoEn: Long?) {
    val tipo = Reportes.tipo(r.tipo)
    Hoja {
        Titulo(Reportes.titulo(r.tipo, r.subtipo))
        Pastilla(Reportes.ESTADO[r.estado] ?: "Sin confirmar", tipo.color)
        LineaFuente("Reportado el ${Tiempo.horaCorta(Tiempo.parsearMs(r.creado_en))}${Tiempo.parsearMs(r.expira_en)?.let { " · vence el ${Tiempo.horaCorta(it)}" } ?: ""}")
        r.descripcion?.takeIf { it.isNotBlank() }?.let { Parrafo(it) }
        LineaFuente("A favor: ${r.likes} · En contra: ${r.dislikes}")
        if (r.estado == "descartado") LineaFuente("La comunidad lo descartó: se sigue viendo, pero atenuado.")
        LineaFuente("Reporte de una persona de la comunidad, no verificado por una autoridad. Inicia sesión en Comunidad para votar y comentar. Leído el ${Tiempo.horaCorta(obtenidoEn)}.")
    }
}

@Composable
private fun HojaFranja(f: FranjaDibujo, obtenidoEn: Long?) {
    val contexto = LocalContext.current
    val r = f.rio
    val est = r.estado
    val aviso = if (est.cauce.porAviso) est.cauce.aviso else null
    val principal = est.zona.senales.firstOrNull()
    Hoja {
        Titulo("Franja de atención · ${r.nombre.replaceFirstChar { it.lowercase() }}")
        Pastilla(
            if (aviso != null) Cauces.etiquetaAviso(est.cauce) else "${est.t?.etiqueta ?: "Sin estación de ANA"} (${FuenteTelefonos.fuente(est.peor)})",
            Paleta.cauce(est.cauce.estado),
        )
        LineaFuente(listOfNotNull(est.peor?.let { "Estación ${it.estacion}" }, r.departamento).joinToString(" · "))
        if (principal != null) Parrafo("${principal.titulo}. ${principal.texto}")
        when (est.zona.nivel) {
            NivelZona.EMERGENCIA -> Text(Cauces.ACCION_EMERGENCIA, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            NivelZona.ALERTA -> Text(Cauces.ACCION_ALERTA, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            else -> {}
        }
        Parrafo("${Cauces.FRANJA_POPUP}${f.anchoM?.let { " Aquí mide $it m a cada lado del trazo (según el tamaño del río)." } ?: ""}")
        LineaFuente("Trazo del río: ${r.fuente ?: "ANA - GeoSNIRH"}${r.licencia?.let { " (${Cauces.licenciaCorta(it)})" } ?: ""}.")
        LineaFuente("Ante una emergencia sigue las indicaciones de Defensa Civil (INDECI). Señales leídas el ${Tiempo.horaCorta(obtenidoEn)}.")
        aviso?.url?.takeIf { it.startsWith("https://") }?.let { url ->
            BotonHoja("Ver el aviso de SENAMHI") { Intents.abrirNavegador(contexto, url) }
        }
    }
}

// ---------------------------------------------------------------------------
// Hoja "Capas": grupos como en la web, un interruptor por capa con su leyenda, su nota y, si la tiene,
// su selector (cuando, periodo, evento y trimestre).
// ---------------------------------------------------------------------------

/** Lo que la hoja "Capas" le pide al ViewModel. */
class AccionesCapas(
    val alternar: (Capa) -> Unit,
    val elegirHorizonte: (Int) -> Unit,
    val elegirLluviaObservada: (String) -> Unit,
    val elegirFen: (String) -> Unit,
    val restablecer: () -> Unit = {},
)

@Composable
fun HojaCapas(estado: EstadoMapa, acciones: AccionesCapas) {
    val capas = estado.capas
    val vista = LocalView.current
    val deFabrica = remember { Capa.entries.filter { it.deFabrica }.toSet() }
    Hoja {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Capas del mapa", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            BotonTextoHoja("Restablecer", enabled = capas != deFabrica) { acciones.restablecer() }
        }
        LineaFuente("Arriba del mapa, Hoy / Mañana / Pasado mueve a la vez los avisos y el pronóstico.")
        for ((g, grupo) in GruposCapa.ORDEN.withIndex()) {
            val delGrupo = Capa.entries.filter { it.grupo == grupo }
            if (delGrupo.isEmpty()) continue
            if (g > 0) HorizontalDivider(Modifier.padding(top = 4.dp))
            Text(grupo, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp))
            for ((i, capa) in delGrupo.withIndex()) {
                if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                FilaCapa(capa, estado, acciones, vista)
            }
        }
        HorizontalDivider(Modifier.padding(top = 4.dp))
        Text("Fuentes", style = MaterialTheme.typography.labelLarge)
        estado.fuentes.forEach { LineaFuente(it) }
        LineaFuente(Lluvia.ATRIBUCION_SENAMHI)
        Spacer(Modifier.height(4.dp))
    }
}

/**
 * Una fila de la hoja Capas: etiqueta, insignia, rueda chica mientras la capa pide datos e
 * interruptor alineado a la derecha; toda la fila conmuta (rol Switch). Al prender la capa se
 * despliegan su selector, su nota y su leyenda; al apagarla se pliegan.
 */
@Composable
private fun FilaCapa(capa: Capa, estado: EstadoMapa, acciones: AccionesCapas, vista: View) {
    val prendida = capa in estado.capas
    Column {
        Row(
            Modifier.fillMaxWidth()
                .toggleable(value = prendida, role = Role.Switch, onValueChange = { Haptica.toque(vista); acciones.alternar(capa) })
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // el texto cede ancho y la insignia no se parte letra por letra
                    Text(capa.etiqueta, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f, fill = false))
                    capa.insignia?.let { Insignia(it) }
                    AnimatedVisibility(
                        visible = estado.cargandoCapa(capa),
                        enter = fadeIn(tween(150, easing = FastOutSlowInEasing)),
                        exit = fadeOut(tween(150, easing = FastOutSlowInEasing)),
                    ) {
                        CircularProgressIndicator(Modifier.size(14.dp).semantics { contentDescription = "Cargando" }, strokeWidth = 2.dp)
                    }
                }
                if (capa.desdeZoom > 0) LineaFuente("Se ve al acercar el mapa (zoom ${capa.desdeZoom.toInt()} o más).")
            }
            Switch(checked = prendida, onCheckedChange = null)
        }
        AnimatedVisibility(visible = prendida, enter = Transiciones.aparecer, exit = Transiciones.desaparecer) {
            Column {
                Selector(capa, estado, acciones)
                NotaCapa(estado.nota(capa))
                Leyenda(capa, estado)
            }
        }
    }
}

/**
 * La nota bajo el interruptor: cambia con fundido (al mover Hoy / Manana / Pasado, el "Cuando" del nowcasting o al llegar
 * el dato); el alto cambia de una vez (es un dato: no se estira).
 */
@Composable
private fun NotaCapa(texto: String?) {
    AnimatedContent(
        targetState = texto,
        transitionSpec = {
            (fadeIn(tween(200, easing = FastOutSlowInEasing)) togetherWith fadeOut(tween(150, easing = FastOutSlowInEasing)))
                .using(SizeTransform(clip = false) { _, _ -> snap() })
        },
        label = "notaCapa",
    ) { t ->
        if (t != null) Text(t, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
        else Spacer(Modifier.height(0.dp))
    }
}

/**
 * Insignia "Oficial" (azul de la marca) o "Experimental" (violeta), con tintas para el tema claro y el oscuro. El
 * verde que llevaba "Oficial" es el del nivel normal del semaforo, y en la app esos colores solo dicen nivel de peligro.
 */
@Composable
private fun Insignia(texto: String) {
    val oficial = texto == "Oficial"
    val oscuro = temaOscuro()
    val fondo = when {
        oficial -> MaterialTheme.colorScheme.primaryContainer
        oscuro -> Color(0xFF4C1D95)
        else -> Color(0xFFEDE9FE)
    }
    val tinta = when {
        oficial -> MaterialTheme.colorScheme.onPrimaryContainer
        oscuro -> Color(0xFFDDD6FE)
        else -> Color(0xFF6D28D9)
    }
    Text(
        texto, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false, color = tinta,
        modifier = Modifier.background(fondo, RoundedCornerShape(999.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** Un selector de opciones (chips) con su etiqueta: la elegida lleva marca ademas del color, y cambiar vibra corto. */
@Composable
private fun Opciones(etiqueta: String, valores: List<Pair<String, String>>, elegido: String, elegir: (String) -> Unit) {
    val vista = LocalView.current
    Text(etiqueta, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 4.dp))
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((valor, texto) in valores) {
            val sel = valor == elegido
            FilterChip(
                selected = sel,
                onClick = { if (!sel) { Haptica.toque(vista); elegir(valor) } },
                label = { Text(texto) },
                leadingIcon = if (sel) ({ Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize)) }) else null,
            )
        }
    }
}

@Composable
private fun Selector(capa: Capa, estado: EstadoMapa, acciones: AccionesCapas) {
    when (capa) {
        Capa.NOWCAST -> Opciones("Cuándo", Nowcast.HORIZONTES.map { it.minutos.toString() to it.etiqueta }, estado.nowcastHorizonte.toString()) { acciones.elegirHorizonte(it.toInt()) }
        Capa.LLUVIA_OBSERVADA -> Opciones("Periodo", Lluvia.OBSERVADA.map { it.clave to it.etiqueta }, estado.lluviaObsOpcion, acciones.elegirLluviaObservada)
        Capa.FEN -> Opciones("Evento y trimestre", Fen.OPCIONES.map { it.valor to it.etiqueta }, estado.fenOpcion, acciones.elegirFen)
        else -> {}
    }
}

@Composable
private fun Muestra(color: Long, texto: String, linea: Boolean = false, zona: Boolean = false, rombo: Boolean = false, anillo: Boolean = false, punteado: Boolean = false, latido: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
        when {
            linea -> Box(Modifier.width(18.dp).height(5.dp).background(Color(color), RoundedCornerShape(3.dp)))
            // el halo que late del mapa, quieto: banda traslucida del color del nivel bajo un cauce tranquilo
            latido -> Box(Modifier.width(26.dp).height(13.dp).background(Color(color).copy(alpha = 0.5f), RoundedCornerShape(7.dp)), contentAlignment = Alignment.Center) {
                Box(Modifier.width(18.dp).height(5.dp).background(Color(Paleta.cauce(EstadoCauce.NORMAL)), RoundedCornerShape(3.dp)))
            }
            zona -> Box(Modifier.size(16.dp).background(Color(color).copy(alpha = 0.55f), RoundedCornerShape(3.dp)).border(1.dp, Color(color), RoundedCornerShape(3.dp)))
            rombo -> Box(Modifier.size(14.dp).rotate(45f).background(Color(color), RoundedCornerShape(2.dp)))
            // el disco blanco de adentro es el del icono del mapa: asi el aro se lee tambien en el tema oscuro
            anillo -> Box(Modifier.size(14.dp).background(Color.White, CircleShape).border(3.dp, Color(color), CircleShape))
            punteado -> Box(Modifier.size(14.dp).background(Color(color).copy(alpha = 0.14f), CircleShape).border(2.dp, Color(color), CircleShape))
            else -> Box(Modifier.size(14.dp).background(Color(color), CircleShape))
        }
        Spacer(Modifier.width(8.dp))
        Text(texto, style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * Muestra de una zona en la leyenda: un cuadrito con borde de 1 dp (punteado o continuo) del color `borde` y, si hay,
 * relleno suave de `relleno` (18 %, como la zona baja en el mapa; la franja, 10 %).
 */
@Composable
private fun MuestraZona(borde: Long, relleno: Long?, texto: String, punteada: Boolean = false, alfa: Float = 0.18f) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
        Canvas(Modifier.size(16.dp)) {
            val grosor = 1.dp.toPx()
            if (relleno != null) drawRect(Color(relleno).copy(alpha = alfa))
            drawRect(
                Color(borde),
                topLeft = androidx.compose.ui.geometry.Offset(grosor / 2, grosor / 2),
                size = androidx.compose.ui.geometry.Size(size.width - grosor, size.height - grosor),
                style = Stroke(
                    width = grosor,
                    pathEffect = if (punteada) PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()), 0f) else null,
                ),
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(texto, style = MaterialTheme.typography.bodySmall)
    }
}

/** Muestra de la capa «Estaciones de SENAMHI (ríos)»: el mismo disco con su ola que se ve en el mapa. */
@Composable
private fun MuestraOla(nivel: Nivel, texto: String) {
    val res = LocalContext.current.resources
    val bmp = remember(nivel) { IconosMapa.olaSenamhi(res, nivel).bitmap.asImageBitmap() }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
        Image(bmp, contentDescription = null, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(8.dp))
        Text(texto, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun MuestraGlifo(glifo: String, texto: String, punteado: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
        Box(
            // disco blanco como el del mapa (los glifos estan dibujados para ese fondo); borde del tema
            Modifier.size(26.dp).background(Color.White, CircleShape)
                .border(if (punteado) 2.dp else 1.dp, if (punteado) Color(0xFF475569) else MaterialTheme.colorScheme.outline, CircleShape),
            contentAlignment = Alignment.Center,
        ) { GlifoTiempo(glifo, 18) }
        Spacer(Modifier.width(8.dp))
        Text(texto, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Leyenda(capa: Capa, estado: EstadoMapa) {
    Column(Modifier.padding(start = 4.dp, bottom = 8.dp)) {
        when (capa) {
            Capa.AVISOS -> {
                Muestra(Paleta.aviso(2), "Amarillo (nivel 2 de 4)", zona = true)
                Muestra(Paleta.aviso(3), "Naranja (nivel 3 de 4)", zona = true)
                Muestra(Paleta.aviso(4), "Rojo (nivel 4 de 4, el más grave)", zona = true)
                LineaFuente("El ícono (gota, gota con rayo, copo, termómetro, viento) marca la zona del aviso, no el lugar exacto. Áreas basadas en los avisos oficiales de SENAMHI (simplificadas); si solo ves la gota, abre el aviso: puede mencionar rayos para una parte.")
            }
            Capa.PRONOSTICO -> {
                MuestraGlifo("lluvia", "Lluvia")
                MuestraGlifo("tendencia", "Puede llover (SENAMHI: «tendencia a»)", punteado = true)
                MuestraGlifo("tormenta", "Tormenta")
                MuestraGlifo("nieve", "Nieve o granizo")
                MuestraGlifo("sol_nube", "Sin lluvia")
                Muestra(0xFF0F172A, "Aro negro: tu localidad", anillo = true)
                LineaFuente("Pronóstico oficial de SENAMHI para cada localidad (hoy, mañana y pasado), no para toda la zona. Donde no hay ícono, SENAMHI no publica pronóstico: no quiere decir que no llueva. Ícono y resumen de SIFEC.")
            }
            Capa.NOWCAST -> {
                for (n in 1..3) Muestra(Nowcast.COLOR.getValue(n), Nowcast.ETIQUETA.getValue(n), zona = true)
                LineaFuente(Nowcast.FUENTE)
            }
            Capa.LLUVIA_AHORA -> {
                Muestra(Lluvia.COLORES.getValue("sin lluvia"), "No llovió en la última hora")
                Muestra(Lluvia.COLORES.getValue("ligera"), "Lluvia ligera (hasta 2 mm)")
                Muestra(Lluvia.COLORES.getValue("moderada"), "Moderada (2 a 15 mm)")
                Muestra(Lluvia.COLORES.getValue("fuerte"), "Fuerte (15 a 30 mm)")
                Muestra(Lluvia.COLORES.getValue("muy fuerte"), "Muy fuerte (30 a 60 mm)")
                Muestra(Lluvia.COLORES.getValue("torrencial"), "Torrencial (más de 60 mm)")
                Muestra(Lluvia.BORDE_REFERENCIA, "Borde amarillo: pasó la referencia de SENAMHI de esa estación (1 h o 6 h); no es un aviso oficial", anillo = true)
                LineaFuente("Lluvia de la última hora en estaciones automáticas de SENAMHI. Escala de intensidad orientativa (AEMET). La referencia es la que SENAMHI usa para cada estación; no es un aviso oficial.")
            }
            Capa.LLUVIA_OBSERVADA -> {
                for ((color, texto) in Lluvia.leyendaObservada(Lluvia.observada(estado.lluviaObsOpcion))) Muestra(color, texto, zona = true)
                LineaFuente("Lluvia medida por SENAMHI e interpolada entre sus estaciones (imágenes del servidor de mapas de SENAMHI, IDESEP).")
            }
            Capa.SATELITE -> {
                for ((color, texto) in Lluvia.LEYENDA_SATELITE) Muestra(color, texto, zona = true)
                LineaFuente("Estimación satelital NASA GPM IMERG (Early): en la sierra puede quedarse corta. Imágenes: NASA Global Imagery Browse Services (GIBS), parte de ESDIS.")
            }
            Capa.RIOS -> {
                Muestra(Paleta.cauce(EstadoCauce.NORMAL), "Azul: río tranquilo (trazo de ANA)", linea = true)
                Muestra(Paleta.cauce(EstadoCauce.ATENTO), "Ámbar: cerca del nivel de alerta (criterio SIFEC)", linea = true)
                Muestra(Paleta.cauce(EstadoCauce.ALERTA), "Naranja: pasó el nivel de alerta (ANA) o aviso hidrológico naranja", linea = true)
                Muestra(Paleta.cauce(EstadoCauce.EMERGENCIA), "Rojo: pasó el nivel de emergencia o aviso hidrológico rojo", linea = true)
                Muestra(Paleta.cauce(EstadoCauce.SD), "Gris: sin nivel de alerta publicado o sin medición de ANA de las últimas 30 horas; en vista país, los ríos sin alerta", linea = true)
                Muestra(Paleta.rio(EstadoCauce.NORMAL), "Disco: estación de caudal de ANA, con el color de su estado (gris si no tiene medición reciente)")
                Muestra(Paleta.zona(NivelZona.ATENTOS), "Halo que late: aviso de lluvia o lluvia medida sobre su cuenca, el río puede subir (naranja o rojo si el río pasó un nivel de alerta); el color del cauce sigue siendo el estado de ANA", latido = true)
                LineaFuente("Nombres de los ríos desde zoom ${Cauces.ROTULOS_DESDE}; trazo fino desde zoom ${Cauces.DETALLE_DESDE}.")
            }
            Capa.HIDRO_SENAMHI -> {
                for ((nivel, texto) in HidroSenamhi.LEYENDA) MuestraOla(nivel, texto)
                LineaFuente(HidroSenamhi.FUENTE_CAPA)
            }
            Capa.ZONAS -> {
                // las muestras de forma solo con borde (sin relleno: no se confunden con el gris de "no sabemos")
                MuestraZona(Paleta.MUESTRA_FORMA, null, LeyendaZonas.PUNTEADA, punteada = true)
                MuestraZona(Paleta.MUESTRA_FORMA, null, LeyendaZonas.CONTINUA)
                MuestraZona(Paleta.zonaTonoOscuro(TonoZona.EMERGENCIA), Paleta.zonaTono(TonoZona.EMERGENCIA), LeyendaZonas.ROJO)
                MuestraZona(Paleta.zonaTonoOscuro(TonoZona.ALERTA), Paleta.zonaTono(TonoZona.ALERTA), LeyendaZonas.NARANJA)
                MuestraZona(Paleta.zonaTonoOscuro(TonoZona.ATENTOS), Paleta.zonaTono(TonoZona.ATENTOS), LeyendaZonas.AMBAR)
                MuestraZona(Paleta.zonaTonoOscuro(TonoZona.SIN_SENALES), Paleta.zonaTono(TonoZona.SIN_SENALES), LeyendaZonas.AZUL)
                MuestraZona(Paleta.zonaTonoOscuro(TonoZona.SIN_DATO), Paleta.zonaTono(TonoZona.SIN_DATO), LeyendaZonas.GRIS)
                MuestraZona(Paleta.zonaTonoOscuro(TonoZona.ALERTA), Paleta.zonaTono(TonoZona.ALERTA), LeyendaZonas.FRANJA, punteada = true, alfa = 0.1f)
                LineaFuente(LeyendaZonas.FUENTE)
            }
            Capa.DESBORDES -> {
                Muestra(Incidentes.COLOR_ROMBO, "Desborde, erosión o puente caído documentado (con su año)", rombo = true)
                LineaFuente("Solo incidentes que nombran al río Mashcón en su fuente: ANA, INDECI, SENAMHI, Municipalidad Provincial de Cajamarca, Red Integrada de Salud Cajamarca, DesInventar, RPP, SOLTV y tesis UNC. Cada rombo cita la suya.")
            }
            Capa.ESTACIONES -> {
                Muestra(Paleta.ESTACION.getValue("M"), "Estación meteorológica de SENAMHI")
                Muestra(Paleta.ESTACION.getValue("H"), "Estación hidrológica de SENAMHI")
            }
            Capa.FEN -> {
                for (c in Fen.CLASES) Muestra(c.color, c.etiqueta, zona = true)
                LineaFuente("Lluvia de un trimestre del evento frente a lo normal; SENAMHI publica cada evento en trimestres (dic a feb, ene a mar, feb a abr) y aquí se elige cuál ver. SENAMHI (IDESEP).")
            }
            Capa.REPORTES -> {
                for (t in Reportes.TIPOS) Muestra(t.color, t.etiqueta)
                LineaFuente("Reportes de personas de la comunidad (vigentes); un reporte descartado por la comunidad se sigue viendo, pero atenuado.")
            }
            Capa.ACUDIR -> {
                Muestra(Paleta.acudir("salud"), "Hospital, centro o puesto de salud (SUSALUD)")
                Muestra(Paleta.acudir("comisaria"), "Comisaría PNP (padrón MININTER 2019)")
                Muestra(Paleta.acudir("bomberos"), "Compañía de bomberos (CGBVP)")
                Muestra(Paleta.acudir("otro"), "Oficina de Defensa Civil")
            }
        }
    }
}
