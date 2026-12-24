package pe.simpac.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import pe.simpac.app.BuildConfig
import pe.simpac.app.dominio.Departamentos

// El DataStore conserva el nombre "simpac_ajustes": renombrarlo perderia el departamento elegido y los ajustes de quien ya usa la app.
private val Context.almacenAjustes: DataStore<Preferences> by preferencesDataStore(name = "simpac_ajustes")

// Lo que es de este telefono y no de la persona (el departamento donde lo ubico el GPS): fuera de la copia de
// seguridad (res/xml/backup_rules.xml y data_extraction_rules.xml), asi un telefono nuevo no hereda la ubicacion del viejo.
private val Context.almacenDispositivo: DataStore<Preferences> by preferencesDataStore(name = "simpac_dispositivo")

/** Un DataStore que no se puede leer (archivo dañado) da los valores de fabrica en vez de romper a quien lo sigue. */
private fun Flow<Preferences>.oVacio(): Flow<Preferences> = catch { if (it is IOException) emit(emptyPreferences()) else throw it }

/** Lo que la persona configura: departamento, notificaciones, GPS y capas del mapa. Las direcciones de la API y la web son fijas (del build). */
data class AjustesApp(
    val departamento: String = Departamentos.POR_DEFECTO.nombre,
    val usarGps: Boolean = false,              // la persona acepto usar su ubicacion para la zona
    val gpsExplicado: Boolean = false,         // ya vio la pantalla que explica el permiso
    val apiUrl: String = Ajustes.API_POR_DEFECTO,   // fija: no se puede cambiar desde la app
    val webUrl: String = Ajustes.WEB_POR_DEFECTO,   // fija: a donde vuelven los enlaces de confirmacion de cuenta
    val notificaciones: Boolean = false,       // interruptor de push por zona
    val temaZonaSuscrito: String? = null,      // ultimo tema zona_<slug> suscrito en FCM
    val capasMapa: Set<String> = Ajustes.CAPAS_POR_DEFECTO,   // interruptores de la pestana Mapa
    val departamentoGps: String? = null,       // departamento donde el GPS ubico el telefono (Inicio lo guarda); null si no se sabe
    val avisosPais: Boolean = false,           // tambien las alertas y emergencias de todo el pais (tema "pais"); por defecto no
    /**
     * Ya se quito una vez el tema "pais" (y el de la zona) con las notificaciones apagadas y sin tema guardado: una
     * version anterior suscribia "pais" a toda instalacion y sin tema guardado no se sabia que quitar (TemasPush.plan).
     */
    val paisLimpiado: Boolean = false,
    /** Mandarle a SIFEC el reporte de caudales de ANA que lee este telefono (data/RelevoAna.kt); encendido por defecto. */
    val compartirAna: Boolean = true,
) {
    /**
     * La zona que sigue todo lo que es "mi zona": el departamento del GPS si la persona eligio "Usar mi ubicacion" y
     * ya se sabe donde esta; si no, el elegido a mano (o el de fabrica). La usan el tema de FCM (push/SuscripcionPush),
     * "Mi zona" de Alertas y la etiqueta de Cuenta.
     */
    val zonaEfectiva: String get() = if (usarGps && departamentoGps != null) departamentoGps else departamento

    /** La zona efectiva sale del GPS ("Piura (tu ubicación)"). */
    val zonaPorGps: Boolean get() = usarGps && departamentoGps != null

    /** Lo que Inicio sigue de Ajustes para recargar: la zona y si ya decidio sobre el GPS (deja la pantalla que lo explica). */
    val zonaYDecision: Triple<String, Boolean, Boolean> get() = Triple(departamento, usarGps, gpsExplicado)

    /**
     * Elegir `departamento` a mano (guardarZona) no cambiaria la zona: ya es esa y sin GPS. Ni `Ajustes.zona` ni
     * [zonaYDecision] cambian (los siguen con distinctUntilChanged; `Ajustes.flujo` puede volver a emitir el mismo
     * valor), asi que nadie recarga solo: InicioViewModel, que la usa, pide la recarga. Desde Cuenta elegir la
     * misma zona no recarga nada (no hace falta).
     */
    fun yaEsLaZona(departamento: String): Boolean = this.departamento == departamento && !usarGps

    /** Repetir la decision del GPS ya guardada (guardarDecisionGps): tampoco cambia [zonaYDecision], e Inicio pide la recarga. */
    fun yaDecidioGps(usar: Boolean): Boolean = gpsExplicado && usarGps == usar
}

/**
 * La zona que eligio la persona: un departamento a mano o "Usar mi ubicacion" (`usarGps`; el departamento
 * guardado queda de respaldo). La siguen desde Ajustes "A donde acudir", Comunidad y el Mapa (`Ajustes.zona`),
 * Inicio (`Ajustes.flujo`, junto con `gpsExplicado`) y Alertas (`Ajustes.flujo`, solo el departamento: re-filtra
 * "Mi zona" sin volver a pedir nada).
 */
data class ZonaElegida(val departamento: String, val usarGps: Boolean)

/** Ajustes en DataStore (Preferences). No guarda ningun secreto: para eso esta AlmacenSeguro. */
class Ajustes(private val contexto: Context) {
    companion object {
        // Direcciones de fabrica: vienen de las propiedades de Gradle simpac.apiUrl / simpac.webUrl
        // (app/build.gradle.kts). En debug sin propiedades son las del emulador (10.0.2.2 es la PC donde
        // corre Docker: API :8000, web nginx :8080); en release son obligatorias y por https.
        val API_POR_DEFECTO: String = BuildConfig.API_URL
        val WEB_POR_DEFECTO: String = BuildConfig.WEB_URL

        private val DEPARTAMENTO = stringPreferencesKey("departamento")
        private val USAR_GPS = booleanPreferencesKey("usar_gps")
        private val GPS_EXPLICADO = booleanPreferencesKey("gps_explicado")
        private val NOTIFICACIONES = booleanPreferencesKey("notificaciones")
        private val TEMA_ZONA = stringPreferencesKey("tema_zona")
        private val CAPAS_MAPA = stringPreferencesKey("capas_mapa")
        private val AVISOS_PAIS = booleanPreferencesKey("avisos_pais")
        private val PAIS_LIMPIADO = booleanPreferencesKey("pais_limpiado")
        private val COMPARTIR_ANA = booleanPreferencesKey("compartir_ana")
        private val DEPARTAMENTO_GPS = stringPreferencesKey("departamento_gps")   // en simpac_dispositivo

        /** Capas encendidas al abrir el mapa por primera vez (igual que la web): avisos, zonas y rios. */
        val CAPAS_POR_DEFECTO: Set<String> = setOf("avisos", "zonas", "rios")
    }

    val flujo: Flow<AjustesApp> = combine(contexto.almacenAjustes.data.oVacio(), contexto.almacenDispositivo.data.oVacio()) { p, d ->
        AjustesApp(
            departamento = p[DEPARTAMENTO] ?: Departamentos.POR_DEFECTO.nombre,
            usarGps = p[USAR_GPS] ?: false,
            gpsExplicado = p[GPS_EXPLICADO] ?: false,
            apiUrl = API_POR_DEFECTO,
            webUrl = WEB_POR_DEFECTO,
            notificaciones = p[NOTIFICACIONES] ?: false,
            temaZonaSuscrito = p[TEMA_ZONA],
            capasMapa = p[CAPAS_MAPA]?.let { t -> t.split(",").map { it.trim() }.filter { it.isNotBlank() }.toSet() } ?: CAPAS_POR_DEFECTO,
            departamentoGps = d[DEPARTAMENTO_GPS],
            avisosPais = p[AVISOS_PAIS] ?: false,
            paisLimpiado = p[PAIS_LIMPIADO] ?: false,
            compartirAna = p[COMPARTIR_ANA] ?: true,
        )
    }

    suspend fun actual(): AjustesApp = flujo.first()

    /** La zona elegida; emite solo cuando cambia (el resto de los ajustes, como las capas del mapa, no cuenta). */
    val zona: Flow<ZonaElegida> = flujo.map { ZonaElegida(it.departamento, it.usarGps) }.distinctUntilChanged()

    /** AjustesApp.zonaEfectiva; emite solo cuando cambia ("Mi zona" de Alertas, el tema de FCM, la etiqueta de Cuenta). */
    val zonaEfectiva: Flow<String> = flujo.map { it.zonaEfectiva }.distinctUntilChanged()

    /**
     * Un departamento elegido a mano (Inicio "cambiar" o Cuenta > Ajustes): apaga "Usar mi ubicacion" en la
     * misma escritura. Con dos escrituras, quien sigue la zona veia un paso intermedio ("Lima con GPS") y el
     * Mapa empezaba una carga por GPS que la segunda escritura cancelaba a medias.
     */
    suspend fun guardarZona(departamento: String) {
        contexto.almacenAjustes.edit {
            it[DEPARTAMENTO] = departamento
            it[USAR_GPS] = false
        }
        guardarDepartamentoGps(null)   // sin "Usar mi ubicacion" no se guarda donde esta el telefono
    }

    /** La decision de la pantalla que explica el GPS ("Usar mi ubicacion" o "Elegir mi departamento"), en una sola escritura. */
    suspend fun guardarDecisionGps(usar: Boolean) {
        contexto.almacenAjustes.edit {
            it[GPS_EXPLICADO] = true
            it[USAR_GPS] = usar
        }
        if (!usar) guardarDepartamentoGps(null)
    }

    /**
     * El departamento donde el GPS ubico el telefono (Inicio, al resolver la ubicacion), con su nombre canonico
     * ("Lima Metropolitana" -> "Lima"); null lo borra. Solo cuenta con "Usar mi ubicacion" (AjustesApp.zonaEfectiva).
     * No escribe si no cambia: el DataStore volveria a emitir y la suscripcion se revisaria por nada.
     */
    suspend fun guardarDepartamentoGps(nombre: String?) {
        val valor = nombre?.let { Departamentos.canonico(it) ?: it.trim().takeIf { t -> t.isNotEmpty() } }
        contexto.almacenDispositivo.edit {
            if (it[DEPARTAMENTO_GPS] == valor) return@edit
            if (valor == null) it.remove(DEPARTAMENTO_GPS) else it[DEPARTAMENTO_GPS] = valor
        }
    }

    /** Recibir tambien las alertas y emergencias de todo el pais (tema "pais"). La suscripcion la ajusta SifecApp al cambiar. */
    suspend fun guardarAvisosPais(valor: Boolean) = contexto.almacenAjustes.edit { it[AVISOS_PAIS] = valor }
    suspend fun guardarNotificaciones(valor: Boolean) = contexto.almacenAjustes.edit { it[NOTIFICACIONES] = valor }
    /** FCM confirmo (o encolo) la baja del tema "pais": la limpieza de una sola vez ya no hace falta (TemasPush.plan). */
    suspend fun guardarPaisLimpiado() = contexto.almacenAjustes.edit { if (it[PAIS_LIMPIADO] != true) it[PAIS_LIMPIADO] = true }
    suspend fun guardarTemaZona(tema: String?) = contexto.almacenAjustes.edit {
        if (tema == null) it.remove(TEMA_ZONA) else it[TEMA_ZONA] = tema
    }
    /** "Compartir los caudales de ANA que lee tu teléfono" (Cuenta): apagado, la app los sigue leyendo solo para su pantalla. */
    suspend fun guardarCompartirAna(valor: Boolean) = contexto.almacenAjustes.edit { it[COMPARTIR_ANA] = valor }
    /** Se guarda siempre como texto (aunque sea vacio): asi "todas apagadas" no vuelve a las de fabrica. */
    suspend fun guardarCapasMapa(capas: Set<String>) = contexto.almacenAjustes.edit { it[CAPAS_MAPA] = capas.joinToString(",") }
}
