package pe.simpac.app.ui.inicio

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Create
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import pe.simpac.app.dominio.Departamentos
import pe.simpac.app.dominio.Nivel
import pe.simpac.app.dominio.Pronostico
import pe.simpac.app.dominio.Tiempo
import pe.simpac.app.ui.EncuadreMapa
import pe.simpac.app.ui.Intents
import pe.simpac.app.ui.acudir.AcudirResumen
import pe.simpac.app.ui.acudir.AcudirViewModel
import pe.simpac.app.ui.componentes.Avisador
import pe.simpac.app.ui.componentes.AvisoDato
import pe.simpac.app.ui.componentes.BotonEnlace
import pe.simpac.app.ui.componentes.Haptica
import pe.simpac.app.ui.componentes.LineaFuente
import pe.simpac.app.ui.componentes.LocalAvisador
import pe.simpac.app.ui.componentes.PieReferencial
import pe.simpac.app.ui.componentes.RefrescarAlTirar
import pe.simpac.app.ui.componentes.Seccion
import pe.simpac.app.ui.componentes.Transiciones
import pe.simpac.app.ui.componentes.bordeTarjeta
import pe.simpac.app.ui.componentes.presionable
import pe.simpac.app.ui.componentes.temaOscuro
import pe.simpac.app.ubicacion.Ubicacion
import kotlin.math.roundToInt

private val PERMISOS_UBICACION = arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)

/**
 * Pantalla Inicio con su ViewModel (la parte sin estado es InicioContenido, que prueba el androidTest).
 * "Tirar para actualizar" y "Reintentar" recargan tambien "A donde acudir" (mismo dueno de ViewModel: la entrada de
 * navegacion de la pestana), y una recarga fallida con datos en pantalla se avisa abajo con el snackbar global.
 */
@Composable
fun InicioScreen(irAlertas: () -> Unit, irReportar: () -> Unit, irMapa: (EncuadreMapa) -> Unit = {}, vm: InicioViewModel = viewModel()) {
    val estado by vm.estado.collectAsStateWithLifecycle()
    val vmAcudir: AcudirViewModel = viewModel()
    val avisador = LocalAvisador.current
    val contexto = LocalContext.current
    val pedirPermiso = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        vm.gpsDecidido(r[Manifest.permission.ACCESS_FINE_LOCATION] == true || r[Manifest.permission.ACCESS_COARSE_LOCATION] == true)
    }
    fun recargar() { vm.cargar(); vmAcudir.cargar() }
    // "Usar mi ubicacion" sigue elegido pero el permiso se fue (se quito o era "solo esta vez"): se vuelve a pedir sin
    // cambiar la decision guardada; si no se da, los ajustes de la app
    val pedirDeNuevo = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.any { it }) recargar()
        else avisador.avisar("SIFEC sigue sin permiso de ubicación", accion = "Ajustes") { abrirAjustesApp(contexto, avisador) }
    }
    LaunchedEffect(estado.error, estado.tieneDatos) {
        val e = estado.error
        if (e != null && estado.tieneDatos) avisador.avisar(e, accion = "Reintentar") { recargar() }
    }
    // al volver de los ajustes del telefono con la ubicacion prendida o el permiso dado, se recarga sola (la zona pasa a ser la del GPS)
    LifecycleResumeEffect(estado.gps) {
        val volvio = when (estado.gps) {
            EstadoGps.UBICACION_APAGADA -> Ubicacion.ubicacionActiva(contexto)
            EstadoGps.SIN_PERMISO -> Ubicacion.tienePermiso(contexto)
            else -> false
        }
        if (volvio) recargar()
        onPauseOrDispose {}
    }
    // con Inicio a la vista, el aviso de huaicos se vuelve a pedir cada 30 min y al vencer el que rige
    LifecycleStartEffect(vm) {
        vm.visible(true)
        onStopOrDispose { vm.visible(false) }
    }
    InicioContenido(
        estado = estado,
        onReintentar = { recargar() },
        onUsarGps = { pedirPermiso.launch(PERMISOS_UBICACION) },
        onSinGps = { vm.gpsDecidido(false) },
        onElegirDepartamento = { vm.elegirDepartamento(it) },
        irAlertas = irAlertas,
        irReportar = irReportar,
        seccionAcudir = { AcudirResumen(vmAcudir) },
        verRioEnMapa = {
            // el rio mas cercano con su encuadre (ArmadoInicio.verRioDe): tu y el tramo mas cercano, o el cauce del vigilado
            estado.verRio?.let { v -> irMapa(EncuadreMapa(v.rioAna, estado.centroLat, estado.centroLon, v.caja, v.zoomMax)) }
        },
        onAccionGps = { gps ->
            when (gps) {
                EstadoGps.SIN_PERMISO -> pedirDeNuevo.launch(PERMISOS_UBICACION)
                EstadoGps.UBICACION_APAGADA -> abrir(contexto, avisador, Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS), "No se pudieron abrir los ajustes de ubicación del teléfono")
                EstadoGps.SIN_SENAL -> recargar()
                else -> {}
            }
        },
        onReintentarQuebrada = { vm.reintentarQuebrada() },
    )
}

private fun abrirAjustesApp(contexto: Context, avisador: Avisador) =
    abrir(contexto, avisador, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", contexto.packageName, null)), "No se pudieron abrir los ajustes de la app")

private fun abrir(contexto: Context, avisador: Avisador, intent: Intent, siFalla: String) {
    try {
        contexto.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        avisador.avisar(siFalla)
    }
}

/**
 * Inicio sin estado propio. Mientras se leen los ajustes no se dibuja nada; despues, la explicacion del GPS o la
 * pantalla, que nunca se tapa entera: sin datos todavia, solo la tarjeta de la zona va en esqueleto (o con el error y
 * "Reintentar"), y los botones de llamada, "A dónde acudir" y Comunidad estan desde el primer momento.
 */
@Composable
fun InicioContenido(
    estado: EstadoInicio,
    onReintentar: () -> Unit,
    onUsarGps: () -> Unit,
    onSinGps: () -> Unit,
    onElegirDepartamento: (String) -> Unit,
    irAlertas: () -> Unit,
    irReportar: () -> Unit = {},
    seccionAcudir: @Composable () -> Unit = {},   // "A donde acudir" con su propio ViewModel (ui/acudir)
    verRioEnMapa: () -> Unit = {},
    onAccionGps: (EstadoGps) -> Unit = {},
    onReintentarQuebrada: () -> Unit = {},   // "Reintentar" del aviso de huaicos: solo esa consulta
) {
    val vista = when {
        estado.leyendoAjustes -> VistaInicio.LEYENDO
        estado.explicarGps -> VistaInicio.EXPLICAR_GPS
        else -> VistaInicio.CONTENIDO
    }
    AnimatedContent(
        targetState = vista,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = { fundido() },
        label = "inicio",
    ) { v ->
        when (v) {
            // todavia no se sabe si toca explicar el GPS: solo el fondo, lo que dure leer los ajustes
            VistaInicio.LEYENDO -> Box(Modifier.fillMaxSize())
            VistaInicio.EXPLICAR_GPS -> ExplicacionGps(onUsarGps, onSinGps)
            VistaInicio.CONTENIDO -> ContenidoInicio(estado, onReintentar, onElegirDepartamento, irAlertas, irReportar, seccionAcudir, verRioEnMapa, onAccionGps, onReintentarQuebrada)
        }
    }
}

/** Que se ve en Inicio: nada (leyendo los ajustes), la explicacion del GPS o el contenido. */
private enum class VistaInicio { LEYENDO, EXPLICAR_GPS, CONTENIDO }

/**
 * La pantalla: avisos (copia guardada, ubicacion, resumen atrasado), la cabecera con el nivel, que hacer en alerta o
 * emergencia, los botones de llamada, la zona, las mediciones cercanas, El Nino, el pronostico, "A dónde acudir",
 * Comunidad y las fuentes. El aviso de huaicos de SENAMHI (AvisoQuebradaInicio.kt) va bajo la zona si el punto esta en
 * una zona del aviso o a 1 km o menos, y si no en una linea tras el pronostico. Sin entradas escalonadas ni movimiento
 * en bucle: solo fundidos cortos al cambiar un dato.
 */
@Composable
private fun ContenidoInicio(
    estado: EstadoInicio,
    onReintentar: () -> Unit,
    onElegirDepartamento: (String) -> Unit,
    irAlertas: () -> Unit,
    irReportar: () -> Unit,
    seccionAcudir: @Composable () -> Unit,
    verRioEnMapa: () -> Unit,
    onAccionGps: (EstadoGps) -> Unit,
    onReintentarQuebrada: () -> Unit,
) {
    val scroll = rememberScrollState()
    val alcance = rememberCoroutineScope()
    var yAcudir by remember { mutableIntStateOf(-1) }
    var menuZona by remember { mutableStateOf(false) }   // el menu de departamentos de la cabecera (lo abre tambien el aviso de ubicacion)
    val sinDatos = !estado.tieneDatos
    // Lo que dice el aviso de huaicos, armado una vez con la hora de ese momento: lo usan el bloque destacado, la linea y
    // el chip de alertas. Se vuelve a armar cuando cambia el bloque o cuando cambia solo (vence el aviso, la lectura pasa
    // a vieja o su edad): tic.
    val q = estado.quebrada
    var tic by remember { mutableIntStateOf(0) }
    val textoQuebrada = remember(q, tic) { q?.texto(System.currentTimeMillis()) }
    LaunchedEffect(q, tic) {
        val espera = q?.esperaCambioMs(System.currentTimeMillis()) ?: return@LaunchedEffect
        delay(espera)
        tic++
    }
    val huaicosDestacado = q?.oculto == false && textoQuebrada?.destacado == true
    RefrescarAlTirar(refrescando = estado.cargando && estado.tieneDatos && !estado.copiaGuardada, onRefrescar = onReintentar, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp).testTag("inicio"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // la copia guardada mientras se actualiza es pasajera; una copia que quedo (sin red, SIFEC caido) o que tiene mas
            // de 90 min va marcada
            estado.banner?.let { AvisoDato(it, Modifier.testTag("aviso_copia"), fuerte = !estado.copiaGuardada || estado.copiaVieja) }
            estado.avisoGps?.let { texto ->
                AvisoNeutro(texto, Modifier.testTag("aviso_gps"), accion = accionGps(estado.gps)) {
                    if (estado.gps == EstadoGps.FUERA_DEL_PERU) menuZona = true else onAccionGps(estado.gps)
                }
            }
            if (estado.desactualizado) {
                val hace = estado.titularRevisadoMs?.let { Tiempo.haceTexto(it) }?.takeIf { it.startsWith("hace ") }
                AvisoDato(
                    (if (hace != null) "El resumen de SIFEC no se actualiza desde $hace" else "El resumen de SIFEC no dice cuándo se revisó") +
                        ": las alertas pueden no estar al día. Verifica con los canales oficiales.",
                    Modifier.testTag("aviso_resumen_viejo"),
                    fuerte = true,
                )
            }
            Cabecera(
                estado, cargandoSinDatos = estado.cargando && sinDatos, menuAbierto = menuZona,
                onMenu = { menuZona = it }, onElegirDepartamento = onElegirDepartamento,
            )
            if (estado.fuerte && estado.accion != null) {
                BloqueAccion(estado) { if (yAcudir >= 0) alcance.launch { scroll.animateScrollTo(yAcudir) } }
            }
            BotonesLlamar(principal = !estado.fuerte)
            when {
                estado.cargando && sinDatos -> ZonaCargando(estado.departamento)
                estado.error != null && sinDatos -> TarjetaError(estado.error, onReintentar)
                else -> TarjetaZona(estado, irAlertas, verRioEnMapa, huaicosDestacado)
            }
            val acudir = @Composable {
                Box(Modifier.fillMaxWidth().onGloballyPositioned { yAcudir = it.positionInParent().y.roundToInt() }) { seccionAcudir() }
            }
            // en alerta o emergencia, a donde acudir va justo despues de la zona, antes del aviso de huaicos destacado (la
            // web: TuZona, {fuerte && acudir}); si no, despues del pronostico y de la linea del aviso de huaicos
            if (estado.fuerte) acudir()
            // el aviso de huaicos de SENAMHI, aparte del nivel: aqui si el punto esta en una zona o a 1 km o menos
            AvisoQuebradaDestacado(q, textoQuebrada)
            TarjetaMediciones(estado)
            ContextoNino(estado)
            PronosticoTresDias(estado)
            // ...y si no, una linea discreta (lejos, sin zonas, todavia no sale o no se pudo leer)
            AvisoQuebradaLinea(q, textoQuebrada, estado.cargando, onReintentarQuebrada)
            if (!estado.fuerte) acudir()
            TarjetaComunidad(irReportar)
            Fuentes(estado)
            PieReferencial()
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** El texto del boton de cada aviso de ubicacion: dar el permiso, prender la ubicacion, otro intento o elegir la zona. */
private fun accionGps(gps: EstadoGps): String? = when (gps) {
    EstadoGps.SIN_PERMISO -> "Dar permiso"
    EstadoGps.UBICACION_APAGADA -> "Activar"
    EstadoGps.SIN_SENAL -> "Volver a intentar"
    EstadoGps.FUERA_DEL_PERU -> "Elegir departamento"
    EstadoGps.SIN_USAR, EstadoGps.UBICADO -> null
}

/**
 * Aviso de la ubicacion con su boton: como AvisoDato (la franja neutra de la app: fondo surfaceVariant, texto del tema,
 * borde fino; nunca los tonos del semaforo, que solo dicen niveles de peligro), mas la accion que lo resuelve.
 */
@Composable
private fun AvisoNeutro(texto: String, modifier: Modifier = Modifier, accion: String? = null, onAccion: () -> Unit = {}) {
    val vista = LocalView.current
    val esquema = MaterialTheme.colorScheme
    val forma = MaterialTheme.shapes.small
    Column(
        modifier
            .fillMaxWidth()
            .background(esquema.surfaceVariant, forma)
            .border(1.dp, esquema.outlineVariant, forma)
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = if (accion != null) 0.dp else 12.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Outlined.Info, contentDescription = null, tint = esquema.onSurfaceVariant, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(texto, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), color = esquema.onSurface, modifier = Modifier.weight(1f))
        }
        if (accion != null) {
            BotonEnlace(accion, modifier = Modifier.align(Alignment.End)) { Haptica.toque(vista); onAccion() }
        }
    }
}

/** Cruce con fundido (Transiciones: entra y sale en menos de 200 ms); el tamano cambia de golpe, sin animar el alto. */
private fun <T> AnimatedContentTransitionScope<T>.fundido(): ContentTransform =
    (fadeIn(tween(Transiciones.APARECER_MS, easing = FastOutSlowInEasing)) togetherWith fadeOut(tween(Transiciones.DESAPARECER_MS, easing = FastOutSlowInEasing)))
        .using(SizeTransform(clip = false) { _, _ -> snap() })

/** Pantalla previa al permiso de ubicacion: icono, por que se pide y las dos salidas. */
@Composable
private fun ExplicacionGps(onUsarGps: () -> Unit, onSinGps: () -> Unit) {
    val vista = LocalView.current
    val fuenteUsar = remember { MutableInteractionSource() }
    val fuenteElegir = remember { MutableInteractionSource() }
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(72.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.LocationOn, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(36.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text("Tu ubicación", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Text(
            "SIFEC usa tu ubicación solo mientras la app está abierta, para saber en qué departamento estás, " +
                "darte el pronóstico de la localidad más cercana y calcular a cuánto quedan la posta, la comisaría y los bomberos. " +
                "No guarda tu posición ni la comparte: solo recuerda el departamento, para tus notificaciones. Si prefieres, elige tu departamento a mano.",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = { Haptica.toque(vista); onUsarGps() },
            interactionSource = fuenteUsar,
            modifier = Modifier.fillMaxWidth().presionable(fuenteUsar),
        ) { Text("Usar mi ubicación") }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = { Haptica.toque(vista); onSinGps() },
            interactionSource = fuenteElegir,
            modifier = Modifier.fillMaxWidth().presionable(fuenteElegir),
        ) { Text("Elegir mi departamento") }
    }
}

/**
 * Cabecera: el disco del nivel (96 dp, con la etiqueta adentro), el departamento y "cambiar" con su menu. Sin datos
 * todavia, el disco va en esqueleto (no se dice "sin datos" mientras se consulta); el departamento ya se sabe.
 */
@Composable
private fun Cabecera(
    estado: EstadoInicio,
    cargandoSinDatos: Boolean,
    menuAbierto: Boolean,
    onMenu: (Boolean) -> Unit,
    onElegirDepartamento: (String) -> Unit,
) {
    val vista = LocalView.current
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (cargandoSinDatos) {
            Box(
                Modifier
                    .size(96.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
                    .semantics { contentDescription = "Consultando el nivel de la zona" },
            )
        } else {
            DiscoNivelAnimado(estado.nivel, Modifier.testTag("semaforo"))
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            AnimatedContent(targetState = estado.departamento, transitionSpec = { fundido() }, label = "departamento") { nombre ->
                Text(nombre, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("departamento"))
            }
            Spacer(Modifier.width(8.dp))
            Box {
                BotonEnlace(if (estado.porGps) "por GPS, cambiar" else "cambiar") { Haptica.toque(vista); onMenu(true) }
                DropdownMenu(expanded = menuAbierto, onDismissRequest = { onMenu(false) }) {
                    Departamentos.TODOS.forEach { d ->
                        DropdownMenuItem(text = { Text(d.nombre) }, onClick = { onMenu(false); onElegirDepartamento(d.nombre) })
                    }
                }
            }
        }
    }
}

/**
 * Disco del semaforo (96 dp): color + etiqueta en tipo oracion ("Alerta", "Sin datos"); su color cruza con un fundido
 * corto cuando cambia el nivel (con las animaciones del sistema apagadas, cambia de golpe). Sin entrada con escala.
 * TalkBack lo lee una sola vez ("Nivel de la zona: Alerta"): clearAndSetSemantics quita la etiqueta del texto de adentro
 * (antes decia el nivel dos veces, y otra mas durante el fundido de AnimatedContent).
 */
@Composable
private fun DiscoNivelAnimado(nivel: Nivel, modifier: Modifier = Modifier, tamano: Int = 96) {
    val fondo = animateColorAsState(Color(nivel.fondo), tween(Transiciones.APARECER_MS, easing = FastOutSlowInEasing), label = "fondoNivel")
    val tinta by animateColorAsState(Color(nivel.textoSobreFondo), tween(Transiciones.APARECER_MS, easing = FastOutSlowInEasing), label = "tintaNivel")
    Box(
        modifier = modifier
            .size(tamano.dp)
            .drawBehind { drawCircle(fondo.value) }
            .clearAndSetSemantics { contentDescription = "Nivel de la zona: ${nivel.etiqueta}" },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(targetState = nivel, transitionSpec = { fundido() }, label = "textoNivel") { n ->
            Text(
                n.etiqueta,
                color = tinta,
                fontWeight = FontWeight.SemiBold,
                fontSize = when (n) {
                    Nivel.EMERGENCIA -> 14.sp
                    Nivel.SIN_DATO -> 15.sp
                    else -> 16.sp
                },
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * En alerta o emergencia, que hacer ahora (la frase del rio si la causa es un rio; la del aviso de SENAMHI si no) y
 * "A dónde acudir" como boton principal, que baja a esa seccion.
 */
@Composable
private fun BloqueAccion(estado: EstadoInicio, irAcudir: () -> Unit) {
    val vista = LocalView.current
    val fuente = remember { MutableInteractionSource() }
    Column(
        Modifier
            .fillMaxWidth()
            .border(2.dp, Color(estado.nivel.fondo), MaterialTheme.shapes.medium)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(estado.accion ?: "", style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("accion_zona"))
        Button(
            onClick = { Haptica.toque(vista); irAcudir() },
            interactionSource = fuente,
            modifier = Modifier.fillMaxWidth().presionable(fuente).testTag("ir_acudir"),
        ) {
            Icon(Icons.Outlined.Place, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("A dónde acudir")
        }
    }
}

/**
 * "Llamar 105" y "Llamar 116" (abren el marcador; la persona confirma). En alerta o emergencia los dos van con borde:
 * el boton principal es "A dónde acudir".
 */
@Composable
private fun BotonesLlamar(principal: Boolean) {
    val contexto = LocalContext.current
    val vista = LocalView.current
    val fuente105 = remember { MutableInteractionSource() }
    val fuente116 = remember { MutableInteractionSource() }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val contenido105: @Composable () -> Unit = {
            Icon(Icons.Outlined.Call, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Llamar 105")
        }
        if (principal) {
            Button(
                onClick = { Haptica.toque(vista); Intents.marcar(contexto, "105") },
                interactionSource = fuente105,
                modifier = Modifier.weight(1f).presionable(fuente105),
            ) { contenido105() }
        } else {
            OutlinedButton(
                onClick = { Haptica.toque(vista); Intents.marcar(contexto, "105") },
                interactionSource = fuente105,
                modifier = Modifier.weight(1f).presionable(fuente105),
            ) { contenido105() }
        }
        OutlinedButton(
            onClick = { Haptica.toque(vista); Intents.marcar(contexto, "116") },
            interactionSource = fuente116,
            modifier = Modifier.weight(1f).presionable(fuente116),
        ) {
            Icon(Icons.Outlined.Call, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Llamar 116")
        }
    }
}

/**
 * "Tu zona ahora": el resumen de SIFEC si esta al dia y dice el mismo nivel que el disco; si no, la frase de reglas
 * (por que el disco dice lo que dice). Debajo, la nota de un corte de ANA, lo que SENAMHI preve para los proximos dias, los
 * chips (cuantas alertas hay y lo que el texto no dice de los rios) y los enlaces.
 */
@Composable
private fun TarjetaZona(estado: EstadoInicio, irAlertas: () -> Unit, verRioEnMapa: () -> Unit, huaicos: Boolean = false) {
    val t = estado.titular
    Seccion("Tu zona ahora") {
        Column(Modifier.fillMaxWidth()) {
            if (t != null && estado.titularUsable) {
                Text(t.titular_corto ?: t.titular ?: "", style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("titular"))
                // sin las oraciones que la tarjeta ya dice (los chips, las notas): cada una se lee una sola vez
                estado.detalleResumen?.let {
                    Spacer(Modifier.height(8.dp))
                    DetalleDesplegable(it)
                }
                Spacer(Modifier.height(8.dp))
                LineaFuente(ArmadoInicio.firmaResumen(t.origen, estado.titularRevisadoMs ?: estado.titularGeneradoMs, System.currentTimeMillis()))
            } else {
                Text(
                    estado.frase ?: "SIFEC todavía no tiene un resumen para ${estado.departamento}. No significa que todo esté en calma: revisa las alertas y los canales oficiales.",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.testTag("frase_zona"),
                )
                estado.fraseDetalle?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.height(8.dp))
                // por que no va el resumen de la BD (otro nivel, viejo, o sin los caudales de ANA que leyo el telefono)
                LineaFuente(ArmadoInicio.fuenteFrase(estado))
            }
            // el corte largo de ANA, una sola vez y con una sola fecha (si el texto de arriba no lo dice ya)
            estado.notaAna?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("nota_ana"))
            }
            // lo que SENAMHI preve para los proximos dias (TuZona.jsx): una linea con su calendario, sin color de nivel
            estado.proxima?.let { LineaProxima(it) }
            Spacer(Modifier.height(12.dp))
            ChipsZona(estado, irAlertas, verRioEnMapa, huaicos)
        }
    }
}

/**
 * "SENAMHI prevé lluvias de nivel naranja el jueves 24 (rojo en parte de Cajamarca).": lo que viene, con un calendario en
 * el color tenue del texto (la web: el icono CalendarClock) y sin color de nivel, porque todavia no rige.
 */
@Composable
private fun LineaProxima(texto: String) {
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.Top, modifier = Modifier.testTag("proxima_zona")) {
        Icon(
            Icons.Outlined.DateRange,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp).size(16.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(texto, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Lineas del detalle del titular que se ven plegadas; "Leer mas" despliega el resto. */
private const val LINEAS_DETALLE = 5

/** Detalle del titular plegado a 5 lineas con "Leer más" / "Leer menos" (solo si hay mas texto que eso). */
@Composable
private fun DetalleDesplegable(detalle: String) {
    val vista = LocalView.current
    var expandido by rememberSaveable { mutableStateOf(false) }
    var desborda by remember { mutableStateOf(false) }
    val giro by animateFloatAsState(if (expandido) 180f else 0f, tween(Transiciones.APARECER_MS, easing = FastOutSlowInEasing), label = "giroLeerMas")
    Column(Modifier.fillMaxWidth()) {
        Text(
            detalle,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = if (expandido) Int.MAX_VALUE else LINEAS_DETALLE,
            overflow = TextOverflow.Ellipsis,
            // se mide plegado: si cabe entero no hace falta el enlace
            onTextLayout = { if (!expandido) desborda = it.hasVisualOverflow },
        )
        if (desborda || expandido) {
            BotonEnlace(
                if (expandido) "Leer menos" else "Leer más",
                iconoFinal = {
                    Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(16.dp).graphicsLayer { rotationZ = giro })
                },
            ) { Haptica.toque(vista); expandido = !expandido }
        }
    }
}

/**
 * Chips de la zona (TuZona.jsx DetalleZona): cuantas alertas oficiales hay y lo que el texto de la zona no dice de los
 * rios: otra estacion de tu rio (con un aviso hidrologico o en alerta), el aviso hidrologico de tu rio y un rio de ANA
 * del departamento en alerta lejos de ti, cada uno con su color (la zona no sube por ellos). Debajo, la nota del rio del
 * medidor sin medicion reciente (o que los rios no se pudieron leer) y los enlaces: las alertas, "Ver el río ... en el
 * mapa" (el rio mas cercano, con su encuadre) y el proximo aviso hidrologico.
 */
@Composable
private fun ChipsZona(estado: EstadoInicio, irAlertas: () -> Unit, verRioEnMapa: () -> Unit, huaicos: Boolean = false) {
    val vista = LocalView.current
    val contexto = LocalContext.current
    val oscuro = temaOscuro()
    val chipAlertas: Pair<String, Nivel?>? = if (!estado.alertasLeidas) null else {
        // el color es el nivel que la alerta pone en tu zona (ZonaAhora.nivelEnZona, el del disco): un aviso hidrologico de
        // otro tramo del departamento o un rio de ANA con su estacion lejos no pintan el chip de rojo
        ArmadoInicio.chipAlertas(estado.alertasZona, estado.avisosSinLeer, huaicos) to estado.colorAlertas
    }
    val hayAlertas = estado.alertasLeidas && estado.alertasZona.isNotEmpty()
    val verRio = estado.verRio
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (chipAlertas != null) {
                AnimatedContent(targetState = chipAlertas, transitionSpec = { fundido() }, label = "chipAlertas") { (texto, nivel) ->
                    ChipZona(texto, Modifier.testTag("chip_alertas"), color = nivel?.let { tintaNivel(it, oscuro) }, maxLines = 2)
                }
            } else if (!estado.cargando) {
                ChipZona("No se pudieron leer las alertas oficiales", Modifier.testTag("chip_alertas"))
            }
            // otra estacion de tu rio, con un aviso hidrologico o en alerta: con su color, pero la zona no sube (zonaAhora.js
            // chipOtraEstacion)
            estado.otraEstacion?.let { o -> ChipZona(o.texto, Modifier.testTag("chip_otra_estacion"), color = tintaNivel(o.nivel, oscuro), maxLines = 2) }
            // el aviso hidrologico de tu rio cuando el texto habla de otra cosa: un aviso oficial nunca queda escondido
            estado.hidroTuRio?.let { h -> ChipZona(h.texto, Modifier.testTag("chip_hidro"), color = tintaNivel(h.nivel, oscuro), maxLines = 2) }
            // un rio de ANA del departamento en alerta lejos de ti, si el texto no lo dice
            estado.rioLejos?.let { l -> ChipZona(l.texto, Modifier.testTag("chip_rio_lejos"), color = tintaNivel(l.nivel, oscuro), maxLines = 2) }
            // lo que marca la red hidrometrica de SENAMHI: su color no es una alerta de SIFEC (no cambia el nivel), sin tinta
            estado.marcaSenamhi?.let { ChipZona(it, Modifier.testTag("chip_senamhi"), maxLines = 2) }
            // el aviso hidrologico de tu rio que todavia no rige: punteado y sin color, no sube ningun nivel
            estado.proximoHidro?.let { ChipProximo(it, Modifier.testTag("chip_hidro_proximo")) }
        }
        // lo que no se pudo leer de los rios y la nota del rio del medidor, las dos (la web las lista). Sin ninguna, en la copia
        // del arranque los rios pueden no estar guardados: se dice que se consultan, no se calla
        val linea = listOfNotNull(estado.avisoRios, estado.notaMedicion).joinToString(" ").takeIf { it.isNotEmpty() }
            ?: if (estado.cargando && !estado.riosLeidos) "Consultando los ríos de ANA…" else null
        linea?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("linea_rios")) }
        estado.notaRios?.let { LineaFuente(it) }
        val urlProximo = estado.urlProximoHidro?.takeIf { estado.proximoHidro != null && it.startsWith("https://") }
        if (hayAlertas || verRio != null || urlProximo != null) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (hayAlertas) EnlacePestana("Ver las alertas de ${estado.departamento}") { Haptica.toque(vista); irAlertas() }
                verRio?.let { v -> EnlacePestana(v.texto, Modifier.testTag("ver_rio_mapa")) { Haptica.toque(vista); verRioEnMapa() } }
                urlProximo?.let { url -> EnlacePestana("Ver el próximo aviso hidrológico") { Haptica.toque(vista); Intents.abrirNavegador(contexto, url) } }
            }
        }
    }
}

/** Pastilla de texto con borde acotada a `maxLines` con puntos suspensivos; el lector de pantalla recibe el texto entero. */
@Composable
private fun ChipZona(texto: String, modifier: Modifier = Modifier, color: Color? = null, maxLines: Int = 1, relleno: Color? = null) {
    Box(
        modifier = modifier
            .then(if (relleno != null) Modifier.background(relleno, Pastilla) else Modifier)
            .border(1.dp, color ?: MaterialTheme.colorScheme.outline, Pastilla)
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Text(
            texto,
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            color = color ?: MaterialTheme.colorScheme.onSurface,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * El chip del aviso hidrologico de tu rio que todavia no rige (zonaAhora.js, chip "hidro_proximo"): borde punteado, sin
 * color de nivel (no sube nada) y una ola delante; hasta dos lineas con puntos suspensivos.
 */
@Composable
private fun ChipProximo(texto: String, modifier: Modifier = Modifier) = ChipPunteado(texto, modifier, ola = true)

/**
 * Un chip que no afirma nada del nivel (zonaAhora.js `punteado`: "Este río no tiene mapa de zonas...", "El río Ichu no
 * tiene estación de medición..."): borde punteado, sin color de nivel; con `ola`, una ola delante (el del aviso que viene).
 * Hasta dos lineas con puntos suspensivos.
 */
@Composable
private fun ChipPunteado(texto: String, modifier: Modifier = Modifier, ola: Boolean = false) {
    val borde = MaterialTheme.colorScheme.outline
    Row(
        modifier = modifier
            .drawBehind {
                val w = 1.dp.toPx()
                drawRoundRect(
                    color = borde,
                    topLeft = Offset(w / 2, w / 2),
                    size = Size(size.width - w, size.height - w),
                    cornerRadius = CornerRadius((size.height - w) / 2),
                    style = Stroke(width = w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx()))),
                )
            }
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (ola) {
            Icon(IconoOla, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
        }
        Text(
            texto,
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Dos olas de trazo redondeado (la app trae solo los iconos basicos de Material, sin el de agua). */
private val IconoOla: ImageVector =
    ImageVector.Builder(name = "Ola", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            pathData = addPathNodes("M2 9c2.5-2.2 4.5-2.2 6.7 0s4.5 2.2 6.6 0 4.5-2.2 6.7 0M2 15c2.5-2.2 4.5-2.2 6.7 0s4.5 2.2 6.6 0 4.5-2.2 6.7 0"),
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        .build()

/** Enlace a otra pestana: texto sin relleno y flecha de 16 dp al final. */
@Composable
private fun EnlacePestana(texto: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    BotonEnlace(
        texto,
        modifier = modifier,
        iconoFinal = { Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null, modifier = Modifier.size(16.dp)) },
        onClick = onClick,
    )
}

/**
 * Lo medido cerca: el medidor de la estacion de ANA del rio de la zona (mientras se consulta, su esqueleto), a cuanto queda
 * el rio mas cercano (un vigilado o un rio del pais con trazo) y su zona, lo que no se pudo consultar de eso, y la
 * estacion de lluvia de SENAMHI mas cercana. No se muestra si no hay nada de eso.
 */
@Composable
private fun TarjetaMediciones(estado: EstadoInicio) {
    val m = estado.medidor
    val l = estado.lluvia
    val esqueleto = m == null && estado.medidorCargando
    if (m == null && !esqueleto && estado.distancias.isEmpty() && estado.notasDistancias.isEmpty() && l == null && estado.notaLluvia == null) return
    val oscuro = temaOscuro()
    Seccion("Medido cerca") {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (m != null) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    MedidorRioVista(m)
                    if (m.atrasada) LineaFuente("Hace más de 3 h: ANA publica por horas y a veces con atraso.")
                }
            } else if (esqueleto) {
                // la copia del arranque sin caudal_actual: el medidor espera su lectura (nunca "sin medición reciente")
                Column(
                    Modifier.fillMaxWidth().testTag("medidor_cargando").semantics(mergeDescendants = true) {
                        contentDescription = "Consultando la medición del río"
                    },
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Marcador(0.5f, 14.dp)
                    Marcador(1f, 12.dp)
                    Marcador(0.7f, 12.dp)
                }
            }
            if (estado.distancias.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // dentro de la zona sin peligro: relleno neutro (la web: bg-foreground/[0.06]), nunca verde
                        val neutro = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
                        estado.distancias.forEach { c ->
                            if (c.punteado) {
                                ChipPunteado(c.texto)
                            } else {
                                ChipZona(
                                    c.texto, color = c.nivel?.let { tintaNivel(it, oscuro) }, maxLines = 2,
                                    relleno = if (c.dentro && c.nivel == null) neutro else null,
                                )
                            }
                        }
                    }
                    estado.origenDistancias?.let { LineaFuente(it) }
                }
            }
            // lo que no se pudo consultar de la distancia o de la zona (las notas de la web bajo sus chips)
            estado.notasDistancias.forEach { LineaFuente(it) }
            if (l != null) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Lluvia medida", style = MaterialTheme.typography.labelLarge)
                    Text(l.texto, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"))
                    l.referencia?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    l.cuando?.let { LineaFuente(it) }
                }
            }
            estado.notaLluvia?.let { LineaFuente(it) }
        }
    }
}

@Composable
private fun ContextoNino(estado: EstadoInicio) {
    Seccion("El Niño ahora") {
        val e = estado.enfen
        when {
            e != null -> Column {
                Text(e.estado ?: "Sin estado", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Comunicado oficial ${e.numero}-${e.anio}${if (e.extraordinario) " (extraordinario)" else ""} del ENFEN, ${Tiempo.fechaLarga(e.fecha)}." +
                        (e.proximo?.let { " Próximo: ${Tiempo.fechaLarga(it)}." } ?: ""),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                )
                estado.notaNino?.let {
                    Spacer(Modifier.height(4.dp))
                    LineaFuente(it)
                }
            }
            estado.errorApi != null -> Text(estado.errorApi, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            estado.cargando && !estado.ninoLeido -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Marcador(0.6f, 16.dp)
                Marcador(0.9f, 12.dp)
            }
            else -> Text("Sin contexto El Niño por ahora.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Pronostico de SENAMHI de la localidad mas cercana: cuando se emitio, si SENAMHI no publica uno nuevo hace dias y que
 * dias faltan. Sin leerlo todavia, esqueleto; si la consulta fallo, se dice (no es lo mismo que no tener pronostico).
 */
@Composable
private fun PronosticoTresDias(estado: EstadoInicio) {
    Seccion(if (estado.localidad != null) "Pronóstico de SENAMHI en ${estado.localidad}" else "Pronóstico de SENAMHI") {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                estado.pronostico.isNotEmpty() -> {
                    estado.pronosticoEmitido?.let { LineaFuente(it, Modifier.testTag("pronostico_emitido")) }
                    estado.pronosticoAtraso?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        estado.pronostico.forEach { f ->
                            Column(Modifier.weight(1f)) {
                                Text(Tiempo.etiquetaDia(f.fecha ?: ""), style = MaterialTheme.typography.labelLarge)
                                Text(Pronostico.resumenDia(f), style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    Pronostico.temperaturas(f),
                                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    estado.pronosticoFalta?.let { LineaFuente(it) }
                }
                estado.errorPronostico != null -> Text(estado.errorPronostico, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                estado.cargando && !estado.pronosticoLeido -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(3) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Marcador(0.6f, 12.dp)
                            Marcador(1f, 12.dp)
                            Marcador(0.8f, 12.dp)
                        }
                    }
                }
                else -> {
                    Text(ArmadoInicio.sinPronostico(estado.pronosticoAtraso), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    estado.pronosticoAtraso?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
            estado.notaPronostico?.let { LineaFuente(it) }
        }
    }
}

@Composable
private fun TarjetaComunidad(irReportar: () -> Unit) {
    val vista = LocalView.current
    val fuente = remember { MutableInteractionSource() }
    Seccion("Comunidad") {
        Text("¿Ves una inundación, un huayco, una vía bloqueada o un atasco? Repórtalo desde donde estás: dura 12 horas y la comunidad lo vota.", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(8.dp))
        Button(onClick = { Haptica.toque(vista); irReportar() }, interactionSource = fuente, modifier = Modifier.presionable(fuente)) {
            Icon(Icons.Outlined.Create, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Reportar")
        }
    }
}

@Composable
private fun Fuentes(estado: EstadoInicio) {
    if (estado.fuentes.isEmpty() && estado.avisos.isEmpty() && estado.anaTelefono == null && estado.notaComunidad == null) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Fuentes y hora", style = MaterialTheme.typography.labelLarge)
        estado.fuentes.forEach { LineaFuente("${it.nombre}: ${it.hora}") }
        // los caudales de ANA que leyo el telefono (el servidor no los recibe): de donde salen los rios de arriba
        estado.anaTelefono?.let { LineaFuente(it, Modifier.testTag("fuente_ana_telefono")) }
        // y los que SIFEC recibe desde telefonos con la app: de donde llegan
        estado.notaComunidad?.let { LineaFuente(it, Modifier.testTag("fuente_ana_comunidad")) }
        estado.avisos.forEach { LineaFuente(it) }
    }
}

/** Sin datos y sin copia guardada, la tarjeta de la zona no se puede leer: "No se pudo cargar", el motivo y "Reintentar". */
@Composable
private fun TarjetaError(error: String, onReintentar: () -> Unit) {
    val vista = LocalView.current
    Seccion("Tu zona ahora") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("No se pudo cargar", style = MaterialTheme.typography.titleMedium)
            Text(error, style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = { Haptica.toque(vista); onReintentar() }) { Text("Reintentar") }
        }
    }
}

/* ---------- Mientras llega el primer dato (sin copia guardada) ---------- */

private val Pastilla = RoundedCornerShape(999.dp)

/**
 * Silueta quieta de una linea de texto que todavia no llego: sin brillo que recorra la pantalla (en una pantalla de
 * datos nada se mueve en bucle); lo que se esta haciendo lo dice el texto de la tarjeta.
 */
@Composable
private fun Marcador(anchoFraccion: Float, alto: Dp, modifier: Modifier = Modifier, forma: Shape = RoundedCornerShape(alto / 2)) {
    Box(modifier.fillMaxWidth(anchoFraccion).height(alto).background(MaterialTheme.colorScheme.surfaceContainerHigh, forma))
}

/** La tarjeta de la zona mientras se consulta por primera vez: dice que se esta consultando (nunca parece calma). */
@Composable
private fun ZonaCargando(departamento: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = bordeTarjeta(),
    ) {
        Column(Modifier.padding(16.dp).testTag("zona_cargando"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Tu zona ahora", style = MaterialTheme.typography.titleMedium)
            Text(
                "Consultando las alertas y los ríos de $departamento…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Marcador(1f, 20.dp)
            Marcador(0.75f, 20.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Marcador(1f, 28.dp, Modifier.width(140.dp), Pastilla)
                Marcador(1f, 28.dp, Modifier.width(120.dp), Pastilla)
            }
        }
    }
}

/**
 * Tinta de texto de un nivel: la de Nivel (para fondo claro) en el tema claro; en el oscuro, una version clara del
 * mismo tono (el relleno del disco no llega a 4,5:1 sobre el fondo oscuro: el rojo da 3,6:1). Solo texto y bordes:
 * los rellenos del semaforo no cambian.
 */
internal fun tintaNivel(n: Nivel, oscuro: Boolean): Color = if (!oscuro) Color(n.tinta) else Color(
    when (n) {
        Nivel.EMERGENCIA -> 0xFFF87171
        Nivel.ALERTA -> 0xFFFB923C
        Nivel.AVISO -> 0xFFFACC15
        Nivel.NORMAL -> 0xFF4ADE80
        Nivel.SIN_DATO -> 0xFF9CA3AF
    },
)
