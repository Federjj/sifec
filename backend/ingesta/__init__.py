"""
Ingesta horaria a Supabase: recolectar() baja de las fuentes y guardar() escribe.

La corre el worker Celery cada hora (ver celery_app.py). Antes de salir a la red mira el latido del
relevo de ANA (relevo_ana.vigente, una consulta corta en su propia conexión): si está fresco, esta
pasada no consulta a ANA (sus lecturas y alertas las escribe el relevo). Cuenta solo el latido 'ana' del
relevo de siempre (relevo_ana.py): el del relevo comunitario (relevo_comunidad.py, con fuente
'comunidad') no frena a la ingesta, que igual prueba ANA directo. Si ese latido no se puede leer, se
consulta a ANA como siempre y queda un aviso.

Para una corrida suelta, dentro del contenedor worker (tiene SUPABASE_DB_URL):
    docker compose run --rm worker python -m backend.ingesta
"""
from __future__ import annotations

import logging

from backend.ingesta import guardar, recolectar, relevo_ana

log = logging.getLogger(__name__)


def _relevo() -> tuple[dict | None, str | None]:
    """(latido fresco del relevo de ANA o None, aviso si no se pudo leer)."""
    try:
        return relevo_ana.vigente(), None
    except Exception as e:   # sin saber del relevo se consulta a ANA: lo seguro
        log.warning("Ingesta: no se pudo leer el latido del relevo de ANA (%s: %s); se consulta a ANA",
                    type(e).__name__, e)
        return None, f"ana: no se pudo leer el latido del relevo ({type(e).__name__}); se consultó a ANA"


def run() -> dict:
    relevo, aviso = _relevo()
    pasada = recolectar.recolectar(relevo=relevo)
    if aviso:
        pasada.avisos.append(aviso)
    resumen = guardar.guardar(pasada)
    if resumen["fallas"]:
        log.warning("Ingesta con fallas parciales: %s", resumen)
    else:
        log.info("Ingesta OK: %s", resumen)
    return resumen
