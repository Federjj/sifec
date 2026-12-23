"""
Panorama cacheado en Redis que sirve la API (GET /api/snapshot), todo asíncrono.

Así muchos usuarios no golpean Supabase en cada request: el worker lo refresca
cada 5 min y la API lo lee de Redis. Las consultas a Supabase van en paralelo
(asyncio.gather) y solo leen con la clave pública, igual que el frontend.

Se guardan dos copias: "snapshot" (vence a los SNAPSHOT_TTL segundos) y
"snapshot:ultimo" (no vence). Si la primera venció y Supabase no responde, se
sirve la última buena en vez de un error, con respaldo=true (ver más abajo).

Alertas (vista alerta_actual): cada una trae `oficial`. Las de tipo 'lluvia' tienen
oficial=false: una estación midió más lluvia que la referencia de SENAMHI para ese lugar,
no es un aviso. Su `umbral` es de esa estación y se lee con `ventana_h` (1 = mm en la
última hora, 6 = mm en las últimas 6 h). La app o las notificaciones nunca deben tratarlas
como alerta oficial. resumen.alertas cuenta filas (compatibilidad); alertas_oficiales y
lluvia_sobre_referencia las separan. Cada alerta trae también hasta, cobertura, en_capital y
desde (migraciones 20261219000000_alertas_verdad y 20261219010000_alerta_desde). Con ellas un
cliente aplica la regla del departamento de titular.py (_nivel_efectivo y _llega_entero):
  - lluvia y nivel_bajo cuentan siempre como 'aviso';
  - un aviso, aviso_hidro o caudal en alerta o emergencia cuenta con su nivel solo si en_capital
    es true, si es un aviso con cobertura >= 0.25 (titular.COBERTURA_ENTERA) o si en_capital y
    cobertura son null (filas anteriores a esas columnas); si no, cuenta como 'aviso'. La
    cobertura vale solo para el aviso de lluvias: un caudal o un aviso_hidro con en_capital
    false cuenta como 'aviso' aunque traiga cobertura.
Son claves nuevas: los clientes viejos las ignoran.

Fuentes (tabla latido, legible con la clave pública): `fuentes` trae, por cada tarea de
SERVICIOS, la hora de su último latido (ts), ok_en, fallando_desde, escritor, fallas (null si el
latido no trae la lista) y atrasado (el latido tiene más de ATRASO_MIN minutos o no hay latido);
la ingesta y el relevo de ANA traen además caudal, y las tareas con respaldo (CON_VIA), via: de
dónde salió lo que se leyó ('geoserver' es el respaldo y no es una falla; null si de ninguna o si
el worker es anterior al respaldo). quebradas (el aviso de activación de quebradas, que no es
fuente del semáforo) va con via, siempre 'geoserver' o null. `degradado` es true si una fuente del
semáforo no está al día y `degradado_por` dice cuáles, en este orden:
  - ana: ni la ingesta ni el relevo trajeron lecturas de ANA en las últimas 2 h (contrato C2,
    ANA_RESPONDIO_MIN): el latido 'ingesta' cuenta con caudal no nulo; el del relevo 'ana' de siempre,
    con caudal no nulo y fallas = [] (la regla de relevo_ana.fresco, que el titular usa con 2 h); el del
    relevo comunitario (resumen.fuente 'comunidad'), con caudal no nulo, con fallas o sin ellas (las
    suyas son fechas sin bastantes teléfonos, no que ANA no respondiera: la misma regla que el titular y
    la web) y medido desde su al_dia_en (lo último que mandaron dos redes), no desde la corrida.
  - avisos, rios, lluvia_nacional: el latido está atrasado o trae una falla de las que impiden
    leer la lista (FALLAS_CRITICAS, las mismas de titular.py).
GET /health/datos (app.py) da lo mismo que `fuentes`, sin el resto del snapshot (salud_datos, que
reusa su lectura SALUD_TTL_S s).

Copias guardadas: la cacheada tiene hasta SNAPSHOT_TTL segundos y el respaldo puede tener horas.
get_snapshot pone al día con la hora del request lo que depende de ella (_al_dia):
  - alertas: salen las que alerta_actual ya no mostraría (_se_ve_ahora: pasó su hasta, la lluvia
    tiene más de 3 h, las demás más de 7 h) y se recuentan las de resumen. Un aviso que venció no
    sale como de ahora, tampoco del respaldo servido con Supabase caído.
  - fuentes: atrasado, degradado y degradado_por se vuelven a calcular.
  - respaldo: false en el snapshot normal; true si Supabase no respondió y se sirve el último
    guardado (`generado` dice de cuándo es). Entonces nada se pudo confirmar ahora: degradado es
    true y degradado_por nombra las cuatro fuentes del semáforo, lo mismo que GET /health/datos
    cuando no puede leer el latido; `fuentes` queda con lo último que se supo.

Nota sobre el cliente Redis y los event loops: un cliente redis.asyncio ata su
pool de conexiones al loop donde se usa por primera vez. El worker corre cada
tarea con asyncio.run(), que crea y CIERRA un loop nuevo en cada corrida, así que
no se puede compartir un cliente global entre corridas ("Event loop is closed").
  - worker / uso suelto: cliente efímero por corrida, que se cierra al terminar.
  - API (uvicorn, loop persistente): inyecta un cliente de larga vida (app.py).
"""
from __future__ import annotations

import asyncio
import json
import logging
import time
from contextlib import asynccontextmanager
from datetime import datetime, timedelta, timezone

import httpx
import redis.asyncio as aioredis

from backend import alerts
from backend.config import ajustes

log = logging.getLogger(__name__)

CLAVE = "snapshot"
CLAVE_RESPALDO = "snapshot:ultimo"
RESPALDO_TTL = 60   # segundos que se sirve el respaldo antes de reintentar Supabase

# Columnas de alerta_actual, en el orden de la vista. Las cuatro últimas son de las migraciones
# 20261219000000_alertas_verdad y 20261219010000_alerta_desde.
COLUMNAS_ALERTA = ("tipo,referencia,zona,nivel,detalle,valor,umbral,ventana_h,ts,lat,lon,"
                   "hasta,cobertura,en_capital,desde")
# Las de la tabla alerta antes de la migración alerta_lluvia_referencia_senamhi (sin ventana_h, lat ni
# lon, ni las de 20261219): en una base así PostgREST da 400 si se piden las nuevas.
COLUMNAS_ALERTA_VIEJAS = "tipo,referencia,zona,nivel,detalle,valor,umbral,ts"
# Caducidad de alerta_actual (20261219010000_alerta_desde), para leer la tabla cuando falta la vista:
# la lluvia vale 3 h desde su medición; las filas sin hasta, 7 h desde que se escribieron.
LLUVIA_VALE_H = 3
SIN_HASTA_VALE_H = 7

# Tareas del worker cuyo latido va en `fuentes`, en este orden. 'ana' es el relevo de ANA
# (backend/ingesta/relevo_ana.py, tarea opcional: la corre solo un worker en el Perú) o el relevo
# comunitario (backend/ingesta/relevo_comunidad.py: los caudales que confirman los teléfonos con la
# app SIFEC), que escribe el mismo latido; su propio latido 'ana_comunidad' no va en `fuentes`.
SERVICIOS = ("ingesta", "ana", "avisos", "rios", "lluvia_nacional", "hidrometria", "quebradas", "pronostico",
             "nowcast", "enfen", "titular", "push")
COLUMNAS_LATIDO = "servicio,ts,resumen"
FILTRO_LATIDO = f"in.({','.join(SERVICIOS)})"   # PostgREST: servicio=in.(ingesta,ana,...)
# Las que traen resumen.caudal (lecturas de ANA escritas; null = ANA no respondió).
CON_CAUDAL = ("ingesta", "ana")
# resumen.fuente del latido 'ana' del relevo comunitario (backend/ingesta/relevo_comunidad.py FUENTE).
FUENTE_COMUNIDAD = "comunidad"
# Las que traen resumen.via: 'api' (avisos, rios, hidrometria) o 'visor' (nowcast) si leyeron su fuente
# de siempre, 'geoserver' si la leyeron por el respaldo (desde fuera del Perú la API y el visor de SENAMHI
# no dejan conectar, 21-12-2026) y null si ninguna respondió. quebradas solo lee la GeoServer: 'geoserver'
# o null.
CON_VIA = ("avisos", "rios", "hidrometria", "quebradas", "nowcast")
# Minutos sin latido para contar una tarea como atrasada (intervalos del beat en backend/tareas.py).
#   - Fuentes del semáforo: la ventana de titular.py (LATIDO_VIEJO_H, 2 h) y del contrato C2. En las de
#     cada hora es una corrida perdida y la siguiente ya tarde; lluvia_nacional corre cada 30 min, pero
#     el titular también le da 2 h.
#   - Las demás: tres vueltas de su intervalo, como la web (frontend/src/lib/salud.js, VUELTAS x
#     CADENCIA_MIN) y, para el titular, push.TITULAR_FRESCO_MIN (90 min). Comparten los 2 procesos del
#     worker con tareas de varios minutos, y una corrida que espera en la cola más del 90 % de su
#     intervalo se descarta (expires).
ATRASO_MIN = {
    "ingesta": 120, "ana": 120, "avisos": 120, "rios": 120,   # cada hora (el relevo 'ana', si corre;
                                                                # el comunitario, cada 10 min)
    "lluvia_nacional": 120,                                     # cada 30 min
    "hidrometria": 180, "pronostico": 180,                      # cada hora
    "titular": 90, "quebradas": 90,                             # cada 30 min
    "nowcast": 15,                                              # cada 5 min
    "push": 15,                                                 # cada 5 min
    "enfen": 1080,                                              # cada 6 h
}
# "ANA respondió" (contrato C2, la misma ventana que titular.py): latido 'ingesta' de hace 2 h o menos
# con caudal no nulo, o latido del relevo 'ana' de hace 2 h o menos con caudal no nulo y sin fallas (el
# del relevo comunitario: desde su al_dia_en y con fallas o sin ellas).
ANA_RESPONDIO_MIN = 120
# Fallas del latido que impiden leer la lista (titular.FALLAS_AVISOS, FALLAS_HIDRO y FALLAS_LLUVIA). Las
# demás ('aviso 377', 'detalle:<ca>', 'fechas') no cambian lo que muestra el semáforo.
FALLAS_CRITICAS = {
    "avisos": ("tabla", "tabla incompleta", "migracion"),
    "rios": ("lista", "lista_rara", "vigentes_ilegibles", "migracion"),
    "lluvia_nacional": ("umbrales",),
}
# Fuentes del semáforo, en el orden de degradado_por.
SEMAFORO = ("ana", "avisos", "rios", "lluvia_nacional")
# GET /health/datos: segundos que se reusa la última lectura del latido (así no va a Supabase en cada
# request) y plazo de esa lectura.
SALUD_TTL_S = 60
SALUD_TIMEOUT_S = 10


def new_redis() -> aioredis.Redis:
    """Crea un cliente Redis nuevo. Quien lo crea debe cerrarlo (await .aclose())."""
    return aioredis.from_url(ajustes().redis_url, decode_responses=True)


@asynccontextmanager
async def _redis_ctx(client: aioredis.Redis | None):
    """Usa el cliente inyectado (persistente) o crea uno efímero y lo cierra al salir."""
    if client is not None:
        yield client
        return
    cli = new_redis()
    try:
        yield cli
    finally:
        await cli.aclose()


def _ahora() -> datetime:
    """Hora actual en UTC (las pruebas la reemplazan)."""
    return datetime.now(timezone.utc)


def _fecha(v) -> datetime | None:
    """Hora ISO 8601 de PostgREST ('2026-12-19T04:18:59.397095+00:00'); sin zona, UTC; None si falta o no se lee."""
    if v is None or v == "":
        return None
    if isinstance(v, datetime):
        d = v
    else:
        try:
            d = datetime.fromisoformat(str(v).replace("Z", "+00:00"))
        except ValueError:
            return None
    return d if d.tzinfo is not None else d.replace(tzinfo=timezone.utc)


def _cliente(timeout: float) -> httpx.AsyncClient:
    """Cliente de PostgREST con la clave pública (la misma que usa el frontend)."""
    cfg = ajustes()
    clave = cfg.supabase_publishable_key
    return httpx.AsyncClient(
        base_url=f"{cfg.supabase_url}/rest/v1",
        headers={"apikey": clave, "Authorization": f"Bearer {clave}"},
        timeout=timeout,
    )


async def _leer(c: httpx.AsyncClient, tabla: str, select: str, **filtros: str) -> list[dict]:
    r = await c.get(f"/{tabla}", params={"select": select, **filtros})
    r.raise_for_status()
    return r.json()


def _se_ve_ahora(a: dict, ahora: datetime) -> bool:
    """
    La regla de alerta_actual (migración 20261219010000_alerta_desde) sobre una fila vigente de la
    tabla alerta: ya empezó (desde null o pasado) y no caducó (lluvia: con ventana_h y medida hace
    LLUVIA_VALE_H horas o menos; con hasta: hasta después de ahora; las demás: escritas hace
    SIN_HASTA_VALE_H horas o menos). Una hora que no se entiende no se da por buena. Una columna que
    la base todavía no tiene falta en la fila y cuenta como null, igual que en la vista.
    """
    if a.get("desde") is not None:
        desde = _fecha(a["desde"])
        if desde is None or desde > ahora:
            return False
    ts = _fecha(a.get("ts"))
    if a.get("tipo") == "lluvia":
        return a.get("ventana_h") is not None and ts is not None and ts >= ahora - timedelta(hours=LLUVIA_VALE_H)
    if a.get("hasta") is not None:
        hasta = _fecha(a["hasta"])
        return hasta is not None and hasta > ahora
    return ts is not None and ts >= ahora - timedelta(hours=SIN_HASTA_VALE_H)


async def _alertas(c: httpx.AsyncClient, ahora: datetime) -> list[dict]:
    """
    alerta_actual = las vigentes, ya empezadas y no caducadas. Si la vista no existe (PostgREST da
    404: la API salió antes que la migración alerta_lluvia_referencia_senamhi, o la vista se borró),
    se leen las vigentes de la tabla alerta y se les aplica aquí la misma regla (_se_ve_ahora): los
    días que vienen de un aviso ya están guardados y sin ese filtro el rojo de mañana saldría como
    de ahora. Si la tabla tampoco tiene las columnas nuevas (400: base anterior a esas migraciones),
    se leen las de antes y las que faltan cuentan como null: la lluvia sin ventana_h no se ve y el
    resto vale 7 h. Así el snapshot no se congela en el respaldo viejo ni falla refresh_snapshot.
    """
    try:
        return await _leer(c, "alerta_actual", COLUMNAS_ALERTA, order="ts.desc")
    except httpx.HTTPStatusError as e:
        if e.response.status_code != 404:
            raise
    log.warning("Falta la vista alerta_actual: se leen las alertas de la tabla alerta con la regla de la vista")
    try:
        filas = await _leer(c, "alerta", COLUMNAS_ALERTA, vigente="eq.true", order="ts.desc")
    except httpx.HTTPStatusError as e:
        if e.response.status_code != 400:
            raise
        log.warning("La tabla alerta no tiene las columnas nuevas (migraciones pendientes): se leen las de antes")
        filas = await _leer(c, "alerta", COLUMNAS_ALERTA_VIEJAS, vigente="eq.true", order="ts.desc")
    claves = COLUMNAS_ALERTA.split(",")
    return [{k: a.get(k) for k in claves}   # las mismas claves que la vista
            for a in filas if _se_ve_ahora(a, ahora)]


async def _latidos(c: httpx.AsyncClient) -> list[dict]:
    """
    Filas de latido de SERVICIOS. Si no se pueden leer, ninguna: las fuentes quedan sin confirmar
    (degradado) y el resto del snapshot se arma igual.
    """
    try:
        return await _leer(c, "latido", COLUMNAS_LATIDO, servicio=FILTRO_LATIDO)
    except httpx.HTTPError as e:
        log.warning("No se pudo leer el latido de las tareas (%s): las fuentes quedan sin confirmar", e)
        return []


def _entrada(servicio: str, ts, datos) -> dict:
    """
    Lo que `fuentes` dice de una tarea: ts de su latido y, de su resumen (o de una entrada ya armada,
    que tiene las mismas claves), ok_en, fallando_desde, escritor, fallas (lista de textos; None si el
    latido no trae una lista o no hay latido), de la ingesta y el relevo, caudal y, de CON_VIA, via.
    """
    d = datos if isinstance(datos, dict) else {}
    fallas = d.get("fallas")
    entrada = {"ts": ts, "ok_en": d.get("ok_en"), "fallando_desde": d.get("fallando_desde"),
               "escritor": d.get("escritor"),
               "fallas": [str(f) for f in fallas] if isinstance(fallas, list) else None}
    if servicio in CON_CAUDAL:
        entrada["caudal"] = d.get("caudal")
    if servicio == "ana":
        # de quién es el latido ('comunidad': el relevo comunitario) y desde cuándo vale (su al_dia_en)
        entrada["fuente"] = d.get("fuente") if isinstance(d.get("fuente"), str) else None
        entrada["al_dia_en"] = d.get("al_dia_en") if isinstance(d.get("al_dia_en"), str) else None
    if servicio in CON_VIA:
        via = d.get("via")
        entrada["via"] = via if isinstance(via, str) else None
    return entrada


def _servicios(filas: list[dict]) -> dict[str, dict]:
    """{servicio: entrada} de las filas de latido; una tarea sin fila va con todo en null (atrasada)."""
    por_servicio = {f.get("servicio"): f for f in filas or [] if isinstance(f, dict)}
    salida = {}
    for s in SERVICIOS:
        fila = por_servicio.get(s) or {}
        salida[s] = _entrada(s, fila.get("ts"), fila.get("resumen"))
    return salida


def _hace_menos(ts, ahora: datetime, minutos: int) -> bool:
    """True si la hora ts se entiende y es de hace `minutos` minutos o menos."""
    t = _fecha(ts)
    return t is not None and ahora - t <= timedelta(minutes=minutos)


def evaluar_fuentes(servicios: dict, ahora: datetime) -> dict:
    """
    {'servicios', 'degradado', 'degradado_por'} a partir de las entradas de _servicios o de las
    `fuentes` de un snapshot guardado (atrasado se vuelve a calcular con `ahora`). Lo usan el
    snapshot y GET /health/datos: la misma regla para los dos (ver el docstring del módulo).
    """
    servicios = servicios if isinstance(servicios, dict) else {}
    salida = {}
    for s in SERVICIOS:
        previa = servicios.get(s) if isinstance(servicios.get(s), dict) else {}
        entrada = _entrada(s, previa.get("ts"), previa)
        entrada["atrasado"] = not _hace_menos(entrada["ts"], ahora, ATRASO_MIN[s])
        salida[s] = entrada
    ingesta, relevo = salida["ingesta"], salida["ana"]
    # el relevo, como relevo_ana.fresco: fallas tiene que ser una lista vacía (sin la lista no se sabe); el
    # comunitario, desde lo último que mandaron dos redes y con fallas o sin ellas (titular.py _motivo_ana)
    comunidad = relevo.get("fuente") == FUENTE_COMUNIDAD
    ts_relevo = (relevo.get("al_dia_en") or relevo["ts"]) if comunidad else relevo["ts"]
    ana_respondio = (
        (ingesta["caudal"] is not None and _hace_menos(ingesta["ts"], ahora, ANA_RESPONDIO_MIN))
        or (relevo["caudal"] is not None and (relevo["fallas"] == [] or comunidad)
            and _hace_menos(ts_relevo, ahora, ANA_RESPONDIO_MIN)))
    por = [] if ana_respondio else ["ana"]
    for s in SEMAFORO[1:]:
        if salida[s]["atrasado"] or any(f in FALLAS_CRITICAS[s] for f in salida[s]["fallas"] or []):
            por.append(s)
    return {"servicios": salida, "degradado": bool(por), "degradado_por": por}


def _conteos(alertas: list[dict]) -> dict:
    """Los conteos de alertas de resumen: filas (compatibilidad), oficiales y lluvia sobre la referencia."""
    return {"alertas": len(alertas),
            "alertas_oficiales": sum(1 for a in alertas if a.get("oficial")),
            "lluvia_sobre_referencia": sum(1 for a in alertas if a.get("tipo") == "lluvia")}


def _al_dia(data: dict, ahora: datetime) -> dict:
    """
    Una copia guardada del snapshot (la cacheada o el respaldo) puesta al día con `ahora` (ver el
    docstring del módulo): sin las alertas que alerta_actual ya no mostraría, con los conteos de
    resumen que trae recalculados y con atrasado, degradado y degradado_por de nuevo. Con
    respaldo=true, degradado con las cuatro fuentes del semáforo. Uno armado por una versión anterior
    (sin fuentes) no gana fuentes, salvo que sea el respaldo: el worker lo reemplaza en 5 min.
    """
    if not isinstance(data, dict):
        return data
    if isinstance(data.get("alertas"), list):
        data["alertas"] = [a for a in data["alertas"] if isinstance(a, dict) and _se_ve_ahora(a, ahora)]
        resumen = data.get("resumen")
        if isinstance(resumen, dict):   # solo las claves que ya trae (un snapshot viejo puede no tenerlas)
            resumen.update({k: v for k, v in _conteos(data["alertas"]).items() if k in resumen})
    respaldo = data.get("respaldo") is True
    if respaldo or isinstance(data.get("fuentes"), dict):
        f = evaluar_fuentes(data.get("fuentes"), ahora)
        # con Supabase caído no se confirmó nada ahora: como un latido que no se puede leer
        por = list(SEMAFORO) if respaldo else f["degradado_por"]
        data.update(fuentes=f["servicios"], degradado=bool(por), degradado_por=por)
    return data


async def _armar(ahora: datetime | None = None) -> dict:
    ahora = ahora or _ahora()
    async with _cliente(20) as c:
        indices, caudales, alertas, enfen, latidos = await asyncio.gather(
            _leer(c, "indice", "fuente,periodo,valor,categoria,origen"),
            # caudal_actual = última lectura de cada estación (no el historial)
            _leer(c, "caudal_actual",
                  "estacion,rio,departamento,fecha,hora,valor,unidad,umbral_alerta,umbral_emergencia,"
                  "tendencia,estado,lat,lon"),
            _alertas(c, ahora),
            _leer(c, "comunicado_enfen", "anio,numero,extraordinario,fecha,estado,proximo,url",
                  order="fecha.desc", limit="1"),
            _latidos(c),
        )
    def bajo(c):   # umbrales de nivel bajo (vaciante): el de emergencia es menor que el de alerta
        ua, ue = c.get("umbral_alerta"), c.get("umbral_emergencia")
        return ua is not None and ue is not None and ue < ua

    for a in alertas:
        a["oficial"] = alerts.es_oficial(a["tipo"])
    activos = [c for c in caudales if c.get("estado") in ("alerta", "emergencia")]
    en_alerta = [c["estacion"] for c in activos if not bajo(c)]      # ríos crecidos
    nivel_bajo = [c["estacion"] for c in activos if bajo(c)]         # ríos demasiado bajos
    fuentes = evaluar_fuentes(_servicios(latidos), ahora)
    return {
        "generado": ahora.isoformat(timespec="seconds"),
        "indices": indices,
        "enfen": enfen[0] if enfen else None,   # último comunicado oficial (estado del Sistema de Alerta)
        "caudales": caudales,
        "alertas": alertas,
        "resumen": {"caudales": len(caudales), "en_alerta": en_alerta, "nivel_bajo": nivel_bajo,
                    **_conteos(alertas)},
        # claves nuevas al final (los clientes viejos no las leen)
        "fuentes": fuentes["servicios"],
        "degradado": fuentes["degradado"],
        "degradado_por": fuentes["degradado_por"],
        "respaldo": False,   # true solo en el respaldo que get_snapshot sirve con Supabase caído
    }


async def _guardar(r: aioredis.Redis, data: dict) -> None:
    texto = json.dumps(data, ensure_ascii=False)
    await r.set(CLAVE, texto, ex=ajustes().snapshot_ttl)
    await r.set(CLAVE_RESPALDO, texto)


async def refresh_snapshot(client: aioredis.Redis | None = None) -> dict:
    """Trae de Supabase y guarda el snapshot en Redis. Devuelve un resumen corto."""
    data = await _armar()
    async with _redis_ctx(client) as r:
        await _guardar(r, data)
    res = data["resumen"]
    return {"cached": True, **res, "en_alerta": len(res["en_alerta"]), "nivel_bajo": len(res["nivel_bajo"]),
            "degradado": data["degradado"], "degradado_por": data["degradado_por"]}


async def get_snapshot(client: aioredis.Redis | None = None) -> dict:
    """
    El snapshot de Redis (o uno nuevo, o el respaldo con respaldo=true si Supabase no responde),
    puesto al día con la hora del request (_al_dia).
    """
    async with _redis_ctx(client) as r:
        cached = await r.get(CLAVE)
        if cached:
            return _al_dia(json.loads(cached), _ahora())
        try:
            data = await _armar()
        except httpx.HTTPError as e:
            respaldo = await r.get(CLAVE_RESPALDO)
            if respaldo is None:
                raise
            log.warning("Supabase no respondió (%s); se sirve el último snapshot", e)
            data = json.loads(respaldo)
            if isinstance(data, dict):
                data["respaldo"] = True   # nada se pudo confirmar ahora: _al_dia lo da por degradado
            # se re-cachea un rato, con la marca, para que cada request no vuelva a esperar el timeout
            await r.set(CLAVE, json.dumps(data, ensure_ascii=False), ex=RESPALDO_TTL)
            return _al_dia(data, _ahora())
        await _guardar(r, data)
        return data


# ---------------------------------------------------------------------------------------
# GET /health/datos
# ---------------------------------------------------------------------------------------
_reloj = time.monotonic          # reloj del caché (las pruebas lo reemplazan)
_salud: dict = {"datos": None, "vence": 0.0}
_candado_salud: dict = {"loop": None, "candado": None}


def _candado() -> asyncio.Lock:
    """Un candado por event loop (uvicorn tiene uno solo; asyncio.run crea uno en cada corrida)."""
    loop = asyncio.get_running_loop()
    if _candado_salud["loop"] is not loop:
        _candado_salud.update(loop=loop, candado=asyncio.Lock())
    return _candado_salud["candado"]


async def _armar_salud() -> dict:
    """Lee el latido y lo evalúa. No lanza: si no se pudo leer, las fuentes quedan sin confirmar."""
    ahora = _ahora()
    filas, error = [], None
    try:
        async with _cliente(SALUD_TIMEOUT_S) as c:
            filas = await _leer(c, "latido", COLUMNAS_LATIDO, servicio=FILTRO_LATIDO)
    except Exception as e:   # GET /health/datos responde siempre 200: la falla va en el JSON
        log.warning("GET /health/datos: no se pudo leer el latido de las tareas: %s", e)
        error = f"no se pudo leer el latido de las tareas ({type(e).__name__})"
    fuentes = evaluar_fuentes(_servicios(filas), ahora)
    salida = {"estado": "degradado" if fuentes["degradado"] else "ok",
              "generado_en": ahora.isoformat(timespec="seconds"),
              "servicios": fuentes["servicios"],
              "degradado_por": fuentes["degradado_por"]}
    if error:
        salida["error"] = error
    return salida


async def salud_datos() -> dict:
    """
    GET /health/datos: {estado: 'ok' | 'degradado', generado_en, servicios, degradado_por} con la
    misma regla que el snapshot (evaluar_fuentes); 'error' si no se pudo leer el latido. La lectura
    se reusa hasta SALUD_TTL_S segundos después de empezada, también si falló, y con varios requests
    a la vez se hace una sola: Supabase recibe a lo más una consulta por minuto por proceso. No usa
    Redis: responde aunque Redis esté caído.
    """
    if _salud["datos"] is not None and _reloj() < _salud["vence"]:
        return _salud["datos"]
    async with _candado():
        if _salud["datos"] is None or _reloj() >= _salud["vence"]:
            inicio = _reloj()
            _salud["datos"] = await _armar_salud()
            _salud["vence"] = inicio + SALUD_TTL_S
        return _salud["datos"]
