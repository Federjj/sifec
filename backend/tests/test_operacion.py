"""
Operación del worker: SIMPAC_TAREAS y la tabla de tareas (backend/tareas.py), los ajustes del worker
(backend/config.py), los ajustes de sesión de cada conexión a la BD (backend/db.py, con un psycopg falso) y
lo que docker-compose.yml, .env.docker.example y railway.worker.json le pasan al worker. Dentro de la imagen
del worker, donde está celery, también backend/celery_app.py: la programación con cada SIMPAC_TAREAS (en un
proceso nuevo), los límites de cada tarea, los ajustes del worker y el arranque (beat simulado con un reloj
falso: qué manda y cuándo, con y sin la espera de SIMPAC_ARRANQUE_S). También que lo que esos archivos
dicen de otros módulos siga siendo cierto: los peores casos de los comentarios de la tabla salen de los plazos
de connectors/_http.py y connectors/ana.py, el tope de inactividad en transacción de db.py pasa el límite duro
más largo y la lista de tareas de celery_app dice lo que manda push. Sin red ni BD.
"""
import importlib.util
import json
import math
import os
import re
import subprocess
import sys
import types
import unittest
from contextlib import contextmanager
from datetime import datetime, timedelta
from pathlib import Path
from unittest import mock

from backend import config, db, tareas

RAIZ = Path(__file__).resolve().parents[2]
HAY_CELERY = importlib.util.find_spec("celery") is not None
SIN_CELERY = "celery solo está en la imagen del worker"

# 'todas', en el orden de la tabla: todas menos el relevo de ANA (el relevo comunitario sí va)
TODAS = ("ingesta", "refresh_cache", "enfen", "avisos", "lluvia_nacional", "pronostico", "nowcast", "rios",
         "titular", "push", "hidrometria", "quebradas", "ana_comunidad")
# (intervalo, soft, hard, expira, arranque) de cada tarea, en segundos
NUMEROS = {
    "ingesta": (3600, 420, 480, 3240, 0),
    "refresh_cache": (300, 120, 180, 270, 0),
    "enfen": (21600, 600, 660, 19440, 0),
    "avisos": (3600, 600, 660, 3240, 0),
    "lluvia_nacional": (1800, 420, 480, 1620, 0),
    "pronostico": (3600, 300, 360, 3240, 0),
    "nowcast": (300, 240, 290, 270, 0),
    "rios": (3600, 240, 300, 3240, 0),
    "titular": (1800, 120, 180, 1620, 300),
    "push": (300, 60, 90, 270, 420),
    "hidrometria": (3600, 360, 420, 3240, 0),
    "quebradas": (1800, 420, 480, 1620, 0),
    "ana_comunidad": (600, 180, 240, 540, 0),
    "ana": (3600, 360, 420, 3240, 0),
}
VARIABLES_WORKER = ("SIMPAC_TAREAS", "SIMPAC_ESCRITOR", "SIMPAC_DB_STATEMENT_TIMEOUT_S", "SIMPAC_DB_LOCK_TIMEOUT_S",
                    "SIMPAC_ARRANQUE_S")
_NADA = object()


@contextmanager
def _modulo(nombre, modulo):
    """
    Pone `modulo` en sys.modules[nombre] y al salir deja esa sola clave como estaba. mock.patch.dict sobre
    sys.modules lo vacía y lo rellena al salir: se pierden los módulos importados mientras tanto (p. ej. los
    que celery importa al finalizar la app) y la próxima importación crea copias nuevas de sus clases.
    """
    anterior = sys.modules.get(nombre, _NADA)
    sys.modules[nombre] = modulo
    try:
        yield modulo
    finally:
        if anterior is _NADA:
            sys.modules.pop(nombre, None)
        else:
            sys.modules[nombre] = anterior


def _comentario(nombre):
    """El comentario que va justo antes de Tarea("<nombre>", ...) en backend/tareas.py, en una sola línea."""
    lineas = (RAIZ / "backend" / "tareas.py").read_text(encoding="utf-8").splitlines()
    i = next(i for i, linea in enumerate(lineas) if linea.strip().startswith(f'Tarea("{nombre}",'))
    bloque = []
    for linea in reversed(lineas[:i]):
        if not linea.strip().startswith("#"):
            break
        bloque.insert(0, linea.strip()[1:].strip())
    return " ".join(bloque)


# ---------------------------------------------------------------------------------------
# SIMPAC_TAREAS y la tabla (backend/tareas.py)
# ---------------------------------------------------------------------------------------
class TestLeerTareas(unittest.TestCase):
    def test_todas_por_defecto_sin_el_relevo(self):
        for texto in (None, "", "   ", ",, ,", "todas", " TODAS "):
            self.assertEqual(tareas.leer_tareas(texto), (TODAS, ()), texto)
        self.assertNotIn("ana", tareas.leer_tareas("todas")[0])

    def test_plan_de_dos_workers(self):
        # antes del despliegue: el local no corre titular ni push (siguen en Railway) y releva ANA
        activas, desconocidas = tareas.leer_tareas("todas,-titular,-push,ana")
        self.assertEqual(activas, ("ingesta", "refresh_cache", "enfen", "avisos", "lluvia_nacional", "pronostico",
                                   "nowcast", "rios", "hidrometria", "quebradas", "ana_comunidad", "ana"))
        self.assertEqual(desconocidas, ())
        # después: solo el relevo
        self.assertEqual(tareas.leer_tareas("ana"), (("ana",), ()))

    def test_sin_todas_la_lista_empieza_vacia(self):
        self.assertEqual(tareas.leer_tareas("push,titular")[0], ("titular", "push"))   # orden de la tabla
        self.assertEqual(tareas.leer_tareas("-push"), ((), ()))

    def test_quitar_gana_en_cualquier_orden(self):
        self.assertNotIn("titular", tareas.leer_tareas("-titular,todas")[0])
        self.assertEqual(tareas.leer_tareas("ana,-ana,todas")[0], TODAS)
        self.assertEqual(tareas.leer_tareas("rios,-rios")[0], ())

    def test_desconocidas_se_ignoran(self):
        activas, desconocidas = tareas.leer_tareas("todas, xyz ,-abc,--push,-todas,backend.celery_app.ana")
        self.assertEqual(activas, TODAS)
        self.assertEqual(desconocidas, ("xyz", "-abc", "--push", "-todas", "backend.celery_app.ana"))

    def test_mayusculas_espacios_y_guiones(self):
        activas, desconocidas = tareas.leer_tareas(" Todas , -Lluvia-Nacional , -REFRESH CACHE, ANA ")
        self.assertEqual(desconocidas, ())
        self.assertEqual(activas, tuple(n for n in TODAS if n not in ("lluvia_nacional", "refresh_cache")) + ("ana",))


class TestTablaTareas(unittest.TestCase):
    def test_numeros(self):
        self.assertEqual(list(tareas.TAREAS), list(NUMEROS))
        for nombre, t in tareas.TAREAS.items():
            self.assertEqual(t.nombre, nombre)
            self.assertEqual((t.intervalo_s, t.soft_s, t.hard_s, t.expira_s, t.arranque_s), NUMEROS[nombre], nombre)
            self.assertEqual(t.nombre_celery, f"backend.celery_app.{nombre}")
            self.assertEqual(t.opcional, nombre == "ana", nombre)

    def test_cada_corrida_termina_antes_de_la_siguiente_y_vence_antes(self):
        for nombre, t in tareas.TAREAS.items():
            self.assertLess(t.soft_s, t.hard_s, nombre)
            self.assertLess(t.hard_s, t.intervalo_s, nombre)
            # expira "un poco antes" del intervalo: ni deja juntarse dos corridas ni descarta una a tiempo
            self.assertLess(t.expira_s, t.intervalo_s, nombre)
            self.assertGreaterEqual(t.expira_s, 0.8 * t.intervalo_s, nombre)

    def test_relevo_comunitario(self):
        # no sale a la red: va en 'todas' (también en Railway) y lo más largo es esperar el candado de la
        # ingesta, que la sesión corta en lock_timeout; después le queda un minuto para leer y escribir
        t = tareas.TAREAS["ana_comunidad"]
        self.assertFalse(t.opcional)
        self.assertIn("ana_comunidad", tareas.leer_tareas("todas")[0])
        comentario = _comentario("ana_comunidad")
        self.assertIn("No sale a la red", comentario)
        self.assertIn(f"lock_timeout ({config.LIMITE_CANDADO_DEFECTO_S:g} s", comentario)
        self.assertIn(f"~{t.soft_s - config.LIMITE_CANDADO_DEFECTO_S:g} s para leer y escribir", comentario)
        self.assertGreaterEqual(t.soft_s - config.LIMITE_CANDADO_DEFECTO_S, 60)
        # su latido 'ana' vale como el del relevo: con una corrida cada 10 min nunca envejece por esperar
        from backend.ingesta import relevo_ana
        self.assertLess(t.intervalo_s, relevo_ana.RELEVO_FRESCO_MIN * 60)

    def test_push_lee_el_titular_del_arranque(self):
        titular, push = tareas.TAREAS["titular"], tareas.TAREAS["push"]
        self.assertGreater(titular.arranque_s, 0)
        self.assertGreaterEqual(push.arranque_s, titular.arranque_s + titular.soft_s)
        self.assertEqual([n for n, t in tareas.TAREAS.items() if t.arranque_s], ["titular", "push"])

    def test_peor_caso_en_los_comentarios(self):
        # Lo que cuesta un pedido colgado o bloqueado sale de los plazos de connectors/_http.py (10 s para
        # conectar, 30 s por lectura, servidor caído 10 min tras 2 conexiones agotadas) y de connectors/ana.py,
        # que tiene su propio pedido (un reintento). El párrafo "Pedidos colgados" y los comentarios de cada
        # tarea citan esos números: si cambian los plazos, hay que revisarlos.
        from backend.connectors import _http, ana
        por_reporte = ana.INTENTOS * (ana.CONECTAR_S + ana.LEER_S) + (ana.INTENTOS - 1) * ana.ESPERA_S   # 145
        esperas = sum(2 ** i for i in range(1, _http.INTENTOS))                                           # 2 + 4
        con_reintentos = _http.INTENTOS * _http.TIMEOUT + esperas                                          # 96
        con_reintentos_y_conexion = _http.INTENTOS * (_http.CONECTAR_S + _http.TIMEOUT) + esperas          # 126
        sin_reintentos = _http.CONECTAR_S + _http.TIMEOUT                                                   # 40
        # un servidor que no deja conectar: con reintentos, hasta que queda dado por caído (2 conexiones)
        bloqueado = _http.FALLAS_CAIDO * _http.CONECTAR_S + sum(2 ** i for i in range(1, _http.FALLAS_CAIDO))   # 22
        ana_bloqueada = ana.INTENTOS * ana.CONECTAR_S + (ana.INTENTOS - 1) * ana.ESPERA_S                  # 25
        texto = (RAIZ / "backend" / "tareas.py").read_text(encoding="utf-8")
        parrafo = " ".join(texto.split("# Pedidos colgados", 1)[1].split("\n#\n", 1)[0].replace("#", " ").split())
        for segundos in (con_reintentos, con_reintentos_y_conexion, _http.TIMEOUT, sin_reintentos, por_reporte,
                         bloqueado, ana_bloqueada):
            self.assertIn(f"~{segundos} s", parrafo)
        self.assertIn(f"CONECTAR_S {_http.CONECTAR_S} s", parrafo)
        self.assertIn(f"{_http.FALLAS_CAIDO} conexiones agotadas seguidas", parrafo)
        self.assertIn(f"dado por caído {_http.CAIDO_S // 60} min", parrafo)
        # La ingesta y el relevo piden los reportes de ANA de ayer y hoy uno detrás del otro, con el pedido
        # del conector, no con los reintentos de _http; los dos tienen que caber en el soft con un minuto
        # más, para esperar el candado y escribir con el latido.
        for nombre in ("ingesta", "ana"):
            comentario = _comentario(nombre)
            self.assertIn(f"~{por_reporte} s", comentario, nombre)
            self.assertIn(f"~{2 * por_reporte} s", comentario, nombre)
            self.assertNotIn(f"~{con_reintentos} s", comentario, nombre)
            self.assertLessEqual(2 * por_reporte + 60, tareas.TAREAS[nombre].soft_s, nombre)
        # los pedidos a SENAMHI, IGP y NOAA de la ingesta van con _http.get, sin reintentos; desde Railway el
        # inventario (sus páginas van en paralelo) cuesta una conexión agotada y ANA lo que tarda en darse por caída
        ingesta = _comentario("ingesta")
        self.assertIn(f"~{sin_reintentos} s (_http sin reintentos", ingesta)
        self.assertIn(f"~{_http.CONECTAR_S + ana_bloqueada} s: {_http.CONECTAR_S} del inventario y {ana_bloqueada} de ANA",
                      ingesta)
        # lluvia_nacional: tres pedidos seguidos con reintentos y sin PLAZO_S; aun en el peor caso queda tiempo
        # para escribir antes del soft
        lluvia = _comentario("lluvia_nacional")
        self.assertIn(f"~{round(3 * con_reintentos, -1)} s los tres", lluvia)
        self.assertIn(f"~{round(3 * con_reintentos_y_conexion, -1)} s", lluvia)
        self.assertIn(f"~{bloqueado} s la primera vez", lluvia)
        soft = tareas.TAREAS["lluvia_nacional"].soft_s
        self.assertIn(f"~{round(soft - 3 * con_reintentos, -1)} s hasta el soft", lluvia)
        self.assertIn(f"~{round(soft - 3 * con_reintentos_y_conexion, -1)} s en ese extremo", lluvia)
        self.assertGreaterEqual(soft - 3 * con_reintentos_y_conexion, 30)

    def test_limites_que_dan_por_sentados_los_modulos(self):
        from backend.connectors import _http
        from backend.connectors import senamhi_nowcast as sn
        from backend.ingesta import avisos, hidrometria, nowcast, push, quebradas, rios, titular
        self.assertEqual(push.LIMITE_S, tareas.TAREAS["push"].soft_s)
        for modulo, nombre in ((titular, "titular"), (rios, "rios"), (nowcast, "nowcast"), (hidrometria, "hidrometria"),
                               (avisos, "avisos"), (quebradas, "quebradas")):
            self.assertLess(modulo.PLAZO_S, tareas.TAREAS[nombre].soft_s, nombre)
        # quebradas: pasado PLAZO_S no empieza otro pedido, y el último (colgado, con sus intentos) termina con
        # tiempo para escribir antes del soft; el comentario de la tabla y el del módulo dicen esos números
        from backend.connectors import senamhi_quebradas
        from backend.connectors.senamhi_avisos import peor_s
        pedido = peor_s(senamhi_quebradas.INTENTOS)               # 82
        ultimo = quebradas.PLAZO_S + pedido                       # 262
        escritura = tareas.TAREAS["quebradas"].soft_s - ultimo   # 158
        modulo = " ".join(Path(quebradas.__file__).read_text(encoding="utf-8").split())
        for texto in (_comentario("quebradas"), modulo):
            self.assertIn(f"~{pedido:.0f} s", texto)
            self.assertIn(f"antes de ~{ultimo:.0f} s", texto)
            self.assertIn(f"~{escritura:.0f} s hasta el soft", texto)
        self.assertIn(f"pasados {quebradas.PLAZO_S} s (PLAZO_S)", _comentario("quebradas"))
        self.assertGreaterEqual(escritura, 120)   # la escritura del día más cargado tardó ~20 s
        # nowcast: pasado PLAZO_S no empieza otro horizonte, y el último (INTENTOS_WFS intentos con 2 s de
        # espera, la pausa y una consulta liviana que confirma un vacío) termina antes del soft
        intento = _http.CONECTAR_S + _http.TIMEOUT
        horizonte = sn.INTENTOS_WFS * intento + 2 + sn.PAUSA_S + intento
        self.assertIn(f"antes de ~{math.ceil((nowcast.PLAZO_S + horizonte) / 5) * 5} s", _comentario("nowcast"))
        self.assertLess(nowcast.PLAZO_S + horizonte, tareas.TAREAS["nowcast"].soft_s)

    def test_programacion(self):
        self.assertEqual(tareas.programacion(["nowcast", "ana"]), {
            "nowcast": {"task": "backend.celery_app.nowcast", "schedule": 300.0, "options": {"expires": 270.0}},
            "ana": {"task": "backend.celery_app.ana", "schedule": 3600.0, "options": {"expires": 3240.0}},
        })
        self.assertEqual(tareas.programacion(()), {})
        todas = tareas.programacion(tareas.leer_tareas("todas")[0])
        self.assertEqual(list(todas), list(TODAS))
        for nombre, entrada in todas.items():
            self.assertLess(entrada["options"]["expires"], entrada["schedule"], nombre)

    def test_describir(self):
        self.assertEqual(tareas.describir(["ana"]), "1 tarea programada: ana; primera corrida al arrancar")
        self.assertEqual(tareas.describir(TODAS), "13 tareas programadas: " + ", ".join(TODAS)
                         + "; primera corrida al arrancar (titular a los 300 s, push a los 420 s)")
        self.assertEqual(tareas.describir([]), "ninguna tarea programada")
        # con la espera de SIMPAC_ARRANQUE_S
        self.assertEqual(tareas.describir(["ana"], 120.0), "1 tarea programada: ana; primera corrida a los 120 s de arrancar")
        self.assertEqual(tareas.describir(TODAS, 120.0), "13 tareas programadas: " + ", ".join(TODAS)
                         + "; primera corrida a los 120 s de arrancar (titular a los 420 s, push a los 540 s)")
        self.assertEqual(tareas.describir(["push"], 2.5), "1 tarea programada: push; primera corrida a los 2.5 s de "
                                                           "arrancar (push a los 422.5 s)")
        self.assertEqual([tareas.primera_s(tareas.TAREAS[n], 120) for n in ("ingesta", "titular")], [120, 420])


# ---------------------------------------------------------------------------------------
# Ajustes del worker (backend/config.py)
# ---------------------------------------------------------------------------------------
class TestAjustesWorker(unittest.TestCase):
    def setUp(self):
        config.ajustes_worker.cache_clear()
        self.addCleanup(config.ajustes_worker.cache_clear)

    def leer(self, **variables):
        base = {k: v for k, v in os.environ.items() if k not in VARIABLES_WORKER}
        with mock.patch.dict(os.environ, {**base, **variables}, clear=True), \
                mock.patch.object(config.socket, "gethostname", lambda: "3f2a9c1d"):
            config.ajustes_worker.cache_clear()
            return config.ajustes_worker()

    def test_por_defecto(self):
        self.assertEqual(self.leer(), config.AjustesWorker(tareas="todas", escritor="sifec-worker@3f2a9c1d",
                                                           limite_sentencia_s=300.0, limite_candado_s=120.0,
                                                           arranque_s=120.0))
        self.assertEqual(self.leer(SIMPAC_TAREAS="  ", SIMPAC_ESCRITOR="").tareas, "todas")
        self.assertEqual(self.leer(SIMPAC_ARRANQUE_S="").arranque_s, 120.0)

    def test_valores(self):
        a = self.leer(SIMPAC_TAREAS=" todas,-titular,-push,ana ", SIMPAC_ESCRITOR=" sifec-railway ",
                      SIMPAC_DB_STATEMENT_TIMEOUT_S="45", SIMPAC_DB_LOCK_TIMEOUT_S="0", SIMPAC_ARRANQUE_S="0")
        self.assertEqual(a, config.AjustesWorker(tareas="todas,-titular,-push,ana", escritor="sifec-railway",
                                                 limite_sentencia_s=45.0, limite_candado_s=0.0, arranque_s=0.0))
        self.assertEqual(self.leer(SIMPAC_DB_LOCK_TIMEOUT_S="2.5").limite_candado_s, 2.5)
        self.assertEqual(self.leer(SIMPAC_ARRANQUE_S=" 90 ").arranque_s, 90.0)

    def test_espera_del_arranque_con_tope(self):
        # una espera de horas dejaría al worker sin actualizar nada: se corta en ARRANQUE_MAX_S
        with self.assertLogs("backend.config", "WARNING") as registro:
            self.assertEqual(self.leer(SIMPAC_ARRANQUE_S="3600").arranque_s, config.ARRANQUE_MAX_S)
        self.assertIn("SIMPAC_ARRANQUE_S", registro.output[0])
        with self.assertLogs("backend.config", "WARNING"):
            self.assertEqual(self.leer(SIMPAC_ARRANQUE_S="-1").arranque_s, config.ARRANQUE_DEFECTO_S)

    def test_numeros_ilegibles_valen_el_defecto(self):
        for malo in ("abc", "-5", "inf", "nan", "5 s"):
            with self.assertLogs("backend.config", "WARNING") as registro:
                a = self.leer(SIMPAC_DB_STATEMENT_TIMEOUT_S=malo, SIMPAC_DB_LOCK_TIMEOUT_S=malo)
            self.assertEqual((a.limite_sentencia_s, a.limite_candado_s), (300.0, 120.0), malo)
            self.assertIn("SIMPAC_DB_STATEMENT_TIMEOUT_S", registro.output[0])

    def test_escritor_como_application_name(self):
        self.assertEqual(config.nombre_escritor("  sifec-ñandú\t"), "sifec-and")
        self.assertEqual(config.nombre_escritor("x" * 100), "x" * 63)
        self.assertEqual(config.nombre_escritor(None, host="worker-7"), "sifec-worker@worker-7")
        self.assertEqual(config.nombre_escritor("ñ", host="ñ"), "sifec-worker@")
        self.assertEqual(len(config.nombre_escritor("", host="h" * 80)), 63)


# ---------------------------------------------------------------------------------------
# Conexión (backend/db.py) con un psycopg falso que anota todo
# ---------------------------------------------------------------------------------------
DSN = "postgresql://postgres.ref:clave@aws-0-sa-east-1.pooler.supabase.com:5432/postgres?sslmode=require"


class _Cursor:
    def __init__(self, registro):
        self.registro = registro

    def __enter__(self):
        return self

    def __exit__(self, *_):
        return False

    def execute(self, sql, params=None):
        self.registro.append(("execute", sql, params))


class _Conexion:
    """Como psycopg: al salir del with, commit sin excepción y rollback con ella; después cierra."""

    def __init__(self, registro):
        self.registro = registro

    def __enter__(self):
        return self

    def __exit__(self, tipo, *_):
        self.registro.append(("rollback",) if tipo else ("commit al salir",))
        return False

    def cursor(self):
        return _Cursor(self.registro)

    def commit(self):
        self.registro.append(("commit",))


class TestConectar(unittest.TestCase):
    def setUp(self):
        for f in (config.ajustes, config.ajustes_worker):
            f.cache_clear()
            self.addCleanup(f.cache_clear)

    @contextmanager
    def entorno(self, **variables):
        base = {k: v for k, v in os.environ.items() if k not in VARIABLES_WORKER + ("SUPABASE_DB_URL",)}
        registro = []
        falso = types.ModuleType("psycopg")

        def connect(dsn, **opciones):
            registro.append(("connect", dsn, opciones))
            return _Conexion(registro)

        falso.connect = connect
        with mock.patch.dict(os.environ, {**base, "SUPABASE_DB_URL": DSN, **variables}, clear=True), \
                _modulo("psycopg", falso):
            config.ajustes.cache_clear()
            config.ajustes_worker.cache_clear()
            yield registro

    def test_sql_de_la_sesion(self):
        self.assertEqual(re.findall(r"set_config\('(\w+)', %s, false\)", db.SQL_SESION),
                         ["application_name", "statement_timeout", "lock_timeout", "idle_in_transaction_session_timeout"])

    def test_ajustes_de_sesion_y_commit_antes_de_entregar(self):
        with self.entorno(SIMPAC_ESCRITOR="sifec-railway") as registro:
            with db.conectar() as conn, conn.cursor() as cur:
                cur.execute("select 1")
        self.assertEqual(registro, [
            ("connect", DSN, {"connect_timeout": 10, "application_name": "sifec-railway"}),
            ("execute", db.SQL_SESION, ("sifec-railway", "300000", "120000", "720000")),
            ("commit",),
            ("execute", "select 1", None),
            ("commit al salir",),
        ])

    def test_un_rollback_de_la_tarea_no_deshace_la_sesion(self):
        with self.entorno() as registro:
            with self.assertRaises(ZeroDivisionError):
                with db.conectar() as conn, conn.cursor() as cur:
                    cur.execute("delete from alerta")
                    1 / 0
        self.assertEqual([r[0] for r in registro], ["connect", "execute", "commit", "execute", "rollback"])

    def test_variables_de_los_topes(self):
        with self.entorno(SIMPAC_DB_STATEMENT_TIMEOUT_S="0", SIMPAC_DB_LOCK_TIMEOUT_S="2.5") as registro:
            with db.conectar():
                pass
        self.assertEqual(registro[1][2][1:], ("0", "2500", "720000"))
        self.assertTrue(registro[1][2][0].startswith("sifec-worker@"))

    def test_inactiva_en_transaccion_no_corta_una_tarea_viva(self):
        # Una tarea no puede quedar inactiva dentro de su transacción más de lo que dura (su límite duro):
        # con más que el límite duro más largo, Postgres nunca corta a una que sigue dentro de sus límites.
        # Con 600 s cortaba a avisos y enfen (660 s).
        duros = {n: t.hard_s for n, t in tareas.TAREAS.items()}
        mayor = max(duros.values())
        self.assertGreater(db.INACTIVA_EN_TRANSACCION_S, mayor)
        # el docstring de db.py dice el valor y contra qué se eligió
        doc = " ".join((RAIZ / "backend" / "db.py").read_text(encoding="utf-8").split('"""')[1].split())
        self.assertIn(f"{db.INACTIVA_EN_TRANSACCION_S} s (INACTIVA_EN_TRANSACCION_S)", doc)
        self.assertIn(f"({mayor} s: {' y '.join(sorted(n for n, s in duros.items() if s == mayor))},", doc)

    def test_un_cargador_largo_levanta_el_tope(self):
        for limite, ms in ((0, "0"), (1800, "1800000"), (0.0001, "1"), (1e12, "2147483647")):
            with self.entorno() as registro:
                with db.conectar(limite_sentencia_s=limite):
                    pass
            self.assertEqual(registro[1][2][1:3], (ms, "120000"), limite)
        with self.entorno() as registro:
            with self.assertRaises(ValueError):
                with db.conectar(limite_sentencia_s=-1):
                    pass
        self.assertEqual(registro, [])

    def test_sin_dsn_no_se_conecta(self):
        with self.entorno(SUPABASE_DB_URL="") as registro:
            with self.assertRaisesRegex(RuntimeError, "Falta SUPABASE_DB_URL"):
                with db.conectar():
                    pass
        self.assertEqual(registro, [])


# ---------------------------------------------------------------------------------------
# Lo que llega al worker: docker-compose.yml, .env.docker.example, railway.worker.json y el
# texto de celery_app (fuera del contenedor no hay celery; lo demás, en las clases de abajo)
# ---------------------------------------------------------------------------------------
class TestDespliegue(unittest.TestCase):
    def test_compose_pasa_las_variables_al_worker(self):
        texto = (RAIZ / "docker-compose.yml").read_text(encoding="utf-8")
        worker = texto.split("\n  worker:", 1)[1].split("\n  frontend:", 1)[0]
        for linea in ("SIMPAC_TAREAS: ${SIMPAC_TAREAS:-todas}", "SIMPAC_ESCRITOR: ${SIMPAC_ESCRITOR:-sifec-local}",
                      "SIMPAC_DB_STATEMENT_TIMEOUT_S: ${SIMPAC_DB_STATEMENT_TIMEOUT_S:-}",
                      "SIMPAC_DB_LOCK_TIMEOUT_S: ${SIMPAC_DB_LOCK_TIMEOUT_S:-}",
                      # compose apaga el worker viejo antes de levantar el nuevo: sin espera
                      "SIMPAC_ARRANQUE_S: ${SIMPAC_ARRANQUE_S:-0}"):
            self.assertIn(linea, worker)
        # el programador de beat va en el código: compose y Railway no pasan --scheduler ni --schedule
        self.assertIn("command: celery -A backend.celery_app worker --beat --loglevel=info\n", worker)
        comando = json.loads((RAIZ / "railway.worker.json").read_text(encoding="utf-8"))["deploy"]["startCommand"]
        self.assertTrue(comando.startswith("celery -A backend.celery_app worker --beat "), comando)
        self.assertNotIn("--schedule", comando)

    def test_env_ejemplo_documenta_el_plan_de_dos_workers(self):
        texto = (RAIZ / ".env.docker.example").read_text(encoding="utf-8")
        for linea in ("SIMPAC_TAREAS=todas,-titular,-push,ana", "SIMPAC_TAREAS=ana", "SIMPAC_ESCRITOR=sifec-railway",
                      "\nSIMPAC_TAREAS=\n", "\nSIMPAC_ESCRITOR=\n", "\nSIMPAC_DB_STATEMENT_TIMEOUT_S=\n",
                      "\nSIMPAC_DB_LOCK_TIMEOUT_S=\n", "\nSIMPAC_ARRANQUE_S=\n"):
            self.assertIn(linea, texto)
        for valor in re.findall(r"SIMPAC_TAREAS=(\S+)", texto):
            self.assertEqual(tareas.leer_tareas(valor)[1], (), valor)

    def test_celery_app_registra_cada_tarea_de_la_tabla(self):
        texto = (RAIZ / "backend" / "celery_app.py").read_text(encoding="utf-8")
        for nombre in tareas.TAREAS:
            self.assertEqual(texto.count(f'@_tarea("{nombre}")'), 1, nombre)
            self.assertIn(f"  - {nombre}:", texto)   # en la lista del docstring
        self.assertIn("from backend.ingesta.relevo_ana import actualizar", texto)
        self.assertIn('beat_scheduler="backend.celery_app:Programador"', texto)

    def test_celery_app_dice_lo_que_manda_push(self):
        # push.py (VERSION_PUSH 2) manda subidas a alerta o emergencia, bajadas confirmadas (baja a aviso y
        # calma) y previsiones: mensajes[].tipo de su latido es alerta|calma|baja|prevision. La lista de
        # tareas de celery_app decía "solo los cambios a alerta/emergencia y la vuelta a la calma".
        texto = (RAIZ / "backend" / "celery_app.py").read_text(encoding="utf-8")
        entrada = " ".join(re.search(r"\n  - push:(.*?)\n  - ", texto, re.S).group(1).split())
        for parte in ("subidas a alerta o emergencia", "bajadas", "a aviso o a la calma", "confirma", "previsiones"):
            self.assertIn(parte, entrada)
        self.assertNotIn("solo los cambios", entrada)


# ---------------------------------------------------------------------------------------
# backend/celery_app.py (solo en la imagen del worker)
# ---------------------------------------------------------------------------------------
_IMPORTAR = r"""
import json, logging, sys
logging.basicConfig(level=logging.INFO, stream=sys.stderr, format="%(levelname)s %(name)s %(message)s")
from backend import celery_app as ca
prog = ca.Programador(app=ca.celery)   # arma la programación y escribe el log del arranque; no se conecta
propias = {n: t for n, t in ca.celery.tasks.items() if n.startswith("backend.celery_app.")}
print(json.dumps({
    "programacion": ca.celery.conf.beat_schedule,
    "entradas": sorted(prog.schedule),
    "limites": {n: [t.soft_time_limit, t.time_limit] for n, t in propias.items()},
}))
"""


@unittest.skipUnless(HAY_CELERY, SIN_CELERY)
class TestSimpacTareasEnCeleryApp(unittest.TestCase):
    """backend.celery_app importado en un proceso nuevo con cada SIMPAC_TAREAS."""

    def importar(self, valor, arranque=None):
        env = {k: v for k, v in os.environ.items() if k not in ("SIMPAC_TAREAS", "SIMPAC_ARRANQUE_S")}
        env["PYTHONIOENCODING"] = "utf-8"
        if valor is not None:
            env["SIMPAC_TAREAS"] = valor
        if arranque is not None:
            env["SIMPAC_ARRANQUE_S"] = arranque
        r = subprocess.run([sys.executable, "-c", _IMPORTAR], cwd=RAIZ, env=env, capture_output=True,
                           encoding="utf-8", timeout=120)
        self.assertEqual(r.returncode, 0, r.stderr)
        return json.loads(r.stdout), r.stderr

    def revisar(self, datos, activas):
        self.assertEqual(datos["programacion"], tareas.programacion(activas))
        self.assertEqual(datos["entradas"], sorted(activas))
        # registradas siempre todas, programadas o no, con los límites de la tabla
        self.assertEqual(datos["limites"], {t.nombre_celery: [t.soft_s, t.hard_s] for t in tareas.TAREAS.values()})

    def test_sin_variable_programa_todas_menos_el_relevo(self):
        datos, log = self.importar(None)
        self.revisar(datos, TODAS)
        self.assertIn("beat (SIMPAC_TAREAS=todas): 13 tareas programadas: ingesta, refresh_cache,", log)
        # sin SIMPAC_ARRANQUE_S (Railway), la espera de 120 s
        self.assertIn("; primera corrida a los 120 s de arrancar (titular a los 420 s, push a los 540 s)", log)

    def test_sin_espera_como_en_docker_compose(self):
        _, log = self.importar(None, arranque="0")
        self.assertIn("; primera corrida al arrancar (titular a los 300 s, push a los 420 s)", log)

    def test_worker_local_antes_del_despliegue(self):
        datos, _ = self.importar("todas,-titular,-push,ana")
        self.revisar(datos, tuple(n for n in TODAS if n not in ("titular", "push")) + ("ana",))

    def test_worker_local_despues_del_despliegue(self):
        datos, log = self.importar("ana", arranque="0")
        self.revisar(datos, ("ana",))
        self.assertIn("1 tarea programada: ana; primera corrida al arrancar", log)

    def test_desconocidas_al_log(self):
        datos, log = self.importar("todas,xyz,-abc")
        self.revisar(datos, TODAS)
        self.assertIn("SIMPAC_TAREAS: 'xyz' no es una tarea, se ignora", log)
        self.assertIn("SIMPAC_TAREAS: '-abc' no es una tarea, se ignora", log)

    def test_ninguna_programada(self):
        datos, log = self.importar("-push")
        self.revisar(datos, ())
        self.assertIn("WARNING backend.celery_app beat (SIMPAC_TAREAS=-push): ninguna tarea programada", log)


@unittest.skipUnless(HAY_CELERY, SIN_CELERY)
class TestCeleryApp(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        from backend import celery_app
        cls.ca = celery_app

    def test_ajustes_del_worker(self):
        from celery.utils.imports import symbol_by_name
        conf = self.ca.celery.conf
        self.assertTrue(conf.task_ignore_result)
        self.assertEqual(conf.worker_prefetch_multiplier, 1)
        self.assertEqual(conf.worker_max_memory_per_child, 300 * 1024)
        self.assertTrue(conf.broker_connection_retry_on_startup)
        self.assertEqual((conf.timezone, conf.enable_utc), ("America/Lima", False))
        self.assertIs(symbol_by_name(conf.beat_scheduler), self.ca.Programador)

    def test_el_beat_del_worker_usa_el_programador(self):
        # 'celery worker --beat' sin --scheduler toma beat_scheduler de la configuración (WorkController)
        from celery.beat import EmbeddedService
        clase = self.ca.celery.either("beat_scheduler", None, None)
        servicio = EmbeddedService(self.ca.celery, scheduler_cls=clase).service
        self.assertIsInstance(servicio.get_scheduler(lazy=True), self.ca.Programador)

    def test_limites_de_cada_tarea(self):
        for t in tareas.TAREAS.values():
            tarea = self.ca.celery.tasks[t.nombre_celery]
            self.assertEqual((tarea.soft_time_limit, tarea.time_limit), (t.soft_s, t.hard_s), t.nombre)
        from backend.ingesta import push
        self.assertEqual(self.ca.celery.tasks["backend.celery_app.push"].soft_time_limit, push.LIMITE_S)

    def test_el_soft_es_una_exception(self):
        # backend/tareas.py cuenta con esto: un except Exception alrededor de un pedido (cada reporte de ANA,
        # el ICEN, el RONI) toma el soft como falla de esa fuente y la corrida sigue hasta el duro
        from celery.exceptions import SoftTimeLimitExceeded
        self.assertTrue(issubclass(SoftTimeLimitExceeded, Exception))

    def test_ana_llama_al_relevo(self):
        falso = types.ModuleType("backend.ingesta.relevo_ana")
        falso.actualizar = mock.Mock(return_value={"caudal": 131, "alertas": 2, "fallas": []})
        with _modulo("backend.ingesta.relevo_ana", falso):
            self.assertEqual(self.ca.ana.run(), {"caudal": 131, "alertas": 2, "fallas": []})
        falso.actualizar.assert_called_once_with()

    def test_ana_comunidad_llama_al_relevo_comunitario(self):
        falso = types.ModuleType("backend.ingesta.relevo_comunidad")
        falso.actualizar = mock.Mock(return_value={"salto": None, "caudal": 131, "fallas": []})
        with _modulo("backend.ingesta.relevo_comunidad", falso):
            self.assertEqual(self.ca.ana_comunidad.run(), {"salto": None, "caudal": 131, "fallas": []})
        falso.actualizar.assert_called_once_with()

    def tras_el_relevo(self, detalle, activas=TODAS) -> tuple[list, list]:
        """Corre ana_comunidad con un relevo que devuelve ese `detalle`: lo que encoló y lo que corrió, en orden."""
        encoladas, corridas = [], []

        def cadena(*pasos):
            encoladas.extend((p.task, p.immutable, p.options) for p in pasos)
            return de_celery(*pasos)

        relevo = types.ModuleType("backend.ingesta.relevo_comunidad")
        relevo.actualizar = lambda: {"salto": None, "caudal": 131, "fallas": [], "detalle": detalle}
        de_celery, conf = self.ca.chain, self.ca.celery.conf
        self.addCleanup(setattr, conf, "task_always_eager", conf.task_always_eager)
        conf.task_always_eager = True     # sin cola: cada paso corre aquí mismo
        with _modulo("backend.ingesta.relevo_comunidad", relevo), mock.patch.object(self.ca, "ACTIVAS", activas), \
                mock.patch.object(self.ca, "chain", cadena), \
                mock.patch("backend.ingesta.titular.actualizar", lambda: corridas.append("titular")), \
                mock.patch("backend.ingesta.push.actualizar", lambda: corridas.append("push")):
            self.assertEqual(self.ca.ana_comunidad.run()["detalle"], detalle)
        return encoladas, corridas

    def test_un_rio_que_sube_corre_titular_y_push_en_el_acto(self):
        encoladas, corridas = self.tras_el_relevo({"subidas": 1})
        self.assertEqual(corridas, ["titular", "push"])
        # sin argumentos (push no recibe lo que devuelve titular) y con su vencimiento de siempre
        self.assertEqual(encoladas, [(tareas.TAREAS[n].nombre_celery, True, {"expires": float(tareas.TAREAS[n].expira_s)})
                                     for n in ("titular", "push")])

    def test_sin_subidas_o_sin_push_en_este_worker_no_encola_nada(self):
        # nada subió, y un relevo sin sus tablas (detalle null)
        for detalle in ({"subidas": 0}, None):
            self.assertEqual(self.tras_el_relevo(detalle), ([], []), detalle)
        # un worker que no programa titular o push no manda notificaciones por su cuenta
        for texto in ("todas,-push", "todas,-titular", "ana_comunidad"):
            self.assertEqual(self.tras_el_relevo({"subidas": 1}, tareas.leer_tareas(texto)[0]), ([], []), texto)

    def test_arrancar_beat_no_encola_nada_aparte(self):
        from celery.signals import beat_init, beat_embedded_init
        with mock.patch.object(self.ca.celery.Task, "apply_async") as encolar:
            beat_init.send(sender=mock.Mock())
            beat_embedded_init.send(sender=mock.Mock())
        encolar.assert_not_called()


@unittest.skipUnless(HAY_CELERY, SIN_CELERY)
class TestProgramador(unittest.TestCase):
    """beat simulado con un reloj falso y sin Redis: qué tareas manda y cuándo."""

    def simular(self, activas, segundos, espera=0.0):
        """Las corridas que manda beat en `segundos`, con SIMPAC_ARRANQUE_S = espera."""
        from backend import celery_app as ca
        inicio = datetime(2026, 12, 19, 0, 0, tzinfo=ca.celery.timezone)
        reloj = [inicio]
        corridas = []

        def mandar(tarea, args=None, kwargs=None, **opciones):
            corridas.append((round((reloj[0] - inicio).total_seconds()), tarea.name, opciones.get("expires")))

        anterior = ca.celery.conf.beat_schedule
        ca.celery.conf.beat_schedule = tareas.programacion(activas)
        self.addCleanup(setattr, ca.celery.conf, "beat_schedule", anterior)
        # apply_async se reemplaza en la clase base de las tareas de esta app (ca.celery.Task): beat la llama
        # con las opciones de la entrada (expires); el producer falso evita conectarse a Redis
        ajustes = config.AjustesWorker(tareas="todas", escritor="sifec-prueba", limite_sentencia_s=300.0,
                                       limite_candado_s=120.0, arranque_s=espera)
        with mock.patch.object(ca, "ajustes_worker", lambda: ajustes), \
                mock.patch.object(ca.celery, "now", lambda: reloj[0]), \
                mock.patch.object(ca.Programador, "producer", mock.Mock()), \
                mock.patch.object(ca.celery.Task, "apply_async", autospec=True, side_effect=mandar), \
                self.assertLogs("backend.celery_app", "INFO"):
            programador = ca.Programador(app=ca.celery)
            while reloj[0] - inicio <= timedelta(seconds=segundos):
                # como Service.start: tick() dice cuánto dormir; el reloj avanza eso (y algo, para no quedarse)
                reloj[0] += timedelta(seconds=max(programador.tick(), 0.001))
        return sorted(corridas)

    @staticmethod
    def esperadas(activas, segundos, espera=0):
        out = []
        for nombre in activas:
            t = tareas.TAREAS[nombre]
            out += [(s, t.nombre_celery, float(t.expira_s))
                    for s in range(espera + t.arranque_s, segundos + 1, t.intervalo_s)]
        return sorted(out)

    def test_una_al_arrancar_y_una_por_intervalo(self):
        corridas = self.simular(TODAS, 7000)
        self.assertEqual(corridas, self.esperadas(TODAS, 7000))
        al_arrancar = [n for s, n, _ in corridas if s == 0]
        self.assertEqual(sorted(al_arrancar), sorted(tareas.TAREAS[n].nombre_celery for n in TODAS
                                                     if n not in ("titular", "push")))
        # push: la primera a los 420 s, después del titular de los 300 s; ninguna antes
        push = [s for s, n, _ in corridas if n == "backend.celery_app.push"]
        self.assertEqual(push[:3], [420, 720, 1020])
        self.assertEqual([s for s, n, _ in corridas if n == "backend.celery_app.titular"], [300, 2100, 3900, 5700])

    def test_la_espera_del_arranque_corre_todo(self):
        # Railway: nada en los primeros 120 s (el contenedor viejo todavía toma lo que se encola), después
        # lo mismo que sin espera, corrido 120 s
        corridas = self.simular(TODAS, 7000, espera=120.0)
        self.assertEqual(corridas, self.esperadas(TODAS, 7000, espera=120))
        self.assertEqual(min(s for s, _, _ in corridas), 120)
        self.assertEqual([s for s, n, _ in corridas if n == "backend.celery_app.push"][:2], [540, 840])
        self.assertEqual([s for s, n, _ in corridas if n == "backend.celery_app.titular"][:2], [420, 2220])

    def test_solo_el_relevo(self):
        self.assertEqual(self.simular(("ana",), 7000), [(0, "backend.celery_app.ana", 3240.0),
                                                       (3600, "backend.celery_app.ana", 3240.0)])

    def test_cada_arranque_empieza_de_cero(self):
        # un reinicio (docker compose restart, redespliegue) vuelve a correr cada tarea una vez, ni más ni menos
        self.assertEqual(self.simular(("ingesta", "push"), 500), self.simular(("ingesta", "push"), 500))
        self.assertEqual(self.simular(("ingesta", "push"), 500), [(0, "backend.celery_app.ingesta", 3240.0),
                                                                 (420, "backend.celery_app.push", 270.0)])


if __name__ == "__main__":
    unittest.main()
