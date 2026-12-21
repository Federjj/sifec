"""
Escritura de una Pasada en Supabase, en una sola transacción. Su primera sentencia es un candado
(SQL_CANDADO): con dos workers (Railway y uno local) o con las dos corridas del arranque, dos
ingestas no intercalan el borrado y la inserción de las mismas alertas.

Regla de las alertas de ríos (caudal, nivel_bajo): se tocan solo si ANA respondió de verdad
(Pasada.caudales no es None: alguna fecha trajo el reporte completo y el pedido de hoy no falló, ver
recolectar.py). Si ANA no respondió o respondió casi vacío, sus alertas se quedan tal cual: no es
un "todo normal", y la vista alerta_actual deja de mostrarlas sola 7 h después de escritas. Si
respondió, se reemplazan las de las estaciones que se volvieron a evaluar (con dato); la de una
estación que no vino se queda, y las que no se refrescan en SIN_DATOS_HORAS se borran. Tampoco
cuenta como re-evaluada la estación que vino con una lectura de un día anterior al de su última
lectura guardada (lecturas_atrasadas: hoy ya había medido y el reporte de hoy llegó sin ella):
con la de ayer, la alerta de hoy se borraría sin reemplazo. Cada alerta lleva el
punto de su estación (geom) y si llega a la ciudad de referencia de su departamento
(alerta.en_capital, ver en_capital()); desde, hasta y cobertura quedan en null. Las de lluvia
las escribe la tarea lluvia_nacional (backend/ingesta/lluvia_nacional.py).

Todo lo de ANA (lectura_caudal y las alertas de ríos) lo escribe escribir_ana(), dentro de una
transacción que ya tomó SQL_CANDADO: la usan la ingesta (guardar) y la tarea 'ana' (relevo_ana.py),
con el mismo candado, así un relevo en un worker y una ingesta en otro van en serie. Si el relevo
está fresco la ingesta no consulta a ANA (Pasada.caudales queda en None) y no toca nada de ANA.

Serie del ICEN (icen_serie, para el gráfico): se guardan los últimos meses del IGP, con la
categoría que calcula SIFEC (igp.categoria; la de los meses del ENFEN es la oficial de la
tabla de su informe). El latido cuenta en 'icen_serie' los meses escritos (insertados o
cambiados), no los enviados: la ingesta reenvía los mismos cada hora. Si la migración de
la tabla todavía no se aplicó, la serie se salta con un aviso y el resto de la pasada se
guarda igual.

Resumen del latido 'ingesta': estaciones, lluvia (filas de la serie), caudal (lecturas de ANA
guardadas; None = ANA no respondió o la lee el relevo), alertas (alertas de ríos escritas; None = no
se tocaron), icen_serie, fallas y avisos; si el relevo de ANA estaba fresco, además
ana = {"relevo": escritor de su latido, "ts": hora de su latido} (y ninguna falla de ANA).

Latido de cada tarea (SQL_LATIDO, lo usan todas): al resumen que manda la tarea se le agregan
  ok_en           hora (la de latido.ts) de la última corrida sin fallas: esta si no tiene; si
                  tiene, la de la fila anterior (null si nunca hubo una)
  fallando_desde  desde cuándo falla sin interrupción: null si esta corrida no tiene fallas; si
                  tiene, el de la fila anterior o, si no había, la hora de esta corrida
  escritor        application_name de la conexión: qué worker escribió el latido
"Sin fallas" es que resumen.fallas falte, no sea una lista o esté vacía. Las horas son now() de
la transacción en ISO 8601. Con dos workers el latido es del último que escribió: escritor lo dice.
"""
from __future__ import annotations

import json
import logging

from backend import alerts
from backend.db import conectar
from backend.ingesta.departamentos import (CIUDAD_CERCA_KM, CIUDAD_REFERENCIA, CIUDAD_RIO_KM, DEPARTAMENTOS,
                                           RIO_CIUDAD_KM, km_a_la_ciudad)
from backend.ingesta.recolectar import Pasada

log = logging.getLogger(__name__)

SIN_DATOS_HORAS = 6

SQL_ESTACION = (
    "insert into estacion (cod,nombre,tipo,categoria,estado,departamento,geom) "
    "values (%s,%s,%s,%s,%s,%s, ST_SetSRID(ST_MakePoint(%s,%s),4326)) "
    "on conflict (cod) do update set nombre=excluded.nombre, tipo=excluded.tipo, "
    "categoria=excluded.categoria, estado=excluded.estado, "
    "departamento=excluded.departamento, geom=excluded.geom"
)
# SENAMHI corrige la última hora en la siguiente consulta: se actualiza si cambió.
SQL_LLUVIA = (
    "insert into lectura_lluvia (cod,ts,medido_en,precip_mm,temp_c) values (%s,%s,%s,%s,%s) "
    "on conflict (cod,ts) do update set medido_en=excluded.medido_en, "
    "precip_mm=excluded.precip_mm, temp_c=excluded.temp_c "
    "where (lectura_lluvia.medido_en, lectura_lluvia.precip_mm, lectura_lluvia.temp_c) "
    "is distinct from (excluded.medido_en, excluded.precip_mm, excluded.temp_c)"
)
SQL_CAUDAL = (
    "insert into lectura_caudal (estacion,rio,departamento,provincia,fecha,hora,valor,unidad,"
    "umbral_alerta,umbral_emergencia,tendencia,estado,geom) "
    "values (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s, ST_SetSRID(ST_MakePoint(%s,%s),4326)) "
    # clave (estacion, rio, fecha, hora): hay nombres repetidos. Si la misma lectura vuelve
    # con otro valor, umbral o estado (p. ej. al cambiar la regla de vaciante), se corrige.
    "on conflict (estacion,rio,fecha,hora) do update set valor=excluded.valor, "
    "umbral_alerta=excluded.umbral_alerta, umbral_emergencia=excluded.umbral_emergencia, "
    "tendencia=excluded.tendencia, estado=excluded.estado, departamento=excluded.departamento "
    "where (lectura_caudal.valor, lectura_caudal.umbral_alerta, lectura_caudal.umbral_emergencia, "
    "lectura_caudal.tendencia, lectura_caudal.estado, lectura_caudal.departamento) is distinct from "
    "(excluded.valor, excluded.umbral_alerta, excluded.umbral_emergencia, excluded.tendencia, "
    "excluded.estado, excluded.departamento)"
)
SQL_INDICE = (
    "insert into indice (fuente,periodo,valor,categoria,origen) values (%s,%s,%s,%s,%s) "
    "on conflict (fuente) do update set periodo=excluded.periodo, valor=excluded.valor, "
    "categoria=excluded.categoria, origen=excluded.origen, ts_captura=now()"
)
# El ICEN llega del IGP (cada hora, a veces meses atrasado) y del Informe Técnico ENFEN:
# se queda el mes más nuevo. En el mismo mes cada origen solo refresca el suyo, y nunca
# se retrocede a un mes más viejo (ni siquiera desde el mismo origen).
SQL_ICEN = SQL_INDICE + (
    " where excluded.periodo > indice.periodo"
    " or (excluded.periodo = indice.periodo and excluded.origen = indice.origen)"
)
# El ICEN_TMP solo sale del Informe Técnico ENFEN: se refresca el mismo mes, pero nunca
# retrocede (una fuente atrasada no lo pisa con el de un informe más viejo).
SQL_ICEN_TMP = SQL_INDICE + " where excluded.periodo >= indice.periodo"
# Serie mensual del ICEN (tabla icen_serie). Un mes del ENFEN (Informe Técnico) nunca lo
# pisa el IGP; el IGP completa los meses que el ENFEN no trae y corrige los suyos; un
# informe nuevo corrige al anterior. Si el mes no cambió no se reescribe: ts_captura dice
# cuándo llegó el valor vigente, y el rowcount del executemany cuenta solo los meses
# insertados o cambiados. Las filas van en orden de mes (así la ingesta y la tarea enfen
# bloquean las filas en el mismo orden y no se trancan si coinciden).
SQL_ICEN_SERIE = (
    "insert into icen_serie (mes,valor,categoria,origen) values (%s,%s,%s,%s) "
    "on conflict (mes) do update set valor=excluded.valor, categoria=excluded.categoria, "
    "origen=excluded.origen, ts_captura=now() "
    "where (excluded.origen = 'ENFEN' or icen_serie.origen = excluded.origen) "
    "and (icen_serie.valor, icen_serie.categoria, icen_serie.origen) "
    "is distinct from (excluded.valor, excluded.categoria, excluded.origen)"
)
# La migración de icen_serie puede no estar aplicada todavía (el worker se despliega aparte).
SQL_HAY_ICEN_SERIE = "select to_regclass('public.icen_serie') is not null"
AVISO_SIN_SERIE = "icen_serie: falta la tabla (migración pendiente); la serie del ICEN no se guardó"
# Primera sentencia de la transacción, siempre: pone en serie las ingestas y el relevo de ANA
# (relevo_ana.py usa el mismo). Se suelta al commit.
SQL_CANDADO = "select pg_advisory_xact_lock(hashtext('ingesta'))"
# Un resumen "tiene fallas" si 'fallas' es una lista no vacía (jsonb_typeof va antes que
# jsonb_array_length, que da error con lo que no es una lista).
_HAY_FALLAS = ("(case when jsonb_typeof({r} -> 'fallas') = 'array' "
               "then jsonb_array_length({r} -> 'fallas') > 0 else false end)")
# Cuándo corrió de verdad cada tarea (el frontend avisa "sin actualizar" si se detiene), con
# ok_en, fallando_desde y escritor (ver el docstring). Parámetros: servicio, resumen (JSON). La
# primera vez (insert) ok_en y fallando_desde salen solo de esta corrida; después (on conflict),
# latido.resumen es la fila anterior y excluded.resumen la de esta corrida con esos dos valores ya
# puestos, y con fallas se toman los anteriores (fallando_desde: si había).
SQL_LATIDO = (
    "insert into latido (servicio, ts, resumen) "
    "select servicio, now(), resumen || jsonb_build_object("
    f"'ok_en', case when {_HAY_FALLAS.format(r='resumen')} then null else now() end, "
    f"'fallando_desde', case when {_HAY_FALLAS.format(r='resumen')} then now() end, "
    "'escritor', current_setting('application_name', true)) "
    "from (values (%s::text, %s::jsonb)) as nuevo (servicio, resumen) "
    "on conflict (servicio) do update set ts = now(), resumen = excluded.resumen || jsonb_build_object("
    f"'ok_en', case when {_HAY_FALLAS.format(r='excluded.resumen')} "
    "then latido.resumen -> 'ok_en' else excluded.resumen -> 'ok_en' end, "
    f"'fallando_desde', case when {_HAY_FALLAS.format(r='excluded.resumen')} "
    "then coalesce(nullif(latido.resumen -> 'fallando_desde', 'null'), excluded.resumen -> 'fallando_desde') end)"
)
SQL_BORRAR_ALERTAS = (
    "delete from alerta where tipo = %s "
    "and (referencia = any(%s) or ts < now() - make_interval(hours => %s))"
)
# Fecha de la última lectura guardada de cada estación de ANA (caudal_actual solo mira ayer y hoy,
# fecha de Perú). lectura_caudal.fecha es la del reporte en que vino la lectura, nunca futura.
SQL_FECHA_ULTIMA_LECTURA = "select estacion, rio, fecha from caudal_actual"
# Sin punto ni en_capital. Ya no lo usa ninguna tarea (avisos.py escribe con su SQL_ALERTA_AVISO, con
# desde, hasta, cobertura y en_capital); se conserva con sus siete parámetros. Las de ríos van con
# SQL_ALERTA_RIO.
SQL_ALERTA = (
    "insert into alerta (tipo,referencia,zona,nivel,detalle,valor,umbral) "
    "values (%s,%s,%s,%s,%s,%s,%s)"
)
# Alertas de ríos de ANA (caudal y nivel_bajo): con el punto de la estación (sin punto, geom
# queda en null) y alerta.en_capital.
SQL_ALERTA_RIO = (
    "insert into alerta (tipo,referencia,zona,nivel,detalle,valor,umbral,geom,en_capital) "
    "values (%s,%s,%s,%s,%s,%s,%s, ST_SetSRID(ST_MakePoint(%s,%s),4326), %s)"
)
# rio_cauce es de una migración aparte (la carga backend/mapas/cargar_cauces.py): sin la tabla, la
# consulta de abajo tumbaría la transacción entera.
SQL_HAY_CAUCES = "select to_regclass('public.rio_cauce') is not null"
# ¿El trazo del río de la estación pasa a %s m o menos de la ciudad? El río se cruza como en la
# vista rio_cauce_senal: mismo río de ANA y la estación en su lista (hay estaciones homónimas en
# ríos distintos). Parámetros: río, estación, lon y lat de la ciudad, metros.
SQL_RIO_POR_LA_CIUDAD = (
    "select exists (select 1 from rio_cauce where rio = %s and %s = any (estaciones) "
    "and st_dwithin(geom::geography, st_setsrid(st_makepoint(%s, %s), 4326)::geography, %s))"
)


def _filas_caudal(p: Pasada) -> list[tuple]:
    return [(c.estacion, c.rio, c.departamento or None, c.provincia, fecha, c.hora,
             c.valor, c.unidad, c.umbral_alerta, c.umbral_emergencia, c.tendencia, c.estado,
             c.lon, c.lat)
            for fecha, c in (p.caudales or []) if c.lat is not None and c.lon is not None]


def lecturas_atrasadas(cur, caudales: list[tuple]) -> set[str]:
    """
    Referencias de alerta de las estaciones que en esta pasada traen (con dato) una lectura de un día
    anterior al de su última lectura guardada: hoy ANA ya las había reportado y el reporte de hoy
    llegó sin ellas (casi vacío o incompleto), así que solo vino la de ayer. Se compara solo la
    fecha del reporte, no la hora: una corrección de ANA dentro del mismo día no las frena.
    """
    cur.execute(SQL_FECHA_ULTIMA_LECTURA)
    guardada = {(estacion, rio): fecha for estacion, rio, fecha in cur.fetchall()}
    return {alerts.referencia_caudal(c) for fecha, c in caudales
            if c.valor is not None and guardada.get((c.estacion, c.rio), fecha) > fecha}


def en_capital(a: dict, rio_por_la_ciudad) -> bool | None:
    """
    alerta.en_capital de una alerta de río de ANA (la regla, en departamentos.CIUDAD_CERCA_KM):
    None sin el punto de la estación; True si la estación está a CIUDAD_CERCA_KM o menos de la
    ciudad de referencia de su departamento, o a CIUDAD_RIO_KM o menos y rio_por_la_ciudad(a) (el
    trazo de su río pasa a RIO_CIUDAD_KM o menos de la ciudad; solo se pregunta en ese caso);
    False si no, también sin departamento conocido (no hay ciudad a la que llegar).
    """
    lat, lon = a.get("lat"), a.get("lon")
    if lat is None or lon is None:
        return None
    km = km_a_la_ciudad(a.get("zona"), lat, lon)
    if km is None:
        return False
    if km <= CIUDAD_CERCA_KM:
        return True
    return km <= CIUDAD_RIO_KM and rio_por_la_ciudad(a)


def filas_alerta_rio(cur, alertas: list[dict]) -> list[tuple]:
    """
    Parámetros de SQL_ALERTA_RIO (alertas de alerts.evaluar_caudal). Pregunta a la BD por el trazo
    del río solo para las estaciones que lo necesitan, y por la tabla rio_cauce una vez (sin la
    tabla, una estación lejos de la ciudad no llega a ella).
    """
    hay_cauces = None

    def rio_por_la_ciudad(a: dict) -> bool:
        nonlocal hay_cauces
        if hay_cauces is None:
            cur.execute(SQL_HAY_CAUCES)
            fila = cur.fetchone()
            hay_cauces = bool(fila and fila[0])
        if not hay_cauces:
            return False
        _, lat, lon = CIUDAD_REFERENCIA[a["zona"]]
        cur.execute(SQL_RIO_POR_LA_CIUDAD, (a.get("rio"), a.get("estacion"), lon, lat, RIO_CIUDAD_KM * 1000))
        fila = cur.fetchone()
        return bool(fila and fila[0])

    return [(a["tipo"], a["referencia"], a.get("zona"), a["nivel"], a.get("detalle", ""), a.get("valor"),
             a.get("umbral"), a.get("lon"), a.get("lat"), en_capital(a, rio_por_la_ciudad))
            for a in alertas]


def hay_icen_serie(cur) -> bool:
    """La tabla icen_serie existe (su migración ya se aplicó)."""
    cur.execute(SQL_HAY_ICEN_SERIE)
    fila = cur.fetchone()
    return bool(fila and fila[0])


def filas_serie(meses: list[tuple[str, float, str]], origen: str) -> list[tuple]:
    """
    Filas de icen_serie a partir de [("AAAA-MM", valor, categoría)], en orden de mes. La
    categoría va tal cual: la oficial de la tabla del informe (ENFEN) o la calculada por
    SIFEC con igp.categoria (IGP).
    """
    return [(mes, valor, categoria, origen) for mes, valor, categoria in sorted(meses)]


def escribir_ana(cur, p: Pasada) -> tuple[int | None, int | None, list[str]]:
    """
    Lecturas de ANA (lectura_caudal) y alertas de ríos (caudal, nivel_bajo) de una pasada, con la regla
    del docstring del módulo. Va dentro de la transacción de quien la llama, después de SQL_CANDADO: la
    ingesta (guardar) y la tarea 'ana' (relevo_ana.py). Devuelve (caudal, alertas, avisos) para el
    latido: lecturas enviadas, alertas de ríos escritas y lo que no se tocó; (None, None, []) si ANA no
    respondió (no se escribe ni se borra nada).
    """
    if p.caudales is None:
        return None, None, []
    avisos: list[str] = []
    caudal = _filas_caudal(p)
    if caudal:
        cur.executemany(SQL_CAUDAL, caudal)
    # la estación que hoy ya midió y ahora vino con la lectura de ayer no se re-evalúa: su alerta se
    # queda como está (sin borrarla ni escribir otra con la lectura vieja)
    atrasadas = lecturas_atrasadas(cur, p.caudales)
    if atrasadas:
        aviso = (f"ana: {len(atrasadas)} estaciones ya tenían lectura de hoy y el reporte de hoy "
                 "llegó sin ellas: sus alertas no se tocaron")
        log.warning("ANA: %s (%s)", aviso, ", ".join(sorted(atrasadas)))
        avisos.append(aviso)
    caudal_ok = [r for r in p.caudal_ok if r not in atrasadas]
    alertas = [a for a in p.alertas_caudal if a["referencia"] not in atrasadas]
    # una estación puede pasar de crecida a nivel bajo: se limpian las dos familias
    for tipo in ("caudal", "nivel_bajo"):
        cur.execute(SQL_BORRAR_ALERTAS, (tipo, caudal_ok, SIN_DATOS_HORAS))
    if alertas:
        cur.executemany(SQL_ALERTA_RIO, filas_alerta_rio(cur, alertas))
    return len(caudal), len(alertas), avisos


def guardar(p: Pasada) -> dict:
    avisos = list(p.avisos)
    serie = 0   # meses del IGP escritos en icen_serie (insertados o cambiados)
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_CANDADO)
        if p.estaciones:
            cur.executemany(SQL_ESTACION, [
                (e.cod, e.nombre, e.tipo, e.categoria, e.estado, DEPARTAMENTOS.get(dp, dp), e.lon, e.lat)
                for dp, e in p.estaciones
            ])
        if p.lluvia:
            # por (cod, ts), el orden de lluvia_nacional (SQL_SERIE_HORA): las dos tareas escriben la última
            # hora de las mismas estaciones y, en otro orden, dos transacciones a la vez podrían trabarse
            cur.executemany(SQL_LLUVIA, sorted(p.lluvia, key=lambda f: (f[0], f[1])))
        if p.icen:
            cur.execute(SQL_ICEN, ("ICEN", f"{p.icen.anio}-{p.icen.mes:02d}", p.icen.valor,
                                   p.icen.categoria, "IGP"))
        if p.icen_serie:
            if hay_icen_serie(cur):
                cur.executemany(SQL_ICEN_SERIE, filas_serie(
                    [(f"{x.anio}-{x.mes:02d}", x.valor, x.categoria) for x in p.icen_serie], "IGP"))
                # psycopg 3 (el worker tiene 3.3.6) suma las filas afectadas de todo el
                # executemany; las que el WHERE deja igual (sin cambios, mes del ENFEN) no cuentan
                serie = cur.rowcount
            else:
                log.warning("Ingesta: %s", AVISO_SIN_SERIE)
                avisos.append(AVISO_SIN_SERIE)
        if p.roni:
            cur.execute(SQL_INDICE, ("RONI", f"{p.roni.temporada} {p.roni.anio}", p.roni.anom,
                                     p.roni.fase, "NOAA"))

        # Lecturas y alertas de ríos: solo con ANA respondida (si no, ni se borran ni se reescriben)
        caudal, alertas, avisos_ana = escribir_ana(cur, p)
        avisos += avisos_ana
        resumen = {
            "estaciones": len(p.estaciones),
            "lluvia": len(p.lluvia),
            "caudal": caudal,
            "alertas": alertas,
            "icen_serie": serie,
            "fallas": p.fallas,
            "avisos": avisos,
        }
        if p.ana_relevo is not None:   # ANA la lee el relevo: no es una falla
            resumen["ana"] = p.ana_relevo
        cur.execute(SQL_LATIDO, ("ingesta", json.dumps(resumen)))
    return resumen
