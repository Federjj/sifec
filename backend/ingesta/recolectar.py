"""
Recolección: una pasada por todas las fuentes. De la BD solo lee, antes de salir a la red, el
inventario de SENAMHI ya guardado (guardadas(), una consulta corta en su propia conexión); lo que se
bajó lo escribe guardar().

El inventario de SENAMHI (una página de www.senamhi.gob.pe por departamento) casi no cambia: el
21-12-2026 las 24 páginas traían 991 estaciones, todas guardadas menos una, y ninguna en dos páginas.
Por eso no se baja entero en cada corrida (por_pedir): solo los departamentos de SIMPAC_LLUVIA_DEPTS (sus
automáticas son las series que se piden después), los que no tienen nada guardado y el del turno (uno
por hora: los 24 en un día). La serie de una estación guardada se pide sin cod_old (la tabla no lo
tiene): ninguna de las 226 automáticas de tipo M del país lo usa y, con o sin él, SENAMHI devolvió la
misma serie de las 18 de Cajamarca (21-12-2026).
  - Una página que no responde (senamhi.sin_respuesta) no es falla si el departamento ya tiene
    estaciones guardadas: se sigue con ellas y queda una sola nota en avisos, no una por departamento.
  - Si no respondió ninguna, SENAMHI no responde (desde Railway no deja ni conectar): tampoco se piden
    las series, que fallarían igual, y quedan como falla 'senamhi:series:N/N'.
  - Una página que responde con otra forma (sin el array, vacía teniendo estaciones guardadas, o con
    más estaciones guardadas en otros departamentos que en el suyo: con un slug que no reconoce,
    SENAMHI devuelve las del país entero) es falla 'senamhi:inventario:<dp>', con el motivo en avisos;
    también se sigue con lo guardado. Sin nada guardado, cualquier falla de su página lo es.
  - Si el inventario guardado no se puede leer, se piden los 24 departamentos, como antes.
El latido dice en 'estaciones' cuántas estaciones del inventario se actualizaron en la corrida.

Las descargas son I/O, por eso van en paralelo (ThreadPoolExecutor). Cada fuente se protege por
separado: si una se cae, la pasada sigue y queda anotado en Pasada.fallas, para que guardar() no borre
como "resuelto" lo que en realidad no se pudo volver a consultar.

ANA cuenta como respondida solo si alguna de las fechas pedidas trae el reporte completo
(MIN_ESTACIONES_ANA estaciones con dato o más) y el pedido de hoy no falló. Si todas fallan o vienen
vacías o casi vacías, o falla el de hoy, la pasada no usa nada de ANA (Pasada.caudales = None, como
con ANA caída) y la falla queda como 'ana:<fecha>' (no respondió) o 'ana:<fecha>:vacio' (respondió
casi sin estaciones; solo si ninguna fecha vino completa): una respuesta vacía no es "todos los
ríos normales". Con el de hoy caído, cada estación se evaluaría con su lectura de ayer y la alerta
que hoy levantó su lectura de hoy se borraría sin reemplazo. El de hoy vacío o casi vacío con el
de ayer completo es lo de cada madrugada (para una fecha sin lecturas ANA responde una lista vacía,
visto el 18-12-2026) y no es falla; si pasa de día, guardar.py no deja que la lectura de ayer
reemplace la alerta de una estación que hoy ya midió. Un bloqueo (403, una página HTML, la conexión
cortada) sale del conector como excepción: cuenta como 'error', nunca como 'vacio'. Si la excepción trae
un atributo `sufijo` (el relevo comunitario: 'sin_consenso', los teléfonos mandaron el reporte pero no
se confirmó), la falla es 'ana:<fecha>:<sufijo>'.

La misma regla sirve a la tarea 'ana' (relevo_ana.py), que pide solo ANA con recolectar_ana(), y a la
tarea 'ana_comunidad' (relevo_comunidad.py), que arma la pasada con recolectar_ana_comunidad() desde los
reportes que confirmaron los teléfonos con la app SIFEC: _caudal recibe esa fuente en lugar del pedido a
ANA, con la misma unión de ayer y hoy y la misma regla de "respondió". Si el latido 'ana' del relevo de
la PC del Perú está fresco (relevo_ana.vigente; el del comunitario no cuenta), recolectar(relevo=...) no
consulta a ANA: la pasada deja caudales en None (las alertas de ríos son del relevo) y anota el relevo en
Pasada.ana_relevo.
"""
from __future__ import annotations

import logging
import math
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field
from datetime import date, datetime, timedelta

from backend import alerts
from backend.config import ajustes
from backend.connectors import ana, igp, noaa, senamhi
from backend.db import conectar
from backend.ingesta.departamentos import DEPARTAMENTOS, nombre_departamento

log = logging.getLogger(__name__)

HILOS = 8   # descargas simultáneas (no golpear de más a SENAMHI)
# Estaciones con dato que trae un reporte completo de ANA (~140 de día). El de hoy pasada la
# medianoche viene casi vacío y es normal (lo cubre el de ayer); si ninguna fecha llega a esto,
# ANA no respondió de verdad.
MIN_ESTACIONES_ANA = 50
MESES_SERIE_IGP = 36   # meses del ICEN.txt que van a icen_serie (el gráfico muestra ~24)
MAX_ICEN = 10.0        # |ICEN| mayor que esto es una fila dañada (el récord ronda +4)
# El inventario que ya escribió guardar.SQL_ESTACION: ~1000 filas, se lee entero.
SQL_GUARDADAS = ("select cod, nombre, tipo, categoria, estado, departamento, lat, lon from estacion "
                 "where fuente = 'SENAMHI'")


@dataclass
class Pasada:
    """Todo lo que se bajó en una corrida, listo para guardar."""
    estaciones: list[tuple[str, senamhi.Estacion]] = field(default_factory=list)   # (departamento, estación)
    lluvia: list[tuple] = field(default_factory=list)          # filas de lectura_lluvia
    # (fecha, lectura); None = ANA no respondió: casi vacío en todas las fechas o falló el pedido de hoy
    caudales: list[tuple[date, ana.EstacionCaudal]] | None = None
    caudal_ok: list[str] = field(default_factory=list)         # referencias de alerta re-evaluadas
    alertas_caudal: list[dict] = field(default_factory=list)
    # cómo vino cada fecha pedida a ANA: {'AAAA-MM-DD': 'completo' | 'vacio' | 'error'} ({} si no se pidió)
    ana_fechas: dict[str, str] = field(default_factory=dict)
    # latido fresco del relevo de ANA, {'relevo': escritor, 'ts': ISO}: esta pasada no consultó a ANA
    ana_relevo: dict | None = None
    # último mes del IGP (nunca posterior al mes anterior al actual) y los MESES_SERIE_IGP
    # hasta él, en orden; su categoría la calcula SIFEC (igp.categoria)
    icen: igp.PuntoICEN | None = None
    icen_serie: list[igp.PuntoICEN] = field(default_factory=list)
    roni: noaa.PuntoRONI | None = None
    fallas: list[str] = field(default_factory=list)
    avisos: list[str] = field(default_factory=list)            # datos raros que se descartaron


@dataclass
class Guardadas:
    """El inventario de SENAMHI que ya está en la BD: estaciones por departamento y el de cada código."""
    por_dp: dict[str, list[senamhi.Estacion]] = field(default_factory=dict)   # slug -> estaciones
    dp_de: dict[str, str] = field(default_factory=dict)                       # cod -> slug

    def de(self, dp: str) -> list[senamhi.Estacion]:
        return self.por_dp.get(dp, [])


def guardadas() -> Guardadas:
    """
    El inventario guardado (tabla estacion), en su propia conexión. Las estaciones cuyo departamento no
    está en DEPARTAMENTOS no cuentan.
    """
    slug_de = {nombre: dp for dp, nombre in DEPARTAMENTOS.items()}
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_GUARDADAS)
        filas = cur.fetchall()
    g = Guardadas()
    for cod, nombre, tipo, categoria, estado, departamento, lat, lon in filas:
        dp = slug_de.get(departamento)
        if dp is None:
            continue
        g.dp_de[cod] = dp
        g.por_dp.setdefault(dp, []).append(senamhi.Estacion(
            cod=cod, nombre=nombre, lat=lat, lon=lon, tipo=tipo or "", categoria=categoria or "",
            estado=estado or ""))
    return g


def turno(ahora: datetime | None = None) -> str:
    """
    El departamento que actualiza su inventario en esta corrida aunque no le toque por otra razón: uno
    por hora de Lima, los 24 en un día; al día siguiente, a cada uno le toca una hora antes (si SENAMHI
    falla siempre a la misma hora, no es siempre el mismo el que se queda sin actualizar).
    """
    t = (ahora or datetime.now(senamhi.HORA_PERU)).astimezone(senamhi.HORA_PERU)
    slugs = list(DEPARTAMENTOS)
    return slugs[(t.toordinal() + t.hour) % len(slugs)]


def por_pedir(g: Guardadas | None, ahora: datetime | None = None) -> list[str]:
    """
    Departamentos cuyo inventario se pide en esta corrida, en el orden de DEPARTAMENTOS: los de
    SIMPAC_LLUVIA_DEPTS, los que no tienen nada guardado y el del turno. Sin lo guardado (None), los 24.
    """
    if g is None:
        return list(DEPARTAMENTOS)
    lluvia, toca = set(ajustes().lluvia_deptos), turno(ahora)
    return [dp for dp in DEPARTAMENTOS if dp == toca or dp in lluvia or not g.de(dp)]


def _forma_rara(dp: str, filas: list[senamhi.Estacion], g: Guardadas | None) -> str | None:
    """Por qué no se usa la página de `dp` que sí respondió, comparada con lo guardado (None: se usa)."""
    if g is None:
        return None
    if not filas:
        return "vino vacía" if g.de(dp) else None
    ajenas = sum(1 for e in filas if g.dp_de.get(e.cod, dp) != dp)
    propias = sum(1 for e in filas if g.dp_de.get(e.cod) == dp)
    if ajenas > propias:
        return f"trae {ajenas} estaciones guardadas en otros departamentos y {propias} del suyo"
    return None


def _motivo(e: Exception) -> str:
    return f"{type(e).__name__}: {e}"[:150]


def _inventario(pasada: Pasada, g: Guardadas | None) -> tuple[dict[str, list[senamhi.Estacion]], bool]:
    """
    Baja el inventario de por_pedir(g) y deja en pasada.estaciones lo que guardar() escribe. Devuelve
    ({departamento: estaciones de su página} de las páginas que se usan, si SENAMHI respondió alguna).
    Las reglas, en el docstring del módulo.
    """
    def bajar(dp):
        try:
            return dp, senamhi.inventario_estaciones(dp), None
        except Exception as e:   # un departamento caído no frena a los demás
            log.warning("SENAMHI inventario %s: %s", dp, _motivo(e))
            return dp, None, e

    pedidos = por_pedir(g)
    frescas: dict[str, list[senamhi.Estacion]] = {}
    callados: list[str] = []                  # no respondieron y siguen con lo guardado
    sin_respuesta: list[Exception] = []
    vistos: set[str] = set()
    with ThreadPoolExecutor(max_workers=HILOS) as ex:
        for dp, filas, error in ex.map(bajar, pedidos):
            guardadas_dp = len(g.de(dp)) if g is not None else 0
            if error is not None and senamhi.sin_respuesta(error):
                sin_respuesta.append(error)
                if guardadas_dp:
                    callados.append(dp)
                else:
                    pasada.fallas.append(f"senamhi:inventario:{dp}")
                continue
            # respondió: un error que no es de red (403, una página sin el array) o una forma rara
            rara = _motivo(error) if error is not None else _forma_rara(dp, filas, g)
            if rara:
                if error is None:
                    log.warning("SENAMHI inventario %s: %s", dp, rara)
                pasada.fallas.append(f"senamhi:inventario:{dp}")
                pasada.avisos.append(f"senamhi inventario {dp}: {rara}"
                                     + (f"; se usan sus estaciones guardadas ({guardadas_dp})" if guardadas_dp else ""))
                continue
            frescas[dp] = filas
            for e in filas:
                if e.cod not in vistos:
                    vistos.add(e.cod)
                    pasada.estaciones.append((dp, e))
    responde = len(sin_respuesta) < len(pedidos) or not pedidos
    if not responde:
        log.warning("SENAMHI no responde (%d páginas del inventario): se sigue con el inventario guardado "
                    "y no se piden las series", len(pedidos))
        pasada.avisos.append(f"senamhi: {senamhi.SERVIDOR} no responde ({_motivo(sin_respuesta[0])}): el "
                             "inventario sigue con las estaciones guardadas y las series de lluvia no se piden")
    elif callados:
        pasada.avisos.append(f"senamhi: no respondió el inventario de {', '.join(callados)} "
                             f"({_motivo(sin_respuesta[0])}); siguen sus estaciones guardadas")
    return frescas, responde


def filas_lluvia(cod: str, serie: senamhi.SerieHoraria) -> list[tuple]:
    """(cod, ts, medido_en, precip_mm, temp_c) por hora. Si a la estación le falta una
    de las dos series (p. ej. no mide temperatura), ese valor va en None: zip() a
    secas cortaría a la lista más corta y se perdería toda la lluvia."""
    def en(lista, i):
        return lista[i] if i < len(lista) else None
    filas = [(cod, ts, senamhi.parse_ts(ts), en(serie.precip_mm, i), en(serie.temp_c, i))
             for i, ts in enumerate(serie.timestamps)]
    # Sin hora no hay dato: una fila con medido_en nulo no la ve nadie (la web y las alertas
    # filtran por medido_en) y su clave sin año chocaría con la del año siguiente.
    return [f for f in filas if f[2] is not None]


def _lluvia(pasada: Pasada, frescas: dict[str, list[senamhi.Estacion]], g: Guardadas | None,
            responde: bool = True) -> None:
    """
    Series horarias de las automáticas de tipo M de SIMPAC_LLUVIA_DEPTS: las de la página recién bajada
    o, si no se pudo usar, las guardadas. Si SENAMHI no respondió el inventario (responde=False) no se
    piden: fallarían igual y, con SENAMHI colgado, cada tanda de HILOS costaría hasta ~40 s.
    """
    autos: list[tuple[str, senamhi.Estacion]] = []
    vistos: set[str] = set()
    for dp in ajustes().lluvia_deptos:
        lista = frescas[dp] if dp in frescas else (g.de(dp) if g is not None else [])
        for e in lista:
            if e.es_automatica and e.tipo == "M" and e.cod not in vistos:
                vistos.add(e.cod)
                autos.append((dp, e))
    if not responde:
        if autos:
            pasada.fallas.append(f"senamhi:series:{len(autos)}/{len(autos)}")
        return

    def bajar(item):
        dp, e = item
        try:
            return dp, e, senamhi.datos_horarios(e)
        except Exception as ex:
            log.warning("SENAMHI serie %s (%s): %s", e.cod, e.nombre, ex)
            return dp, e, None

    fallidas = 0
    con_formato_raro = 0
    with ThreadPoolExecutor(max_workers=HILOS) as ex:
        for _, e, serie in ex.map(bajar, autos):
            if serie is None:
                fallidas += 1
                continue
            if serie.sin_formato:
                con_formato_raro += 1
                log.warning("SENAMHI serie %s (%s): %d horas en un formato que no se entiende",
                            e.cod, e.nombre, serie.sin_formato)
            # solo la serie: las alertas de lluvia las escribe la tarea lluvia_nacional
            pasada.lluvia += filas_lluvia(e.cod, serie)
    if fallidas:
        pasada.fallas.append(f"senamhi:series:{fallidas}/{len(autos)}")
    if con_formato_raro:
        # SENAMHI ya cambió una vez el formato de las horas (19-11-2026) y la lluvia se guardó
        # sin fecha durante un mes sin que nadie se enterara: que quede como falla visible.
        pasada.fallas.append(f"senamhi:series_formato:{con_formato_raro}/{len(autos)}")


def _caudal(pasada: Pasada, reporte=None) -> None:
    # El reporte de ANA de un día trae solo las estaciones que YA midieron ese día: de
    # madrugada viene casi vacío y hay estaciones que miden una vez al día. Por eso se
    # piden ayer y hoy y se queda la última lectura de cada estación. "Hoy" es el de
    # Perú: el contenedor corre en UTC y desde las 19:00 de Lima ya sería mañana.
    # `reporte(fecha)`: la fuente de cada fecha (lista de EstacionCaudal; una excepción es una
    # fecha que no respondió). Por defecto, el pedido a ANA (se busca al llamar: las pruebas lo
    # reemplazan); el relevo comunitario pasa sus reportes confirmados (recolectar_ana_comunidad).
    reporte = ana.reporte_caudal if reporte is None else reporte
    hoy = datetime.now(senamhi.HORA_PERU).date()
    ultimas: dict[tuple[str, str], tuple[date, ana.EstacionCaudal]] = {}
    estado: dict[date, str] = {}   # por fecha: 'completo', 'vacio' (pocas estaciones con dato) o 'error'
    sufijos: dict[date, str] = {}  # el `sufijo` de la excepción de una fecha con 'error', si trae uno
    for fecha in (hoy - timedelta(days=1), hoy):
        try:
            filas = reporte(fecha)
        except Exception as e:
            log.warning("ANA caudales %s: %s", fecha, e)
            estado[fecha] = "error"
            if isinstance(getattr(e, "sufijo", None), str) and e.sufijo:
                sufijos[fecha] = e.sufijo
            # el motivo (timeout, 403, no es JSON...) también va al latido: sin él no se sabe qué pasó
            pasada.avisos.append(f"ana {fecha.isoformat()}: {type(e).__name__}: {e}"[:200])
            continue
        con_dato = sum(1 for c in filas if c.valor is not None)
        estado[fecha] = "completo" if con_dato >= MIN_ESTACIONES_ANA else "vacio"
        if estado[fecha] == "vacio":
            log.info("ANA caudales %s: %d estaciones con dato (un reporte completo trae %d o más)",
                     fecha, con_dato, MIN_ESTACIONES_ANA)
        for c in filas:
            c.departamento = nombre_departamento(c.departamento) or ""
            clave = (c.estacion, c.rio)
            if c.valor is not None or clave not in ultimas:   # una fila sin dato no pisa una con dato
                ultimas[clave] = (fecha, c)
    pasada.ana_fechas = {f.isoformat(): e for f, e in estado.items()}
    completo = "completo" in estado.values()
    # Con el de hoy caído no alcanza el de ayer: las estaciones que hoy ya midieron se evaluarían
    # con su lectura de ayer (ver el docstring).
    respondio = completo and estado.get(hoy) != "error"
    for fecha, e in estado.items():
        if e == "error":
            pasada.fallas.append(f"ana:{fecha.isoformat()}" + (f":{sufijos[fecha]}" if fecha in sufijos else ""))
        elif e == "vacio" and not completo:
            pasada.fallas.append(f"ana:{fecha.isoformat()}:vacio")
    if not respondio:
        # Nada de ANA en esta pasada: ni lecturas ni cambios en sus alertas (guardar.py las deja
        # como están; la vista alerta_actual las deja de mostrar 7 h después de escritas).
        log.warning("ANA sin reporte completo o sin el de hoy (%s): no se usa en esta pasada",
                    ", ".join(f"{f}: {e}" for f, e in estado.items()))
        return
    pasada.caudales = list(ultimas.values())
    actuales = [c for _, c in pasada.caudales]
    # solo cuenta como re-evaluada la estación que trae un valor
    pasada.caudal_ok = [alerts.referencia_caudal(c) for c in actuales if c.valor is not None]
    pasada.alertas_caudal = alerts.evaluar_caudal(actuales)


def serie_icen_igp(puntos: list[igp.PuntoICEN], meses: int = MESES_SERIE_IGP,
                   ahora: datetime | None = None) -> tuple[list[igp.PuntoICEN], int]:
    """
    Los últimos `meses` meses del ICEN.txt (contados desde su último mes, no por filas), en
    orden. Descarta las filas imposibles (mes fuera de 1-12, año raro, valor no finito o
    |ICEN| > MAX_ICEN) y las de meses posteriores al anterior al actual en hora de Perú
    (igp.ultimo_mes_posible; `ahora`: por defecto, ya): una sola fila dañada no debe tumbar
    la escritura de la pasada, y un mes futuro correría la ventana, quedaría para siempre en
    icen_serie (nada se borra) y dejaría fijo el ICEN de indice. Si un mes se repite, vale
    la última fila. Devuelve (serie, filas descartadas).
    """
    anio_tope, mes_tope = igp.ultimo_mes_posible(ahora)
    tope = anio_tope * 12 + mes_tope - 1
    por_mes: dict[int, igp.PuntoICEN] = {}
    descartadas = 0
    for p in puntos:
        k = p.anio * 12 + p.mes - 1
        if not (1 <= p.mes <= 12 and 1900 <= p.anio <= 2100 and k <= tope
                and math.isfinite(p.valor) and abs(p.valor) <= MAX_ICEN):
            descartadas += 1
            continue
        por_mes[k] = p
    if not por_mes:
        return [], descartadas
    desde = max(por_mes) - meses + 1
    return [por_mes[k] for k in sorted(por_mes) if k >= desde], descartadas


def _indices(pasada: Pasada) -> None:
    # El ICEN.txt trae la serie completa: se baja una vez y de ahí salen el último mes
    # (tabla indice) y la serie (icen_serie). El de indice sale de la serie ya filtrada:
    # nunca es de un mes posterior al anterior al actual.
    try:
        puntos = igp.icen()
    except Exception as e:
        log.warning("IGP: %s", e)
        pasada.fallas.append("igp")
    else:
        pasada.icen_serie, descartadas = serie_icen_igp(puntos)
        pasada.icen = pasada.icen_serie[-1] if pasada.icen_serie else None
        if descartadas:
            pasada.avisos.append(f"igp: {descartadas} filas del ICEN.txt descartadas "
                                 "(mes imposible o futuro, o valor imposible)")
        if not pasada.icen_serie:
            pasada.avisos.append("igp: el ICEN.txt no trae ningún mes válido")
    try:
        pasada.roni = noaa.ultimo()
    except Exception as e:
        log.warning("NOAA: %s", e)
        pasada.fallas.append("noaa")


def recolectar(relevo: dict | None = None) -> Pasada:
    """
    Una pasada por todas las fuentes. `relevo`: el latido fresco del relevo de ANA (relevo_ana.vigente());
    con él no se consulta a ANA (ver el docstring del módulo).
    """
    pasada = Pasada()
    try:
        g = guardadas()
    except Exception as e:   # sin lo guardado se pide todo, como antes
        log.warning("SENAMHI: no se pudo leer el inventario guardado (%s): se piden los %d departamentos",
                    _motivo(e), len(DEPARTAMENTOS))
        pasada.avisos.append(f"senamhi: no se pudo leer el inventario guardado ({type(e).__name__}); "
                             f"se pidieron los {len(DEPARTAMENTOS)} departamentos")
        g = None
    frescas, responde = _inventario(pasada, g)
    _lluvia(pasada, frescas, g, responde)
    if relevo is None:
        _caudal(pasada)
    else:
        pasada.ana_relevo = relevo
        log.info("ANA: la lee el relevo (%s%s, latido de %s); esta pasada no la consulta", relevo.get("relevo"),
                 f", fuente {relevo['fuente']}" if relevo.get("fuente") else "", relevo.get("ts"))
    _indices(pasada)
    return pasada


def recolectar_ana() -> Pasada:
    """Solo ANA, con la misma regla que la ingesta: la pasada de la tarea 'ana' (relevo_ana.py)."""
    pasada = Pasada()
    _caudal(pasada)
    return pasada


def recolectar_ana_comunidad(reporte) -> Pasada:
    """
    Solo ANA, con la misma regla que la ingesta, desde los reportes que confirmaron los teléfonos: la
    pasada de la tarea 'ana_comunidad' (relevo_comunidad.py). reporte(fecha) da las estaciones confirmadas
    de esa fecha o lanza una excepción si no la mandaron bastantes teléfonos o no se confirmó (cuenta como
    un pedido a ANA que falló: 'error', con el `sufijo` de la excepción si trae uno). No sale a la red.
    """
    pasada = Pasada()
    _caudal(pasada, reporte)
    return pasada
