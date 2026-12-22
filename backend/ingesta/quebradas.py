"""
Aviso de corto plazo ante posible activación de quebradas de SENAMHI (huaicos) -> tablas
aviso_quebrada_dia (estado de cada aviso), aviso_quebrada (zonas por distrito) y aviso_quebrada_nivel
(zonas por nivel); la web y la app leen la vista aviso_quebrada_mapa y la función quebrada_en(lon, lat).

Este aviso nunca sube el semáforo de un departamento: no escribe en alerta, y titular.py y push.py no
lo leen. Tampoco se avisa por push: eso necesita una regla por ubicación que está por decidir.

La capa (backend/connectors/senamhi_quebradas.py) tiene solo el último aviso: rige de las 13:00 de Lima
de su fecha a las 13:00 del día siguiente y SENAMHI la cambia entre las ~11:15 y las ~13:50. La tarea
'quebradas' (cada 30 min, celery_app) llama a actualizar(), que:
  1. Comprueba que existan las tablas (la migración 20261222000000_aviso_quebrada puede no estar
     aplicada todavía: el worker se despliega aparte) y lee lo guardado de los avisos de ayer y hoy.
     Sin las tablas deja el latido con la falla 'migracion' y termina con excepción, sin consultar a
     SENAMHI.
  2. Sondea la capa: su fecha y su total de polígonos (~220 bytes).
  3. Decide, con la hora de Lima:
     - capa con el aviso de hoy, o con el de ayer antes de las 13:00 (el que rige): si lo guardado
       tiene la misma fecha y el mismo total, solo lo confirma (visto_hasta). Si no, baja los tres
       niveles (comprimidos) y vuelve a sondear: si la capa cambió entretanto (SENAMHI la está
       renovando) no guarda nada y la lee en la próxima corrida; si los niveles no suman el total de
       la capa (un nivel que no es 2, 3 ni 4), tampoco. Un polígono sin geometría usable se descarta
       (falla 'geometria') y lo demás se guarda. Lo guardado queda incompleto hasta que cambie la capa:
       cada corrida que lo confirma repite la falla (aviso_quebrada_dia.descartados), sin volver a bajarlo.
     - capa con un aviso vencido (el de ayer desde las 13:00, o uno más viejo): no baja nada (la vista
       ya no lo muestra). Hasta las 15:00 es un aviso ("todavía no sale el de hoy"); desde las 15:00 o
       con uno de antes de ayer, la falla 'atrasado'.
     - capa vacía: pide el control, la fecha del aviso de lluvia de 24 h. Si es de hoy y ya son las
       15:00, el aviso de hoy no marcó zonas: 'sin_zonas'. Antes no: SENAMHI publica el de 24 h antes
       que el de quebradas (el 21-12-2026, a las 11:00 y a las ~13:48), así que hasta esa hora la capa
       vacía puede ser todavía la de ayer sin zonas; es un aviso y no se guarda nada de hoy (quebrada_en
       dice 'pendiente' desde las 13:00). Si el control es de ayer y todavía rige el de ayer, confirma
       su 'sin_zonas' si así se guardó. Todo lo demás es falla ('vacia', 'atrasado', 'control') o, solo
       entre las 11:00 y las 15:00, cuando SENAMHI renueva la capa, un aviso: nunca calma. Un aviso
       guardado 'con_zonas' nunca pasa a 'sin_zonas' por una capa vacía.
  4. En una transacción, con un candado para que dos corridas no se pisen: las zonas del aviso leído
     (borra las de esa fecha y las vuelve a armar en la BD, SQL_ZONAS), su fila en aviso_quebrada_dia,
     la confirmación de lo que no cambió, la purga de lo de más de PURGA_DIAS días y el latido. Si dos
     corridas se cruzan (el beat y una suelta, o dos workers), la que empezó antes puede escribir
     después: visto_desde y visto_hasta solo se ensanchan.
     El aviso de ayer se queda hasta su fin (las 13:00 de hoy): la vista y quebrada_en miran la fecha
     del que rige. Cuando la capa ya trae el de hoy, la corrida confirma también el de ayer: SENAMHI
     ya no lo cambia, y sin eso quebrada_en lo daría por no leído a los 90 min.

Zonas por distrito (aviso_quebrada): los polígonos de SENAMHI de cada (nivel, departamento, provincia,
distrito) unidos (ST_MakeValid y ST_Union), sin las partes de menos de 1 ha (MIN_PARTE_M2: astillas de
los bordes) salvo la mayor del distrito, y simplificados a 0,001 grados (TOLERANCIA_DISTRITO, ~110 m,
aunque el borde se corre hasta el doble porque también se quita el vértice de inicio de cada anillo:
quebrada_en da distancia 0 a 225 m o menos, y mira 1 km). Así ningún distrito que SENAMHI marcó se
pierde: el 21-12-2026 Sayan y Lancones tenían solo astillas (151 y 486 m²) y quedaban fuera de
quebrada_en. km2 es el de la unión antes de simplificar (a 0,001 grados el área se corre hasta ~1 % en
los días chicos). El departamento es el canónico ('Áncash'); la provincia y el distrito, los de
SENAMHI legibles y sin tildes (fuente.nombre_lugar). Zonas por nivel (aviso_quebrada_nivel, el mapa):
la unión de los distritos de ese nivel antes de simplificarlos, simplificada a 0,002 grados
(TOLERANCIA_MAPA). Unir los distritos ya simplificados deja rendijas entre ellos (408 huecos nuevos en
el nivel 2 del 21-12-2026) y en la vista costaría ~5 s en cada lectura el día más cargado: por eso se
guarda armada. Medido con PostGIS 3.4 en una PC: el 21-12-2026 (673 polígonos) ~3 s; el 01-12-2026
(14 945) ~20 s.

Resumen del latido 'quebradas':
  via          'geoserver' si el sondeo respondió (es su única fuente); None si no
  fecha        la del aviso que se leyó en esta corrida (ISO); None si no se pudo saber
  estado       'con_zonas' o 'sin_zonas' de esa fecha tras la corrida; None si no hay
  poligonos    total de polígonos de la capa según el sondeo
  nivel_max    nivel más alto de esa fecha (2, 3 o 4); distritos: sus filas de aviso_quebrada;
  km2          y la suma de sus áreas
  rige         fecha del aviso que rige ahora (ISO); rige_estado: su estado guardado (None: no leído)
  descargado   si se bajaron los niveles en esta corrida
  descartados  {motivo: polígonos} que no se pudieron usar; sin_nombre: usados sin algún nombre (los
               dos, de la bajada de esta corrida)
  purgados     avisos (días) borrados por antigüedad
  atribucion   leyenda literal que exigen los términos de uso de SENAMHI
  fallas       'migracion' (faltan las tablas), 'sondeo' (no respondió, otra forma o fecha futura),
               'control' (el aviso de 24 h no respondió, otra forma o fecha futura), 'capa' (un
               nivel no respondió, vino recortado o con otra forma, o los niveles no suman el total),
               'plazo' (no alcanzó el tiempo para leer los niveles), 'cambio' (la capa cambió mientras
               se leía, fuera de 11:00 a 15:00), 'vacia' (capa vacía sin el aviso de hoy publicado, o
               con un aviso guardado con zonas, fuera de 11:00 a 15:00), 'atrasado' (desde las 15:00
               sigue sin el aviso de hoy), 'geometria' (polígonos descartados: lo demás se guardó; se
               repite en cada corrida que confirma ese aviso)
  avisos       detalle de cada falla y de lo que no es falla (capa en renovación, aviso de hoy que
               todavía no sale, departamentos desconocidos)

Con cualquier falla la tarea termina con excepción después de escribir el latido (Celery la marca como
fallida); lo que la corrida pudo confirmar o guardar queda escrito.

Corrida suelta, dentro del contenedor worker:
    docker compose run --rm worker python -m backend.ingesta.quebradas
"""
from __future__ import annotations

import json
import logging
import time
from datetime import date, datetime, timedelta, timezone
from datetime import time as hora
from typing import NamedTuple

from backend.connectors import senamhi_quebradas as fuente
from backend.connectors.senamhi import HORA_PERU
from backend.connectors.senamhi_avisos import ATRIBUCION
from backend.db import conectar
from backend.ingesta.departamentos import nombre_departamento
from backend.ingesta.guardar import SQL_LATIDO

log = logging.getLogger(__name__)

SERVICIO = "quebradas"
PURGA_DIAS = 60
MIN_PARTE_M2 = 10_000          # 1 ha
TOLERANCIA_DISTRITO = 0.001    # grados (~110 m)
TOLERANCIA_MAPA = 0.002        # grados (~220 m)
RENUEVA = (hora(11, 0), hora(15, 0))   # SENAMHI cambia la capa entre las ~11:15 y las ~13:50 de Lima
ATRASADO_DESDE = hora(15, 0)           # sin el aviso de hoy a esta hora: falla 'atrasado'
MAX_AVISOS = 20
# No se empieza otro pedido pasados estos segundos desde el inicio: con la GeoServer colgada cada uno
# cuesta hasta ~82 s (peor_s(fuente.INTENTOS)), así que el último termina antes de ~262 s y la escritura
# (~20 s el día más cargado) tiene ~158 s hasta el soft de 420 s (backend/tareas.py).
PLAZO_S = 180
_reloj = time.monotonic   # las pruebas lo reemplazan

# La migración puede no estar aplicada todavía (el worker se despliega aparte).
SQL_HAY_TABLAS = ("select to_regclass('public.aviso_quebrada_dia') is not null "
                  "and to_regclass('public.aviso_quebrada') is not null "
                  "and to_regclass('public.aviso_quebrada_nivel') is not null")
AVISO_SIN_TABLAS = ("aviso_quebrada_dia / aviso_quebrada / aviso_quebrada_nivel: faltan las tablas (aplicar la "
                    "migración 20261222000000_aviso_quebrada); no se consultó ni se guardó nada")
SQL_GUARDADOS = ("select fecha, estado, poligonos, distritos, nivel_max, km2, descartados from aviso_quebrada_dia "
                 "where fecha >= %s")
# Primera sentencia de la transacción de escritura: pone en serie el beat y una corrida suelta.
SQL_CANDADO = "select pg_advisory_xact_lock(hashtext('quebradas'))"
SQL_BORRAR = """
with z as (delete from aviso_quebrada where fecha = %(fecha)s returning 1),
     n as (delete from aviso_quebrada_nivel where fecha = %(fecha)s returning 1)
select (select count(*) from z), (select count(*) from n)
"""
# Un nivel por vez (el más pesado del año: 7194 polígonos y 12,7 MB). poligonos: JSON
# [{"n": nivel, "d": departamento, "p": provincia, "t": distrito, "g": "<GeoJSON>"}]. Los CTE van
# materialized: sin eso Postgres repite la unión y la simplificación en cada uso (35 s en vez de 7 el
# día más cargado). limpio deja la parte mayor de cada distrito aunque mida menos de min_m2 (un distrito
# marcado nunca se pierde) y km2 se mide ahí, antes de simplificar.
SQL_ZONAS = """
with crudo as materialized (
  select r.n as nivel, r.d as departamento, r.p as provincia, r.t as distrito,
         st_collectionextract(st_makevalid(st_force2d(st_setsrid(st_geomfromgeojson(r.g), 4326))), 3) as geom
  from jsonb_to_recordset(%(poligonos)s::jsonb) as r(n smallint, d text, p text, t text, g text)
), unido as materialized (
  select nivel, departamento, provincia, distrito, st_union(geom) as geom
  from crudo
  group by nivel, departamento, provincia, distrito
), limpio as materialized (
  select u.nivel, u.departamento, u.provincia, u.distrito, l.geom
  from unido u
  cross join lateral (
    select st_multi(st_collect(p.geom)) as geom
    from st_dump(u.geom) p
    where st_area(p.geom::geography) >= least(%(min_m2)s,
      (select max(st_area(x.geom::geography)) from st_dump(u.geom) x))
  ) l
  where l.geom is not null
), zonas as (
  insert into aviso_quebrada (fecha, nivel, departamento, provincia, distrito, km2, geom)
  select %(fecha)s, l.nivel, l.departamento, l.provincia, l.distrito, st_area(l.geom::geography) / 1e6, s.geom
  from limpio l
  cross join lateral (
    select st_multi(st_collectionextract(st_makevalid(st_simplifypreservetopology(l.geom, %(tolerancia)s)), 3))
           as geom
  ) s
  where not st_isempty(s.geom)
  returning 1
), niveles as (
  insert into aviso_quebrada_nivel (fecha, nivel, distritos, km2, geom)
  select %(fecha)s, u.nivel, u.distritos, st_area(u.geom::geography) / 1e6,
         st_multi(st_collectionextract(st_makevalid(st_simplifypreservetopology(u.geom, %(tolerancia_mapa)s)), 3))
  from (select nivel, count(*) as distritos, st_union(geom) as geom from limpio group by nivel) u
  returning 1
)
select (select count(*) from zonas), (select count(*) from niveles)
"""
# El estado del aviso de esa fecha con los totales de sus zonas ya guardadas. visto_desde se queda si
# el aviso sigue igual (mismo estado y total) y vuelve a empezar si cambió. Una corrida que empezó antes
# que otra puede escribir después (el candado la hace esperar) con un `ahora` anterior: por eso
# least/greatest, y visto_hasta nunca queda antes de visto_desde.
SQL_DIA = """
insert into aviso_quebrada_dia as d (fecha, estado, poligonos, descartados, distritos, nivel_max, km2, visto_desde,
                                     visto_hasta)
select %(fecha)s, %(estado)s, %(poligonos)s, %(descartados)s, count(*), max(q.nivel), coalesce(sum(q.km2), 0),
       %(ahora)s, %(ahora)s
from aviso_quebrada q
where q.fecha = %(fecha)s
on conflict (fecha) do update set
  estado = excluded.estado, poligonos = excluded.poligonos, descartados = excluded.descartados,
  distritos = excluded.distritos, nivel_max = excluded.nivel_max, km2 = excluded.km2,
  visto_desde = case when (d.estado, d.poligonos) = (excluded.estado, excluded.poligonos)
                     then least(d.visto_desde, excluded.visto_desde)
                     else excluded.visto_desde end,
  visto_hasta = greatest(d.visto_hasta, excluded.visto_hasta)
returning distritos, nivel_max, km2
"""
SQL_CONFIRMAR = ("update aviso_quebrada_dia set visto_hasta = %(ahora)s "
                 "where fecha = any(%(fechas)s) and visto_hasta < %(ahora)s")
SQL_PURGA = """
with z as (delete from aviso_quebrada where fecha < %(limite)s returning 1),
     n as (delete from aviso_quebrada_nivel where fecha < %(limite)s returning 1),
     d as (delete from aviso_quebrada_dia where fecha < %(limite)s returning 1)
select (select count(*) from d)
"""

_CLAVES = ("via", "fecha", "estado", "poligonos", "nivel_max", "distritos", "km2", "rige", "rige_estado",
           "descargado", "sin_nombre", "purgados")


class Guardado(NamedTuple):
    """Lo que aviso_quebrada_dia ya tiene de una fecha."""
    estado: str
    poligonos: int
    distritos: int
    nivel_max: int | None
    km2: float
    descartados: int = 0   # polígonos de la capa que no se guardaron (sin geometría usable)


class Decision(NamedTuple):
    accion: str               # 'bajar', 'confirmar', 'sin_zonas' o 'nada'
    fecha: date | None        # la del aviso leído (None si no se pudo saber)
    falla: str | None = None
    aviso: str | None = None


def _error(e: Exception) -> str:
    return f"{type(e).__name__}: {e}"


def _recortar(lista: list[str], maximo: int = MAX_AVISOS) -> list[str]:
    if len(lista) <= maximo:
        return lista
    return lista[:maximo] + [f"... y {len(lista) - maximo} más"]


def _resumen(fallas: list[str], avisos: list[str], **datos) -> dict:
    """El resumen del latido, siempre con todas las claves (None = no se supo en esta corrida)."""
    base = {**dict.fromkeys(_CLAVES), "descartados": {}}
    return {**base, **datos, "atribucion": ATRIBUCION, "fallas": fallas, "avisos": _recortar(avisos)}


def _latido(resumen: dict) -> None:
    """Latido en su propia transacción (cuando no hay nada más que escribir)."""
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_LATIDO, (SERVICIO, json.dumps(resumen)))


def _leer_bd(desde: date) -> dict[date, Guardado] | None:
    """{fecha: Guardado} desde esa fecha; None si faltan las tablas de la migración."""
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_HAY_TABLAS)
        fila = cur.fetchone()
        if not (fila and fila[0]):
            return None
        cur.execute(SQL_GUARDADOS, (desde,))
        return {fecha: Guardado(*resto) for fecha, *resto in cur.fetchall()}


def _dia(d: date) -> str:
    return d.strftime("%d-%m-%Y")


def rige(ahora: datetime) -> date:
    """Fecha del aviso que rige en `ahora` (con zona): el de hoy desde las 13:00 de Lima; antes, el de ayer."""
    return (ahora.astimezone(HORA_PERU) - timedelta(hours=13)).date()


def renovando(ahora: datetime) -> bool:
    """¿Es la hora en que SENAMHI renueva la capa (RENUEVA, hora de Lima)?"""
    return RENUEVA[0] <= ahora.astimezone(HORA_PERU).time() < RENUEVA[1]


def decidir_capa(sondeo: fuente.Sondeo, guardados: dict[date, Guardado], ahora: datetime) -> Decision:
    """Qué hacer con una capa que trae polígonos (sondeo.total > 0)."""
    local = ahora.astimezone(HORA_PERU)
    hoy, fecha = local.date(), sondeo.fecha
    if fecha > hoy:
        return Decision("nada", None, "sondeo", f"sondeo: la capa trae un aviso del {_dia(fecha)}, de mañana")
    if ahora >= fuente.vigencia(fecha)[1]:
        texto = (f"capa: sigue con el aviso del {_dia(fecha)}, que venció; todavía no sale el de hoy (no se "
                 "muestra nada)")
        atrasado = local.time() >= ATRASADO_DESDE or fecha < hoy - timedelta(days=1)
        return Decision("nada", fecha, "atrasado" if atrasado else None, texto)
    g = guardados.get(fecha)
    if g is not None and g.estado == "con_zonas" and g.poligonos == sondeo.total:
        return Decision("confirmar", fecha)
    return Decision("bajar", fecha)


def decidir_vacia(control: date, guardados: dict[date, Guardado], ahora: datetime) -> Decision:
    """Qué hacer con una capa vacía, según la fecha del aviso de lluvia de 24 h (`control`)."""
    local = ahora.astimezone(HORA_PERU)
    hoy = local.date()
    ayer = hoy - timedelta(days=1)
    falla_vacia = None if renovando(ahora) else "vacia"
    if control > hoy:
        return Decision("nada", None, "control", f"control: el aviso de 24 h es del {_dia(control)}, de mañana")
    if control == hoy:
        g = guardados.get(hoy)
        if g is not None and g.estado == "con_zonas":
            return Decision("nada", hoy, falla_vacia,
                            f"capa: vino vacía y el aviso de hoy ya se guardó con {g.poligonos} polígonos: se "
                            "conservan")
        if g is not None:
            return Decision("confirmar", hoy)
        # El de 24 h sale antes que el de quebradas: hasta las 15:00 la capa vacía puede ser la de ayer.
        if local.time() < ATRASADO_DESDE:
            return Decision("nada", hoy, None,
                            "capa: vino vacía con el aviso de 24 h de hoy, pero el de quebradas sale después "
                            "(SENAMHI cambia la capa hasta las ~13:50): no se da por 'sin_zonas' antes de las 15:00")
        return Decision("sin_zonas", hoy)
    if control == ayer:
        if ahora < fuente.vigencia(ayer)[1]:   # todavía rige el de ayer
            g = guardados.get(ayer)
            if g is not None and g.estado == "sin_zonas":
                return Decision("confirmar", ayer)
            cual = "se guardó con zonas: se conservan" if g is not None else "no se llegó a leer"
            return Decision("nada", ayer, falla_vacia,
                            f"capa: vino vacía con el aviso de 24 h de ayer, y el aviso de ayer {cual}; no se da "
                            "por calma")
        atrasado = local.time() >= ATRASADO_DESDE
        return Decision("nada", None, "atrasado" if atrasado else None,
                        "capa: vino vacía y todavía no sale el aviso de hoy (el de 24 h es de ayer)")
    return Decision("nada", None, "atrasado",
                    f"capa: vino vacía y el aviso de 24 h es del {_dia(control)}: SENAMHI no publica desde entonces")


def _a_tiempo(inicio: float) -> bool:
    return _reloj() - inicio <= PLAZO_S


def _filas_zonas(nivel: fuente.Nivel, avisos: list[str], desconocidos: set[str]) -> str:
    """Los polígonos de un nivel como el JSON de SQL_ZONAS, con el departamento canónico."""
    filas = []
    for p in nivel.poligonos:
        departamento = nombre_departamento(p.departamento) if p.departamento else None
        if departamento is None and p.departamento:
            if p.departamento not in desconocidos:
                desconocidos.add(p.departamento)
                avisos.append(f"departamento desconocido: {p.departamento!r} (queda como viene)")
            departamento = p.departamento
        filas.append({"n": p.nivel, "d": departamento or "", "p": p.provincia, "t": p.distrito, "g": p.geometria})
    return json.dumps(filas, ensure_ascii=False)


def _bajar(sondeo: fuente.Sondeo, inicio: float, ahora: datetime, fallas: list[str],
           avisos: list[str]) -> list[fuente.Nivel] | None:
    """
    Los tres niveles del aviso del sondeo, comprobados contra un segundo sondeo; None (con la falla o
    el aviso anotados) si no se pudieron leer enteros o la capa cambió mientras tanto.
    """
    falla_cambio = None if renovando(ahora) else "cambio"
    niveles: list[fuente.Nivel] = []
    for n in fuente.NIVELES:
        if not _a_tiempo(inicio):
            fallas.append("plazo")
            avisos.append(f"capa: no se pidió el nivel {n} (la tarea ya lleva más de {PLAZO_S} s); se lee en la "
                          "próxima corrida")
            return None
        try:
            niveles.append(fuente.leer_nivel(n, sondeo.fecha))
        except fuente.CapaEnCambio as e:
            if falla_cambio:
                fallas.append(falla_cambio)
            avisos.append(f"capa: cambió mientras se leía ({e}); se lee en la próxima corrida")
            return None
        except Exception as e:
            fallas.append("capa")
            avisos.append(f"capa: nivel {n}: {_error(e)}")
            return None
    if not _a_tiempo(inicio):
        fallas.append("plazo")
        avisos.append(f"capa: no se volvió a sondear (la tarea ya lleva más de {PLAZO_S} s); se lee en la próxima "
                      "corrida")
        return None
    try:
        otra = fuente.sondeo()
    except Exception as e:
        fallas.append("sondeo")
        avisos.append(f"sondeo: el segundo no respondió ({_error(e)}); no se guarda lo bajado")
        return None
    if otra != sondeo:
        if falla_cambio:
            fallas.append(falla_cambio)
        avisos.append(f"capa: cambió mientras se leía ({sondeo.total} polígonos del {_dia(sondeo.fecha)} y después "
                      f"{otra.total}" + (f" del {_dia(otra.fecha)}" if otra.fecha else "") + "); se lee en la próxima "
                      "corrida")
        return None
    suma = sum(nv.total for nv in niveles)
    if suma != sondeo.total:
        fallas.append("capa")
        avisos.append(f"capa: los niveles 2, 3 y 4 suman {suma} polígonos y la capa tiene {sondeo.total}: hay "
                      "polígonos de otro nivel; no se guarda nada")
        return None
    if not any(nv.poligonos for nv in niveles):
        fallas.append("capa")
        avisos.append(f"capa: ninguno de sus {sondeo.total} polígonos tiene una geometría usable; no se guarda nada")
        return None
    return niveles


def actualizar(ahora: datetime | None = None) -> dict:
    """Tarea 'quebradas' (Celery la llama sin argumentos; `ahora` (UTC) es para las pruebas)."""
    ahora = ahora or datetime.now(timezone.utc)
    inicio = _reloj()
    hoy = ahora.astimezone(HORA_PERU).date()
    ayer = hoy - timedelta(days=1)
    fallas: list[str] = []
    avisos: list[str] = []

    guardados = _leer_bd(ayer)
    if guardados is None:
        _latido(_resumen(["migracion"], [AVISO_SIN_TABLAS]))
        log.error("Quebradas SENAMHI: %s", AVISO_SIN_TABLAS)
        raise RuntimeError(f"Quebradas SENAMHI: {AVISO_SIN_TABLAS}")

    # 1) Sondeo y decisión (los pedidos van antes de abrir la transacción: no se deja una transacción
    #    esperando la red).
    via = sondeo = None
    decision = Decision("nada", None)
    try:
        sondeo = fuente.sondeo()
        via = "geoserver"
    except Exception as e:
        fallas.append("sondeo")
        avisos.append(f"sondeo: {_error(e)}")
    if sondeo is not None and sondeo.total > 0:
        decision = decidir_capa(sondeo, guardados, ahora)
    elif sondeo is not None:
        try:
            decision = decidir_vacia(fuente.control(), guardados, ahora)
        except Exception as e:
            fallas.append("control")
            avisos.append(f"control: el aviso de 24 h no se pudo leer ({_error(e)}); la capa vacía no se da por "
                          "calma")
    if decision.falla:
        fallas.append(decision.falla)
    if decision.aviso:
        avisos.append(decision.aviso)

    niveles = None
    if decision.accion == "bajar":
        niveles = _bajar(sondeo, inicio, ahora, fallas, avisos)
    descartados: dict[str, int] = {}
    sin_nombre = None
    if niveles:
        for nv in niveles:
            for motivo, cuantos in nv.descartados.items():
                descartados[motivo] = descartados.get(motivo, 0) + cuantos
        sin_nombre = sum(nv.sin_nombre for nv in niveles)
        if descartados:
            fallas.append("geometria")
            avisos.append("capa: polígonos descartados: "
                          + ", ".join(f"{motivo} ({cuantos})" for motivo, cuantos in sorted(descartados.items()))
                          + "; lo demás se guardó")
        if sin_nombre:
            avisos.append(f"capa: {sin_nombre} polígonos sin departamento, provincia o distrito (se guardan igual)")

    # 2) Escritura y latido en una sola transacción, con el candado.
    fecha = decision.fecha
    estado = totales = None
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_CANDADO)
        confirmar: list[date] = []
        if niveles or decision.accion == "sin_zonas":
            estado = "con_zonas" if niveles else "sin_zonas"
            cur.execute(SQL_BORRAR, {"fecha": fecha})
            desconocidos: set[str] = set()
            for nv in niveles or ():
                if nv.poligonos:
                    cur.execute(SQL_ZONAS, {"fecha": fecha, "poligonos": _filas_zonas(nv, avisos, desconocidos),
                                            "min_m2": MIN_PARTE_M2, "tolerancia": TOLERANCIA_DISTRITO,
                                            "tolerancia_mapa": TOLERANCIA_MAPA})
            cur.execute(SQL_DIA, {"fecha": fecha, "estado": estado, "poligonos": sondeo.total if niveles else 0,
                                  "descartados": sum(descartados.values()), "ahora": ahora})
            totales = cur.fetchone()
        elif fecha in guardados:
            g = guardados[fecha]
            estado, totales = g.estado, (g.distritos, g.nivel_max, g.km2)
            if decision.accion == "confirmar":
                confirmar.append(fecha)
                # la capa no cambió y no se vuelve a bajar: lo guardado sigue incompleto
                if g.descartados:
                    fallas.append("geometria")
                    avisos.append(f"capa: el aviso guardado deja fuera {g.descartados} de sus {g.poligonos} "
                                  "polígonos (sin geometría usable): no están en el mapa ni en quebrada_en")
        # Con el aviso de hoy ya publicado, el de ayer no cambia más: sigue leído hasta su fin.
        if fecha == hoy and ayer in guardados:
            confirmar.append(ayer)
        if confirmar:
            cur.execute(SQL_CONFIRMAR, {"fechas": confirmar, "ahora": ahora})
        cur.execute(SQL_PURGA, {"limite": hoy - timedelta(days=PURGA_DIAS)})
        purgados = cur.fetchone()[0]
        estados = {f: g.estado for f, g in guardados.items()}
        if fecha is not None and estado is not None:
            estados[fecha] = estado
        vigente = rige(ahora)
        distritos, nivel_max, km2 = totales if totales else (None, None, None)
        resumen = _resumen(
            fallas, avisos, via=via, fecha=fecha.isoformat() if fecha else None, estado=estado,
            poligonos=sondeo.total if sondeo else None, nivel_max=nivel_max, distritos=distritos,
            km2=round(km2, 1) if km2 is not None else None, rige=vigente.isoformat(),
            rige_estado=estados.get(vigente), descargado=niveles is not None, descartados=descartados,
            sin_nombre=sin_nombre, purgados=purgados)
        cur.execute(SQL_LATIDO, (SERVICIO, json.dumps(resumen)))

    # El latido ya registró las fallas (y lo que se pudo se guardó); la excepción hace que Celery marque
    # la tarea como fallida.
    if fallas:
        raise RuntimeError(f"Quebradas SENAMHI ({', '.join(fallas)}): " + " | ".join(avisos))
    if avisos:
        log.warning("Quebradas SENAMHI con avisos: %s", resumen)
    else:
        log.info("Quebradas SENAMHI: %s", resumen)
    return resumen


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s %(message)s")
    actualizar()
