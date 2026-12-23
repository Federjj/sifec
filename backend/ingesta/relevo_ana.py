"""
Relevo de ANA: tarea 'ana' (Celery 'backend.celery_app.ana'), que lee solo ANA.

Por qué: desde el 02-12-2026 snirh.ana.gob.pe no le responde al worker en Railway (us-east) y desde el
Perú sí. Un worker en el Perú (el de Docker en la PC local) corre esta tarea y escribe de ANA lo mismo
que escribiría la ingesta; el de Railway corre todo lo demás. Es opcional: SIMPAC_TAREAS 'todas' no la
incluye, hay que pedirla por su nombre ('ana').

actualizar() hace la parte de ANA de la ingesta, con su misma regla y su mismo código:
  1. recolectar.recolectar_ana(): los reportes de ayer y hoy (fechas de Perú). ANA cuenta como
     respondida si alguna fecha trae el reporte completo (recolectar.MIN_ESTACIONES_ANA estaciones con
     dato) y el pedido de hoy no falló. La red va antes de abrir la transacción.
  2. Una transacción con el candado de la ingesta (guardar.SQL_CANDADO, pg_advisory_xact_lock(
     hashtext('ingesta'))): un relevo en un worker y una ingesta en otro no intercalan el borrado y la
     inserción de las mismas filas. Adentro, guardar.escribir_ana() (lectura_caudal y las alertas
     caudal y nivel_bajo, con la guarda de lecturas_atrasadas, en_capital y la purga de
     SIN_DATOS_HORAS) y el latido 'ana' (guardar.SQL_LATIDO). Si ANA no respondió no se escribe ni se
     borra nada de ANA y el latido lo dice.
Sin SUPABASE_DB_URL falla como las demás tareas (db.conectar). Si ANA no respondió la tarea no lanza
excepción, como la ingesta: lo dice el latido y queda un aviso en el log.

La ingesta no consulta a ANA mientras el relevo esté fresco (vigente(), con fresco() y
RELEVO_FRESCO_MIN): su latido 'ana' tiene RELEVO_FRESCO_MIN minutos o menos (hora de la BD), caudal no
es null y fallas es una lista vacía. Entonces su pasada deja caudales en None (las alertas de ríos son
del relevo) y su latido 'ingesta' lleva caudal null, ana = {"relevo": escritor, "ts": hora del latido}
y ninguna falla de ANA. Si el relevo está viejo, falló o nunca corrió, la ingesta consulta a ANA como
siempre. El titular usa fresco() con su propia ventana de 2 h (titular.LATIDO_VIEJO_H).

El mismo latido 'ana' lo escribe también la tarea 'ana_comunidad' (relevo_comunidad.py, el relevo
comunitario: lo que confirman los teléfonos con la app SIFEC), con "fuente": "comunidad" y solo cuando
escribe lecturas; la regla de fresco() vale igual para los dos. Esa tarea no escribe lecturas mientras
este relevo esté fresco. El suyo, en cambio, no frena a la ingesta (vigente lo ignora): lo que llega por
los teléfonos lo puede mandar cualquiera, y ANA directo, si responde, es mejor.

Resumen del latido 'ana':
  caudal   lecturas de ANA enviadas a lectura_caudal (las que traen coordenadas), como el de la
           ingesta; None = ANA no respondió
  alertas  alertas de ríos escritas (caudal y nivel_bajo); None = no se tocaron
  fechas   {'AAAA-MM-DD': 'completo' | 'vacio' | 'error'}, ayer y hoy
  fallas   'ana:<fecha>' (no respondió) o 'ana:<fecha>:vacio' (casi sin estaciones; solo si ninguna
           fecha vino completa), como en la ingesta
  avisos   por qué falló cada pedido y las estaciones cuya alerta no se tocó (lecturas_atrasadas)
SQL_LATIDO le agrega ok_en, fallando_desde y escritor (el application_name del worker).

Corrida suelta, dentro del contenedor worker:
    docker compose run --rm worker python -m backend.ingesta.relevo_ana
"""
from __future__ import annotations

import json
import logging
from datetime import datetime, timedelta

from backend.db import conectar
from backend.ingesta import guardar, recolectar
from backend.ingesta.guardar import SQL_LATIDO

log = logging.getLogger(__name__)

SERVICIO = "ana"
# El relevo corre cada hora: con un latido de hasta 90 min se tolera que una corrida llegue tarde.
RELEVO_FRESCO_MIN = 90
# El latido del relevo con la hora de la BD (la misma que escribió latido.ts: sin desfase de relojes).
SQL_LATIDO_RELEVO = "select ts, resumen, now() from latido where servicio = 'ana'"


def _como_dict(v) -> dict:
    """resumen del latido: jsonb (dict) o, por si acaso, su texto."""
    if isinstance(v, str):
        try:
            v = json.loads(v)
        except ValueError:
            return {}
    return v if isinstance(v, dict) else {}


def fresco(ts: datetime | None, resumen, ahora: datetime, ventana: timedelta) -> bool:
    """
    El relevo está fresco: su latido (ts, con zona) tiene `ventana` o menos respecto de `ahora`, trae
    caudal (no null: ANA le respondió) y fallas es una lista vacía. resumen: jsonb (dict) o su texto.
    La ingesta lo usa con RELEVO_FRESCO_MIN y el titular con su ventana de 2 h.
    """
    r = _como_dict(resumen)
    fallas = r.get("fallas")
    return (ts is not None and ahora - ts <= ventana and r.get("caudal") is not None
            and isinstance(fallas, list) and not fallas)


def vigente(minutos: int = RELEVO_FRESCO_MIN) -> dict | None:
    """
    {'relevo': escritor, 'ts': ISO} del latido 'ana' si el relevo está fresco (lo que la ingesta anota en
    su latido); None si no lo está, nunca escribió o el latido es del relevo comunitario (resumen.fuente
    'comunidad', relevo_comunidad.py): con ese, la ingesta igual prueba ANA directo. Una consulta corta en
    su propia conexión, antes de que la ingesta salga a la red.
    """
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(SQL_LATIDO_RELEVO)
        fila = cur.fetchone()
    if fila is None:
        return None
    ts, resumen, ahora = fila
    if not fresco(ts, resumen, ahora, timedelta(minutes=minutos)):
        return None
    r = _como_dict(resumen)
    if r.get("fuente") is not None:   # el relevo comunitario (u otra fuente que no es ANA directo)
        return None
    return {"relevo": r.get("escritor") or None, "ts": ts.isoformat()}


def actualizar() -> dict:
    """Tarea 'ana' (Celery la llama sin argumentos)."""
    p = recolectar.recolectar_ana()   # la red, antes de abrir la transacción
    with conectar() as conn, conn.cursor() as cur:
        cur.execute(guardar.SQL_CANDADO)
        caudal, alertas, avisos = guardar.escribir_ana(cur, p)
        resumen = {
            "caudal": caudal,
            "alertas": alertas,
            "fechas": p.ana_fechas,
            "fallas": p.fallas,
            "avisos": p.avisos + avisos,
        }
        cur.execute(SQL_LATIDO, (SERVICIO, json.dumps(resumen)))
    if caudal is None:
        log.warning("Relevo de ANA: ANA no respondió, no se tocó nada de ANA: %s", resumen)
    elif resumen["fallas"]:
        log.warning("Relevo de ANA con fallas parciales: %s", resumen)
    else:
        log.info("Relevo de ANA OK: %s", resumen)
    return resumen


if __name__ == "__main__":
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s %(message)s")
    actualizar()
