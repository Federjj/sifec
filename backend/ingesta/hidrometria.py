"""
Red hidrométrica de SENAMHI (API del Observatorio) -> tablas hidro_senamhi_estacion (catálogo) y
hidro_senamhi_lectura (lecturas); la web y la app leen la vista hidro_senamhi_actual.

Por qué: es el respaldo de los caudales de ANA. Desde el 02-12-2026 snirh.ana.gob.pe no le responde al
worker en Railway (us-east): "ANA caudales <fecha>: <urlopen error timed out>" cada hora, aunque desde
el Perú responde bien. caudal_actual solo guarda ayer y hoy, así que todas las ciudades quedaron "Sin
medición". La API de SENAMHI (backend/connectors/senamhi_hidrometria.py) tampoco responde desde fuera del
Perú (21-12-2026: la conexión agota el plazo desde Railway y desde AWS São Paulo); por eso hay un respaldo
(abajo) con la capa de estaciones del GeoServer de SENAMHI, que sí responde.

La tarea 'hidrometria' (cada hora, celery_app) llama a actualizar(), que:
  1. Comprueba que existan las tablas (la migración 20261218200000_hidrometria_senamhi puede no estar
     aplicada todavía: el worker se despliega aparte) y lee del catálogo qué estaciones ya tienen río,
     departamento y cuándo se pidió su detalle, más el código, el departamento y las coordenadas de
     nuestra tabla estacion (el inventario de SENAMHI que guarda la ingesta, con las hidrológicas).
     Sin las tablas deja el latido con la falla 'migracion' y termina con excepción, sin consultar a
     SENAMHI.
  2. Baja la lista de monitoreo (nivel de alerta, lastDate y coordenadas de 144 estaciones) y los
     reportes diarios que hacen falta para fechar sus valores (fuente.reportes_a_pedir): el de la
     hora en curso de Perú y, de 00:00 a 02:59, también el de las 23:00 de ayer (las automáticas
     llegan con atraso y a esa hora su lastDate todavía es de ayer). Cada uno se intenta por su lado.
     Los une por código (fuente.unir): cada valor se fecha con la lastDate de su estación y sale del
     reporte del mismo día; si no se puede fechar, no se usa.
     RESPALDO: si la lista no responde (o vino con otra forma), en la misma corrida se lee la capa de
     estaciones del GeoServer (fuente.capa_estaciones): el nivel de alerta y la hora de la última
     lectura de cada estación, SIN el valor medido. El código sale de la coordenada contra el catálogo
     guardado (lat, lon); las que no calzan se anotan (sueltas) y no se guardan. Una capa vieja (la
     mayoría de sus lecturas no es de hoy: fuente.CapaVieja) no sirve. No se piden reportes, resumen ni
     detalles (el servidor de la API está caído: cada pedido solo gastaría tiempo). Las lecturas van sin
     valor: SQL_LECTURA no pisa el valor que ya tenga la misma (codigo, fecha_hora), y cuando la API
     vuelve, su valor completa la fila; el nivel de la capa sí reemplaza al de la misma hora (cuadró con
     los umbrales en 161 de 161 series; la API se equivocó en HUALLAPE: ver el conector). El catálogo no
     pierde nada: un departamento ya guardado no se toca (de la capa solo se toma si no hay ninguno) y la
     cuenca es la de la capa (la misma del reporte en 75 de 75). La vista hidro_senamhi_actual, la web
     (lib/hidroSenamhi.js) y titular.py solo usan fecha_hora y nivel_alerta para el semáforo: una lectura
     con nivel y sin valor se entiende bien ("Lectura: solo nivel de alerta"); en las 6 h siguientes a la
     caída la vista muestra el último valor de la API con su hora y el nivel nuevo de la capa, y como la
     web y titular.py miden la frescura con esa hora (3 h), entre las 3 y las 6 h la estación queda sin
     color y fuera del semáforo (se lee como sin datos recientes, nunca como calma); pasadas las 6 h
     vuelve con la hora de la capa y solo el nivel.
  3. Compara la lista con el resumen del observatorio (si no cuadra, queda un aviso) y pide el detalle
     de las estaciones de la lista cuyo río no se conoce (no vienen en el reporte ni lo tiene el
     catálogo), las que están en alerta primero: MAX_DETALLES por corrida como mucho, en serie, con
     pausa y solo hasta PLAZO_S. Un detalle que la API dice que no existe (fuente.Rechazo), o que no
     trae el cuerpo de agua, no se vuelve a pedir hasta REINTENTO_DIAS después; uno que falla por la
     red, o con 403/408/429, se vuelve a pedir en la próxima corrida (con 403 o 429 no se piden más en
     esta). Todo antes de abrir la transacción.
  4. En una transacción, con un candado para que dos corridas no se pisen: upsert del catálogo (una
     corrida sin el dato no borra lo que ya se sabía: río, cuenca, departamento...), upsert de las
     lecturas por (codigo, fecha_hora) sin pisar nunca un valor con null, purga de las lecturas de
     más de PURGA_DIAS días y latido.

Catálogo: el río sale del reporte o del detalle, al estilo de ANA (fuente.nombre_rio) y con el mapa
'senamhi' de backend/data/rios/cauces_alias.json (Biavo -> Biabo, como lo escribe ANA). El departamento
sale del reporte diario y, para las estaciones que no están en él, de nuestra tabla estacion: el de la
fila con el mismo código o, si no hay, el de la estación más cercana a menos de RADIO_DEPARTAMENTO_KM
(un río suele ser el límite entre dos departamentos: más lejos no se adivina). Las pocas sin vecina a esa
distancia están fijadas a mano en DEPARTAMENTO_FIJO. La cuenca solo la da el reporte.

Lecturas: la misma (codigo, fecha_hora) vuelve en varias corridas, a veces sin valor fechable: un null
nunca pisa un valor, y el valor no nulo más nuevo reemplaza al guardado (así entran las correcciones de
SENAMHI). La lista y el reporte se guardan en caché por separado en el servidor y pueden no ir a la par,
en los dos sentidos (ver las trampas de connectors/senamhi_hidrometria.py): un valor puede quedar con
la hora de la lectura siguiente o de la anterior. No se puede detectar.

Regla de "no borrar": con la lista y el respaldo caídos no se escribe nada (sin la hora de la lectura no
se puede fechar ningún valor) y la vista sigue mostrando lo último de las 48 h anteriores; con el reporte
caído (o con el respaldo) se guardan igual los niveles de alerta, sin valores, y la vista sigue mostrando
el valor de la lectura anterior (hasta 6 h más vieja) con su hora.

La tarea no crea filas en `alerta` ni toca caudal_actual: la vista hidro_senamhi_actual es aparte y la
web decide cómo usarla junto a la de ANA.

Resumen del latido 'hidrometria':
  via               'api' (la lista de la API), 'geoserver' (el respaldo: niveles sin valores) o None (no
                    se pudo leer ninguna)
  estaciones        estaciones válidas de la lista de monitoreo, o de la capa (None si no se pudo leer)
  en_reporte        filas del reporte de la hora en curso (None si no se pudo leer)
  con_valor         lecturas escritas con un valor fechado
  sin_hora          lecturas de estaciones del reporte que quedaron sin valor: la lista ya anuncia una
                    lectura más nueva que el reporte de su día, o el reporte de las 23:00 de ayer se
                    pidió y falló
  sobre_umbral      estaciones de la lista en amarillo, naranja o rojo (lo que el observatorio llama
                    overThreshold)
  alertas           {"amarillo": n, "naranja": n, "rojo": n} según la lista
  reporte           'AAAA-MM-DD HH:00' (hora de Perú) del reporte de la hora en curso
  reporte_anterior  el de las 23:00 de ayer, si se pidió y respondió (de 00:00 a 02:59)
  hora              lastDate más reciente de la lista (ISO, hora de Perú)
  con_rio           estaciones de la lista con río conocido tras esta corrida
  sin_rio           estaciones de la lista sin río todavía (su detalle queda para otra corrida)
  sin_departamento  estaciones de la lista sin departamento (ni del reporte ni de la tabla estacion)
  detalles          códigos cuyo detalle se leyó en esta corrida
  solo_en_reporte   códigos del reporte que no están en la lista (hoy TAMSHIYACU, 240103): sin lastDate
                    no se pueden fechar; solo dejan aviso los que no están en SOLO_EN_REPORTE_CONOCIDAS
  viejas            estaciones cuya última lectura es de hace más de PURGA_DIAS días: no se guardan (se
                    insertarían y purgarían en cada corrida)
  nivel_desconocido estaciones con un alertLevel que el conector no conoce (quedan sin nivel)
  sueltas           con el respaldo: estaciones de la capa que no calzan con el catálogo, con el motivo
                    (hoy TAMSHIYACU, 240103, que no está en la lista de la API); no se guardan
  escritas          lecturas insertadas o cambiadas
  purgadas          lecturas borradas por antigüedad
  atribucion        leyenda literal que exigen los términos de uso de SENAMHI
  fallas            'migracion' (faltan las tablas), 'estaciones' (lista caída o con otra forma, y el
                    respaldo también: no se escribe nada), 'reporte' (el de la hora en curso caído o con otra forma, o ningún
                    reporte trae valores: solo niveles), 'nivel' (alertLevel desconocido: hay que
                    revisar el conector)
  avisos            detalle: estaciones descartadas, reportes caídos, valores sin fechar, resumen que no
                    cuadra, detalles pendientes, detalles que fallaron por la red o cambiaron de forma (se
                    reintentan en la próxima corrida)...

Con cualquier falla la tarea termina con excepción después de escribir el latido (Celery la marca como
fallida). Un detalle que falla no es falla, solo aviso: el río de una estación puede esperar a la
próxima corrida, y guardar.SQL_LATIDO cuenta toda falla como corrida fallida (deja quieto ok_en y
pone fallando_desde).

Corrida suelta, dentro del contenedor worker:
    docker compose run --rm worker python -m backend.ingesta.hidrometria
"""
from __future__ import annotations

import json
import logging
import time
import urllib.error
from collections import Counter
from dataclasses import asdict
from datetime import date, datetime, timedelta, timezone
from functools import lru_cache
from typing import NamedTuple

from backend.connectors import _http
from backend.connectors import senamhi_hidrometria as fuente
from backend.connectors.ana_rios import nombre_normalizado
from backend.connectors.senamhi import HORA_PERU
from backend.connectors.senamhi_avisos import ATRIBUCION
from backend.db import conectar
from backend.ingesta.departamentos import distancia_km, nombre_departamento
from backend.ingesta.guardar import SQL_LATIDO
from backend.mapas.cargar_cauces import COPIAS, leer_alias

log = logging.getLogger(__name__)

SERVICIO = "hidrometria"
MAX_DETALLES = 25       # detalles por corrida: hoy faltan 69 (las que no están en el reporte), ~3 corridas
REINTENTO_DIAS = 30     # un detalle inexistente o sin cuerpo de agua se vuelve a pedir pasado este plazo
PURGA_DIAS = 30         # la vista solo mira 48 h; el resto queda como historial corto
MAX_AVISOS = 20
# Departamento de una estación que no está en el reporte ni en la tabla estacion con su código: el de
# la estación de SENAMHI más cercana, si está a menos de esto (~0,1°, como el área de los avisos).
# Probado con el inventario de SENAMHI del 18-12-2026 (API stations/actives) en las 75 del reporte,
# que traen su departamento: a menos de 11 km tienen vecina 68 y acierta en 66; las dos que falla están
# en un límite (PUENTE CUNYAC, sobre el Apurímac, es de Cusco y su vecina, a 0,1 km, de Apurímac). Por
# eso primero se busca el mismo código, y más lejos no se adivina.
RADIO_DEPARTAMENTO_KM = 11.0
# Estaciones sin vecina a esa distancia (el 21-12-2026, 3 de 144): su departamento según el mapa de OSM.
DEPARTAMENTO_FIJO = {
    "230602": "Loreto",       # YURIMAGUAS DHN, en Yurimaguas (Alto Amazonas); la vecina está a 25 km
    "251105": "Ucayali",      # LAGARTO IRD, sobre el Ucayali en Raimondi (Atalaya); la vecina, a 76 km, es de Junín
    "472AE494": "Apurímac",   # SANTA ROSA CHAPIMARCA, en Chapimarca (Aymaraes); la vecina está a 34 km
}
# Un detalle con estos códigos HTTP no se marca (se pide en la próxima corrida) y corta los de esta.
PARAR_HTTP = (403, 429)
# No se pide el resumen ni otro detalle pasados estos segundos desde el inicio de la tarea: con SENAMHI
# colgado cada pedido tarda hasta ~96 s (3 intentos de 30 s, _http.con_reintentos) y la lista y los dos
# reportes (de 00:00 a 02:59) ya pueden sumar 288 s; la tarea tiene 360 s (backend/tareas.py), así que el
# latido se escribe siempre. Si además cada conexión tarda sus 10 s (~126 s cada pedido), el límite llega
# en el segundo reporte, que queda como falla, y el latido se escribe antes del duro (420 s).
PLAZO_S = 150
_RANGO = {"rojo": 3, "naranja": 2, "amarillo": 1}
_reloj = time.monotonic   # las pruebas lo reemplazan

# La migración puede no estar aplicada todavía (el worker se despliega aparte).
SQL_HAY_TABLAS = ("select to_regclass('public.hidro_senamhi_estacion') is not null "
                  "and to_regclass('public.hidro_senamhi_lectura') is not null")
AVISO_SIN_TABLAS = ("hidro_senamhi_estacion / hidro_senamhi_lectura: faltan las tablas (aplicar la migración "
                    "20261218200000_hidrometria_senamhi); no se consultó ni se guardó nada")
SQL_CATALOGO = "select codigo, rio_crudo, detalle_en, departamento, lat, lon from hidro_senamhi_estacion"
# El inventario de SENAMHI que guarda la ingesta horaria (meteorológicas e hidrológicas, ~980).
SQL_ESTACIONES_SENAMHI = "select cod, departamento, lat, lon from estacion where departamento is not null"
# Primera sentencia de la transacción de escritura: pone en serie el beat y una corrida suelta.
SQL_CANDADO = "select pg_advisory_xact_lock(hashtext('hidrometria'))"
# Lo que no trae esta corrida (río, cuenca, departamento, detalle_en...) se queda como estaba.
SQL_ESTACION = """
insert into hidro_senamhi_estacion as e (codigo, nombre, rio, rio_crudo, cuenca, departamento, zona, sector,
                                         variable, lat, lon, detalle_en, actualizado_en)
values (%(codigo)s, %(nombre)s, %(rio)s, %(rio_crudo)s, %(cuenca)s, %(departamento)s, %(zona)s, %(sector)s,
        %(variable)s, %(lat)s, %(lon)s, %(detalle_en)s, now())
on conflict (codigo) do update set
  nombre = excluded.nombre,
  rio = coalesce(excluded.rio, e.rio),
  rio_crudo = coalesce(excluded.rio_crudo, e.rio_crudo),
  cuenca = coalesce(excluded.cuenca, e.cuenca),
  departamento = coalesce(excluded.departamento, e.departamento),
  zona = coalesce(excluded.zona, e.zona),
  sector = coalesce(excluded.sector, e.sector),
  variable = coalesce(excluded.variable, e.variable),
  lat = excluded.lat, lon = excluded.lon,
  detalle_en = coalesce(excluded.detalle_en, e.detalle_en),
  actualizado_en = now()
"""
# La misma lectura (codigo, fecha_hora) vuelve en varias corridas: un null nunca pisa un valor y el
# valor no nulo más nuevo reemplaza al guardado (las correcciones de SENAMHI, y el valor anterior que
# trajo un reporte de la caché del servidor: ver el docstring del módulo). Si nada cambió la fila no se
# reescribe (ts_captura dice cuándo llegó lo que tiene; el rowcount del executemany cuenta solo las
# insertadas o cambiadas).
SQL_LECTURA = """
insert into hidro_senamhi_lectura as l (codigo, fecha_hora, valor, unidad, umbral_rojo, tendencia, anomalia_pct,
                                        nivel_alerta)
values (%(codigo)s, %(fecha_hora)s, %(valor)s, %(unidad)s, %(umbral_rojo)s, %(tendencia)s, %(anomalia_pct)s,
        %(nivel_alerta)s)
on conflict (codigo, fecha_hora) do update set
  valor = coalesce(excluded.valor, l.valor),
  unidad = coalesce(excluded.unidad, l.unidad),
  umbral_rojo = coalesce(excluded.umbral_rojo, l.umbral_rojo),
  tendencia = coalesce(excluded.tendencia, l.tendencia),
  anomalia_pct = coalesce(excluded.anomalia_pct, l.anomalia_pct),
  nivel_alerta = coalesce(excluded.nivel_alerta, l.nivel_alerta),
  ts_captura = now()
where (l.valor, l.unidad, l.umbral_rojo, l.tendencia, l.anomalia_pct, l.nivel_alerta) is distinct from
      (coalesce(excluded.valor, l.valor), coalesce(excluded.unidad, l.unidad),
       coalesce(excluded.umbral_rojo, l.umbral_rojo), coalesce(excluded.tendencia, l.tendencia),
       coalesce(excluded.anomalia_pct, l.anomalia_pct), coalesce(excluded.nivel_alerta, l.nivel_alerta))
"""
SQL_PURGA = "delete from hidro_senamhi_lectura where fecha_hora < now() - make_interval(days => %s)"

_CLAVES = ("via", "estaciones", "en_reporte", "con_valor", "sin_hora", "sobre_umbral", "alertas", "reporte",
           "reporte_anterior", "hora", "con_rio", "sin_rio", "sin_departamento", "escritas", "purgadas")
_LISTAS = ("detalles", "solo_en_reporte", "viejas", "nivel_desconocido", "sueltas")


class Guardada(NamedTuple):
    """Lo que el catálogo ya sabe de una estación."""
    rio_crudo: str | None
    detalle_en: datetime | None
    departamento: str | None
    lat: float | None = None     # con la coordenada se reconoce cada estación de la capa del respaldo
    lon: float | None = None


_NADA = Guardada(None, None, None)


def _error(e: Exception) -> str:
    return f"{type(e).__name__}: {e}"


def _recortar(lista: list[str], maximo: int = MAX_AVISOS) -> list[str]:
    if len(lista) <= maximo:
        return lista
    return lista[:maximo] + [f"... y {len(lista) - maximo} más"]


def _resumen(fallas: list[str], avisos: list[str], **datos) -> dict:
    """El resumen del latido, siempre con todas las claves (None = no se supo en esta corrida)."""
    base = {**dict.fromkeys(_CLAVES), **{k: [] for k in _LISTAS}}
    return {**base, **datos, "atribucion": ATRIBUCION, "fallas": fallas, "avisos": _recortar(avisos)}


def _latido(resumen: dict) -> None:
    """Latido en su propia transacción (cuando no hay nada más que escribir)."""
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_LATIDO, (SERVICIO, json.dumps(resumen)))


def _leer_bd() -> tuple[dict[str, Guardada], list[tuple]] | None:
    """
    ({codigo: Guardada} del catálogo, [(cod, departamento, lat, lon)] de la tabla estacion); None si
    faltan las tablas de la migración.
    """
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_HAY_TABLAS)
        fila = cur.fetchone()
        if not (fila and fila[0]):
            return None
        cur.execute(SQL_CATALOGO)
        catalogo = {codigo: Guardada(*resto) for codigo, *resto in cur.fetchall()}
        cur.execute(SQL_ESTACIONES_SENAMHI)
        return catalogo, [tuple(f) for f in cur.fetchall()]


@lru_cache(maxsize=1)
def alias_rios() -> dict[str, str]:
    """
    Mapa 'senamhi' de backend/data/rios/cauces_alias.json (el que usa mapas/cargar_cauces.py para los
    avisos de SENAMHI) con el nombre de ANA de cada destino: {'biavo': 'Biabo', 'cajamarquino':
    'Cajamarca'}. El nombre sale de la copia del cauce (backend/data/cauces/<rio_ana>.geojson,
    propiedad 'rio'); sin copia, del propio rio_ana. Sin el archivo de alias (o ilegible), vacío.
    """
    try:
        alias = leer_alias()["senamhi"]
    except (OSError, ValueError) as e:
        log.warning("Hidrometría SENAMHI: no se pudo leer el alias de ríos (%s)", _error(e))
        return {}
    nombres = {}
    for propio, rio_ana in alias.items():
        try:
            nombre = json.loads((COPIAS / f"{rio_ana}.geojson").read_text(encoding="utf-8")).get("rio")
        except (OSError, ValueError):
            nombre = None
        nombres[nombre_normalizado(propio)] = nombre or str(rio_ana).replace("_", " ").title()
    return nombres


def rio_como_ana(rio: str | None) -> str | None:
    """'Biavo' -> 'Biabo' (alias_rios); los demás quedan como están."""
    if not rio:
        return rio
    return alias_rios().get(nombre_normalizado(rio), rio)


def pendientes(estaciones: list[fuente.Estacion], reportes: list[fuente.Reporte], catalogo: dict[str, Guardada],
               ahora: datetime) -> list[fuente.Estacion]:
    """
    Estaciones de la lista cuyo río no se conoce (no lo trae ningún reporte ni lo tiene el catálogo) y
    cuyo detalle no se pidió en los últimos REINTENTO_DIAS: las de nivel más alto primero, luego por
    código.
    """
    con_rio = {f.codigo for r in reportes for f in r.filas if f.rio_crudo}
    out = []
    for e in estaciones:
        guardada = catalogo.get(e.codigo, _NADA)
        if e.codigo in con_rio or guardada.rio_crudo:
            continue
        if guardada.detalle_en is not None and ahora - guardada.detalle_en < timedelta(days=REINTENTO_DIAS):
            continue
        out.append(e)
    return sorted(out, key=lambda e: (-_RANGO.get(e.nivel_alerta, 0), e.codigo))


def _bajar_detalles(pedir: list[fuente.Estacion], inicio: float,
                    avisos: list[str]) -> tuple[dict[str, fuente.Detalle], set[str]]:
    """
    ({codigo: Detalle} leídos, códigos a marcar con detalle_en) de las primeras MAX_DETALLES de
    `pedir`, en serie y con pausa, hasta PLAZO_S desde `inicio` (_reloj()). Se marcan los leídos y los
    que la API dice que no existen (fuente.Rechazo); los que fallan por la red, con otro error HTTP o
    con otra forma no se marcan (se piden de nuevo en la próxima corrida) y dejan un aviso, no una
    falla (ver el docstring del módulo); un 403 o 429 (SENAMHI pide parar) corta los de esta corrida.
    """
    detalles: dict[str, fuente.Detalle] = {}
    marcados: set[str] = set()
    if len(pedir) > MAX_DETALLES:
        avisos.append(f"detalles: faltan {len(pedir) - MAX_DETALLES} más (máximo {MAX_DETALLES} por corrida); "
                      "quedan para la próxima corrida")
    lote = pedir[:MAX_DETALLES]
    for i, e in enumerate(lote):
        if _reloj() - inicio > PLAZO_S:
            avisos.append(f"detalles: sin pedir {len(lote) - i} (la tarea ya lleva más de {PLAZO_S} s: "
                          "SENAMHI responde lento); quedan para la próxima corrida")
            break
        fuente.pausa()   # también antes del primero: un pedido a la vez
        try:
            d = fuente.detalle(e.codigo)
        except fuente.Rechazo as err:
            marcados.add(e.codigo)
            avisos.append(f"detalle {e.codigo} ({e.nombre}): {err}; se vuelve a pedir en {REINTENTO_DIAS} días")
            continue
        except Exception as err:
            if isinstance(err, _http.ServidorCaido):
                avisos.append(f"detalle {e.codigo} ({e.nombre}): {_error(err)}; este y los {len(lote) - i - 1} que "
                              "faltaban quedan para la próxima corrida")
                break
            if isinstance(err, urllib.error.HTTPError) and err.code in PARAR_HTTP:
                avisos.append(f"detalle {e.codigo} ({e.nombre}): {_error(err)}; SENAMHI pide parar: este y los "
                              f"{len(lote) - i - 1} que faltaban quedan para la próxima corrida")
                break
            avisos.append(f"detalle {e.codigo} ({e.nombre}): {_error(err)}; se vuelve a pedir en la próxima corrida")
            continue
        detalles[e.codigo] = d
        marcados.add(e.codigo)
        if not d.rio_crudo:
            avisos.append(f"detalle {e.codigo} ({e.nombre}): SENAMHI no da su cuerpo de agua; "
                          f"se vuelve a pedir en {REINTENTO_DIAS} días")
    return detalles, marcados


def _bajar_reportes(ahora: datetime, avisos: list[str]) -> tuple[fuente.Reporte | None, fuente.Reporte | None,
                                                                  date | None]:
    """
    (actual, anterior, caido): el reporte de la hora en curso y, de 00:00 a 02:59, el de las 23:00 de
    ayer (fuente.reportes_a_pedir), cada uno con su propio intento; uno que falla deja su aviso y va en
    None. caido = el día del de ayer si se pidió y falló (sus lecturas quedan sin valor).
    """
    bajados: list[tuple[date, fuente.Reporte | None]] = []
    for dia, hora in fuente.reportes_a_pedir(ahora):
        try:
            r, notas = fuente.reporte(dia, hora)
        except Exception as e:
            log.error("Hidrometría SENAMHI: no se pudo leer el reporte de %s %02d:00: %s", dia, hora, _error(e))
            avisos.append(f"reporte: el de {dia.isoformat()} {hora:02d}:00 falló ({_error(e)})")
            bajados.append((dia, None))
            continue
        avisos.extend(f"reporte: {a}" for a in notas)
        bajados.append((dia, r))
    actual = bajados[0][1]
    anterior = bajados[1][1] if len(bajados) > 1 else None
    caido = bajados[1][0] if len(bajados) > 1 and anterior is None else None
    return actual, anterior, caido


def comparar_resumen(r: fuente.Resumen, estaciones: list[fuente.Estacion]) -> list[str]:
    """Avisos si el widget del observatorio no cuadra con la lista (total, niveles y sobre_umbral)."""
    avisos = []
    if r.total != len(estaciones):
        avisos.append(f"resumen: el observatorio cuenta {r.total} estaciones y la lista trae "
                      f"{len(estaciones)} válidas")
    cuenta = Counter(e.nivel_alerta for e in estaciones)
    distintos = [f"{n} {r.niveles.get(n, 0)} frente a {cuenta.get(n, 0)}" for n in fuente.NIVELES
                 if r.niveles.get(n, 0) != cuenta.get(n, 0)]
    if distintos:
        avisos.append("resumen: los niveles del observatorio no cuadran con la lista (" + "; ".join(distintos) + ")")
    en_alerta = sum(cuenta.get(n, 0) for n in _RANGO)
    if r.sobre_umbral != en_alerta:
        avisos.append(f"resumen: el observatorio dice {r.sobre_umbral} estaciones sobre umbral y la lista tiene "
                      f"{en_alerta} en amarillo, naranja o rojo")
    return avisos


def departamentos(estaciones: list[fuente.Estacion], refs: list[tuple]) -> dict[str, str]:
    """
    codigo -> departamento canónico según nuestra tabla estacion (refs: (cod, departamento, lat, lon)):
    el de la fila con el mismo código o, si no hay, el de la estación más cercana a menos de
    RADIO_DEPARTAMENTO_KM o el de DEPARTAMENTO_FIJO. Las estaciones sin ninguno no van en el resultado.
    """
    por_codigo = {cod: depto for cod, depto, _, _ in refs if depto}
    puntos = [(lat, lon, depto) for _, depto, lat, lon in refs if depto and lat is not None and lon is not None]
    out: dict[str, str] = {}
    for e in estaciones:
        depto = por_codigo.get(e.codigo)
        if depto is None and puntos:
            km, cercano = min((distancia_km(e.lat, e.lon, lat, lon), d) for lat, lon, d in puntos)
            if km <= RADIO_DEPARTAMENTO_KM:
                depto = cercano
        canonico = nombre_departamento(depto or DEPARTAMENTO_FIJO.get(e.codigo))
        if canonico:
            out[e.codigo] = canonico
    return out


def filas_catalogo(estaciones: list[fuente.Estacion], reportes: list[fuente.Reporte],
                   detalles: dict[str, fuente.Detalle], marcados: set[str], ahora: datetime,
                   deptos: dict[str, str] | None = None) -> list[dict]:
    """
    Parámetros de SQL_ESTACION, una por estación de la lista y en orden de código. El río sale de los
    reportes o, si no viene ahí, del detalle leído en esta corrida (al estilo de ANA, con alias_rios);
    el departamento, del reporte o, si no, de `deptos` (departamentos()). Lo que no se sabe va en None
    y el upsert conserva lo guardado.
    """
    del_reporte: dict[str, fuente.FilaReporte] = {}
    for r in reportes:
        for f in r.filas:
            del_reporte.setdefault(f.codigo, f)   # el primero: el de la hora en curso
    deptos = deptos or {}
    out = []
    for e in sorted(estaciones, key=lambda e: e.codigo):
        f, d = del_reporte.get(e.codigo), detalles.get(e.codigo)
        rio_crudo = (f.rio_crudo if f else None) or (d.rio_crudo if d else None)
        out.append({
            "codigo": e.codigo, "nombre": e.nombre,
            "rio": rio_como_ana(fuente.nombre_rio(rio_crudo)), "rio_crudo": rio_crudo,
            "cuenca": f.cuenca if f else None,
            "departamento": (nombre_departamento(f.departamento) if f else None) or deptos.get(e.codigo),
            "zona": e.zona or (f.zona if f else None),
            "sector": (f.sector if f else None) or (d.sector if d else None),
            "variable": e.variable, "lat": e.lat, "lon": e.lon,
            "detalle_en": ahora if e.codigo in marcados else None,
        })
    return out


def filas_lectura(lecturas: list[fuente.Lectura]) -> list[dict]:
    """Parámetros de SQL_LECTURA, en orden de (código, hora)."""
    return [asdict(lec) for lec in sorted(lecturas, key=lambda lec: (lec.codigo, lec.fecha_hora))]


def conteo_niveles(estaciones: list[fuente.Estacion]) -> dict:
    cuenta = Counter(e.nivel_alerta for e in estaciones)
    return {n: cuenta.get(n, 0) for n in ("amarillo", "naranja", "rojo")}


def _por_la_capa(ahora: datetime, catalogo: dict[str, Guardada],
                 error: Exception) -> tuple[list[fuente.Estacion], list[str], list[str]]:
    """
    Respaldo cuando la lista de la API no responde (`error`): la red desde la capa de estaciones del
    GeoServer (fuente.capa_estaciones, con las coordenadas del catálogo) -> (estaciones, avisos, sueltas).
    Si la capa tampoco sirve, deja el latido con la falla 'estaciones' (y los dos motivos) y RuntimeError.
    """
    puntos = {c: (g.lat, g.lon) for c, g in catalogo.items() if g.lat is not None and g.lon is not None}
    try:
        return fuente.capa_estaciones(ahora, puntos)
    except Exception as e:
        log.error("Hidrometría SENAMHI: tampoco sirvió el respaldo (%s): %s", fuente.CAPA_ESTACIONES, _error(e))
        _latido(_resumen(["estaciones"], [f"lista: {_error(error)}", f"respaldo {fuente.CAPA_ESTACIONES}: {_error(e)}"]))
        raise RuntimeError(f"Hidrometría SENAMHI: no se pudo leer la lista de monitoreo ({_error(error)}) ni la capa "
                           f"{fuente.CAPA_ESTACIONES} del GeoServer ({_error(e)})") from e


def actualizar(ahora: datetime | None = None) -> dict:
    """Tarea 'hidrometria' (Celery la llama sin argumentos; `ahora` (UTC) es para las pruebas)."""
    ahora = ahora or datetime.now(timezone.utc)
    inicio = _reloj()
    fallas: list[str] = []
    avisos: list[str] = []

    bd = _leer_bd()
    if bd is None:
        _latido(_resumen(["migracion"], [AVISO_SIN_TABLAS]))
        log.error("Hidrometría SENAMHI: %s", AVISO_SIN_TABLAS)
        raise RuntimeError(f"Hidrometría SENAMHI: {AVISO_SIN_TABLAS}")
    catalogo, refs = bd

    # 1) Lista de monitoreo (descargas antes de abrir la transacción: no se deja una transacción
    #    esperando la red). Sin ella no se puede fechar nada: el respaldo o solo el latido.
    via, sueltas = "api", []
    try:
        estaciones, descartes = fuente.estaciones(ahora)
    except Exception as e:
        log.error("Hidrometría SENAMHI: no se pudo leer la lista de monitoreo: %s", _error(e))
        estaciones, descartes, sueltas = _por_la_capa(ahora, catalogo, e)
        via = "geoserver"
        avisos.append(f"lista: la API no respondió ({_error(e)}); se usó la capa {fuente.CAPA_ESTACIONES} del "
                      "GeoServer: nivel y hora de cada estación, sin el valor medido (se completa cuando la API "
                      "vuelva); no se pidieron reportes ni detalles")
    avisos += [f"{'lista' if via == 'api' else 'capa'}: {a}" for a in descartes]
    desconocidos = sorted(e.codigo for e in estaciones if e.nivel_desconocido)
    if desconocidos:
        fallas.append("nivel")

    actual = anterior = caido = None
    reportes: list[fuente.Reporte] = []
    detalles: dict[str, fuente.Detalle] = {}
    marcados: set[str] = set()
    if via == "api":
        # 2) Reportes: el de la hora en curso y, de madrugada, el de las 23:00 de ayer.
        actual, anterior, caido = _bajar_reportes(ahora, avisos)
        reportes = [r for r in (actual, anterior) if r is not None]
        if actual is None or not any(r.con_valor for r in reportes):
            fallas.append("reporte")
            if actual is not None and anterior is not None:
                avisos.append(f"reporte: ni el de {actual.etiqueta} ni el de {anterior.etiqueta} traen valores")
            elif actual is not None:
                avisos.append(f"reporte: el de {actual.etiqueta} no trae ningún valor")

        # 3) Control con el resumen del observatorio y detalles de las estaciones sin río.
        if _reloj() - inicio <= PLAZO_S:
            try:
                avisos += comparar_resumen(fuente.resumen(), estaciones)
            except Exception as e:
                avisos.append(f"resumen: {_error(e)}")
        else:
            avisos.append(f"resumen: no se pidió (la tarea ya lleva más de {PLAZO_S} s)")
        pedir = pendientes(estaciones, reportes, catalogo, ahora)
        detalles, marcados = _bajar_detalles(pedir, inicio, avisos)

    lecturas, conteo = fuente.unir(estaciones, reportes)
    if conteo["sin_hora"]:
        avisos.append(f"reporte: valores sin fechar: {conteo['sin_hora']} (la lista ya anuncia una lectura más "
                      "nueva que el reporte de su día); esas lecturas van sin valor")
    if caido is not None:
        red = {f.codigo for r in reportes for f in r.filas}
        perdidas = sum(1 for lec in lecturas
                       if lec.valor is None and lec.codigo in red and lec.fecha_hora.date() == caido)
        if perdidas:
            conteo["sin_hora"] += perdidas
            avisos.append(f"reporte: {perdidas} lecturas del {caido.isoformat()} van sin valor (falló el reporte "
                          "de las 23:00 de ese día)")
    # Una estación que no lee hace más de PURGA_DIAS se insertaría y purgaría en cada corrida.
    limite = ahora - timedelta(days=PURGA_DIAS)
    viejas = sorted(lec.codigo for lec in lecturas if lec.fecha_hora < limite)
    lecturas = [lec for lec in lecturas if lec.fecha_hora >= limite]
    nuevas = [c for c in conteo["solo_en_reporte"] if c not in fuente.SOLO_EN_REPORTE_CONOCIDAS]
    if nuevas:
        avisos.append("reporte: estaciones que no están en la lista de monitoreo (sin lastDate no se pueden "
                      f"fechar): {', '.join(nuevas)}")
    catalogo_filas = filas_catalogo(estaciones, reportes, detalles, marcados, ahora, departamentos(estaciones, refs))
    guardada = lambda codigo: catalogo.get(codigo, _NADA)   # noqa: E731
    if via == "geoserver":
        # Sin el reporte, el departamento sale de la tabla estacion y podría no ser el que el reporte de la
        # API guardó (en una estación de límite): lo guardado no se toca; el de la capa, solo si no hay ninguno.
        de_la_capa = {e.codigo: e for e in estaciones}
        for fila in catalogo_filas:
            e = de_la_capa[fila["codigo"]]
            fila["cuenca"] = e.cuenca
            if guardada(fila["codigo"]).departamento:
                fila["departamento"] = None
            elif not fila["departamento"]:
                fila["departamento"] = nombre_departamento(e.departamento) if e.departamento else None
    con_rio = sum(1 for f in catalogo_filas if f["rio_crudo"] or guardada(f["codigo"]).rio_crudo)
    sin_departamento = sum(1 for f in catalogo_filas
                           if not (f["departamento"] or guardada(f["codigo"]).departamento))
    ultima = max((e.ultima for e in estaciones if e.ultima), default=None)

    # 4) Escritura y latido en una sola transacción, con el candado.
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_CANDADO)
        cur.executemany(SQL_ESTACION, catalogo_filas)
        escritas = 0
        if lecturas:
            cur.executemany(SQL_LECTURA, filas_lectura(lecturas))
            # psycopg 3 suma las filas afectadas de todo el executemany; las que el WHERE deja igual no cuentan
            escritas = cur.rowcount
        cur.execute(SQL_PURGA, (PURGA_DIAS,))
        purgadas = cur.rowcount
        resumen = _resumen(
            fallas, avisos, via=via, sueltas=sueltas,
            estaciones=len(estaciones), en_reporte=len(actual.filas) if actual else None,
            con_valor=conteo["con_valor"], sin_hora=conteo["sin_hora"],
            sobre_umbral=sum(conteo_niveles(estaciones).values()), alertas=conteo_niveles(estaciones),
            reporte=actual.etiqueta if actual else None, reporte_anterior=anterior.etiqueta if anterior else None,
            hora=ultima.astimezone(HORA_PERU).isoformat() if ultima else None,
            con_rio=con_rio, sin_rio=len(estaciones) - con_rio, sin_departamento=sin_departamento,
            detalles=sorted(detalles), solo_en_reporte=conteo["solo_en_reporte"], viejas=viejas,
            nivel_desconocido=desconocidos, escritas=escritas, purgadas=purgadas)
        cur.execute(SQL_LATIDO, (SERVICIO, json.dumps(resumen)))

    # El latido ya registró las fallas (y lo que se pudo se guardó); la excepción hace que Celery marque
    # la tarea como fallida.
    motivos = []
    if "reporte" in fallas:
        motivos.append("el reporte diario no respondió o no trae valores: "
                       + " | ".join(a for a in avisos if a.startswith("reporte:")))
    if "nivel" in fallas:
        motivos.append(f"alertLevel desconocido en {', '.join(desconocidos)} (quedan sin nivel): hay que revisar "
                       "el conector")
    if motivos:
        raise RuntimeError("Hidrometría SENAMHI: " + " / ".join(motivos))
    if fallas or avisos:
        log.warning("Hidrometría SENAMHI con fallas o avisos: %s", resumen)
    else:
        log.info("Hidrometría SENAMHI: %s", resumen)
    return resumen


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s %(message)s")
    actualizar()
