"""
Relevo comunitario de ANA (backend/ingesta/relevo_comunidad.py, tarea 'ana_comunidad'): el consenso de las
formas (basta una red; dos le ganan a una, una en contra no frena y dos sí; una hora que ANA no publica no
cuenta cuando dos redes mandan el reporte sin ella pasado el margen; los textos son de la estación conocida),
qué reportes cuentan como respondidos, la regla de "respondió" de la ingesta con los reportes confirmados, lo
que se decide de cada estación (lo que sube o queda igual va en la misma vuelta, lo que baja una alerta
espera, lo que espera no se toca), quién respalda cada alerta, lo que se deshace, el latido 'ana' solo cuando la pasada respondió, el salto cuando la ingesta o
el relevo 'ana' están al día, la purga y el orden de la transacción, con la BD simulada, y los escenarios del
ataque con dos redes. Sin red ni psycopg. Las sentencias SQL se prueban contra Postgres en
supabase/pruebas/relevo_ana.sql (backend/tests/test_relevo_ana_bd.py revisa que sean las mismas).

Muestra real (backend/tests/muestras/ana_reportes_20261221_22.json): 59 filas de cada reporte de ANA del
21-12-2026 y del 22-12-2026 (las primeras 52 del 22 y las estaciones raras: umbral de nivel bajo, sin umbral,
en alerta y Amaru Mayu, cuyo río trae espacios duros), con solo las claves que manda la app, y las 60
estaciones conocidas que les corresponden (copia de privado.ana_estacion, sembrada de lectura_caudal; el
departamento, la provincia y la unidad, de las filas). El reporte del 21 hace de "ayer" y el del 22 de "hoy".
"""
import json
import logging
import unittest
from contextlib import contextmanager
from datetime import date, datetime, time, timedelta, timezone
from pathlib import Path
from typing import NamedTuple
from unittest import mock

from backend.connectors import ana, senamhi
from backend.ingesta import guardar, recolectar, relevo_ana, titular
from backend.ingesta import relevo_comunidad as tarea
from backend.ingesta.guardar import (DETALLE_COMUNIDAD, DETALLE_UN_TELEFONO, SQL_ALERTA_RIO, SQL_BORRAR_ALERTAS,
                                     SQL_BORRAR_ALERTAS_COMUNIDAD, SQL_CANDADO, SQL_CAUDAL, SQL_CAUDAL_COMUNIDAD,
                                     SQL_FECHA_ULTIMA_LECTURA, SQL_HAY_CAUCES, SQL_LATIDO, SQL_RIO_POR_LA_CIUDAD)
from backend.ingesta.recolectar import MIN_ESTACIONES_ANA

MUESTRA = json.loads((Path(__file__).parent / "muestras" / "ana_reportes_20261221_22.json").read_text("utf-8"))
REPORTE_AYER = MUESTRA["reportes"]["2026-12-21"]
REPORTE_HOY = MUESTRA["reportes"]["2026-12-22"]
ORIGENES = [f"origen-{i}" for i in range(1, 20)]   # en la base, 8 bits de un HMAC
RED = {o: f"red-{i}" for i, o in enumerate(ORIGENES, 1)}   # cada origen en su red, salvo que se diga otra
A, B, C, D, E = ORIGENES[:5]
CLAVES_ANA = {"caudal", "alertas", "fechas", "fallas", "avisos", "fuente", "al_dia_en"}
# el latido 'ana_comunidad' es público: solo lo que leen el titular y la web
CLAVES_COMUNIDAD = {"salto", "sin_telefonos", "hoy_vacio", "umbrales", "al_dia_en", "caudal", "alertas", "fallas",
                    "avisos"}
CLAVES_DETALLE = {"envios", "redes", "votos", "envios_guardados", "confirmadas", "rechazos", "deshechas", "subidas",
                  "esperan", "purgados", "estaciones"}
SIN_PURGA = {"votos": 0, "vistas": 0, "envios": 0, "sales": 0, "rechazos": 0, "umbrales": 0}
# maduras: MADURA_MIN minutos después de confirmadas, con las redes que sean
MADURAS_MIN = 140
# La hora de la BD simulada: hoy a las 13:30 (Perú). Lo de ayer madura solo si maduró antes de la medianoche:
# los reportes de ayer que deben estar maduros, mandados ayer a las 21:30 (hace 16 h).
HORA_DE_LA_BD = time(13, 30)
AYER_MADURO_MIN = 16 * 60


def _texto(s):
    """privado.relevo_ana_texto: sin espacios al borde (también el duro, U+00A0); vacío o null: None."""
    if s is None:
        return None
    t = str(s).strip(" \t\n\r\f\v\u00a0")
    return t or None


def _clave(fila):
    return _texto(fila["ESTACION"]), _texto(fila.get("RIO")) or ""


def _conocidas():
    """privado.ana_estacion de la muestra: coordenadas y umbrales de 'conocidas'; departamento, provincia y
    unidad, como los guardó la ingesta (los de las filas, sin espacios al borde)."""
    textos = {_clave(f): {"departamento": _texto(f.get("DEPARTAMENTO")), "provincia": _texto(f.get("PROVINCIA")),
                          "unidad": _texto(f.get("UNIDADMEDIDA"))} for f in REPORTE_AYER + REPORTE_HOY}
    return {(c["estacion"], c["rio"]): {**c, **textos.get((c["estacion"], c["rio"]), {})} for c in MUESTRA["conocidas"]}


CONOCIDAS = _conocidas()


def _fechas():
    """(ayer, hoy) de Perú, como los pide recolectar._caudal."""
    hoy = datetime.now(senamhi.HORA_PERU).date()
    return hoy - timedelta(days=1), hoy


def _lima(fecha, hora):
    """Esa fecha y hora de Perú, en UTC (como las guarda la BD)."""
    return datetime.combine(fecha, hora, tzinfo=senamhi.HORA_PERU).astimezone(timezone.utc)


def _real(reporte, estacion):
    """La fila real de `estacion` en un reporte de la muestra."""
    [fila] = [f for f in reporte if f["ESTACION"] == estacion]
    return fila


class Voto(NamedTuple):
    """Una fila de privado.relevo_ana_voto."""
    fecha: date
    estacion: str
    rio: str
    hora: str
    origen: str
    red: str
    valor: float | None
    tendencia: str | None
    recibido: datetime
    visto: datetime


class Vista(NamedTuple):
    """Una fila de privado.relevo_ana_vista: lo más nuevo que un origen mandó de una estación sin que fuera un
    voto (la hora más nueva y la última vez)."""
    fecha: date
    estacion: str
    rio: str
    origen: str
    red: str
    hora: str
    visto: datetime


class Envio(NamedTuple):
    """Una fila de privado.relevo_ana_envio (solo lo que lee la tarea). con_ayer: un "[]" de hoy de una red que
    mandó el de ayer con filas que calzaron en las 2 h anteriores (lo anota la RPC). en_red: la red del origen,
    si no es la suya de siempre (RED)."""
    fecha: date
    origen: str
    recibido: datetime
    filas: int = 59
    descartadas: int = 0
    con_ayer: bool = False
    en_red: str | None = None

    @property
    def red(self):
        return self.en_red or RED[self.origen]


def _tendencia(s):
    """privado.relevo_ana_tendencia."""
    t = (_texto(s) or "").lower()
    return {"ascendente": "Ascendente", "descendente": "Descendente", "estable": "Estable"}.get(t)


def _voto(fila, fecha, origen, recibido, visto=None, red=None, **cambios):
    """El voto que guarda la RPC para una fila de ANA: el valor como número y la tendencia, nada más."""
    f = {**fila, **cambios}
    estacion, rio = _clave(f)
    return Voto(fecha, estacion, rio, _texto(f["HORA"]), origen, red or RED[origen], ana._num(f.get("VALOR")),
                _tendencia(f.get("TENDENCIA")), recibido, visto or recibido)


def _votos(filas, fecha, origenes, recibido):
    """Los votos de cada origen que mandó esas filas."""
    return [_voto(f, fecha, o, recibido) for o in origenes for f in filas]


def _formas(votos, vistas, envios, conocidas, ahora, desde_envios, hasta_envios, origenes_por_red, desde, hasta,
            minimo, margen, _margen2, _margen3, ventana):
    """Lo que responde SQL_FORMAS: por lectura y forma, las redes, confirmada_en, su edad, las redes en contra
    pasado el margen (contra) y sin esperarlo (contra_ya): las que tienen un origen que mandó el reporte de esa
    fecha (con filas que calzaron, o "[]") después de confirmarse sin haber visto la estación a esa hora o
    después (lo más nuevo que vio cada origen: la hora más nueva y la última vez, de sus votos y de lo visto);
    las redes que mandaron el reporte desde `ventana` minutos antes de confirmarse y no la votaron así
    (pendientes), y la estación. De cada fecha y red, solo los `origenes_por_red` orígenes que mandaron más
    tarde (entre iguales, el menor)."""
    todos: dict[tuple, datetime] = {}
    for e in envios:
        if desde_envios <= e.fecha <= hasta_envios and (e.filas == 0 or e.filas > e.descartadas):
            k = (e.fecha, e.red, e.origen)
            todos[k] = max(todos.get(k, e.recibido), e.recibido)
    por_red: dict[tuple, list] = {}
    for (fecha, red, origen), ultimo in todos.items():
        por_red.setdefault((fecha, red), []).append((ultimo, origen))
    mandaron: dict[tuple, datetime] = {}
    for (fecha, red), lista in por_red.items():
        for ultimo, origen in sorted(lista, key=lambda x: (-x[0].timestamp(), x[1]))[:origenes_por_red]:
            mandaron[(fecha, red, origen)] = ultimo
    votos = [v for v in votos if desde <= v.fecha <= hasta]
    estaciones = {(v.fecha, v.estacion, v.rio) for v in votos}
    vio: dict[tuple, tuple] = {}
    for x in votos + [s for s in vistas if (s.fecha, s.estacion, s.rio) in estaciones]:
        k = (x.fecha, x.estacion, x.rio, x.red, x.origen)
        hora, visto = vio.get(k, (x.hora, x.visto))
        vio[k] = (max(hora, x.hora), max(visto, x.visto))
    primeros: dict[tuple, datetime] = {}
    for v in votos:
        k = (v.fecha, v.estacion, v.rio, v.hora, v.valor, v.tendencia, v.red)
        primeros[k] = min(primeros.get(k, v.recibido), v.recibido)
    formas: dict[tuple, dict] = {}
    for k, t in primeros.items():
        formas.setdefault(k[:6], {})[k[6]] = t
    filas = []
    for k, por_red in formas.items():
        tiempos = sorted(por_red.values())
        confirmada_en = tiempos[minimo - 1] if len(tiempos) >= minimo else None
        contra = ya = pendientes = 0
        if confirmada_en is not None:
            fecha, estacion, rio, hora = k[:4]
            limite = confirmada_en + timedelta(minutes=margen)
            en_contra, en_contra_ya, recientes = set(), set(), set()
            for (f, red, origen), ultimo in mandaron.items():
                if f != fecha:
                    continue
                if ultimo >= confirmada_en - timedelta(minutes=ventana):
                    recientes.add(red)
                if ultimo <= confirmada_en:
                    continue
                h, t = vio.get((fecha, estacion, rio, red, origen), (None, None))
                if not (h is not None and h >= hora and t > confirmada_en):
                    en_contra_ya.add(red)
                if max(ultimo, t or ultimo) > limite and not (h is not None and h >= hora and t > limite):
                    en_contra.add(red)
            contra, ya, pendientes = len(en_contra), len(en_contra_ya), len(recientes - set(por_red))
        e = conocidas.get((k[1], k[2]))
        datos = ((e["lat"], e["lon"], e["umbral_alerta"], e["umbral_emergencia"], e.get("departamento"),
                  e.get("provincia"), e.get("unidad")) if e else (None,) * 7)
        edad = None if confirmada_en is None else ahora - confirmada_en
        filas.append(k + (len(tiempos), confirmada_en, edad, contra, ya, pendientes, e is not None) + datos)
    return filas


class _Cursor:
    def __init__(self, bd):
        self.bd, self.rowcount = bd, -1

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False

    def execute(self, sql, params=None):
        bd = self.bd
        bd.registro.append((sql, params))
        if sql in bd.fallar:
            raise bd.fallar[sql]
        self.rowcount = -1
        if sql == tarea.SQL_ESTACIONES:
            self.rowcount = bd.estaciones
        elif sql == tarea.SQL_DESHACER:
            pedidas = set(zip(*params))
            deshechas = [k for k, (valor, origen) in bd.lecturas.items()
                         if k in pedidas and origen == "comunidad" and valor is not None]
            for k in deshechas:
                bd.lecturas[k] = (None, "comunidad")
            self.rowcount = len(deshechas)
        elif sql == tarea.SQL_SIN_DATO:
            estaciones, rios, desde, _ = params
            self.rowcount = 0
            for estacion, rio in zip(estaciones, rios):
                suyas = [k for k in bd.lecturas if k[:2] == (estacion, rio) and k[2] >= desde]
                if suyas:
                    k = max(suyas, key=lambda k: (k[2], k[3]))
                    valor, origen = bd.lecturas[k]
                    if origen == "comunidad" and valor is not None:
                        bd.lecturas[k] = (None, "comunidad")
                        self.rowcount += 1
        elif sql == SQL_BORRAR_ALERTAS_COMUNIDAD:
            tipo, caudal_ok, vencidas, horas, conservar = params
            antes = len(bd.alertas)
            bd.alertas = [a for a in bd.alertas if not (a["tipo"] == tipo and (
                a["referencia"] in caudal_ok or (vencidas and a["ts"] < bd.ahora - timedelta(hours=horas)
                                                 and a["referencia"] not in conservar)))]
            self.rowcount = antes - len(bd.alertas)
        elif sql == tarea.SQL_PURGA_INUTILES:
            *listas, margen = params
            maduras = list(zip(*listas))
            mas_nueva: dict[tuple, str] = {}
            for v in bd.votos:
                k = (v.fecha, v.estacion, v.rio, v.red, v.origen)
                mas_nueva[k] = max(mas_nueva.get(k, v.hora), v.hora)
            antes = len(bd.votos)
            bd.votos = [v for v in bd.votos if not (
                v.hora < mas_nueva[(v.fecha, v.estacion, v.rio, v.red, v.origen)]
                and any((v.estacion, v.rio, v.fecha) == (e, r, f) and v.hora < h
                        and v.visto <= t + timedelta(minutes=margen) for e, r, f, h, t in maduras))]
            self.rowcount = antes - len(bd.votos)
        elif sql == tarea.SQL_PURGA_VOTOS:
            self.rowcount = bd.purgar("votos", *params)
        elif sql == tarea.SQL_PURGA_VISTAS:
            antes_de, dias = params
            quedan = [s for s in bd.vistas if s.fecha >= antes_de and s.visto >= bd.ahora - timedelta(days=dias)]
            self.rowcount = len(bd.vistas) - len(quedan)
            bd.vistas = quedan
        elif sql == tarea.SQL_PURGA_ENVIOS:
            self.rowcount = bd.purgar("envios", *params)
        elif sql == tarea.SQL_PURGA_SALES:
            self.rowcount = bd.sales_viejas
        elif sql == tarea.SQL_PURGA_RECHAZOS:
            self.rowcount = bd.rechazos_viejos
        elif sql == tarea.SQL_PURGA_UMBRALES:
            self.rowcount = bd.umbrales_viejos

    def executemany(self, sql, filas):
        bd = self.bd
        filas = list(filas)
        bd.registro.append((sql, filas))
        self.rowcount = len(filas)
        if sql == SQL_CAUDAL_COMUNIDAD:
            for f in filas:
                clave = (f[0], f[1], f[4], f[5])
                if bd.lecturas.get(clave, (None, "comunidad"))[1] == "comunidad":   # no pisa una de ANA directo
                    bd.lecturas[clave] = (f[6], "comunidad")
        elif sql == SQL_ALERTA_RIO:
            bd.alertas += [{"tipo": f[0], "referencia": f[1], "nivel": f[3], "detalle": f[4], "ts": bd.ahora}
                           for f in filas]

    def fetchone(self):
        bd = self.bd
        sql, params = bd.registro[-1]
        if sql == tarea.SQL_HAY_TABLAS:
            return (bd.hay_tablas,)
        if sql == tarea.SQL_LIMITE:
            return ("5min", "60s")   # el de antes (db.conectar pone 300 s) y el nuevo
        if sql == tarea.SQL_CUENTA:
            return (len(bd.votos), bd.bytes, len(bd.envios) if bd.cuenta_envios is None else bd.cuenta_envios)
        if sql == SQL_HAY_CAUCES:
            return (False,)
        assert sql == SQL_RIO_POR_LA_CIUDAD, sql
        return (False,)

    def fetchall(self):
        bd = self.bd
        sql, params = bd.registro[-1]
        if sql == tarea.SQL_LATIDOS:
            return [(s, ts, r, bd.ahora) for s, ts, r in bd.latidos if s in ("ingesta", "ana")]
        if sql == tarea.SQL_ENVIOS:
            desde, hasta = params
            grupos: dict[tuple, list] = {}
            for e in bd.envios:
                if desde <= e.fecha <= hasta:
                    grupos.setdefault((e.fecha, e.red), []).append(e)
            filas = []
            for (fecha, _), es in sorted(grupos.items()):
                ultimo = max((e.recibido for e in es if e.filas > e.descartadas), default=None)
                vacio = max((e.recibido for e in es if e.filas == 0 and e.con_ayer), default=None)
                sin = max((e.recibido for e in es if 0 < e.filas == e.descartadas), default=None)
                filas.append((fecha, len(es), ultimo, vacio, sin, bd.ahora))
            return filas
        if sql == tarea.SQL_FORMAS:
            return _formas(bd.votos, bd.vistas, bd.envios, bd.conocidas, bd.ahora, *params)
        if sql == tarea.SQL_MANDADAS:
            desde, hasta, minimo = params
            redes: dict[tuple, set] = {}
            for v in bd.votos:
                if desde <= v.fecha <= hasta and v.valor is not None:
                    redes.setdefault((v.fecha, v.estacion, v.rio), set()).add(v.red)
            cuenta: dict[date, int] = {}
            for (fecha, _, _), r in redes.items():
                if len(r) >= minimo:
                    cuenta[fecha] = cuenta.get(fecha, 0) + 1
            return sorted(cuenta.items())
        if sql == tarea.SQL_GUARDADAS:
            [desde] = params
            ultimas: dict[tuple, tuple] = {}
            for (estacion, rio, fecha, hora), (valor, origen) in bd.lecturas.items():
                if fecha >= desde and valor is not None:
                    if (estacion, rio) not in ultimas or (fecha, hora) > ultimas[(estacion, rio)][:2]:
                        ultimas[(estacion, rio)] = (fecha, hora, origen)
            return [(e, r, f, h, o) for (e, r), (f, h, o) in sorted(ultimas.items())]
        if sql == tarea.SQL_NIVELES:
            return [(a["referencia"], a["nivel"], a.get("detalle")) for a in bd.alertas]
        if sql == tarea.SQL_RECHAZOS:
            return list(bd.rechazos)
        assert sql == tarea.SQL_UMBRALES, sql
        return list(bd.umbrales)


class _Bd:
    """
    La BD simulada: los votos, lo visto y los envíos del buzón, las estaciones conocidas, los latidos
    ((servicio, ts, resumen)), lectura_caudal y las alertas de ríos, y lo que responde cada consulta de la tarea,
    como Postgres; anota cada sentencia. La hora de la BD es `ahora` (por defecto, hoy a las HORA_DE_LA_BD de
    Perú: las pruebas no dependen de la hora en que corren). hay_tablas: si la migración ya se aplicó.
    estaciones: filas que cambia SQL_ESTACIONES. guardadas: lecturas de ANA directo con valor ((estación, río,
    fecha, hora)); escritas: las del relevo comunitario con valor (SQL_DESHACER las deshace). alertas: (tipo,
    referencia, nivel, hace cuántos minutos se escribió). rechazos: filas de SQL_RECHAZOS; umbrales: de
    SQL_UMBRALES. bytes y cuenta_envios: los de la cuenta (cuenta_envios None: los envíos del buzón). fallar:
    {sql: excepción}.
    """

    def __init__(self, votos=(), envios=(), latidos=(), conocidas=None, hay_tablas=True, estaciones=0,
                 guardadas=(), escritas=(), alertas=(), rechazos=(), umbrales=(), bytes=0, cuenta_envios=None,
                 fallar=None, vistas=(), ahora=None):
        self.votos, self.envios, self.latidos, self.vistas = list(votos), list(envios), list(latidos), list(vistas)
        self.conocidas = CONOCIDAS if conocidas is None else conocidas
        self.hay_tablas, self.estaciones = hay_tablas, estaciones
        self.ahora = ahora or _lima(_fechas()[1], HORA_DE_LA_BD)
        self.lecturas = {tuple(k): (1.0, None) for k in guardadas}
        self.lecturas.update({tuple(k): (1.0, "comunidad") for k in escritas})
        self.alertas = [{"tipo": t, "referencia": r, "nivel": n, "ts": self.ahora - timedelta(minutes=m)}
                        for t, r, n, m in alertas]
        self.rechazos, self.umbrales, self.bytes, self.cuenta_envios = list(rechazos), list(umbrales), bytes, cuenta_envios
        self.sales_viejas = self.rechazos_viejos = self.umbrales_viejos = 0
        self.fallar = fallar or {}
        self.registro = []

    @property
    def escritas(self):
        """Las lecturas del relevo comunitario que tienen valor en lectura_caudal."""
        return {k for k, (valor, origen) in self.lecturas.items() if origen == "comunidad" and valor is not None}

    def cursor(self):
        return _Cursor(self)

    def purgar(self, tabla, antes_de, dias):
        filas = getattr(self, tabla)
        quedan = [f for f in filas if f.fecha >= antes_de and f.recibido >= self.ahora - timedelta(days=dias)]
        setattr(self, tabla, quedan)
        return len(filas) - len(quedan)

    def sentencias(self):
        return [s for s, _ in self.registro]

    def params(self, sql):
        return [p for s, p in self.registro if s == sql]

    def latido(self, servicio):
        """El resumen del latido `servicio` que escribió la corrida (None si no lo escribió)."""
        escritos = [json.loads(datos) for s, datos in self.params(SQL_LATIDO) if s == servicio]
        assert len(escritos) <= 1, escritos
        return escritos[0] if escritos else None

    def referencias(self):
        """Las referencias de las alertas de ríos que hay ahora."""
        return sorted(a["referencia"] for a in self.alertas)

    def valor(self, estacion, rio, fecha, hora):
        """El valor de esa lectura en lectura_caudal (None sin valor o si no está)."""
        return self.lecturas.get((estacion, rio, fecha, hora), (None, None))[0]


def _con_reportes(ayer_origenes=(A, B, C), hoy_origenes=(A, B, C), hace_min=20, reporte_ayer=None,
                  reporte_hoy=None, reenvio_min=None, ayer_hace_min=None, **kw):
    """La BD con los reportes reales mandados por esos orígenes (ayer y hoy), hace `hace_min` minutos (el de
    ayer, hace `ayer_hace_min` si se da) y, con `reenvio_min`, mandados otra vez hace esos minutos (la app
    reenvía el reporte: otro envío y visto)."""
    ayer, hoy = _fechas()
    bd = _Bd(**kw)
    for fecha, filas, origenes, hace in (
            (ayer, REPORTE_AYER if reporte_ayer is None else reporte_ayer, ayer_origenes,
             hace_min if ayer_hace_min is None else ayer_hace_min),
            (hoy, REPORTE_HOY if reporte_hoy is None else reporte_hoy, hoy_origenes, hace_min)):
        recibido = _hace(bd, hace)
        bd.votos += _votos(filas, fecha, origenes, recibido)
        bd.envios += [Envio(fecha, o, recibido, filas=len(filas)) for o in origenes]
        if reenvio_min is not None:
            bd.envios += [Envio(fecha, o, _hace(bd, reenvio_min), filas=len(filas)) for o in origenes]
    if reenvio_min is not None:
        bd.votos = [v._replace(visto=_hace(bd, reenvio_min)) for v in bd.votos]
    return bd


def _directo(reportes):
    """La pasada de la ingesta si leyera a ANA directo con esos reportes ({fecha: filas de ANA})."""
    p = recolectar.Pasada()
    with mock.patch.object(ana, "reporte_caudal", side_effect=lambda f: ana.estaciones_de(reportes[f])):
        recolectar._caudal(p)
    return p


def _lo_que_se_compara(e):
    """Lo que la pasada usa de una estación (lectura_caudal no guarda distrito ni operador)."""
    return (e.estacion, e.rio, e.departamento, e.provincia, e.valor, e.unidad, e.umbral_alerta, e.umbral_emergencia,
            e.tendencia, e.hora, e.lat, e.lon, e.estado)


def _correr(bd):
    @contextmanager
    def falso_conectar():
        yield bd

    bd.registro = []   # cada corrida, sus sentencias
    with mock.patch.object(tarea, "conectar", falso_conectar):
        return tarea.actualizar()


def _hace(bd, minutos):
    return bd.ahora - timedelta(minutes=minutos)


def _pasan(bd, minutos):
    """Pasan `minutos` en la BD simulada (lo guardado queda más viejo)."""
    bd.ahora += timedelta(minutes=minutos)


def _reenvian(bd, origenes, hace):
    """Esos orígenes volvieron a mandar hace `hace` minutos lo mismo que ya habían mandado: un envío de cada
    fecha y, como en la RPC, el visto de la hora más nueva de cada estación (de sus votos o de lo visto)."""
    t = _hace(bd, hace)
    redes = {v.origen: v.red for v in bd.votos}
    nuevas: dict[tuple, str] = {}
    for v in bd.votos:
        if v.origen in origenes:
            k = (v.origen, v.fecha, v.estacion, v.rio)
            nuevas[k] = max(nuevas.get(k, v.hora), v.hora)
    vistas = {(s.origen, s.fecha, s.estacion, s.rio): s.hora for s in bd.vistas if s.origen in origenes}
    bd.envios += [Envio(f, o, t, en_red=redes.get(o)) for f in sorted({k[1] for k in [*nuevas, *vistas]})
                  for o in origenes]
    bd.votos = [v._replace(visto=t) if nuevas.get(k := (v.origen, v.fecha, v.estacion, v.rio)) == v.hora
                and vistas.get(k, "") <= v.hora else v for v in bd.votos]
    bd.vistas = [s._replace(visto=t) if s.origen in origenes
                 and s.hora >= nuevas.get((s.origen, s.fecha, s.estacion, s.rio), "") else s for s in bd.vistas]


def _ve(bd, voto, t):
    """Lo que la RPC anota como visto (privado.relevo_ana_vista): de cada fecha, estación, red y origen, la hora
    más nueva y la última vez."""
    clave = (voto.fecha, voto.estacion, voto.rio, voto.red, voto.origen)
    for i, s in enumerate(bd.vistas):
        if (s.fecha, s.estacion, s.rio, s.red, s.origen) == clave:
            bd.vistas[i] = s._replace(hora=max(s.hora, voto.hora), visto=t)
            return
    bd.vistas.append(Vista(voto.fecha, voto.estacion, voto.rio, voto.origen, voto.red, voto.hora, t))


def _manda(bd, origenes, hace, filas, fecha=None, red=None, sin_votos=False, lleno=False):
    """Esos orígenes mandan hace `hace` minutos esas filas de ANA (un reporte de `fecha`; por defecto, hoy), cada
    uno en su llamada, con las reglas del voto de la RPC (sin revisar coordenadas ni la hora: eso lo prueba
    supabase/pruebas/relevo_ana.sql). De cada estación conocida, la fila de hora más nueva: lo que el origen ya
    votó a esa hora, solo el visto; un voto nuevo si su red ya votó esa hora con el mismo valor, o si es una
    hora nueva para su red y ni el origen sumó otra hora de esa estación en la hora de reloj en curso ni su red
    tres; lo demás (otro valor, una hora de más, otros umbrales o, con `sin_votos`, los votos que un límite no
    deja entrar), visto. Y el envío (con_ayer en un "[]" de hoy de una red que mandó el de ayer en las 2 h
    anteriores). `red`: la red de esos orígenes (por defecto, la de cada uno). `lleno`: el buzón en el techo de
    bytes (la RPC responde 'lleno'): ni votos nuevos ni vistos, pero sí el visto de lo ya votado y el envío."""
    ayer, hoy = _fechas()
    fecha = fecha or hoy
    t = _hace(bd, hace)
    en_punto = t.replace(minute=0, second=0, microsecond=0)
    for o in origenes:
        r = red or RED[o]
        unicas: dict[tuple, dict] = {}
        for f in filas:
            k = _clave(f)
            if k in bd.conocidas and (k not in unicas or _texto(f["HORA"]) > _texto(unicas[k]["HORA"])):
                unicas[k] = f
        calzan = 0
        for (estacion, rio), f in unicas.items():
            v = _voto(f, fecha, o, t, red=r)
            e = bd.conocidas[(estacion, rio)]
            calza = (ana._num(f.get("UALERTA")), ana._num(f.get("UEMERGENCIA"))) == (e["umbral_alerta"],
                                                                                     e["umbral_emergencia"])
            calzan += calza
            de_la_estacion = [w for w in bd.votos if (w.fecha, w.estacion, w.rio, w.red) == (fecha, estacion, rio, r)]
            su_red = [w for w in de_la_estacion if w.hora == v.hora]
            propia = any(w.origen == o for w in su_red)
            como_su_red = None if not su_red else all((w.valor, w.tendencia) == (v.valor, v.tendencia) for w in su_red)
            otras = [w for w in de_la_estacion if w.hora != v.hora]
            origen_con_otra = any(w.origen == o and w.recibido >= en_punto for w in otras)
            primeras: dict[str, datetime] = {}
            for w in otras:
                primeras[w.hora] = min(primeras.get(w.hora, w.recibido), w.recibido)
            horas_de_la_red = sum(1 for p in primeras.values() if p >= en_punto)
            if calza and propia:
                bd.votos = [w._replace(visto=t) if (w.fecha, w.estacion, w.rio, w.hora, w.red, w.origen)
                            == (fecha, estacion, rio, v.hora, r, o) else w for w in bd.votos]
            elif lleno:
                pass   # no cabe nada: ni el voto ni lo visto
            elif (calza and not sin_votos
                  and (como_su_red or (como_su_red is None and not origen_con_otra and horas_de_la_red < 3))):
                bd.votos.append(v)
            else:
                _ve(bd, v, t)
        con_ayer = fecha == hoy and not filas and any(
            e.fecha == ayer and e.red == r and e.filas > e.descartadas and t - timedelta(minutes=120) < e.recibido <= t
            for e in bd.envios)
        bd.envios.append(Envio(fecha, o, t, filas=len(filas), descartadas=len(filas) - calzan, con_ayer=con_ayer,
                               en_red=None if r == RED[o] else r))


def _con_cambios(reporte, **cambios):
    """El reporte real con las filas de esas estaciones cambiadas ({estación: cambios}; con None, sin esa fila):
    lo que manda quien inventa (el resto, copiado del real, para no contradecir nada)."""
    filas = []
    for f in reporte:
        cambio = cambios.get(f["ESTACION"].replace(" ", "_"), {})
        if cambio is not None:
            filas.append({**f, **cambio})
    return filas


def _confirmar(votos, envios=(), conocidas=CONOCIDAS, ahora=None, vistas=()):
    """confirmar() con lo que respondería SQL_FORMAS."""
    ayer, hoy = _fechas()
    m = tarea.MARGEN_OMISION_MIN
    return tarea.confirmar(_formas(votos, list(vistas), list(envios), conocidas, ahora or datetime.now(timezone.utc),
                                   ayer, hoy, tarea.ORIGENES_POR_RED, ayer, hoy, tarea.CONSENSO_MIN, m, m, m,
                                   tarea.VENTANA_HOY_MIN))


# ---------------------------------------------------------------------------------------
# La muestra
# ---------------------------------------------------------------------------------------
class TestMuestra(unittest.TestCase):
    def test_reportes_reales_y_estaciones_conocidas(self):
        self.assertEqual((len(REPORTE_AYER), len(REPORTE_HOY), len(CONOCIDAS)), (59, 59, 60))
        for reporte in (REPORTE_AYER, REPORTE_HOY):
            claves = [_clave(f) for f in reporte]
            self.assertEqual(len(claves), len(set(claves)))           # cada estación una sola vez
            self.assertTrue(set(claves) <= set(CONOCIDAS))
            # las dos fechas traen un reporte completo
            self.assertGreaterEqual(sum(1 for f in reporte if _texto(f["VALOR"])), MIN_ESTACIONES_ANA)
        # Amaru Mayu: su río, con los espacios duros con que lo trae ANA desde diciembre
        self.assertIn(("Amaru Mayu", "Madre\u00a0De\u00a0Dios"), CONOCIDAS)
        self.assertEqual(_real(REPORTE_AYER, "Amaru Mayu")["RIO"], "Madre\u00a0De\u00a0Dios")
        # Pucallpa, en alerta en el reporte de hoy (los escenarios la usan); Palmales, normal
        self.assertEqual(ana.estaciones_de([_real(REPORTE_HOY, "Pucallpa")])[0].estado, "alerta")
        self.assertEqual(ana.estaciones_de([_real(REPORTE_HOY, "Palmales")])[0].estado, "normal")


# ---------------------------------------------------------------------------------------
# El consenso
# ---------------------------------------------------------------------------------------
class TestConsenso(unittest.TestCase):
    """confirmar() con votos de filas reales de ANA."""

    def confirmar(self, votos, conocidas=CONOCIDAS, envios=(), ahora=None, vistas=()):
        return _confirmar(votos, envios, conocidas, ahora, vistas)

    def votos(self, fila, origenes, fecha=None, recibido=None, **cambios):
        fecha = fecha or _fechas()[1]
        return [_voto(fila, fecha, o, recibido or datetime.now(timezone.utc), **cambios) for o in origenes]

    def estaciones(self, consenso, fecha=None):
        return ana.estaciones_de(consenso.reportes.get(fecha or _fechas()[1], []))

    def test_dos_redes_confirman_lo_mismo_que_leeria_la_ingesta(self):
        palmales = _real(REPORTE_HOY, "Palmales")
        c = self.confirmar(self.votos(palmales, (A, B)))
        [e] = self.estaciones(c)
        # la misma conversión que el pedido a ANA con la fila real tal como vino (espacios incluidos)
        self.assertEqual(_lo_que_se_compara(e), _lo_que_se_compara(ana.estaciones_de([palmales])[0]))
        self.assertEqual(_lo_que_se_compara(e),
                         ("Palmales", "Zarumilla", "Tumbes", "Zarumilla", 61.85, "m³/s", 600.0, 800.0, "Descendente",
                          "08:00", -3.652913, -80.187063, "normal"))
        self.assertEqual((c.disputadas, c.excluidas, c.ignorados), ([], set(), 0))

    def test_el_reporte_entero_con_dos_redes(self):
        c = self.confirmar(_votos(REPORTE_HOY, _fechas()[1], (A, B), datetime.now(timezone.utc)))
        self.assertEqual(sorted(map(_lo_que_se_compara, self.estaciones(c))),
                         sorted(map(_lo_que_se_compara, ana.estaciones_de(REPORTE_HOY))))
        self.assertEqual((c.ignorados, c.disputadas, len(c.estaciones)), (0, [], 59))

    def test_basta_una_red(self):
        palmales = _real(REPORTE_HOY, "Palmales")
        c = self.confirmar(self.votos(palmales, (A,)))
        self.assertEqual([_lo_que_se_compara(e) for e in self.estaciones(c)],
                         [_lo_que_se_compara(ana.estaciones_de([palmales])[0])])
        # cinco teléfonos de la misma red (la misma /24) son una sola red
        votos = [_voto(palmales, _fechas()[1], o, datetime.now(timezone.utc), red="red-casa") for o in ORIGENES[:5]]
        [lectura] = self.confirmar(votos).estaciones[("Palmales", "Zarumilla")]
        self.assertEqual([g.redes for g in lectura.fuertes], [1])

    def test_entre_formas_de_una_sola_red_la_mas_alta_y_la_que_llego_al_ultimo(self):
        # sin dos redes que digan lo mismo no hay disputa: cuenta primero la que deja más alta a la estación y,
        # entre iguales, la que llegó al último (ANA corrigió el valor)
        pucallpa, ahora = _real(REPORTE_HOY, "Pucallpa"), datetime.now(timezone.utc)
        votos = [v for o, hace, valor in ((A, 30, "146.62"), (B, 20, "100.00"), (C, 10, "101.00"))
                 for v in self.votos(pucallpa, (o,), recibido=ahora - timedelta(minutes=hace), VALOR=valor)]
        c = self.confirmar(votos)
        [lectura] = c.estaciones[("Pucallpa", "Ucayali")]
        self.assertEqual(([g.valor for g in lectura.fuertes], lectura.motivo, c.disputadas),
                         ([146.62, 101.0, 100.0], None, []))
        # en cuanto otra red repite una, solo cuenta esa
        [lectura] = self.confirmar(votos + self.votos(pucallpa, (D,), VALOR="100.00")).estaciones[("Pucallpa", "Ucayali")]
        self.assertEqual([(g.valor, g.redes) for g in lectura.fuertes], [(100.0, 2)])

    def test_dos_redes_le_ganan_a_una_por_omision(self):
        # A sola manda Palmales a las 09:00; pasado el margen B y C siguen con la 08:00: la 09:00 no cuenta (si ya se
        # escribió, se deshace) y la estación sigue con la 08:00, sin quedar en disputa. Con una sola en contra, vale
        _, hoy = _fechas()
        ahora = datetime.now(timezone.utc)
        palmales = _real(REPORTE_HOY, "Palmales")
        nueve = self.votos(palmales, (A,), recibido=ahora - timedelta(minutes=90), HORA="09:00", VALOR="62.00")
        for redes, hora in (((B, C), "08:00"), ((B,), "09:00")):
            with self.subTest(redes=len(redes)):
                ocho = [_voto(palmales, hoy, o, ahora - timedelta(minutes=200), visto=ahora - timedelta(minutes=5))
                        for o in redes]
                c = self.confirmar(nueve + ocho, envios=[Envio(hoy, o, ahora - timedelta(minutes=5)) for o in redes],
                                   ahora=ahora)
                self.assertEqual(([e.hora for e in self.estaciones(c)], c.excluidas), ([hora], set()))
                self.assertEqual([(d["hora"], d["motivo"]) for d in c.disputadas],
                                 [("09:00", "omision")] if len(redes) == 2 else [])

    def test_una_red_en_contra_no_frena_a_las_demas(self):
        _, hoy = _fechas()
        palmales = _real(REPORTE_HOY, "Palmales")
        votos = self.votos(palmales, (A, B)) + self.votos(palmales, (C,), VALOR="     70.00")
        [e] = self.estaciones(self.confirmar(votos))
        self.assertEqual(e.valor, 61.85)
        # dos redes en contra: en disputa, y la estación queda fuera
        c = self.confirmar(votos + self.votos(palmales, (D,), VALOR="70.00"))
        self.assertEqual(c.reportes, {})
        self.assertEqual(c.disputadas, [{"estacion": "Palmales", "rio": "Zarumilla", "fecha": hoy.isoformat(),
                                         "hora": "08:00", "motivo": "valor"}])
        self.assertEqual(c.excluidas, {("Palmales", "Zarumilla")})

    def test_valor_y_tendencia_son_la_forma(self):
        palmales = _real(REPORTE_HOY, "Palmales")
        for cambio in ({"VALOR": "61.86"}, {"TENDENCIA": "Estable"}):
            with self.subTest(cambio=cambio):
                c = self.confirmar(self.votos(palmales, (A, B)) + self.votos(palmales, (C, D), **cambio))
                self.assertEqual((c.reportes, len(c.disputadas)), ({}, 1))
        # el número se compara como número ('61.850' es 61.85) y la tendencia sin mayúsculas ni espacios
        c = self.confirmar(self.votos(palmales, (A,)) + self.votos(palmales, (B,), VALOR="61.850",
                                                                    TENDENCIA=" descendente "))
        self.assertEqual(len(self.estaciones(c)), 1)
        # una tendencia que no es de ANA no cuenta como texto libre: queda sin tendencia
        c = self.confirmar(self.votos(palmales, (A, B), TENDENCIA="Sube mucho, evacuen"))
        self.assertEqual(self.estaciones(c)[0].tendencia, "")

    def test_los_textos_son_los_de_la_estacion_no_los_del_telefono(self):
        # departamento, provincia, unidad, umbrales y coordenadas: los de privado.ana_estacion; lo que manden los
        # teléfonos en esas claves no llega a lectura_caudal ni a las alertas (alerta.zona es el departamento)
        palmales = _real(REPORTE_HOY, "Palmales")
        votos = self.votos(palmales, (A, B), DEPARTAMENTO="Lima", PROVINCIA="Inventada", UNIDADMEDIDA="litros",
                           UALERTA="1", LATITUD="-12.0")
        [e] = self.estaciones(self.confirmar(votos))
        self.assertEqual((e.departamento, e.provincia, e.unidad, e.umbral_alerta, e.lat),
                         ("Tumbes", "Zarumilla", "m³/s", 600.0, -3.652913))

    def test_estacion_desconocida_no_cuenta(self):
        palmales = _real(REPORTE_HOY, "Palmales")
        conocidas = {k: v for k, v in CONOCIDAS.items() if k != ("Palmales", "Zarumilla")}
        c = self.confirmar(self.votos(palmales, (A, B, C)), conocidas)
        self.assertEqual((c.reportes, c.disputadas, c.ignorados), ({}, [], 3))

    def test_sin_umbral_y_rio_con_espacios_duros(self):
        ayer, _ = _fechas()
        amaru, biavo = _real(REPORTE_AYER, "Amaru Mayu"), _real(REPORTE_HOY, "Biavo")
        c = self.confirmar(self.votos(amaru, (A, B), fecha=ayer) + self.votos(biavo, (A, B)))
        [e_amaru] = self.estaciones(c, ayer)
        self.assertEqual(e_amaru.rio, "Madre\u00a0De\u00a0Dios")
        [e_biavo] = self.estaciones(c)
        self.assertEqual((e_biavo.umbral_alerta, e_biavo.umbral_emergencia, e_biavo.estado), (None, None, "s.d."))

    def test_lectura_sin_valor(self):
        palmales = _real(REPORTE_HOY, "Palmales")
        [e] = self.estaciones(self.confirmar(self.votos(palmales, (A, B), VALOR="s.d.")))
        self.assertEqual((e.valor, e.estado), (None, "s.d."))

    def test_la_ultima_hora_confirmada(self):
        palmales = _real(REPORTE_HOY, "Palmales")
        votos = self.votos(palmales, (A, B)) + self.votos(palmales, (A, B), HORA="09:00", VALOR="62.00")
        [e] = self.estaciones(self.confirmar(votos))
        self.assertEqual((e.hora, e.valor), ("09:00", 62.0))
        votos += self.votos(palmales, (C,), HORA="10:00", VALOR="63.00")   # una sola red basta
        [e] = self.estaciones(self.confirmar(votos))
        self.assertEqual((e.hora, e.valor), ("10:00", 63.0))

    def test_una_hora_que_ana_no_publica_queda_en_disputa_por_omision(self):
        # Pucallpa en alerta a las 07:00; dos redes se adelantan con una lectura de las 07:01 en 1.00 (normal). Si,
        # pasado el margen, dos redes siguen mandando el reporte con las 07:00 como la más nueva (un envío y el
        # visto de su voto), ANA no publica las 07:01
        _, hoy = _fechas()
        ahora = datetime.now(timezone.utc)
        pucallpa = _real(REPORTE_HOY, "Pucallpa")
        confirmada = ahora - timedelta(minutes=tarea.MARGEN_OMISION_MIN + 30)   # el margen pasó hace 30 min
        falsa = self.votos(pucallpa, (A, B), recibido=confirmada, HORA="07:01", VALOR="1.00")
        for vistas, redes, en_disputa in ((35, (C, D), False), (25, (C, D), True), (25, (C,), False)):
            with self.subTest(minutos_atras=vistas, redes=len(redes)):
                visto = ahora - timedelta(minutes=vistas)
                honestas = [_voto(pucallpa, hoy, o, ahora - timedelta(minutes=200), visto=visto) for o in redes]
                envios = [Envio(hoy, o, visto, filas=5) for o in redes]
                c = self.confirmar(falsa + honestas, envios=envios, ahora=ahora)
                if en_disputa:
                    self.assertEqual(c.disputadas, [{"estacion": "Pucallpa", "rio": "Ucayali", "fecha": hoy.isoformat(),
                                                     "hora": "07:01", "motivo": "omision"}])
                    self.assertEqual((c.reportes, c.excluidas), ({}, {("Pucallpa", "Ucayali")}))
                else:
                    [e] = self.estaciones(c)
                    self.assertEqual((e.hora, e.valor, c.disputadas), ("07:01", 1.0, []))

    def test_la_omision_ve_la_hora_inventada_sin_votos_anteriores(self):
        # de madrugada: dos redes inventan Pucallpa de hoy a las 01:00 y el reporte de hoy de los teléfonos
        # honestos todavía no trae Pucallpa (no hay ningún voto de una hora anterior de hoy). Lo que cuenta en
        # contra es haber mandado el reporte de esa fecha sin esa estación pasado el margen
        _, hoy = _fechas()
        ahora = datetime.now(timezone.utc)
        pucallpa, palmales = _real(REPORTE_HOY, "Pucallpa"), _real(REPORTE_HOY, "Palmales")
        falsa = self.votos(pucallpa, (D, E), recibido=ahora - timedelta(minutes=80), HORA="01:00", VALOR="1.00")

        def honestos(redes, hace):
            # Palmales, que mandan desde hace 200 min y volvieron a mandar hace `hace` (su visto)
            return [_voto(palmales, hoy, o, ahora - timedelta(minutes=200), visto=ahora - timedelta(minutes=hace))
                    for o in redes]

        for hace, redes, en_disputa in ((5, (A, B), True), (5, (A,), False), (25, (A, B), False)):
            with self.subTest(hace=hace, redes=redes):
                # el margen de la falsa pasó hace 20 min: un envío de hace 25 min todavía no la contradice
                envios = [Envio(hoy, o, ahora - timedelta(minutes=hace), filas=5) for o in redes]
                c = self.confirmar(falsa + honestos(redes, hace), envios=envios, ahora=ahora)
                self.assertEqual([d["motivo"] for d in c.disputadas], ["omision"] if en_disputa else [])
        # la red que manda la estación a esa hora o después no la contradice
        envios = [Envio(hoy, o, ahora - timedelta(minutes=5), filas=5) for o in (A, B)]
        despues = self.votos(pucallpa, (A,), recibido=ahora - timedelta(minutes=5), HORA="02:00")
        c = self.confirmar(falsa + honestos((A, B), 5) + despues, envios=envios, ahora=ahora)
        self.assertEqual(c.disputadas, [])
        # un envío "[]" cuenta en contra: de madrugada es lo único que trae ANA de hoy (antes no contaba, y una
        # hora de hoy inventada de madrugada maduraba sin que nadie la contradijera)
        envios = [Envio(hoy, o, ahora - timedelta(minutes=5), filas=0) for o in (A, B)]
        c = self.confirmar(falsa + honestos((A, B), 5), envios=envios, ahora=ahora)
        self.assertEqual([d["motivo"] for d in c.disputadas], ["omision"])
        # uno sin ninguna fila que calce, no
        envios[1] = Envio(hoy, B, ahora - timedelta(minutes=5), filas=5, descartadas=5)
        self.assertEqual(self.confirmar(falsa + honestos((A, B), 5), envios=envios, ahora=ahora).disputadas, [])

    def test_la_edad_y_las_redes_en_contra_de_cada_forma(self):
        _, hoy = _fechas()
        ahora = datetime.now(timezone.utc)
        palmales = _real(REPORTE_HOY, "Palmales")
        votos = (self.votos(palmales, (A,), recibido=ahora - timedelta(minutes=90))
                 + self.votos(palmales, (B, C), recibido=ahora - timedelta(minutes=75)))
        c = self.confirmar(votos, envios=[Envio(hoy, D, ahora - timedelta(minutes=5), filas=3)], ahora=ahora)
        [lectura] = c.estaciones[("Palmales", "Zarumilla")]
        [g] = lectura.fuertes
        # confirmada con la primera red; D mandó el reporte sin Palmales pasado el margen: una red en contra (y
        # también sin esperar el margen), y una red que venía mandando el reporte y no la votó (pendiente)
        self.assertEqual((g.redes, g.edad, g.contra, g.contra_ya, g.pendientes, lectura.motivo),
                         (3, timedelta(minutes=90), 1, 1, 1, None))
        # si D la manda así, ya no está en contra ni pendiente
        votos += self.votos(palmales, (D,), recibido=ahora - timedelta(minutes=5))
        [lectura] = self.confirmar(votos, envios=[Envio(hoy, D, ahora - timedelta(minutes=5), filas=3)],
                                   ahora=ahora).estaciones[("Palmales", "Zarumilla")]
        self.assertEqual([(g.redes, g.contra, g.contra_ya, g.pendientes) for g in lectura.fuertes], [(4, 0, 0, 0)])

    def test_lo_que_un_origen_vio_sin_votar_no_cuenta_en_contra(self):
        # Palmales 09:00 confirmada por B y C. A y D también la mandaron, pero su fila quedó como vista (su red ya
        # había votado esa hora con otro valor o ya había sumado sus horas nuevas de esa hora de reloj); pasado
        # el margen siguen mandando el reporte con Palmales a las 09:00. No la contradicen: la vieron (antes
        # contaban en contra y la lectura real quedaba en disputa)
        _, hoy = _fechas()
        ahora = datetime.now(timezone.utc)
        palmales = _real(REPORTE_HOY, "Palmales")
        votos = self.votos(palmales, (B, C), recibido=ahora - timedelta(minutes=180), HORA="09:00", VALOR="62.00")
        envios = [Envio(hoy, o, ahora - timedelta(minutes=5), filas=5) for o in (A, D)]
        vistas = [Vista(hoy, "Palmales", "Zarumilla", o, RED[o], "09:00", ahora - timedelta(minutes=5)) for o in (A, D)]
        c = self.confirmar(votos, envios=envios, ahora=ahora, vistas=vistas)
        self.assertEqual((c.disputadas, [e.hora for e in self.estaciones(c)]), ([], ["09:00"]))
        # sin lo visto, A y D la contradecían
        c = self.confirmar(votos, envios=envios, ahora=ahora)
        self.assertEqual([d["motivo"] for d in c.disputadas], ["omision"])
        # lo visto de una hora anterior, o de otra estación, no la respalda
        for cambio in ({"hora": "08:00"}, {"estacion": "El Tigre", "rio": "Tumbes"}):
            with self.subTest(cambio=cambio):
                c = self.confirmar(votos, envios=envios, ahora=ahora, vistas=[s._replace(**cambio) for s in vistas])
                self.assertEqual([d["motivo"] for d in c.disputadas], ["omision"])

    def test_de_cada_red_cuentan_sus_ocho_origenes_mas_recientes(self):
        # SQL_FORMAS mira de cada fecha y red solo los envíos de sus ORIGENES_POR_RED orígenes más recientes. A y B
        # confirmaron Palmales 09:00; C y D mandaron después el reporte sin ella: dos redes en contra. Ocho
        # orígenes más en la red de C que mandaron más tarde y la vieron tapan a C: su red ya no está en contra
        # (lo que queda: quien tiene 8 orígenes en una red tapa a los honestos de esa red); con siete, no
        ayer, hoy = _fechas()
        ahora = datetime.now(timezone.utc)
        votos = self.votos(_real(REPORTE_HOY, "Palmales"), (A, B), recibido=ahora - timedelta(minutes=100),
                           HORA="09:00", VALOR="62.00")
        envios = [Envio(hoy, o, ahora - timedelta(minutes=20)) for o in (C, D)]
        ocho = ORIGENES[10:18]
        tapan = [Envio(hoy, o, ahora - timedelta(minutes=10), en_red=RED[C]) for o in ocho]
        vieron = [Vista(hoy, "Palmales", "Zarumilla", o, RED[C], "09:00", ahora - timedelta(minutes=10)) for o in ocho]
        m = tarea.MARGEN_OMISION_MIN
        for n, contra in ((0, 2), (7, 2), (8, 1)):
            with self.subTest(origenes=n):
                [fila] = _formas(votos, vieron[:n], envios + tapan[:n], CONOCIDAS, ahora, ayer, hoy,
                                 tarea.ORIGENES_POR_RED, ayer, hoy, tarea.CONSENSO_MIN, m, m, m, tarea.VENTANA_HOY_MIN)
                self.assertEqual((fila[3], fila[9]), ("09:00", contra))

    def test_la_disputa_de_hoy_no_vuelve_a_la_lectura_de_ayer(self):
        # Palmales: ayer confirmada; hoy, su lectura más nueva en disputa. Fuera de las dos fechas: con la de ayer
        # se volvería a evaluar su alerta con un dato viejo
        ayer, hoy = _fechas()
        palmales_ayer, palmales = _real(REPORTE_AYER, "Palmales"), _real(REPORTE_HOY, "Palmales")
        votos = self.votos(palmales_ayer, (A, B), fecha=ayer)
        votos += self.votos(palmales, (A, B)) + self.votos(palmales, (C, D), VALOR="640.00")
        c = self.confirmar(votos)
        self.assertEqual((c.reportes, c.excluidas), ({}, {("Palmales", "Zarumilla")}))
        # una disputa más vieja que la lectura confirmada más nueva no la saca
        votos += self.votos(palmales, (A, B), HORA="09:00", VALOR="62.00")
        c = self.confirmar(votos)
        self.assertEqual([e.hora for e in self.estaciones(c)], ["09:00"])
        self.assertEqual([e.estacion for e in self.estaciones(c, ayer)], ["Palmales"])
        self.assertEqual(c.excluidas, set())

    def test_las_disputas_mas_nuevas_primero(self):
        ayer, hoy = _fechas()
        votos = []
        for fecha, reporte in ((ayer, REPORTE_AYER), (hoy, REPORTE_HOY)):
            for fila in reporte[:3]:
                votos += self.votos(fila, (A, B), fecha=fecha) + self.votos(fila, (C, D), fecha=fecha, VALOR="0.01")
        c = self.confirmar(votos)
        self.assertEqual([d["fecha"] for d in c.disputadas], [hoy.isoformat()] * 3 + [ayer.isoformat()] * 3)
        self.assertEqual(c.reportes, {})


# ---------------------------------------------------------------------------------------
# El buzón y las constantes
# ---------------------------------------------------------------------------------------
class TestBuzon(unittest.TestCase):
    def test_hoy_solo_con_los_envios_recientes_y_con_filas_que_calzaron(self):
        ayer, hoy = _fechas()
        ahora = datetime.now(timezone.utc)
        filas = [(ayer, 4, ahora - timedelta(hours=20), None, None, ahora), (ayer, 1, None, None, None, ahora),
                 (hoy, 2, ahora - timedelta(minutes=10), None, None, ahora),
                 (hoy, 1, ahora - timedelta(minutes=30), None, None, ahora),
                 (hoy, 3, ahora - timedelta(minutes=121), None, None, ahora), (hoy, 5, None, None, None, ahora),
                 (hoy - timedelta(days=2), 9, ahora, None, None, ahora)]
        b = tarea._buzon(filas, ayer, hoy)
        self.assertEqual(b.envios, {ayer: 5, hoy: 11})
        # una red cuyos envíos no trajeron ninguna fila que calce (como '[]') no cuenta, ni la de hace más de 2 h
        self.assertEqual(b.redes, {ayer: 1, hoy: 2})
        # al día desde el último envío de la red más reciente
        self.assertEqual(b.al_dia_en, ahora - timedelta(minutes=10))
        self.assertIsNone(tarea._buzon(filas[1:2], ayer, hoy).al_dia_en)

    def test_el_vacio_de_hoy_de_una_red_que_mando_el_de_ayer(self):
        # de madrugada el reporte de hoy viene vacío ("[]"): cuenta para hoy si esa red también mandó el de ayer
        # con filas que calzaron en las 2 h anteriores (la RPC lo anota: con_ayer), y al_dia_en sale también de
        # ese "[]": de madrugada los teléfonos siguen al día aunque ANA no traiga nada de hoy (antes al_dia_en
        # salía solo de los envíos con filas y el titular culpaba a SIFEC o a los teléfonos)
        ayer, hoy = _fechas()
        ahora = datetime.now(timezone.utc)
        filas = [(ayer, 1, ahora - timedelta(minutes=20), None, None, ahora),
                 (ayer, 1, ahora - timedelta(minutes=40), None, None, ahora),
                 (hoy, 1, None, ahora - timedelta(minutes=15), None, ahora),
                 (hoy, 1, None, ahora - timedelta(minutes=35), None, ahora)]
        b = tarea._buzon(filas, ayer, hoy)
        self.assertEqual((b.redes, b.al_dia_en, b.hoy_vacio),
                         ({ayer: 2, hoy: 2}, ahora - timedelta(minutes=15), True))
        # un "[]" de hace más de la ventana ya no cuenta para hoy, pero hoy sigue vacío
        filas[3] = (hoy, 1, None, ahora - timedelta(minutes=121), None, ahora)
        b = tarea._buzon(filas, ayer, hoy)
        self.assertEqual((b.redes[hoy], b.hoy_vacio), (1, True))
        # con un envío de hoy con filas más nuevo que el "[]", ya no
        filas.append((hoy, 1, ahora - timedelta(minutes=3), None, None, ahora))
        self.assertFalse(tarea._buzon(filas, ayer, hoy).hoy_vacio)

    def test_redes_que_mandan_filas_que_no_calzan(self):
        ayer, hoy = _fechas()
        ahora = datetime.now(timezone.utc)
        filas = [(hoy, 1, None, None, ahora - timedelta(minutes=5), ahora),
                 (hoy, 2, ahora - timedelta(minutes=3), None, ahora - timedelta(minutes=5), ahora),
                 (hoy, 1, None, None, ahora - timedelta(minutes=150), ahora)]
        # la que también mandó filas que calzaron y la de hace más de la ventana no cuentan
        self.assertEqual(tarea._buzon(filas, ayer, hoy).sin_calzar, {ayer: 0, hoy: 1})

    def test_constantes(self):
        self.assertEqual((tarea.SERVICIO, tarea.FUENTE, tarea.VENTANA_HOY_MIN, tarea.PURGA_DIAS, tarea.MAX_DISPUTADAS,
                          tarea.MARGEN_OMISION_MIN, tarea.LATIDO_VIVO_MIN),
                         ("ana_comunidad", "comunidad", 120, 2, 10, 60, 30))
        # basta un teléfono; dos redes, solo para contradecir, bajar en el acto y la notificación
        self.assertEqual((tarea.CONSENSO_MIN, tarea.RESPALDO_MIN), (1, 2))
        # los techos, como los de la migración
        self.assertEqual((tarea.TECHO_BYTES, tarea.TECHO_ENVIOS), (32 * 1024 * 1024, 200_000))
        # madura: el margen, un reenvío de la app y una vuelta, con las redes que sean (quien inventa puede tener
        # cuatro redes: antes maduraban a los 70 min y a los honestos les quedaban 10 para contradecir)
        self.assertEqual((tarea.MADURA_MIN, tarea.REENVIO_MIN, tarea.CADENCIA_MIN, tarea.VENTANA_SUBIDA_H),
                         (130, 60, 10, 3))
        self.assertEqual(tarea.MADURA_MIN, tarea.MARGEN_OMISION_MIN + tarea.REENVIO_MIN + tarea.CADENCIA_MIN)
        self.assertFalse(hasattr(tarea, "MADURA_LENTA_MIN"))
        # el tope de las formas, lejos de los 180 s en que Celery corta la tarea (backend/tareas.py)
        self.assertEqual((tarea.LIMITE_FORMAS_S, tarea.SQLSTATE_CORTADA), (60, "57014"))

    def test_al_dia_y_faltan_telefonos(self):
        ahora = datetime.now(timezone.utc)
        antes = ahora - timedelta(minutes=50)
        comunidad = {"fuente": "comunidad", "al_dia_en": antes.isoformat()}
        self.assertEqual(tarea.al_dia(comunidad, ahora), antes)
        for resumen in ({"fuente": "comunidad"}, {"fuente": "comunidad", "al_dia_en": "ayer"},
                        {"fuente": "comunidad", "al_dia_en": "2026-12-22T10:00:00"}, {"al_dia_en": antes.isoformat()}):
            with self.subTest(resumen=resumen):
                self.assertEqual(tarea.al_dia(resumen, ahora), ahora)
        self.assertTrue(tarea.faltan_telefonos(ahora - timedelta(minutes=30), {"sin_telefonos": True}, ahora))
        self.assertFalse(tarea.faltan_telefonos(ahora - timedelta(minutes=31), {"sin_telefonos": True}, ahora))
        for resumen in ({"sin_telefonos": False}, {}, {"sin_telefonos": "sí"}, None):
            self.assertFalse(tarea.faltan_telefonos(ahora, resumen, ahora))
        self.assertFalse(tarea.faltan_telefonos(None, {"sin_telefonos": True}, ahora))
        # hoy_vacio y las estaciones por revisar, igual: solo con el latido de los últimos LATIDO_VIVO_MIN minutos
        self.assertTrue(tarea.hoy_vacio(ahora - timedelta(minutes=30), {"hoy_vacio": True}, ahora))
        self.assertFalse(tarea.hoy_vacio(ahora - timedelta(minutes=31), {"hoy_vacio": True}, ahora))
        for resumen in ({"hoy_vacio": False}, {}, {"hoy_vacio": 1}, None):
            self.assertFalse(tarea.hoy_vacio(ahora, resumen, ahora))
        revisar = {"umbrales": ["Palmales (Zarumilla)", 3]}
        self.assertEqual(tarea.umbrales_por_revisar(ahora, revisar, ahora), ["Palmales (Zarumilla)"])
        self.assertEqual(tarea.umbrales_por_revisar(ahora - timedelta(minutes=31), revisar, ahora), [])
        for resumen in ({"umbrales": "Palmales"}, {}, None):
            self.assertEqual(tarea.umbrales_por_revisar(ahora, resumen, ahora), [])


class TestRespondio(unittest.TestCase):
    """La regla de la ingesta (recolectar._caudal) con los reportes confirmados (_reporte)."""

    def pasada(self, votos, redes):
        _, hoy = _fechas()
        consenso = _confirmar(votos)
        # SQL_MANDADAS: por fecha, las estaciones que mandaron con valor CONSENSO_MIN redes o más
        quienes: dict[tuple, set] = {}
        for v in votos:
            if v.valor is not None:
                quienes.setdefault((v.fecha, v.estacion, v.rio), set()).add(v.red)
        mandadas: dict[date, int] = {}
        for (fecha, _, _), r in quienes.items():
            mandadas[fecha] = mandadas.get(fecha, 0) + (len(r) >= tarea.CONSENSO_MIN)
        return recolectar.recolectar_ana_comunidad(tarea._reporte(consenso, redes, mandadas, hoy))

    def test_los_dos_completos_como_la_ingesta(self):
        ayer, hoy = _fechas()
        ahora = datetime.now(timezone.utc)
        votos = _votos(REPORTE_AYER, ayer, (A, B), ahora) + _votos(REPORTE_HOY, hoy, (A, B), ahora)
        p = self.pasada(votos, {ayer: 2, hoy: 2})
        directo = _directo({ayer: REPORTE_AYER, hoy: REPORTE_HOY})
        self.assertEqual((p.fallas, p.ana_fechas), ([], directo.ana_fechas))
        clave = (lambda f: (f[0], f[1]))
        self.assertEqual(sorted(guardar._filas_caudal(p), key=clave), sorted(guardar._filas_caudal(directo), key=clave))

    def test_basta_que_una_red_mande_el_de_hoy(self):
        ayer, hoy = _fechas()
        ahora = datetime.now(timezone.utc)
        votos = _votos(REPORTE_AYER, ayer, (A,), ahora) + _votos(REPORTE_HOY, hoy, (A,), ahora)
        p = self.pasada(votos, {ayer: 1, hoy: 1})
        self.assertEqual((p.fallas, len(p.caudales)), ([], 60))
        # sin ninguna, hoy no respondió
        p = self.pasada(votos, {ayer: 1, hoy: 0})
        self.assertIsNone(p.caudales)
        self.assertEqual(p.fallas, [f"ana:{hoy.isoformat()}"])
        self.assertIn("lo mandaron 0 redes en los últimos 120 min (mínimo: 1)", p.avisos[0])

    def test_mandado_pero_sin_consenso_es_una_falla_propia(self):
        # los teléfonos mandaron el reporte de hoy entero, pero dos redes en contra dejan en disputa la mayoría:
        # hoy falla como 'sin_consenso' y no se escribe la de ayer como si fuera la de hoy
        ayer, hoy = _fechas()
        ahora = datetime.now(timezone.utc)
        votos = _votos(REPORTE_AYER, ayer, (A, B), ahora) + _votos(REPORTE_HOY, hoy, (A, B), ahora)
        votos += [_voto(f, hoy, o, ahora, VALOR="0.01") for o in (C, D) for f in REPORTE_HOY[:40]]
        p = self.pasada(votos, {ayer: 2, hoy: 4})
        self.assertIsNone(p.caudales)
        # las estaciones en disputa quedan fuera de las dos fechas: tampoco alcanza el de ayer
        self.assertEqual(p.fallas, [f"ana:{ayer.isoformat()}:sin_consenso", f"ana:{hoy.isoformat()}:sin_consenso"])
        self.assertEqual(p.ana_fechas, {ayer.isoformat(): "error", hoy.isoformat(): "error"})
        self.assertRegex(p.avisos[0], r"SinConsenso: los teléfonos mandaron 59 estaciones con dato y se confirmaron \d+ \(un ")
        # con pocas en disputa, el reporte se confirma y las demás estaciones se escriben
        votos = [v for v in votos if not (v.origen in (C, D) and v.estacion not in
                                          {_clave(f)[0] for f in REPORTE_HOY[:3]})]
        p = self.pasada(votos, {ayer: 2, hoy: 4})
        self.assertEqual(p.fallas, [])
        self.assertEqual(len(p.caudales), len({_clave(f) for f in REPORTE_AYER + REPORTE_HOY}) - 3)

    def test_de_madrugada_el_de_hoy_casi_vacio(self):
        ayer, hoy = _fechas()
        ahora = datetime.now(timezone.utc)
        votos = _votos(REPORTE_AYER, ayer, (A, B), ahora) + _votos(REPORTE_HOY[:5], hoy, (A, B), ahora)
        p = self.pasada(votos, {ayer: 2, hoy: 2})
        self.assertEqual((p.fallas, p.ana_fechas), ([], {ayer.isoformat(): "completo", hoy.isoformat(): "vacio"}))

    def test_no_sale_a_la_red(self):
        ayer, hoy = _fechas()
        with mock.patch.object(ana, "reporte_caudal", side_effect=AssertionError("salió a la red")):
            p = self.pasada([], {ayer: 0, hoy: 0})
        self.assertEqual(p.fallas, [f"ana:{ayer.isoformat()}", f"ana:{hoy.isoformat()}"])


# ---------------------------------------------------------------------------------------
# Lo que se decide de cada estación
# ---------------------------------------------------------------------------------------
class TestDecidir(unittest.TestCase):
    """decidir(): lo que sube o deja igual a la estación va en la misma vuelta con una sola red; lo que baja su alerta,
    solo maduro (o con dos redes, si la levantó un solo teléfono) y sin quedar por debajo de una lectura más nueva;
    lo que espera no se toca. Con Pucallpa (alerta desde 146, emergencia desde 147)."""

    REF = "Pucallpa (Ucayali)"

    def setUp(self):
        self.ayer, self.hoy = _fechas()
        self.ahora = datetime.now(timezone.utc)
        self.pucallpa = _real(REPORTE_HOY, "Pucallpa")   # hoy 07:00, 146.62: alerta

    def votos(self, origenes, hace, **cambios):
        return [_voto(self.pucallpa, self.hoy, o, self.ahora - timedelta(minutes=hace), **cambios) for o in origenes]

    def decidir(self, votos, nivel=0, guardada=None, solo_subidas=False, envios=(), comunidad=False,
                bloqueada=False, de_uno=False):
        """decidir() para Pucallpa: `guardada`, la hora de hoy de su lectura guardada (de ANA directo o, con
        `comunidad`, de este relevo); `bloqueada`: le llegan otros umbrales; `de_uno`: su alerta de ahora la levantó
        un solo teléfono."""
        consenso = _confirmar(votos, envios, ahora=self.ahora)
        guardadas = {} if guardada is None else {("Pucallpa", "Ucayali"): (self.hoy, guardada)}
        return tarea.decidir(consenso, guardadas, {self.REF: nivel} if nivel else {}, solo_subidas, hoy=self.hoy,
                             bloqueadas={self.REF} if bloqueada else frozenset(),
                             de_comunidad={("Pucallpa", "Ucayali")} if comunidad else frozenset(),
                             de_uno={self.REF} if de_uno else frozenset())

    def escritas(self, d):
        return [(c.estacion, c.hora, c.valor, c.estado) for _, c in d.caudales]

    def test_una_subida_va_en_el_acto(self):
        d = self.decidir(self.votos((A, B), 5))
        self.assertEqual(self.escritas(d), [("Pucallpa", "07:00", 146.62, "alerta")])
        self.assertEqual((d.caudal_ok, [a["nivel"] for a in d.alertas], d.subidas, d.conservar),
                         ([self.REF], ["alerta"], 1, []))
        # de alerta a emergencia también sube
        d = self.decidir(self.votos((A, B), 5, VALOR="150.00"), nivel=1)
        self.assertEqual(([a["nivel"] for a in d.alertas], d.subidas), (["emergencia"], 1))
        # ya en alerta, la misma alerta no sube: se escribe igual y su alerta se renueva
        d = self.decidir(self.votos((A, B), 5), nivel=1)
        self.assertEqual((self.escritas(d), d.caudal_ok, [a["nivel"] for a in d.alertas], d.subidas, d.esperan),
                         ([("Pucallpa", "07:00", 146.62, "alerta")], [self.REF], ["alerta"], 0, 0))

    def test_basta_una_red_para_subir_y_la_alerta_dice_que_falta_confirmarla(self):
        d = self.decidir(self.votos((A,), 5))
        self.assertEqual((self.escritas(d), [(a["nivel"], a["por_confirmar"]) for a in d.alertas], d.subidas),
                         ([("Pucallpa", "07:00", 146.62, "alerta")], [("alerta", True)], 1))
        # la respaldan: otra red, haber madurado sin que nadie la contradiga, u otra hora reciente igual de alta que
        # mandaron dos redes (no una más baja, ni una de hace más de VENTANA_SUBIDA_H horas)
        for nombre, votos, por_confirmar in (
                ("otra red", self.votos((A, B), 5), False),
                ("madura", self.votos((A,), 135), False),
                ("la hora de antes, de dos redes", self.votos((A, B), 60) + self.votos((A,), 5, HORA="08:00"), False),
                ("la de antes era más baja", self.votos((A, B), 60, VALOR="100.00") + self.votos((A,), 5, HORA="08:00"),
                 True),
                ("la de antes es de hace 4 h", self.votos((A, B), 60, HORA="04:00") + self.votos((A,), 5, HORA="08:00"),
                 True)):
            with self.subTest(nombre):
                d = self.decidir(votos, nivel=1)
                self.assertEqual([a["por_confirmar"] for a in d.alertas], [por_confirmar])

    def test_lo_que_no_baja_va_en_la_misma_vuelta_con_una_red(self):
        # Pucallpa normal y sin alerta, sin ninguna lectura desde ayer ("sin datos"): con un teléfono ya tiene dato,
        # también si es de ayer y se confirmó hoy
        d = self.decidir(self.votos((A,), 1, VALOR="100.00"))
        self.assertEqual((self.escritas(d), d.caudal_ok, d.alertas, d.conservar),
                         ([("Pucallpa", "07:00", 100.0, "normal")], [self.REF], [], []))
        ayer = [_voto(_real(REPORTE_AYER, "Pucallpa"), self.ayer, A, self.ahora - timedelta(minutes=1), VALOR="100.00")]
        self.assertEqual(self.escritas(self.decidir(ayer)), [("Pucallpa", "18:00", 100.0, "normal")])

    def test_lo_que_baja_una_alerta_espera_a_madurar(self):
        # de alerta a normal: madura a los MADURA_MIN minutos de llegar, con las redes que sean, y entonces borra la
        # alerta
        for redes in ((A,), (A, B, C), (A, B, C, D)):
            for hace, madura in ((75, False), (125, False), (135, True)):
                with self.subTest(redes=len(redes), hace=hace):
                    d = self.decidir(self.votos(redes, hace, VALOR="100.00"), nivel=1)
                    if madura:
                        self.assertEqual((self.escritas(d), d.caudal_ok, d.alertas, d.conservar),
                                         ([("Pucallpa", "07:00", 100.0, "normal")], [self.REF], [], []))
                    else:
                        self.assertEqual((d.caudales, d.caudal_ok, d.conservar, d.esperan), ([], [], [self.REF], 1))
        # con una sola red, otra en contra es un empate: no baja la alerta; con dos redes, una en contra no la frena
        contra = [Envio(self.hoy, D, self.ahora - timedelta(minutes=5), filas=10)]
        d = self.decidir(self.votos((A,), 135, VALOR="100.00"), nivel=1, envios=contra)
        self.assertEqual((d.caudales, d.conservar), ([], [self.REF]))
        d = self.decidir(self.votos((A, B), 135, VALOR="100.00"), nivel=1, envios=contra)
        self.assertEqual((self.escritas(d), d.alertas), ([("Pucallpa", "07:00", 100.0, "normal")], []))

    def test_dos_redes_bajan_en_el_acto_lo_que_levanto_un_solo_telefono(self):
        # un teléfono dejó a Pucallpa en alerta; dos redes mandan esa hora, o una más nueva, en normal: se corrige en
        # la misma vuelta. Con una sola red, o si la alerta la respaldaban dos, espera a madurar
        falsa = self.votos((D,), 30)
        for nombre, votos, de_uno, baja in (
                ("la misma hora", self.votos((A, B), 5, VALOR="100.00"), True, "07:00"),
                ("una más nueva", self.votos((A, B), 5, HORA="08:00", VALOR="100.00"), True, "08:00"),
                ("una sola red", self.votos((A,), 5, HORA="08:00", VALOR="100.00"), True, None),
                ("la alerta la respaldaban dos", self.votos((A, B), 5, HORA="08:00", VALOR="100.00"), False, None)):
            with self.subTest(nombre):
                d = self.decidir(falsa + votos, nivel=1, guardada="07:00", comunidad=True, de_uno=de_uno)
                if baja:
                    self.assertEqual((self.escritas(d), d.caudal_ok, d.alertas),
                                     ([("Pucallpa", baja, 100.0, "normal")], [self.REF], []))
                else:   # sigue en alerta con la 07:00
                    self.assertEqual((self.escritas(d), [a["nivel"] for a in d.alertas]),
                                     ([("Pucallpa", "07:00", 146.62, "alerta")], ["alerta"]))

    def test_con_dos_redes_en_contra_no_madura(self):
        # confirmada hace 3 h, pero dos redes mandaron el reporte de hoy después del margen sin esa estación
        envios = [Envio(self.hoy, o, self.ahora - timedelta(minutes=5), filas=10) for o in (D, E)]
        d = self.decidir(self.votos((A, B, C), 180, VALOR="100.00"), nivel=1, envios=envios)
        self.assertEqual((d.caudales, d.caudal_ok, d.conservar), ([], [], [self.REF]))

    def test_la_subida_no_la_frena_una_hora_mas_nueva(self):
        # la 07:00 en alerta sube aunque haya una 07:30 más nueva sin madurar, o en disputa por valor
        votos = self.votos((A, B, C), 30) + self.votos((D, E), 5, HORA="07:30", VALOR="100.00")
        d = self.decidir(votos)
        self.assertEqual((self.escritas(d), [a["nivel"] for a in d.alertas], d.subidas),
                         ([("Pucallpa", "07:00", 146.62, "alerta")], ["alerta"], 1))
        votos += self.votos((A, B), 5, HORA="07:30", VALOR="101.00")
        d = self.decidir(votos)
        self.assertEqual((self.escritas(d), d.subidas), ([("Pucallpa", "07:00", 146.62, "alerta")], 1))

    def test_dos_redes_con_otro_valor_no_frenan_una_subida(self):
        # la 07:00 en disputa por valor (la real en alerta y otra en 1.00): la alerta se crea en el acto y la
        # lectura no se escribe (no se sabe cuál es)
        d = self.decidir(self.votos((A, B, C), 5) + self.votos((D, E), 5, VALOR="1.00"))
        self.assertEqual((d.caudales, d.caudal_ok, [a["nivel"] for a in d.alertas], d.subidas),
                         ([], [self.REF], ["alerta"], 1))

    def test_la_bajada_llega_cuando_madura_y_no_por_debajo_de_una_mas_nueva(self):
        # Pucallpa en alerta con la 07:00 ya escrita; la 08:00 en normal madura y la baja. Con una 09:00 más nueva
        # en alerta (sin madurar), la bajada no va (el tope): se escribe la 09:00, que la deja igual, aunque otras
        # redes que venían mandando el reporte todavía no la vieron
        votos = self.votos((A, B, C), 300) + self.votos((A, B, C), 140, HORA="08:00", VALOR="100.00")
        d = self.decidir(votos, nivel=1, guardada="07:00")
        self.assertEqual((self.escritas(d), d.caudal_ok, d.alertas),
                         ([("Pucallpa", "08:00", 100.0, "normal")], [self.REF], []))
        votos += self.votos((A, B, C), 10, HORA="09:00")
        d = self.decidir(votos, nivel=1, guardada="07:00")
        self.assertEqual((self.escritas(d), [a["nivel"] for a in d.alertas]),
                         ([("Pucallpa", "09:00", 146.62, "alerta")], ["alerta"]))
        pendientes = [Envio(self.hoy, o, self.ahora - timedelta(minutes=30)) for o in (D, E)]
        d = self.decidir(votos, nivel=1, guardada="07:00", envios=pendientes)
        self.assertEqual(self.escritas(d), [("Pucallpa", "09:00", 146.62, "alerta")])
        # si dos redes contradicen la 09:00, espera: ni la 09:00 ni la 08:00, que quedaría más baja
        contra = [Envio(self.hoy, o, self.ahora - timedelta(minutes=2)) for o in (D, E)]
        d = self.decidir(votos, nivel=1, guardada="08:00", envios=contra)
        self.assertEqual((d.caudales, d.caudal_ok, d.conservar), ([], [], [self.REF]))

    def test_una_hora_inventada_entre_dos_reales_no_baja(self):
        # entre la 07:00 (alerta, escrita) y la 08:00 real (alerta, sin madurar), dos redes inventaron una 07:30
        # en 1.00 hace 140 min. Nadie la contradice (la 08:00 llegó antes de su margen) y madura, pero la 08:00
        # deja a Pucallpa en alerta: no baja y se escribe la 08:00
        votos = (self.votos((A, B, C), 300) + self.votos((D, E), 140, HORA="07:30", VALOR="1.00")
                 + self.votos((A, B, C), 100, HORA="08:00"))
        envios = [Envio(self.hoy, o, self.ahora - timedelta(minutes=140)) for o in (D, E)]
        d = self.decidir(votos, nivel=1, guardada="07:00", envios=envios)
        self.assertEqual((self.escritas(d), [a["nivel"] for a in d.alertas]),
                         ([("Pucallpa", "08:00", 146.62, "alerta")], ["alerta"]))

    def test_una_lectura_mas_vieja_que_la_madura_no_sube(self):
        # la 07:00 en alerta nunca se aplicó y la 08:00, normal, ya maduró: Pucallpa está normal
        votos = self.votos((A, B), 300) + self.votos((A, B, C), 140, HORA="08:00", VALOR="100.00")
        d = self.decidir(votos)
        self.assertEqual((self.escritas(d), d.alertas, d.subidas), ([("Pucallpa", "08:00", 100.0, "normal")], [], 0))

    def test_solo_subidas(self):
        # la pasada no respondió: lo maduro espera y lo que sube va igual
        d = self.decidir(self.votos((A, B, C), 140, VALOR="100.00"), nivel=1, solo_subidas=True)
        self.assertEqual((d.caudales, d.caudal_ok, d.conservar), ([], [], [self.REF]))
        d = self.decidir(self.votos((A, B), 5), solo_subidas=True)
        self.assertEqual((d.caudal_ok, d.subidas), ([self.REF], 1))

    def test_la_madura_con_dato_antes_que_una_sin_dato(self):
        # como en la ingesta, una lectura sin dato no pisa una con dato
        votos = self.votos((A, B, C), 300, VALOR="100.00") + self.votos((A, B, C), 140, HORA="08:00", VALOR="s.d.")
        d = self.decidir(votos)
        self.assertEqual(self.escritas(d), [("Pucallpa", "07:00", 100.0, "normal")])
        # si ninguna madura trae dato, la más nueva, sin re-evaluar la estación
        d = self.decidir(self.votos((A, B, C), 140, VALOR="s.d."))
        self.assertEqual((self.escritas(d), d.caudal_ok), ([("Pucallpa", "07:00", None, "s.d.")], []))

    def test_lo_mas_viejo_que_lo_guardado_no_se_toca(self):
        d = self.decidir(self.votos((A, B), 5), guardada="08:00")
        self.assertEqual((d.caudales, d.caudal_ok, d.conservar, d.atrasadas), ([], [], [], 1))

    def test_lo_que_deja_igual_a_la_estacion_no_espera(self):
        # Pucallpa en alerta con la 07:00 guardada; la 08:00 (también alerta) llegó hace 10 min: se escribe sin
        # esperar a madurar (no baja nada) y la alerta se re-evalúa
        envios = [Envio(self.hoy, o, self.ahora - timedelta(minutes=10)) for o in (A, B, C)]
        votos = self.votos((A, B, C), 10, HORA="08:00", VALOR="146.70")
        d = self.decidir(votos, nivel=1, guardada="07:00", envios=envios)
        self.assertEqual((self.escritas(d), d.caudal_ok, [a["nivel"] for a in d.alertas], d.esperan),
                         ([("Pucallpa", "08:00", 146.7, "alerta")], [self.REF], ["alerta"], 0))
        # normal y sin alerta, igual
        normal = self.votos((A, B, C), 10, HORA="08:00", VALOR="100.00")
        d = self.decidir(normal, guardada="05:00", envios=envios)
        self.assertEqual((self.escritas(d), d.alertas), ([("Pucallpa", "08:00", 100.0, "normal")], []))
        # una red sola que mandó el reporte sin votarla (quien sea, o una que manda "[]") no la frena; tampoco dos que
        # lo mandaron antes de que llegara, una guardada de muchas horas antes o no tener ninguna
        for nombre, hace, filas in (("hace poco, sin votarla", 50, 59), ("después, sin esa hora", 2, 59),
                                    ('un "[]" después', 2, 0)):
            with self.subTest(f"una red: {nombre}"):
                d = self.decidir(votos, nivel=1, guardada="07:00",
                                 envios=envios + [Envio(self.hoy, D, self.ahora - timedelta(minutes=hace), filas=filas)])
                self.assertEqual((self.escritas(d), d.caudal_ok), ([("Pucallpa", "08:00", 146.7, "alerta")], [self.REF]))
        for nombre, cambios in {
                "dos redes que lo mandaron antes": dict(
                    envios=envios + [Envio(self.hoy, o, self.ahora - timedelta(minutes=50)) for o in (D, E)]),
                "la guardada es de más de 3 h antes": dict(guardada="04:59"),
                "sin guardada (sin datos)": dict(guardada=None)}.items():
            with self.subTest(nombre):
                d = self.decidir(votos, **{"nivel": 1, "guardada": "07:00", "envios": envios, **cambios})
                self.assertEqual(self.escritas(d), [("Pucallpa", "08:00", 146.7, "alerta")])
        esperan = {
            "dos redes que mandaron el reporte después, sin esa hora": dict(
                envios=envios + [Envio(self.hoy, o, self.ahora - timedelta(minutes=2)) for o in (D, E)]),
            "baja de alerta a normal": dict(votos=normal),
            "con otros umbrales": dict(bloqueada=True),
        }
        for nombre, cambios in esperan.items():
            with self.subTest(nombre):
                kw = {"votos": votos, "nivel": 1, "guardada": "07:00", "envios": envios, **cambios}
                d = self.decidir(kw.pop("votos"), **kw)
                self.assertEqual((d.caudales, d.caudal_ok, d.conservar), ([], [], [self.REF]))

    def test_una_subida_inventada_mas_nueva_no_tapa_una_crecida(self):
        # Pucallpa en alerta por una 07:39 en 146.10 que dos redes se adelantaron a mandar: subió y se escribió en
        # el acto (la guardada, de este relevo, sin madurar ni al día). La 07:00 real en 150.00 (emergencia),
        # confirmada después por tres redes, sube igual en el acto (antes esperaba a que madurara la falsa)
        envios = ([Envio(self.hoy, o, self.ahora - timedelta(minutes=5)) for o in (A, B, C)]
                  + [Envio(self.hoy, o, self.ahora - timedelta(minutes=30)) for o in (D, E)])
        votos = self.votos((D, E), 30, HORA="07:39", VALOR="146.10") + self.votos((A, B, C), 5, VALOR="150.00")
        d = self.decidir(votos, nivel=1, guardada="07:39", comunidad=True, envios=envios)
        self.assertEqual((self.escritas(d), [a["nivel"] for a in d.alertas], d.subidas),
                         ([("Pucallpa", "07:00", 150.0, "emergencia")], ["emergencia"], 1))
        # si la 07:39 es de ANA directo, la 07:00 ya no dice cómo está el río: no se toca
        d = self.decidir(votos, nivel=1, guardada="07:39", envios=envios)
        self.assertEqual((d.caudales, d.alertas, d.subidas), ([], [], 0))

    def test_lo_de_ayer_madura_solo_si_maduro_antes_de_la_medianoche(self):
        # Pucallpa en alerta; una lectura de ayer en 100.00 (normal) la bajaría. Madura solo si maduró antes de la
        # medianoche: después los teléfonos mandan el reporte de hoy y casi nadie vuelve a mandar el de ayer para
        # contradecirla (una hora de ayer inventada de día maduraba sin que nadie la viera)
        pucallpa_ayer = _real(REPORTE_AYER, "Pucallpa")   # ayer 18:00, 146.37
        medianoche = _lima(self.hoy, time(0))
        ahora = medianoche + timedelta(hours=14)
        for confirmada, madura in ((medianoche - timedelta(minutes=tarea.MADURA_MIN + 1), True),
                                   (medianoche - timedelta(minutes=tarea.MADURA_MIN - 1), False),
                                   (medianoche + timedelta(hours=10), False)):
            with self.subTest(confirmada=confirmada.astimezone(senamhi.HORA_PERU).isoformat()):
                votos = [_voto(pucallpa_ayer, self.ayer, o, confirmada, VALOR="100.00") for o in (A, B, C)]
                d = tarea.decidir(_confirmar(votos, ahora=ahora), {}, {self.REF: 1}, hoy=self.hoy)
                if madura:
                    self.assertEqual((self.escritas(d), d.alertas), ([("Pucallpa", "18:00", 100.0, "normal")], []))
                else:
                    self.assertEqual((d.caudales, d.caudal_ok, d.conservar), ([], [], [self.REF]))
        # lo que sube va igual, aunque sea de ayer y se haya confirmado hoy
        votos = [_voto(pucallpa_ayer, self.ayer, o, ahora - timedelta(minutes=5), VALOR="150.00") for o in (A, B)]
        d = tarea.decidir(_confirmar(votos, ahora=ahora), {}, {self.REF: 1}, hoy=self.hoy)
        self.assertEqual(([a["nivel"] for a in d.alertas], d.subidas), (["emergencia"], 1))

    def test_una_estacion_con_otros_umbrales_solo_sube(self):
        # dos redes mandan otros umbrales para Pucallpa (ANA se los cambió): lo maduro que la baja no se escribe y
        # su alerta no se toca (espera); lo que sube va igual
        d = self.decidir(self.votos((A, B, C), 140, VALOR="100.00"), nivel=1, bloqueada=True)
        self.assertEqual((d.caudales, d.caudal_ok, d.conservar), ([], [], [self.REF]))
        d = self.decidir(self.votos((A, B), 5, VALOR="150.00"), nivel=1, bloqueada=True)
        self.assertEqual(([a["nivel"] for a in d.alertas], d.subidas), (["emergencia"], 1))

# ---------------------------------------------------------------------------------------
# La tarea
# ---------------------------------------------------------------------------------------
class TestTarea(unittest.TestCase):
    def setUp(self):
        logging.disable(logging.CRITICAL)
        self.addCleanup(logging.disable, logging.NOTSET)

    def correr(self, bd):
        """Corre la tarea: el latido 'ana_comunidad' es lo que devuelve, sin el detalle (queda en self.detalle)."""
        resultado = _correr(bd)
        self.detalle = resultado["detalle"]
        resumen = {k: v for k, v in resultado.items() if k != "detalle"}
        self.assertEqual(bd.latido("ana_comunidad"), resumen)
        self.assertEqual(set(resumen), CLAVES_COMUNIDAD)
        if self.detalle is not None:
            self.assertEqual(set(self.detalle), CLAVES_DETALLE)
        return resumen

    def niveles(self, bd):
        """{referencia: [niveles]} de las alertas de ríos que hay ahora."""
        n: dict[str, list] = {}
        for a in bd.alertas:
            n.setdefault(a["referencia"], []).append(a["nivel"])
        return n

    def assertNadaDeANA(self, bd, resumen):
        """Ni lecturas ni alertas de ríos, ni el latido 'ana'."""
        for sql in (SQL_CAUDAL, SQL_CAUDAL_COMUNIDAD, SQL_FECHA_ULTIMA_LECTURA, SQL_BORRAR_ALERTAS,
                    SQL_BORRAR_ALERTAS_COMUNIDAD, SQL_ALERTA_RIO):
            self.assertEqual(bd.params(sql), [], sql)
        self.assertIsNone(bd.latido("ana"))
        self.assertEqual((resumen["caudal"], resumen["alertas"]), (None, None))

    def assertSoloSubidas(self, bd):
        """La pasada no respondió: sin latido 'ana'; solo se escriben lecturas que suben (en alerta o emergencia) y
        ninguna alerta se borra por vieja."""
        self.assertIsNone(bd.latido("ana"))
        for filas in bd.params(SQL_CAUDAL_COMUNIDAD):
            self.assertTrue(all(f[11] in ("alerta", "emergencia") for f in filas), filas)
        self.assertTrue(all(p[2] is False for p in bd.params(SQL_BORRAR_ALERTAS_COMUNIDAD)))
        for sql in (SQL_CAUDAL, SQL_FECHA_ULTIMA_LECTURA, SQL_BORRAR_ALERTAS):
            self.assertEqual(bd.params(sql), [], sql)

    def test_corrida_con_los_reportes_reales(self):
        # los reportes reales de ayer y hoy de tres redes, confirmados hace MADURAS_MIN minutos (el de ayer, ayer a
        # las 21:30) y mandados otra vez hace 15: todo maduró y se escribe lo mismo que escribiría la ingesta con
        # ANA directo
        ayer, hoy = _fechas()
        bd = _con_reportes(estaciones=2, hace_min=MADURAS_MIN, ayer_hace_min=AYER_MADURO_MIN, reenvio_min=15)
        resumen = self.correr(bd)
        # una sola transacción: lo que se lee, sin el candado de la ingesta (las formas, con su tope y en un
        # savepoint, y la cuenta del buzón antes de decidir); el candado y, ya con él, los latidos que deciden el
        # salto; la purga, la cuenta y su latido al final
        sentencias = bd.sentencias()
        self.assertEqual(sentencias[:18], [tarea.SQL_HAY_TABLAS, tarea.SQL_ESTACIONES, tarea.SQL_ENVIOS,
                                           tarea.SAVEPOINT_FORMAS, tarea.SQL_LIMITE, tarea.SQL_FORMAS,
                                           tarea.SQL_RESTAURAR, tarea.SOLTAR_FORMAS, tarea.SQL_RECHAZOS,
                                           tarea.SQL_UMBRALES, tarea.SQL_CUENTA, SQL_CANDADO, tarea.SQL_LATIDOS,
                                           tarea.SQL_MANDADAS, tarea.SQL_GUARDADAS, tarea.SQL_NIVELES,
                                           SQL_CAUDAL_COMUNIDAD, SQL_BORRAR_ALERTAS_COMUNIDAD])
        self.assertEqual(sentencias[-10:], [SQL_LATIDO, tarea.SQL_PURGA_INUTILES, tarea.SQL_PURGA_VOTOS,
                                            tarea.SQL_PURGA_VISTAS, tarea.SQL_PURGA_ENVIOS, tarea.SQL_PURGA_SALES,
                                            tarea.SQL_PURGA_RECHAZOS, tarea.SQL_PURGA_UMBRALES, tarea.SQL_CUENTA,
                                            SQL_LATIDO])
        for sql in (SQL_CAUDAL, SQL_FECHA_ULTIMA_LECTURA, SQL_BORRAR_ALERTAS, tarea.SQL_DESHACER, tarea.SQL_SIN_DATO,
                    tarea.VOLVER_FORMAS):
            self.assertNotIn(sql, sentencias)   # sin disputas ni estaciones por revisar no hay nada que deshacer
        self.assertEqual([p[0] for p in bd.params(SQL_LATIDO)], ["ana", "ana_comunidad"])
        self.assertEqual(bd.params(tarea.SQL_ESTACIONES), [(ayer,)])
        self.assertEqual(bd.params(tarea.SQL_ENVIOS), [(ayer, hoy)])
        self.assertEqual(bd.params(tarea.SQL_LIMITE), [("60s",)])
        self.assertEqual(bd.params(tarea.SQL_FORMAS), [(ayer, hoy, 8, ayer, hoy, 1, 60, 60, 60, 120)])
        self.assertEqual(bd.params(tarea.SQL_RESTAURAR), [("5min",)])
        self.assertEqual(bd.params(tarea.SQL_RECHAZOS), [(120,)])
        self.assertEqual(bd.params(tarea.SQL_UMBRALES), [(120,)])
        self.assertEqual(bd.params(tarea.SQL_MANDADAS), [(ayer, hoy, 1)])
        self.assertEqual(bd.params(tarea.SQL_GUARDADAS), [(ayer,)])
        # lo mismo que la ingesta con ANA directo: la lectura más nueva de cada estación (en otro orden: va por
        # estación), sus alertas y nada que espere
        directo = _directo({ayer: REPORTE_AYER, hoy: REPORTE_HOY})
        por_estacion = (lambda f: (f[0], f[1]))
        [filas] = bd.params(SQL_CAUDAL_COMUNIDAD)
        self.assertEqual(sorted(filas, key=por_estacion), sorted(guardar._filas_caudal(directo), key=por_estacion))
        [alertas] = bd.params(SQL_ALERTA_RIO)
        suben = sorted(a["referencia"] for a in directo.alertas_caudal)
        self.assertEqual(sorted(a[1] for a in alertas), suben)
        self.assertIn("Pucallpa (Ucayali)", suben)   # 146.62 con la alerta en 146
        self.assertEqual(bd.referencias(), suben)
        # el detalle de cada alerta dice de dónde vino el dato
        self.assertTrue(all(a[4].endswith(DETALLE_COMUNIDAD) for a in alertas))
        caudal_ok = sorted(f"{f[0]} ({f[1]})" for f in filas)
        self.assertEqual([(p[0], sorted(p[1]), p[2], p[4]) for p in bd.params(SQL_BORRAR_ALERTAS_COMUNIDAD)],
                         [("caudal", caudal_ok, True, []), ("nivel_bajo", caudal_ok, True, [])])
        fechas = {ayer.isoformat(): "completo", hoy.isoformat(): "completo"}
        al_dia_en = _hace(bd, 15).isoformat()
        latido_ana = bd.latido("ana")
        self.assertEqual(set(latido_ana), CLAVES_ANA)
        self.assertEqual(latido_ana, {"caudal": len(filas), "alertas": len(alertas), "fechas": fechas, "fallas": [],
                                      "avisos": [], "fuente": "comunidad", "al_dia_en": al_dia_en})
        self.assertEqual(resumen, {"salto": None, "sin_telefonos": False, "hoy_vacio": False, "umbrales": [],
                                   "al_dia_en": al_dia_en, "caudal": len(filas), "alertas": len(alertas),
                                   "fallas": [], "avisos": []})
        dos = {ayer.isoformat(): 6, hoy.isoformat(): 6}
        self.assertEqual(self.detalle, {
            "envios": dos, "redes": {ayer.isoformat(): 3, hoy.isoformat(): 3}, "votos": 6 * 59,
            "envios_guardados": 12, "confirmadas": {ayer.isoformat(): 59, hoy.isoformat(): 59}, "rechazos": {},
            "deshechas": 0, "subidas": len(alertas), "esperan": 0, "purgados": SIN_PURGA, "estaciones": 2})
        self.assertEqual(tarea.al_dia(latido_ana, bd.ahora), _hace(bd, 15))

    def test_un_solo_telefono_pone_al_dia_todos_los_rios(self):
        # un teléfono abre la app una vez y manda ayer y hoy: la primera corrida escribe todas las estaciones, aunque
        # ninguna tenía lectura. Solo espera Palmales, normal en el reporte y con una alerta de hace 8 h (bajarla
        # espera a madurar y tampoco se borra por vieja)
        ayer, hoy = _fechas()
        bd = _con_reportes(ayer_origenes=(A,), hoy_origenes=(A,), hace_min=2,
                           alertas=[("caudal", "Palmales (Zarumilla)", "alerta", 8 * 60)])
        resumen = self.correr(bd)
        directo = _directo({ayer: REPORTE_AYER, hoy: REPORTE_HOY})
        suben = sorted(a["referencia"] for a in directo.alertas_caudal)
        [filas] = bd.params(SQL_CAUDAL_COMUNIDAD)
        self.assertEqual({(f[0], f[1]) for f in filas}, set(CONOCIDAS) - {("Palmales", "Zarumilla")})
        self.assertEqual(bd.referencias(), sorted(suben + ["Palmales (Zarumilla)"]))
        [caudal, nivel_bajo] = bd.params(SQL_BORRAR_ALERTAS_COMUNIDAD)
        self.assertEqual((caudal[2], caudal[4], nivel_bajo[1:]), (True, ["Palmales (Zarumilla)"], caudal[1:]))
        self.assertEqual((resumen["caudal"], resumen["alertas"], resumen["fallas"], resumen["sin_telefonos"]),
                         (59, len(suben), [], False))
        self.assertEqual((self.detalle["subidas"], self.detalle["esperan"]), (len(suben), 1))
        self.assertEqual((bd.latido("ana")["fuente"], bd.latido("ana")["al_dia_en"]),
                         ("comunidad", _hace(bd, 2).isoformat()))
        # sus alertas dicen que falta otro teléfono, hasta que otra red manda lo mismo
        detalles = (lambda: {a["detalle"][a["detalle"].index(" ("):] for a in bd.alertas if a.get("detalle")})
        self.assertEqual(detalles(), {DETALLE_UN_TELEFONO})
        _pasan(bd, 10)
        _manda(bd, (B,), 1, REPORTE_AYER, fecha=ayer)
        _manda(bd, (B,), 1, REPORTE_HOY)
        self.correr(bd)
        self.assertEqual(detalles(), {DETALLE_COMUNIDAD})

    def test_una_falsa_alarma_de_un_telefono_la_corrigen_dos(self):
        # Pucallpa normal; un teléfono inventa la 07:30 en 999 (emergencia). Se ve en la corrida siguiente, con el
        # detalle de un solo teléfono. Las dos redes honestas siguen mandando la 07:00: pasado el margen, la 07:30 se
        # deshace y la emergencia se borra en esa misma corrida
        _, hoy = _fechas()
        ref, normal = "Pucallpa (Ucayali)", _con_cambios(REPORTE_HOY, Pucallpa={"VALOR": "100.00"})
        bd = _con_reportes(ayer_origenes=(A, B), hoy_origenes=(A, B), reporte_hoy=normal, hace_min=30)
        self.correr(bd)
        self.assertNotIn(ref, self.niveles(bd))
        _manda(bd, (D,), 0, [{**_real(REPORTE_HOY, "Pucallpa"), "HORA": "07:30", "VALOR": "999.00"}])
        self.correr(bd)
        self.assertEqual(self.niveles(bd)[ref], ["emergencia"])
        [alerta] = [a for a in bd.alertas if a["referencia"] == ref]
        self.assertTrue(alerta["detalle"].endswith(DETALLE_UN_TELEFONO))
        for minutos, sigue in ((40, True), (30, False)):
            _pasan(bd, minutos)
            _reenvian(bd, (A, B), 1)
            self.correr(bd)
            self.assertEqual(ref in self.niveles(bd), sigue)
        self.assertEqual((self.detalle["deshechas"], bd.valor("Pucallpa", "Ucayali", hoy, "07:30")), (1, None))

    def test_la_alerta_de_un_telefono_que_cerro_la_app_queda_respaldada_al_madurar(self):
        # un teléfono manda el reporte con Pucallpa en alerta y cierra la app. Pasadas 2 h el reporte de hoy ya no
        # cuenta como respondido, pero su lectura maduró sin que nadie la contradijera: la alerta se escribe igual,
        # ya respaldada (sale su notificación), una sola vez; lo normal no se toca
        ref = "Pucallpa (Ucayali)"
        bd = _con_reportes(ayer_origenes=(A,), hoy_origenes=(A,), hace_min=2)
        self.correr(bd)
        lecturas = dict(bd.lecturas)
        for minutos, detalle, escribe in ((120, DETALLE_UN_TELEFONO, False), (20, DETALLE_COMUNIDAD, True),
                                          (10, DETALLE_COMUNIDAD, False)):
            with self.subTest(minutos=minutos):
                _pasan(bd, minutos)
                self.correr(bd)
                self.assertIsNone(bd.latido("ana"))
                [alerta] = [a for a in bd.alertas if a["referencia"] == ref]
                self.assertEqual((alerta["nivel"], alerta["detalle"].endswith(detalle)), ("alerta", True))
                self.assertEqual(alerta["ts"] == bd.ahora, escribe)
        self.assertEqual(bd.lecturas, lecturas)

    def test_hoy_sin_ninguna_red_reciente_solo_sube(self):
        ayer, hoy = _fechas()
        # los votos de hoy de A valen, pero lo mandó hace 3 h: hoy no cuenta como respondido. Lo que sube se escribe
        # igual (ninguna subida frenada); nada más, y el latido 'ana' no se escribe
        bd = _con_reportes(hoy_origenes=())
        bd.votos += _votos(REPORTE_HOY, hoy, (A,), _hace(bd, 180))
        bd.envios.append(Envio(hoy, A, _hace(bd, 180)))
        resumen = self.correr(bd)
        self.assertSoloSubidas(bd)
        self.assertIn("Pucallpa (Ucayali)", bd.referencias())
        self.assertEqual(resumen["fallas"], [f"ana:{hoy.isoformat()}"])
        self.assertEqual(resumen["avisos"], [f"ana {hoy.isoformat()}: SinConfirmar: lo mandaron 0 redes en los "
                                             "últimos 120 min (mínimo: 1)"])
        # al día por el de ayer, que mandaron tres redes hace 20 min; hoy faltan teléfonos
        self.assertEqual((resumen["sin_telefonos"], resumen["al_dia_en"]), (True, _hace(bd, 20).isoformat()))
        self.assertEqual(self.detalle["envios"], {ayer.isoformat(): 3, hoy.isoformat(): 1})

    def test_justo_en_el_borde_de_la_ventana(self):
        _, hoy = _fechas()
        for minutos, cuenta in ((119, True), (121, False)):
            with self.subTest(minutos=minutos):
                bd = _con_reportes(hoy_origenes=())
                bd.envios.append(Envio(hoy, B, _hace(bd, minutos)))
                bd.votos += _votos(REPORTE_HOY, hoy, (B,), _hace(bd, minutos))
                resumen = self.correr(bd)
                self.assertEqual(bd.latido("ana") is not None, cuenta)
                self.assertEqual(resumen["sin_telefonos"], not cuenta)

    def test_envios_sin_filas_que_calcen_no_cuentan(self):
        # una red que manda '[]' (sin haber mandado el de ayer en las 2 h anteriores: la RPC no lo anota con_ayer) y
        # otra con filas que no calzan no dejan "respondido" el reporte de hoy; la segunda manda y SIFEC no la
        # entiende: no es que falten teléfonos
        _, hoy = _fechas()
        for envios, fallas, faltan in (([Envio(hoy, B, None, filas=0)], [], True),
                                       ([Envio(hoy, C, None, filas=59, descartadas=59)], ["rechazos"], False)):
            with self.subTest(fallas=fallas):
                bd = _con_reportes(hoy_origenes=())
                bd.envios += [e._replace(recibido=_hace(bd, 5)) for e in envios]
                resumen = self.correr(bd)
                self.assertSoloSubidas(bd)
                self.assertEqual((resumen["fallas"], resumen["sin_telefonos"]), ([f"ana:{hoy.isoformat()}", *fallas], faltan))

    def test_el_vacio_de_madrugada_cuenta_si_la_red_mando_el_de_ayer(self):
        # de madrugada el reporte de hoy viene vacío: las tres redes mandan el de ayer completo y después "[]" de
        # hoy (la RPC lo anota con_ayer). Cuenta como respondido, como en la ingesta (hoy 'vacio', ayer
        # 'completo'), y el "[]" también deja al día al relevo (al_dia_en): ANA todavía no trae nada de hoy
        ayer, hoy = _fechas()
        bd = _con_reportes(hoy_origenes=(), hace_min=MADURAS_MIN, ayer_hace_min=AYER_MADURO_MIN, reenvio_min=20)
        _manda(bd, (A, B, C), 5, [])
        self.assertTrue(all(e.con_ayer for e in bd.envios if e.fecha == hoy))
        resumen = self.correr(bd)
        latido_ana = bd.latido("ana")
        self.assertEqual((latido_ana["fechas"], latido_ana["fallas"], latido_ana["al_dia_en"]),
                         ({ayer.isoformat(): "completo", hoy.isoformat(): "vacio"}, [], _hace(bd, 5).isoformat()))
        self.assertEqual((resumen["fallas"], resumen["sin_telefonos"], resumen["hoy_vacio"], resumen["al_dia_en"],
                          resumen["caudal"]), ([], False, True, _hace(bd, 5).isoformat(), 59))
        # un "[]" de una red que no mandó el de ayer en las 2 h anteriores no cuenta: solo, hoy no respondió y
        # faltan teléfonos
        bd = _con_reportes(hoy_origenes=(), hace_min=MADURAS_MIN, ayer_hace_min=AYER_MADURO_MIN)
        _manda(bd, (A, B, C), 5, [])
        self.assertFalse(any(e.con_ayer for e in bd.envios if e.fecha == hoy))
        resumen = self.correr(bd)
        self.assertEqual((resumen["fallas"], resumen["sin_telefonos"], resumen["hoy_vacio"]),
                         ([f"ana:{hoy.isoformat()}"], True, False))
        self.assertIsNone(bd.latido("ana"))
        # un "[]" que contó, pero de hace más de la ventana: hoy no respondió, pero no faltan teléfonos (ANA
        # todavía no trae nada de hoy): el titular y la web no culpan a nadie (hoy_vacio)
        bd = _con_reportes(hoy_origenes=(), hace_min=MADURAS_MIN, ayer_hace_min=AYER_MADURO_MIN, reenvio_min=150)
        _manda(bd, (A, B, C), 140, [])
        resumen = self.correr(bd)
        self.assertEqual((resumen["fallas"], resumen["sin_telefonos"], resumen["hoy_vacio"]),
                         ([f"ana:{hoy.isoformat()}"], False, True))

    def test_una_sola_red_distinta_no_congela_el_relevo(self):
        # una red manda otra cosa para todas las estaciones de hoy: no hay disputas, se escribe lo de las demás
        ayer, hoy = _fechas()
        bd = _con_reportes(hace_min=MADURAS_MIN, ayer_hace_min=AYER_MADURO_MIN, reenvio_min=15)
        bd.votos += [_voto(f, hoy, D, _hace(bd, 5), VALOR="0.01") for f in REPORTE_HOY]
        bd.envios.append(Envio(hoy, D, _hace(bd, 5)))
        resumen = self.correr(bd)
        self.assertEqual((resumen["fallas"], self.detalle["deshechas"], resumen["caudal"]), ([], 0, 60))
        self.assertEqual(self.detalle["confirmadas"], {ayer.isoformat(): 59, hoy.isoformat(): 59})
        self.assertNotIn(tarea.SQL_DESHACER, bd.sentencias())

    def test_una_red_sola_de_madrugada_no_frena_el_relevo(self):
        # de madrugada las tres redes mandan hoy 5 estaciones; otra red manda 59 estaciones de hoy con dato a las
        # 00:30: la pasada responde con lo que mandó
        ayer, hoy = _fechas()
        bd = _con_reportes(reporte_hoy=REPORTE_HOY[:5], hace_min=MADURAS_MIN, reenvio_min=15)
        bd.votos += [_voto(f, hoy, D, _hace(bd, 10), HORA="00:30") for f in REPORTE_HOY]
        bd.envios.append(Envio(hoy, D, _hace(bd, 10)))
        resumen = self.correr(bd)
        self.assertEqual(resumen["fallas"], [])
        self.assertEqual(bd.latido("ana")["fechas"], {ayer.isoformat(): "completo", hoy.isoformat(): "completo"})

    def test_una_lectura_inventada_que_baja_no_toca_la_alerta(self):
        # Pucallpa en alerta con su 07:00 real (tres redes, ya escrita). Dos redes se adelantan con una 07:01 en
        # 1.00 (normal). Corrida 1: no maduró, no se escribe y la alerta se queda. Corrida 2, 80 min después, con
        # las tres redes todavía en la 07:00: la 07:01 queda en disputa y Pucallpa sigue en alerta
        _, hoy = _fechas()
        bd = _con_reportes(hace_min=300, reenvio_min=5, escritas=[("Pucallpa", "Ucayali", hoy, "07:00")],
                           alertas=[("caudal", "Pucallpa (Ucayali)", "alerta", 10)])
        _manda(bd, (D, E), 10, _con_cambios(REPORTE_HOY, Pucallpa={"HORA": "07:01", "VALOR": "1.00"}))
        self.correr(bd)
        self.assertNotIn(("Pucallpa", "Ucayali", hoy, "07:01"), bd.lecturas)
        self.assertEqual(self.niveles(bd)["Pucallpa (Ucayali)"], ["alerta"])
        _pasan(bd, 80)
        _reenvian(bd, (A, B, C), 5)
        resumen = self.correr(bd)
        self.assertNotIn(("Pucallpa", "Ucayali", hoy, "07:01"), bd.lecturas)
        self.assertEqual(self.niveles(bd)["Pucallpa (Ucayali)"], ["alerta"])
        self.assertIn("ana: 1 estaciones con lecturas en disputa: se quedan como estaban hasta que los teléfonos "
                      "coincidan", resumen["avisos"])
        # sin estaciones ni horas en los latidos públicos (van al log)
        self.assertNotIn("07:01", json.dumps(resumen) + json.dumps(bd.latido("ana")))

    def test_una_alarma_falsa_en_disputa_se_queda_hasta_una_lectura_nueva(self):
        # dos redes inventan Pucallpa a las 07:01 en 999 (emergencia): sube en el acto (no hay cómo saberlo) y se
        # escribe. 80 min después las tres redes honestas siguen en la 07:00: la 07:01 se deshace, pero la
        # emergencia se queda (una disputa nunca baja una alerta). Se va cuando madura la 08:00 real
        _, hoy = _fechas()
        bd = _con_reportes(hace_min=300, reenvio_min=5, alertas=[("caudal", "Pucallpa (Ucayali)", "alerta", 10)])
        _manda(bd, (D, E), 10, _con_cambios(REPORTE_HOY, Pucallpa={"HORA": "07:01", "VALOR": "999.00"}))
        self.correr(bd)
        self.assertEqual(bd.valor("Pucallpa", "Ucayali", hoy, "07:01"), 999.0)
        self.assertEqual(self.niveles(bd)["Pucallpa (Ucayali)"], ["emergencia"])
        _pasan(bd, 80)
        _reenvian(bd, (A, B, C), 5)
        self.correr(bd)
        self.assertEqual(self.detalle["deshechas"], 1)
        self.assertIsNone(bd.valor("Pucallpa", "Ucayali", hoy, "07:01"))
        self.assertEqual(self.niveles(bd)["Pucallpa (Ucayali)"], ["emergencia"])
        # la 08:00 real, en alerta: cuando madura, Pucallpa queda en alerta
        _manda(bd, (A, B, C), 0, _con_cambios(REPORTE_HOY, Pucallpa={"HORA": "08:00"}))
        _pasan(bd, MADURAS_MIN)
        _reenvian(bd, (A, B, C), 5)
        self.correr(bd)
        self.assertEqual(bd.valor("Pucallpa", "Ucayali", hoy, "08:00"), 146.62)
        self.assertEqual(self.niveles(bd)["Pucallpa (Ucayali)"], ["alerta"])

    def test_una_hora_de_hoy_inventada_de_madrugada(self):
        # Pucallpa en alerta por su lectura de ayer (18:00, 146.37). Las tres redes honestas mandan ayer completo y
        # el de hoy sin Pucallpa ni El Tigre (todavía no miden hoy), vistas hace 5 min. Dos redes confirmaron hace
        # 4 h 'Pucallpa hoy 02:23 en 1.00' y hace 5 h 'El Tigre hoy 01:03 en 999'. Nadie más las trae: quedan en
        # disputa, Pucallpa sigue en alerta y El Tigre no sube
        ayer, hoy = _fechas()
        sin_ellas = [f for f in REPORTE_HOY if f["ESTACION"] not in ("Pucallpa", "El Tigre")]
        bd = _con_reportes(reporte_hoy=sin_ellas, hace_min=300, reenvio_min=5,
                           escritas=[("Pucallpa", "Ucayali", ayer, "18:00")],
                           alertas=[("caudal", "Pucallpa (Ucayali)", "alerta", 10)])
        tigre = {"HORA": "01:03", "VALOR": "999.00"}
        _manda(bd, (D, E), 300, _con_cambios(REPORTE_HOY, Pucallpa=None, El_Tigre=tigre))
        _manda(bd, (D, E), 240, _con_cambios(REPORTE_HOY, Pucallpa={"HORA": "02:23", "VALOR": "1.00"},
                                             El_Tigre=tigre))
        resumen = self.correr(bd)
        self.assertNotIn(("Pucallpa", "Ucayali", hoy, "02:23"), bd.lecturas)
        self.assertNotIn(("El Tigre", "Tumbes", hoy, "01:03"), bd.lecturas)
        self.assertEqual(self.niveles(bd)["Pucallpa (Ucayali)"], ["alerta"])
        self.assertNotIn("El Tigre (Tumbes)", bd.referencias())
        self.assertIn("ana: 2 estaciones con lecturas en disputa: se quedan como estaban hasta que los teléfonos "
                      "coincidan", resumen["avisos"])
        self.assertEqual(resumen["fallas"], [])

    def test_la_hora_rodante(self):
        # Pucallpa honesta: hoy 02:00 (alerta), de tres redes. Dos redes confirman una hora nueva en cada hora de
        # reloj (una por hora y red, lo que deja la RPC): 03:22, 04:22, 05:22 y 06:22, todas en 1.00. Ninguna se
        # escribe, Pucallpa sigue en alerta y los votos honestos de las 02:00 no se purgan
        _, hoy = _fechas()
        honesta = {**_real(REPORTE_HOY, "Pucallpa"), "HORA": "02:00"}
        reporte_hoy = [honesta if f["ESTACION"] == "Pucallpa" else f for f in REPORTE_HOY]
        bd = _con_reportes(reporte_hoy=reporte_hoy, hace_min=300, reenvio_min=5,
                           alertas=[("caudal", "Pucallpa (Ucayali)", "alerta", 10)])
        for i, hora in enumerate(("03:22", "04:22", "05:22", "06:22")):
            _manda(bd, (D, E), 240 - 60 * i, _con_cambios(reporte_hoy, Pucallpa={"HORA": hora, "VALOR": "1.00"}))
        self.correr(bd)
        de_hoy = {k[3]: v for k, v in bd.lecturas.items() if k[:3] == ("Pucallpa", "Ucayali", hoy)}
        self.assertEqual(de_hoy, {"02:00": (146.62, "comunidad")})
        self.assertEqual(self.niveles(bd)["Pucallpa (Ucayali)"], ["alerta"])
        honestos = [v for v in bd.votos if (v.estacion, v.fecha, v.hora) == ("Pucallpa", hoy, "02:00")]
        self.assertEqual(len(honestos), 3)

    def test_una_estacion_que_ana_mide_cada_hora_baja_cuando_madura_una_hora(self):
        # solo teléfonos honestos: Pucallpa tenía alerta y ANA publica una hora nueva cada hora, ya normal (de
        # 145.90 a 145.60). Ninguna madura antes de que llegue la siguiente; igual baja con la madura más nueva
        # (las 09:00), porque ninguna lectura más nueva la deja más alta
        _, hoy = _fechas()
        bd = _con_reportes(hace_min=260, alertas=[("caudal", "Pucallpa (Ucayali)", "alerta", 10)])
        for hace, hora, valor in ((200, "08:00", "145.90"), (140, "09:00", "145.80"), (80, "10:00", "145.70"),
                                  (20, "11:00", "145.60")):
            _manda(bd, (A, B, C), hace, _con_cambios(REPORTE_HOY, Pucallpa={"HORA": hora, "VALOR": valor}))
        self.correr(bd)
        de_hoy = {k[3]: v for k, v in bd.lecturas.items() if k[:3] == ("Pucallpa", "Ucayali", hoy)}
        self.assertEqual(de_hoy, {"09:00": (145.8, "comunidad")})
        self.assertNotIn("Pucallpa (Ucayali)", self.niveles(bd))

    def test_un_reporte_parcial_de_dos_redes_no_baja_nada(self):
        # dos redes mandan el reporte de hoy con una sola fila: pasado el margen, contradicen a todas las demás
        # estaciones de hoy. Quedan en disputa: no se escribe nada que no suba, ninguna alerta se borra (Palmales
        # tenía una de hace 8 h) y la falla se ve ('sin_consenso'), en vez de pasar por buena
        ayer, hoy = _fechas()
        bd = _con_reportes(hace_min=300, reenvio_min=5, alertas=[("caudal", "Palmales (Zarumilla)", "alerta", 8 * 60)])
        _manda(bd, (D, E), 5, [_real(REPORTE_HOY, "Pucallpa")])
        resumen = self.correr(bd)
        self.assertSoloSubidas(bd)
        self.assertEqual(resumen["fallas"], [f"ana:{ayer.isoformat()}:sin_consenso",
                                             f"ana:{hoy.isoformat()}:sin_consenso"])
        self.assertEqual(sorted(self.niveles(bd)), ["Palmales (Zarumilla)", "Pucallpa (Ucayali)"])

    def test_la_estacion_que_ya_tenia_una_hora_mas_nueva_no_se_toca(self):
        # como en la ingesta: ANA directo ya trajo Pucallpa de hoy a las 08:00 y los teléfonos confirman la de las
        # 07:00
        _, hoy = _fechas()
        bd = _con_reportes(guardadas=[("Pucallpa", "Ucayali", hoy, "08:00")])
        resumen = self.correr(bd)
        [alertas] = bd.params(SQL_ALERTA_RIO) or [[]]
        self.assertNotIn("Pucallpa (Ucayali)", [a[1] for a in alertas])
        for p in bd.params(SQL_BORRAR_ALERTAS_COMUNIDAD):
            self.assertNotIn("Pucallpa (Ucayali)", p[1])
        self.assertTrue(any("ya tenían una lectura más nueva" in a for a in resumen["avisos"]))

    def test_salto_si_la_ingesta_lee_ana_directo(self):
        ayer, hoy = _fechas()
        for fallas in ([], [f"ana:{ayer.isoformat()}"]):
            with self.subTest(fallas=fallas):
                # con la falla de una fecha también: lo que trajo es de ANA directo
                bd = _con_reportes(estaciones=1)
                bd.latidos = [("ingesta", _hace(bd, 30), {"caudal": 120, "alertas": 1, "fallas": fallas,
                                                          "avisos": []})]
                resumen = self.correr(bd)
                self.assertNadaDeANA(bd, resumen)
                self.assertEqual((resumen["salto"], resumen["fallas"], resumen["avisos"]), ("ingesta", [], []))
                self.assertEqual(bd.params(tarea.SQL_ESTACIONES), [(ayer,)])
                self.assertEqual(bd.sentencias()[-3:], [tarea.SQL_PURGA_UMBRALES, tarea.SQL_CUENTA, SQL_LATIDO])
                self.assertEqual(self.detalle["confirmadas"], {ayer.isoformat(): 59, hoy.isoformat(): 59})
                for sql in (tarea.SQL_MANDADAS, tarea.SQL_GUARDADAS, tarea.SQL_NIVELES):
                    self.assertNotIn(sql, bd.sentencias())

    def test_sin_salto_si_la_ingesta_no_leyo_ana(self):
        casos = {"sin caudal": {"caudal": None, "fallas": ["ana:2026-12-22"]},
                 "vieja": {"caudal": 120, "fallas": []}}
        for nombre, resumen_ingesta in casos.items():
            with self.subTest(nombre):
                bd = _con_reportes()
                hace = relevo_ana.RELEVO_FRESCO_MIN + 1 if nombre == "vieja" else 10
                bd.latidos = [("ingesta", _hace(bd, hace), resumen_ingesta)]
                resumen = self.correr(bd)
                self.assertIsNone(resumen["salto"])
                self.assertIsNotNone(bd.latido("ana"))

    def test_salto_si_el_relevo_ana_esta_fresco_pero_no_con_el_propio(self):
        bd = _con_reportes()
        bd.latidos = [("ana", _hace(bd, 10), {"caudal": 120, "fallas": [], "escritor": "pc-peru"})]
        resumen = self.correr(bd)
        self.assertNadaDeANA(bd, resumen)
        self.assertEqual(resumen["salto"], "relevo")
        bd = _con_reportes()
        bd.latidos = [("ana", _hace(bd, 10), {"caudal": 120, "fallas": [], "fuente": "comunidad"})]
        self.assertIsNone(self.correr(bd)["salto"])

    def test_aunque_se_salte_deshace_lo_que_quedo_en_disputa(self):
        # con ANA directo al día, una lectura inventada que el relevo escribió antes seguiría siendo la más nueva
        _, hoy = _fechas()
        bd = _con_reportes(escritas=[("Palmales", "Zarumilla", hoy, "08:00")])
        bd.votos += [_voto(_real(REPORTE_HOY, "Palmales"), hoy, o, _hace(bd, 5), VALOR="640.00") for o in (D, E)]
        bd.latidos = [("ingesta", _hace(bd, 30), {"caudal": 120, "alertas": 1, "fallas": [], "avisos": []})]
        resumen = self.correr(bd)
        self.assertEqual((resumen["salto"], self.detalle["deshechas"]), ("ingesta", 1))
        self.assertEqual(bd.escritas, set())

    def test_purga(self):
        ayer, hoy = _fechas()
        bd = _con_reportes(hace_min=MADURAS_MIN, ayer_hace_min=AYER_MADURO_MIN, reenvio_min=15)
        viejo = _hace(bd, 3 * 24 * 60)
        bd.votos.append(_voto(REPORTE_AYER[0], ayer - timedelta(days=1), A, viejo))
        bd.envios.append(Envio(ayer - timedelta(days=1), A, viejo))
        bd.vistas += [Vista(ayer - timedelta(days=1), "Palmales", "Zarumilla", A, RED[A], "08:00", viejo),
                      Vista(hoy, "Palmales", "Zarumilla", D, RED[D], "08:00", _hace(bd, 30))]
        # votos de horas anteriores a la madura más nueva: los vistos antes de su margen ya no hacen falta; el visto
        # después, sí (todavía puede poner algo en disputa)
        palmales = _real(REPORTE_HOY, "Palmales")
        bd.votos += [_voto(palmales, hoy, o, _hace(bd, 300), HORA="06:00") for o in (A, B)]
        bd.votos.append(_voto(palmales, hoy, C, _hace(bd, 300), visto=_hace(bd, 1), HORA="07:00"))
        # el voto más nuevo de cada origen se queda: lo que F vio de Palmales (si la madura queda en disputa, la
        # lectura de antes sigue respaldada)
        F = ORIGENES[5]
        bd.votos.append(_voto(palmales, hoy, F, _hace(bd, 300), HORA="06:00"))
        # una hora más nueva que todavía no madura no purga nada: los votos de El Tigre de las 20:00 se quedan
        bd.votos += [_voto(_real(REPORTE_HOY, "El Tigre"), hoy, o, _hace(bd, 10), HORA="21:00") for o in (D, E)]
        bd.sales_viejas, bd.rechazos_viejos, bd.umbrales_viejos = 1, 4, 2
        self.correr(bd)
        self.assertEqual(self.detalle["purgados"], {"votos": 3, "vistas": 1, "envios": 1, "sales": 1, "rechazos": 4,
                                                    "umbrales": 2})
        self.assertEqual(bd.params(tarea.SQL_PURGA_VOTOS), [(ayer, 2)])
        self.assertEqual(bd.params(tarea.SQL_PURGA_VISTAS), [(ayer, 2)])
        self.assertEqual([s.origen for s in bd.vistas], [D])
        self.assertEqual(bd.params(tarea.SQL_PURGA_ENVIOS), [(ayer, 2)])
        self.assertEqual(bd.params(tarea.SQL_PURGA_SALES), [(ayer,)])
        self.assertEqual(bd.params(tarea.SQL_PURGA_RECHAZOS), [(2,)])
        self.assertEqual(bd.params(tarea.SQL_PURGA_UMBRALES), [(2,)])
        [inutiles] = bd.params(tarea.SQL_PURGA_INUTILES)
        self.assertEqual((inutiles[-1], len(inutiles[0])), (60, 2 * 59))
        quedan = {(v.estacion, v.hora, v.origen) for v in bd.votos if v.fecha == hoy}
        self.assertIn(("Palmales", "07:00", C), quedan)
        self.assertNotIn(("Palmales", "06:00", A), quedan)
        self.assertIn(("Palmales", "06:00", F), quedan)
        self.assertEqual({o for e, h, o in quedan if (e, h) == ("El Tigre", "20:00")}, {A, B, C})
        self.assertEqual(self.detalle["votos"], len(bd.votos))

    def test_buzon_lleno_es_una_falla_propia(self):
        _, hoy = _fechas()
        for kw in ({"bytes": tarea.TECHO_BYTES}, {"cuenta_envios": tarea.TECHO_ENVIOS}, {"rechazos": [("lleno", 3, 1)]}):
            with self.subTest(caso=str(kw)):
                bd = _con_reportes(hoy_origenes=(), **kw)
                resumen = self.correr(bd)
                self.assertIn("buzon_lleno", resumen["fallas"])
                self.assertFalse(resumen["sin_telefonos"])   # no faltan teléfonos: es nuestro límite
        # un "lleno" de hace más de la ventana ya no cuenta
        bd = _con_reportes(hoy_origenes=(), rechazos=[("lleno", 3, 0)])
        resumen = self.correr(bd)
        self.assertEqual((resumen["fallas"], resumen["sin_telefonos"]), ([f"ana:{hoy.isoformat()}"], True))
        bd = _con_reportes(hoy_origenes=(), rechazos=[("limite_global", 9, 2)])
        resumen = self.correr(bd)
        self.assertEqual((resumen["fallas"], resumen["sin_telefonos"]),
                         ([f"ana:{hoy.isoformat()}", "limite_global"], False))

    def test_con_el_buzon_lleno_la_pasada_no_responde(self):
        # los reportes reales maduros de tres redes, pero el buzón está lleno: la RPC guarda los envíos sin sus
        # votos, así que lo que falta no es de nadie y lo que hay no basta. Se decide como una pasada que no
        # respondió (solo lo que sube, sin borrar alertas por viejas y sin latido 'ana'), con la cuenta leída
        # antes de decidir
        for kw in ({"bytes": tarea.TECHO_BYTES}, {"cuenta_envios": tarea.TECHO_ENVIOS}, {"rechazos": [("lleno", 3, 1)]}):
            with self.subTest(caso=str(kw)):
                bd = _con_reportes(hace_min=MADURAS_MIN, ayer_hace_min=AYER_MADURO_MIN, reenvio_min=15,
                                   alertas=[("caudal", "Palmales (Zarumilla)", "alerta", 8 * 60)], **kw)
                resumen = self.correr(bd)
                self.assertSoloSubidas(bd)
                self.assertIn("Palmales (Zarumilla)", self.niveles(bd))   # normal en el reporte: no se borra
                self.assertIn("Pucallpa (Ucayali)", self.niveles(bd))     # sube: en el acto
                self.assertIn("buzon_lleno", resumen["fallas"])
                sentencias = bd.sentencias()
                self.assertLess(sentencias.index(tarea.SQL_CUENTA), sentencias.index(tarea.SQL_GUARDADAS))

    def test_el_buzon_lleno_no_calla_a_los_honestos(self):
        # Pucallpa en alerta (ayer 18:00), horaria; tres redes honestas mandan el reporte de hoy cada hora a las :45.
        # A las 10:00 dos redes confirman 'Pucallpa 09:59 = 1.00' (la deja normal) y desde las 10:01 el buzón está
        # en su techo de bytes: la RPC responde lleno a los envíos honestos (traen la hora nueva) y los guarda sin
        # sus votos; las dos redes reenvían lo mismo cada 30 min. Los envíos honestos cuentan en lo que mandó su
        # red y dejan la 09:59 en disputa; además, lleno, la pasada no responde: solo subidas. La alerta se queda
        # (antes, la RPC los rechazaba sin guardar el envío, nadie contradecía la 09:59 y a las 12:10 se escribía y
        # borraba la alerta)
        ayer, hoy = _fechas()
        ref = "Pucallpa (Ucayali)"
        bd = _Bd(ahora=_lima(hoy, time(7, 40)), escritas=[("Pucallpa", "Ucayali", ayer, "18:00")],
                 alertas=[("caudal", ref, "alerta", 10)])
        bd.votos += _votos(REPORTE_AYER, ayer, (A, B, C), _lima(ayer, time(21, 30)))
        bd.envios += [Envio(ayer, o, _lima(ayer, time(21, 30))) for o in (A, B, C)]
        valores = {7: "146.62", 8: "146.70", 9: "146.80", 10: "146.90", 11: "147.10", 12: "147.30"}
        llenas = []
        while bd.ahora <= _lima(hoy, time(13, 0)):
            local = bd.ahora.astimezone(senamhi.HORA_PERU)
            lleno = local.time() >= time(10, 1)
            if lleno:
                bd.bytes, bd.rechazos = tarea.TECHO_BYTES, [("lleno", 30, 30)]
            if local.minute == 45 and local.hour in valores:
                _manda(bd, (A, B, C), 0, _con_cambios(REPORTE_HOY, Pucallpa={"HORA": f"{local.hour:02d}:00",
                                                                              "VALOR": valores[local.hour]}),
                       lleno=lleno)
            if local.time() == time(10, 0):
                _manda(bd, (D, E), 0, _con_cambios(REPORTE_HOY, Pucallpa={"HORA": "09:59", "VALOR": "1.00"}))
            if lleno and local.minute in (0, 30):
                _reenvian(bd, (D, E), 0)
            if local.minute % 10 == 0:
                resumen = self.correr(bd)
                self.assertEqual(self.niveles(bd).get(ref), ["alerta"], local)
                if lleno:
                    llenas.append((resumen["fallas"], bd.latido("ana")))
            bd.ahora += timedelta(minutes=5)
        self.assertIsNone(bd.valor("Pucallpa", "Ucayali", hoy, "09:59"))
        self.assertEqual(len(llenas), 18)
        self.assertTrue(all("buzon_lleno" in f and latido is None for f, latido in llenas))
        # los envíos honestos con el buzón lleno se guardaron, sin sus votos
        self.assertEqual(sorted(e.recibido.astimezone(senamhi.HORA_PERU).strftime("%H:%M") for e in bd.envios
                                if e.origen == A and e.fecha == hoy), ["07:45", "08:45", "09:45", "10:45", "11:45",
                                                                       "12:45"])
        self.assertNotIn("10:00", {v.hora for v in bd.votos if v.estacion == "Pucallpa" and v.fecha == hoy})
        # la 09:59 quedó en disputa: las tres redes honestas en contra, pasado el margen
        consenso = _confirmar(bd.votos, bd.envios, ahora=bd.ahora, vistas=bd.vistas)
        self.assertIn(("Pucallpa", hoy.isoformat(), "09:59"),
                      {(d["estacion"], d["fecha"], d["hora"]) for d in consenso.disputadas})

    def test_el_salto_se_decide_con_el_candado(self):
        # la ingesta lee ANA directo y escribe su latido (con el candado de la ingesta) mientras se arman las
        # formas: la tarea lee los latidos ya con el candado, ve que la ingesta está al día y se salta (antes los
        # leía al principio y escribía encima de lo que acababa de traer ANA directo)
        class Cursor(_Cursor):
            def execute(self, sql, params=None):
                super().execute(sql, params)
                if sql == tarea.SQL_FORMAS:
                    self.bd.latidos.append(("ingesta", self.bd.ahora, {"caudal": 120, "alertas": 1, "fallas": [],
                                                                       "avisos": []}))

        bd = _con_reportes(hace_min=MADURAS_MIN, ayer_hace_min=AYER_MADURO_MIN, reenvio_min=15)
        bd.cursor = lambda: Cursor(bd)
        resumen = self.correr(bd)
        self.assertNadaDeANA(bd, resumen)
        self.assertEqual(resumen["salto"], "ingesta")
        sentencias = bd.sentencias()
        self.assertLess(sentencias.index(SQL_CANDADO), sentencias.index(tarea.SQL_LATIDOS))

    def test_lo_que_sifec_no_entiende_no_es_falta_de_telefonos(self):
        # hoy no llega nada que sirva, pero por algo nuestro: rechazos recientes de formato, tamaño o filas, otros
        # umbrales que mandan dos redes o envíos de dos redes sin ninguna fila que calce
        _, hoy = _fechas()
        casos = {"formato": {"rechazos": [("formato", 36, 36)]}, "tamano": {"rechazos": [("tamano", 2, 1)]},
                 "fila": {"rechazos": [("fila", 5, 5)]}, "umbral": {"umbrales": [("Palmales", "Zarumilla", hoy, 2, 2)]}}
        for nombre, kw in casos.items():
            with self.subTest(nombre):
                resumen = self.correr(_con_reportes(hoy_origenes=(), **kw))
                umbrales = ["umbrales"] if nombre == "umbral" else []
                self.assertEqual((resumen["fallas"], resumen["sin_telefonos"]),
                                 ([f"ana:{hoy.isoformat()}", *umbrales, "rechazos"], False))
        bd = _con_reportes(hoy_origenes=())
        bd.envios += [Envio(hoy, o, _hace(bd, 5), filas=59, descartadas=59) for o in (A, B, C)]
        resumen = self.correr(bd)
        self.assertEqual((resumen["fallas"], resumen["sin_telefonos"]), ([f"ana:{hoy.isoformat()}", "rechazos"], False))
        # los límites del teléfono (fuera del Perú, demasiados envíos), los rechazos viejos o una sola red con otros
        # umbrales sí son falta de teléfonos
        for kw in ({"rechazos": [("fuera_del_peru", 40, 12), ("limite", 3, 1), ("limite_red", 2, 2)]},
                   {"rechazos": [("formato", 36, 0)]}, {"umbrales": [("Palmales", "Zarumilla", hoy, 1, 1)]}):
            with self.subTest(caso=str(kw)):
                resumen = self.correr(_con_reportes(hoy_origenes=(), **kw))
                self.assertEqual((resumen["fallas"], resumen["sin_telefonos"]), ([f"ana:{hoy.isoformat()}"], True))

    def test_rechazos_en_el_detalle_y_umbrales_en_los_avisos(self):
        ayer, hoy = _fechas()
        rechazos = [("fuera_del_peru", 40, 0), ("limite", 3, 1), ("fila", 12, 2)]
        umbrales = [("Palmales", "Zarumilla", hoy, 1, 1), ("El Tigre", "Tumbes", hoy, 3, 0),
                    ("El Tigre", "Tumbes", ayer, 2, 0), ("Biavo", "Biavo", hoy, 2, 2)]
        bd = _con_reportes(rechazos=rechazos, umbrales=umbrales)
        resumen = self.correr(bd)
        self.assertEqual(self.detalle["rechazos"], {"fila": 12, "fuera_del_peru": 40, "limite": 3})
        aviso = ("ana: {}: en las últimas 24 h llegaron otros umbrales que los que SIFEC conoce, desde {} redes "
                 "distintas; esas filas no se usan hasta revisar la estación")
        # una red sola (Palmales) no basta para el aviso
        self.assertEqual([a for a in resumen["avisos"] if "umbrales" in a],
                         [aviso.format("El Tigre (Tumbes)", 3), aviso.format("Biavo (Biavo)", 2)])
        self.assertIn(aviso.format("El Tigre (Tumbes)", 3), bd.latido("ana")["avisos"])
        # hoy respondió: lo nuestro queda en los avisos y en el detalle, sin culpar a los teléfonos; Biavo, con
        # otros umbrales de dos redes en la ventana de hoy, queda sin dato y se nombra (la falla 'umbrales')
        self.assertEqual((resumen["fallas"], resumen["sin_telefonos"], resumen["umbrales"]),
                         (["umbrales"], False, ["Biavo (Biavo)"]))
        self.assertEqual(bd.params(tarea.SQL_SIN_DATO), [(["Biavo"], ["Biavo"], ayer, ayer)])

    def test_el_latido_publico_no_dice_cuantos_ni_que_entro(self):
        # el latido 'ana_comunidad' lo lee cualquiera: ni envíos, ni redes, ni votos, ni confirmadas, ni rechazos
        bd = _con_reportes(rechazos=[("fila", 12, 2)])
        resultado = _correr(bd)
        texto = json.dumps(bd.latido("ana_comunidad")) + json.dumps(bd.latido("ana"))
        for clave in CLAVES_DETALLE:
            self.assertNotIn(f'"{clave}"', texto)
        self.assertEqual(set(resultado["detalle"]), CLAVES_DETALLE)   # van al resultado de la tarea y al log

    def test_buzon_vacio(self):
        ayer, hoy = _fechas()
        bd = _Bd()
        resumen = self.correr(bd)
        self.assertNadaDeANA(bd, resumen)
        ceros = {ayer.isoformat(): 0, hoy.isoformat(): 0}
        self.assertEqual(resumen, {"salto": None, "sin_telefonos": True, "hoy_vacio": False, "umbrales": [],
                                   "al_dia_en": None, "caudal": None, "alertas": None,
                                   "fallas": [f"ana:{ayer.isoformat()}", f"ana:{hoy.isoformat()}"],
                                   "avisos": [f"ana {ayer.isoformat()}: SinConfirmar: lo mandaron 0 redes (mínimo: 1)",
                                              f"ana {hoy.isoformat()}: SinConfirmar: lo mandaron 0 redes en los "
                                              "últimos 120 min (mínimo: 1)"]})
        self.assertEqual(self.detalle, {"envios": ceros, "redes": ceros, "votos": 0, "envios_guardados": 0,
                                        "confirmadas": ceros, "rechazos": {}, "deshechas": 0, "subidas": 0,
                                        "esperan": 0, "purgados": SIN_PURGA, "estaciones": 0})
        self.assertNotIn(tarea.SQL_PURGA_INUTILES, bd.sentencias())

    def test_sin_las_tablas_de_la_migracion(self):
        bd = _Bd(hay_tablas=False)
        resumen = self.correr(bd)
        self.assertEqual(bd.sentencias(), [tarea.SQL_HAY_TABLAS, SQL_LATIDO])
        self.assertEqual((resumen["fallas"], resumen["avisos"]), (["migracion"], [tarea.AVISO_SIN_TABLAS]))
        self.assertEqual({k for k, v in resumen.items() if v is not None}, {"fallas", "avisos", "umbrales"})
        self.assertEqual(resumen["umbrales"], [])
        self.assertIsNone(self.detalle)

    def test_una_falla_de_la_bd_no_se_traga(self):
        bd = _con_reportes(fallar={tarea.SQL_FORMAS: RuntimeError("se cortó")})
        with self.assertRaises(RuntimeError):
            _correr(bd)
        self.assertIsNone(bd.latido("ana_comunidad"))

    def test_si_las_formas_no_alcanzan_su_tope_no_se_decide_nada(self):
        # con muchísimos votos SQL_FORMAS no alcanza a armarse en LIMITE_FORMAS_S y Postgres la corta (57014):
        # se vuelve al savepoint (también el tope), no se decide ni se escribe nada de ANA, el candado de la
        # ingesta no estuvo tomado mientras tanto y la falla 'buzon_lento' se ve; no es falta de teléfonos
        ayer, hoy = _fechas()

        class Cortada(Exception):
            sqlstate = tarea.SQLSTATE_CORTADA

        bd = _con_reportes(fallar={tarea.SQL_FORMAS: Cortada("canceling statement due to statement timeout")},
                           alertas=[("caudal", "Palmales (Zarumilla)", "alerta", 8 * 60)])
        resumen = self.correr(bd)
        sentencias = bd.sentencias()
        self.assertEqual(sentencias[:8], [tarea.SQL_HAY_TABLAS, tarea.SQL_ESTACIONES, tarea.SQL_ENVIOS,
                                          tarea.SAVEPOINT_FORMAS, tarea.SQL_LIMITE, tarea.SQL_FORMAS,
                                          tarea.VOLVER_FORMAS, tarea.SOLTAR_FORMAS])
        self.assertLess(sentencias.index(tarea.SQL_FORMAS), sentencias.index(SQL_CANDADO))
        for sql in (tarea.SQL_RESTAURAR, tarea.SQL_MANDADAS, tarea.SQL_GUARDADAS, tarea.SQL_DESHACER,
                    tarea.SQL_PURGA_INUTILES):
            self.assertNotIn(sql, sentencias)
        self.assertNadaDeANA(bd, resumen)
        self.assertEqual(bd.referencias(), ["Palmales (Zarumilla)"])   # ninguna alerta se borra por vieja
        self.assertEqual((resumen["fallas"], resumen["sin_telefonos"]), (["buzon_lento"], False))
        self.assertEqual(self.detalle["confirmadas"], {ayer.isoformat(): 0, hoy.isoformat(): 0})

    def honestos_de_madrugada(self, bd, origenes, minutos):
        """Las redes honestas de madrugada: el reporte de ayer, votado ayer a las 21:30 y, hace cada uno de esos
        minutos, el de ayer otra vez y el de hoy, que ANA todavía trae vacío ("[]", con_ayer)."""
        ayer, hoy = _fechas()
        bd.votos += _votos(REPORTE_AYER, ayer, origenes, _lima(ayer, time(21, 30)))
        bd.envios += [Envio(ayer, o, _lima(ayer, time(21, 30))) for o in origenes]
        for hace in minutos:
            _manda(bd, origenes, hace, REPORTE_AYER, fecha=ayer)
            _manda(bd, origenes, hace, [])

    def test_de_madrugada_el_vacio_contradice_una_hora_inventada(self):
        # 03:30. Pucallpa en alerta por su lectura de ayer (18:00, escrita). Las tres redes honestas mandan cada
        # hora el de ayer y el de hoy, que ANA todavía trae vacío ("[]"). Dos redes inventaron hace 140 min
        # 'Pucallpa hoy 00:29 = 1.00' (la bajaría) y 'Marripon hoy 00:29' (sin lectura: pasaría de "sin datos" a
        # normal). Los "[]" de después del margen las contradicen: quedan en disputa y nada cambia (antes un "[]"
        # no contaba en contra: maduraban, Pucallpa quedaba en normal sin su alerta y Marripon, en normal)
        ayer, hoy = _fechas()
        bd = _Bd(ahora=_lima(hoy, time(3, 30)), escritas=[("Pucallpa", "Ucayali", ayer, "18:00")],
                 alertas=[("caudal", "Pucallpa (Ucayali)", "alerta", 10)])
        self.honestos_de_madrugada(bd, (A, B, C), (185, 125, 65, 5))
        _manda(bd, (D, E), 140, [{**_real(REPORTE_HOY, "Pucallpa"), "HORA": "00:29", "VALOR": "1.00"},
                                 {**_real(REPORTE_HOY, "Marripon"), "HORA": "00:29"}])
        resumen = self.correr(bd)
        self.assertEqual(self.niveles(bd)["Pucallpa (Ucayali)"], ["alerta"])
        self.assertEqual([k for k in bd.lecturas if k[2] == hoy], [])
        self.assertIn("ana: 2 estaciones con lecturas en disputa: se quedan como estaban hasta que los teléfonos "
                      "coincidan", resumen["avisos"])
        self.assertEqual((resumen["fallas"], resumen["sin_telefonos"], resumen["hoy_vacio"]), ([], False, True))
        self.assertEqual(bd.latido("ana")["fechas"], {ayer.isoformat(): "completo", hoy.isoformat(): "vacio"})

    def madrugada(self, fases, vacio_cada_hora):
        """De 00:00 a 05:30, redes honestas que mandan en su minuto el reporte de ayer (y antes de la medianoche,
        el de hoy, que entonces era ese) y el de hoy vacío ("[]"): cada hora o, sin `vacio_cada_hora`, una sola
        vez después de la medianoche (sin repetir un reporte igual). La tarea corre cada 10 min; en cada corrida,
        su resumen y el motivo que daría el titular si ANA estuviera atrasada (titular._estado_fuentes)."""
        ayer, hoy = _fechas()
        bd = _Bd(ahora=_lima(ayer, time(21, 30)))
        bd.votos += _votos(REPORTE_AYER, ayer, tuple(fases), bd.ahora)
        for o, minuto in fases.items():
            for hora in (21, 22, 23):
                bd.ahora = _lima(ayer, time(hora, minuto))
                _manda(bd, (o,), 0, REPORTE_AYER, fecha=ayer)
        bd.ahora = _lima(hoy, time(0))
        corridas, lat_ana, escrita = [], None, None
        while bd.ahora <= _lima(hoy, time(5, 30)):
            local = bd.ahora.astimezone(senamhi.HORA_PERU)
            for o, minuto in fases.items():
                if local.minute == minuto and (vacio_cada_hora or local.hour == 0):
                    _manda(bd, (o,), 0, REPORTE_AYER, fecha=ayer)
                    _manda(bd, (o,), 0, [])
            if local.minute % 10 == 0:
                resumen = _correr(bd)
                if escrita is None and bd.escritas:
                    escrita = bd.ahora
                if bd.latido("ana") is not None:
                    lat_ana = (bd.ahora, bd.latido("ana"))
                latidos = [{"servicio": "ingesta", "ts": bd.ahora - timedelta(minutes=20),
                            "resumen": {"caudal": None, "alertas": None,
                                        "fallas": [f"ana:{ayer.isoformat()}", f"ana:{hoy.isoformat()}"]}},
                           {"servicio": "ana_comunidad", "ts": bd.ahora, "resumen": bd.latido("ana_comunidad")}]
                if lat_ana is not None:
                    latidos.append({"servicio": "ana", "ts": lat_ana[0], "resumen": lat_ana[1]})
                crudo = {"ana": [{"departamento": "Piura", "ultima": f"{ayer.isoformat()} 20:00", "captura": escrita}],
                         "latidos": latidos}
                motivo = titular._estado_fuentes(crudo, bd.ahora)["ana_motivo"]
                corridas.append((local.strftime("%H:%M"), resumen, bd.latido("ana"), motivo))
            bd.ahora += timedelta(minutes=5)
        return corridas

    def test_toda_la_madrugada_con_tres_redes_honestas(self):
        # Con el "[]" de cada hora (lo que la app tiene que hacer), el relevo responde y queda al día toda la
        # noche: ANA todavía no trae nada de hoy y no se culpa a nadie (antes el "[]" no refrescaba al_dia_en y,
        # pasadas 2 h, el titular decía que no pudimos leer ANA o que ningún teléfono la confirma)
        fases = {A: 35, B: 45, C: 55}
        for hora, resumen, latido_ana, motivo in self.madrugada(fases, vacio_cada_hora=True):
            if hora < "01:00":
                continue   # todavía nadie mandó el de hoy
            with self.subTest(hora=hora):
                self.assertIsNotNone(latido_ana)
                self.assertEqual((resumen["fallas"], resumen["sin_telefonos"], resumen["hoy_vacio"]), ([], False, True))
                al_dia = datetime.fromisoformat(resumen["al_dia_en"])
                self.assertLessEqual(_lima(_fechas()[1], time.fromisoformat(hora)) - al_dia, timedelta(minutes=70))
                self.assertEqual(motivo, titular.SIN_MOTIVO_ANA)
        # con un solo "[]" después de la medianoche el relevo deja de estar al día, pero ANA sigue sin traer nada
        # de hoy: tampoco se culpa a nadie (ni "no pudimos leer" ni "ningún teléfono confirma")
        corridas = self.madrugada(fases, vacio_cada_hora=False)
        self.assertTrue(any(r["fallas"] for h, r, _, _ in corridas if h >= "03:00"))
        for hora, resumen, _, motivo in corridas:
            if hora >= "01:00":
                with self.subTest(hora=hora, vacio="una vez"):
                    self.assertEqual((resumen["sin_telefonos"], resumen["hoy_vacio"], motivo),
                                     (False, True, titular.SIN_MOTIVO_ANA))

    def test_cuatro_redes_de_quien_inventa_no_maduran_a_los_70_min(self):
        # Pucallpa en alerta por su 07:00 real (escrita); las redes honestas mandan cada hora (hace 75 y 15 min).
        # Cuatro redes inventan, justo después del envío honesto, 'Pucallpa hoy 07:59 = 1.00'. A los 72 min no se
        # escribe (antes, con cuatro redes, maduraba a los 70); el envío honesto siguiente la deja en disputa
        _, hoy = _fechas()
        F, G = ORIGENES[5:7]
        bd = _Bd(escritas=[("Pucallpa", "Ucayali", hoy, "07:00")], alertas=[("caudal", "Pucallpa (Ucayali)", "alerta", 10)])
        _manda(bd, (A, B, C), 300, REPORTE_HOY)
        _reenvian(bd, (A, B, C), 75)
        _reenvian(bd, (A, B, C), 15)
        _manda(bd, (D, E, F, G), 72, _con_cambios(REPORTE_HOY, Pucallpa={"HORA": "07:59", "VALOR": "1.00"}))
        self.correr(bd)
        self.assertNotIn(("Pucallpa", "Ucayali", hoy, "07:59"), bd.lecturas)
        self.assertEqual(self.niveles(bd)["Pucallpa (Ucayali)"], ["alerta"])
        _pasan(bd, 45)
        _reenvian(bd, (A, B, C), 0)
        resumen = self.correr(bd)
        self.assertNotIn(("Pucallpa", "Ucayali", hoy, "07:59"), bd.lecturas)
        self.assertEqual(self.niveles(bd)["Pucallpa (Ucayali)"], ["alerta"])
        self.assertIn("ana: 1 estaciones con lecturas en disputa: se quedan como estaban hasta que los teléfonos "
                      "coincidan", resumen["avisos"])

    def test_una_subida_inventada_no_demora_una_crecida_real(self):
        # Pucallpa normal (hoy 06:00 en 145.00, de tres redes, escrita). ANA publica la 07:00 en 150.00
        # (emergencia). Quien también lee ANA se adelanta: dos redes mandan 'hoy 07:39 = 146.10' (alerta), que
        # sube en el acto. Cuando las tres redes honestas confirman la 07:00 real, la emergencia va en esa misma
        # corrida (antes la falsa, escrita y más nueva, la tapaba hasta madurar: una hora de demora)
        _, hoy = _fechas()
        bd = _Bd(escritas=[("Pucallpa", "Ucayali", hoy, "06:00")])
        _manda(bd, (A, B, C), 300, _con_cambios(REPORTE_HOY, Pucallpa={"HORA": "06:00", "VALOR": "145.00"}))
        _reenvian(bd, (A, B, C), 30)
        _manda(bd, (D, E), 20, [{**_real(REPORTE_HOY, "Pucallpa"), "HORA": "07:39", "VALOR": "146.10"}])
        self.correr(bd)
        self.assertEqual(self.niveles(bd)["Pucallpa (Ucayali)"], ["alerta"])
        _manda(bd, (A, B, C), 5, _con_cambios(REPORTE_HOY, Pucallpa={"HORA": "07:00", "VALOR": "150.00"}))
        self.correr(bd)
        self.assertEqual(self.niveles(bd)["Pucallpa (Ucayali)"], ["emergencia"])
        self.assertEqual(bd.valor("Pucallpa", "Ucayali", hoy, "07:00"), 150.0)

    def test_una_hora_de_ayer_inventada_de_dia(self):
        # 13:30. Pucallpa en alerta por su lectura de ayer (18:00, escrita). Las tres redes honestas mandaron el
        # de ayer durante ayer (la app no repite un reporte igual) y mandan el de hoy cada hora, sin Pucallpa (hoy
        # todavía no mide). Dos redes inventan hace 140 min 'Pucallpa AYER 23:59 = 1.00': nadie vuelve a mandar
        # el de ayer para contradecirla. Se confirmó después de la medianoche: no madura y Pucallpa sigue en
        # alerta (antes maduraba y la bajaba)
        ayer, hoy = _fechas()
        sin_pucallpa = [f for f in REPORTE_HOY if f["ESTACION"] != "Pucallpa"]
        bd = _con_reportes(reporte_hoy=sin_pucallpa, hace_min=300, ayer_hace_min=AYER_MADURO_MIN,
                           escritas=[("Pucallpa", "Ucayali", ayer, "18:00")],
                           alertas=[("caudal", "Pucallpa (Ucayali)", "alerta", 10)])
        for hace in (240, 180, 120, 60, 5):
            _manda(bd, (A, B, C), hace, sin_pucallpa)
        _manda(bd, (D, E), 140, _con_cambios(REPORTE_AYER, Pucallpa={"HORA": "23:59", "VALOR": "1.00"}), fecha=ayer)
        resumen = self.correr(bd)
        self.assertNotIn(("Pucallpa", "Ucayali", ayer, "23:59"), bd.lecturas)
        self.assertEqual(self.niveles(bd)["Pucallpa (Ucayali)"], ["alerta"])
        self.assertEqual(resumen["fallas"], [])

    def test_con_el_limite_de_votos_el_envio_cuenta_y_lo_que_trae_queda_visto(self):
        # Pucallpa en alerta por su 07:00 real (escrita). ANA publica la 08:00 en 145.00 (normal: una bajada
        # real). C y D la votan; A y B también la mandan, pero el límite de votos nuevos de su red no los deja
        # entrar: el envío se guarda igual (antes se rechazaba entero) y la fila queda como vista. Pasado el
        # margen, A y B no cuentan en contra de lo que vieron: la bajada llega cuando madura
        _, hoy = _fechas()
        bd = _con_reportes(ayer_origenes=(), hoy_origenes=(A, B, C, D), hace_min=300, reenvio_min=200,
                           escritas=[("Pucallpa", "Ucayali", hoy, "07:00")],
                           alertas=[("caudal", "Pucallpa (Ucayali)", "alerta", 10)])
        ocho = _con_cambios(REPORTE_HOY, Pucallpa={"HORA": "08:00", "VALOR": "145.00"})
        _manda(bd, (C, D), 150, ocho)
        _manda(bd, (A, B), 140, ocho, sin_votos=True)
        self.assertEqual({(s.origen, s.hora) for s in bd.vistas}, {(A, "08:00"), (B, "08:00")})
        self.assertEqual({v.origen for v in bd.votos if (v.estacion, v.hora) == ("Pucallpa", "08:00")}, {C, D})
        _reenvian(bd, (A, B, C, D), 5)
        resumen = self.correr(bd)
        self.assertEqual(bd.valor("Pucallpa", "Ucayali", hoy, "08:00"), 145.0)
        self.assertNotIn("Pucallpa (Ucayali)", self.niveles(bd))
        self.assertEqual((self.detalle["redes"][hoy.isoformat()], self.detalle["deshechas"]), (4, 0))
        self.assertNotIn(f"ana:{hoy.isoformat()}", resumen["fallas"])

    def test_dos_telefonos_por_red_y_una_hora_que_sale_tarde(self):
        # Tres redes honestas: R (dos teléfonos), Q (dos) y T (uno). ANA publica Palmales cada hora a las :30,
        # salvo la de las 11:00, que sale tarde (a las 12:02). Cada teléfono manda su reporte una vez por hora en
        # su minuto. El segundo teléfono de R y el de Q traen la hora nueva cuando su red ya sumó otra en esa
        # hora de reloj: entra igual (cada origen suma una por estación y su red, tres) y lo que no entra queda
        # visto. Ninguna red cuenta en contra de lo que vio: ninguna lectura real queda en disputa (antes esas
        # filas se descartaban y R y Q dejaban en disputa las lecturas de las 11:00 y de las 12:00)
        _, hoy = _fechas()
        R1, R2, Q1, Q2, T1 = ORIGENES[10:15]
        telefonos = {R1: ("red-R", 5), R2: ("red-R", 35), Q1: ("red-Q", 8), Q2: ("red-Q", 40), T1: ("red-T", 15)}
        publica = [("10:00", time(10, 30), "63.10"), ("11:00", time(12, 2), "62.40"), ("12:00", time(12, 30), "61.85"),
                   ("13:00", time(13, 30), "61.20"), ("14:00", time(14, 30), "60.90")]
        bd = _Bd(ahora=_lima(hoy, time(10, 30)))
        deshechas, disputas = 0, set()
        while bd.ahora <= _lima(hoy, time(15, 30)):
            local = bd.ahora.astimezone(senamhi.HORA_PERU)
            for o, (red, minuto) in telefonos.items():
                if local.minute == minuto:
                    hora, _, valor = [p for p in publica if p[1] <= local.time().replace(second=0, microsecond=0)][-1]
                    _manda(bd, (o,), 0, _con_cambios(REPORTE_HOY, Palmales={"HORA": hora, "VALOR": valor}), red=red)
            if local.minute % 10 == 0:
                resumen = _correr(bd)
                deshechas += resumen["detalle"]["deshechas"]
                disputas |= {a for a in resumen["avisos"] if "en disputa" in a}
            bd.ahora += timedelta(minutes=1)
        self.assertEqual((deshechas, disputas), (0, set()))
        palmales = sorted(k[3] for k in bd.escritas if k[0] == "Palmales")
        self.assertEqual(palmales[-1], "14:00")

    def cada_hora(self, fases, hasta, publica_min=30, solo_vacio=None):
        """Redes honestas que mandan el reporte de hoy cada hora en su minuto, con lo más nuevo que publicó ANA
        (la hora H, a las H:publica_min; todas las estaciones de la muestra, horarias, desde las 06:00); el de
        ayer lo mandaron ayer a las 21:30. `solo_vacio` ({origen: minuto}): redes que solo mandan cada hora el
        "[]" de hoy. La tarea corre cada 10 min desde las 05:00. Devuelve la BD, la edad de la lectura más nueva
        escrita de hoy en cada corrida, cuándo se escribió cada lectura y los últimos latidos 'ana' y
        'ana_comunidad'."""
        ayer, hoy = _fechas()
        bd = _Bd(ahora=_lima(ayer, time(21, 30)))
        bd.votos += _votos(REPORTE_AYER, ayer, tuple(fases), bd.ahora)
        bd.envios += [Envio(ayer, o, bd.ahora) for o in fases]
        bd.ahora = _lima(hoy, time(5, 0))
        edades, escrita_en, lat_ana, lat_com = [], {}, None, None
        while bd.ahora <= hasta:
            local = bd.ahora.astimezone(senamhi.HORA_PERU)
            for o, minuto in fases.items():
                publicado = local - timedelta(minutes=publica_min)
                if local.minute == minuto and publicado.hour >= 6:
                    _manda(bd, (o,), 0, [{**f, "HORA": f"{publicado.hour:02d}:00"} for f in REPORTE_HOY])
            for o, minuto in (solo_vacio or {}).items():
                if local.minute == minuto:
                    _manda(bd, (o,), 0, [])
            if local.minute % 10 == 0:
                antes = dict(bd.lecturas)
                _correr(bd)
                escrita_en.update({k: bd.ahora for k, v in bd.lecturas.items() if antes.get(k) != v})
                if bd.latido("ana") is not None:
                    lat_ana = (bd.ahora, bd.latido("ana"))
                lat_com = (bd.ahora, bd.latido("ana_comunidad"))
                de_hoy = [(f, h) for (_, _, f, h), (v, _) in bd.lecturas.items() if v is not None and f == hoy]
                edad = bd.ahora - _lima(hoy, time.fromisoformat(max(de_hoy)[1])) if de_hoy else None
                edades.append((local.strftime("%H:%M"), edad))
            bd.ahora += timedelta(minutes=5)
        bd.ahora -= timedelta(minutes=5)
        return bd, edades, escrita_en, lat_ana, lat_com

    def test_con_telefonos_honestos_cada_hora_los_rios_no_quedan_sin_datos(self):
        # De una a tres redes honestas mandan el reporte de hoy cada hora, apenas ANA publica. Lo que no baja la
        # alerta de la estación va en la vuelta siguiente: la lectura más nueva escrita nunca tiene más de
        # titular.FRESCO_H horas y el titular de Piura a media mañana no queda "sin datos" (antes, con 130 min de
        # madurez para todo, las lecturas llegaban con 3 a 4 h y casi todo el día se veía sin datos)
        ayer, hoy = _fechas()
        for fases in ({A: 35, B: 45, C: 55}, {A: 35, B: 50}, {A: 35}):
            with self.subTest(redes=len(fases)):
                hasta = _lima(hoy, time(12, 30))
                bd, edades, escrita_en, lat_ana, lat_com = self.cada_hora(fases, hasta)
                atrasadas = [(h, e) for h, e in edades if h >= "09:10" and (e is None or e > timedelta(hours=titular.FRESCO_H))]
                self.assertEqual(atrasadas, [])
                self.assertLessEqual(max(e for h, e in edades if h >= "10:00"), timedelta(hours=2))
                crudo = self.crudo_titular(bd, escrita_en, lat_ana, lat_com, bd.ahora)
                i = titular.armar_insumos("Piura", crudo, bd.ahora)
                self.assertEqual((i["nivel"], i["faltan"]), ("normal", []))

    def test_una_red_que_solo_manda_vacio_no_deja_los_rios_sin_datos(self):
        # Una red más (quien sea) manda cada hora el "[]" de hoy: no votó las lecturas ni las vio, así que es una
        # red pendiente y en contra en el acto de cada lectura de la mañana. Sola no las frena, tampoco si hay un solo
        # teléfono honesto
        _, hoy = _fechas()
        for fases in ({A: 35, B: 45, C: 55}, {A: 35, B: 50}, {A: 35}):
            with self.subTest(redes=len(fases)):
                hasta = _lima(hoy, time(14, 0))
                _, edades, *_ = self.cada_hora(fases, hasta, solo_vacio={D: 40})
                atrasadas = [(h, e) for h, e in edades if h >= "09:10" and (e is None or e > timedelta(hours=titular.FRESCO_H))]
                self.assertEqual(atrasadas, [])

    def crudo_titular(self, bd, escrita_en, lat_ana, lat_com, ahora):
        """Lo que leería el titular (titular.armar_insumos) de la BD simulada: la lectura más nueva con valor de
        cada estación (caudal_actual), la más nueva con nivel de alerta de cada departamento y cuándo llegó, la
        ingesta que no llega a ANA y los latidos del relevo."""
        ayer, hoy = _fechas()
        ultimas: dict[tuple, tuple] = {}
        for (e, r, f, h), (v, o) in bd.lecturas.items():
            if v is not None and ((e, r) not in ultimas or (f, h) > ultimas[(e, r)][:2]):
                ultimas[(e, r)] = (f, h, v, o, escrita_en.get((e, r, f, h), ahora))
        caudales, deptos = [], {}
        for (e, r), (f, h, v, o, ts) in ultimas.items():
            k = CONOCIDAS[(e, r)]
            caudales.append({"estacion": e, "rio": r, "departamento": k["departamento"], "fecha": f, "hora": h,
                             "valor": v, "unidad": k["unidad"], "umbral_alerta": k["umbral_alerta"],
                             "umbral_emergencia": k["umbral_emergencia"], "tendencia": "Estable", "estado": None,
                             "origen": o})
            if k["umbral_alerta"] is not None:
                ultima = f"{f.isoformat()} {h}"
                if k["departamento"] not in deptos or ultima > deptos[k["departamento"]]["ultima"]:
                    deptos[k["departamento"]] = {"departamento": k["departamento"], "ultima": ultima, "captura": ts}
        latidos = [{"servicio": "ingesta", "ts": ahora - timedelta(minutes=20),
                    "resumen": {"caudal": None, "alertas": None,
                                "fallas": [f"ana:{ayer.isoformat()}", f"ana:{hoy.isoformat()}"]}},
                   {"servicio": "ana", "ts": lat_ana[0], "resumen": lat_ana[1]},
                   {"servicio": "ana_comunidad", "ts": lat_com[0], "resumen": lat_com[1]}]
        latidos += [{"servicio": s, "ts": ahora - timedelta(minutes=15), "resumen": {"fallas": []}}
                    for s in ("avisos", "rios", "lluvia_nacional")]
        lluvia = [{"nombre": "MIRAFLORES", "departamento": "PIURA", "pp_1h": 0.0, "umbral_1h": 10.0, "pp_6h": 0.0,
                   "umbral_6h": 40.0, "medido_en": ahora - timedelta(minutes=30)}]
        return {"alertas": [], "caudales": caudales, "lluvia": lluvia, "avisos": [], "rios": [], "enfen": None,
                "previos": {}, "ana": list(deptos.values()), "latidos": latidos, "hidro": None, "proximas": [],
                "leido_en": ahora}

    def test_una_estacion_con_otros_umbrales_queda_sin_dato_y_se_nombra(self):
        # Dos redes mandan en la ventana de hoy otros umbrales para Pucallpa (ANA se los cambió: la RPC deja esas
        # filas como vistas y las cuenta). Su lectura más nueva de este relevo queda sin dato (no una de ANA
        # directo ni una más vieja), su alerta se queda aunque tenga 8 h (no se borra por vieja: antes se borraba
        # y Pucallpa quedaba en calma), lo que la bajaría no se escribe y la falla 'umbrales' la nombra hasta que
        # alguien la revise
        ayer, hoy = _fechas()
        bd = _con_reportes(hace_min=MADURAS_MIN, ayer_hace_min=AYER_MADURO_MIN, reenvio_min=15,
                           reporte_hoy=_con_cambios(REPORTE_HOY, Pucallpa={"VALOR": "100.00"}),
                           guardadas=[("Pucallpa", "Ucayali", ayer, "18:00")],
                           escritas=[("Pucallpa", "Ucayali", hoy, "06:00")],
                           alertas=[("caudal", "Pucallpa (Ucayali)", "alerta", 8 * 60)],
                           umbrales=[("Pucallpa", "Ucayali", hoy, 2, 2)])
        resumen = self.correr(bd)
        self.assertEqual(bd.lecturas[("Pucallpa", "Ucayali", hoy, "06:00")], (None, "comunidad"))
        self.assertEqual(bd.lecturas[("Pucallpa", "Ucayali", ayer, "18:00")], (1.0, None))
        self.assertNotIn(("Pucallpa", "Ucayali", hoy, "07:00"), bd.lecturas)
        self.assertEqual(self.niveles(bd)["Pucallpa (Ucayali)"], ["alerta"])
        self.assertEqual((resumen["fallas"], resumen["umbrales"], resumen["sin_telefonos"]),
                         (["umbrales"], ["Pucallpa (Ucayali)"], False))
        self.assertEqual(bd.params(tarea.SQL_SIN_DATO), [(["Pucallpa"], ["Ucayali"], ayer, ayer)])
        self.assertEqual(self.detalle["deshechas"], 1)
        # cuando ya no las mandan dos redes en la ventana, la estación vuelve a decidirse sola
        bd.umbrales = [("Pucallpa", "Ucayali", hoy, 2, 1)]
        resumen = self.correr(bd)
        self.assertEqual((resumen["fallas"], resumen["umbrales"]), ([], []))
        self.assertEqual(bd.valor("Pucallpa", "Ucayali", hoy, "07:00"), 100.0)
        self.assertNotIn("Pucallpa (Ucayali)", self.niveles(bd))
        # con la ingesta leyendo ANA directo este relevo no decide nada (ella pone los umbrales al día): nada queda
        # sin dato por esto y no se nombra
        bd = _con_reportes(umbrales=[("Pucallpa", "Ucayali", hoy, 2, 2)])
        bd.latidos = [("ingesta", _hace(bd, 30), {"caudal": 120, "alertas": 1, "fallas": [], "avisos": []})]
        resumen = self.correr(bd)
        self.assertEqual((resumen["salto"], resumen["fallas"], resumen["umbrales"]), ("ingesta", [], []))
        self.assertNotIn(tarea.SQL_SIN_DATO, bd.sentencias())

    def test_no_sale_a_la_red(self):
        bd = _con_reportes()
        with mock.patch.object(ana, "reporte_caudal", side_effect=AssertionError("salió a la red")):
            resumen = self.correr(bd)
        self.assertIsNotNone(resumen["caudal"])


class TestSql(unittest.TestCase):
    """Lo que se puede revisar del texto de las sentencias (contra Postgres: supabase/pruebas/relevo_ana.sql)."""

    def test_las_estaciones_solo_con_ana_directo_y_sin_agregar(self):
        self.assertIn("c.origen is null", tarea.SQL_ESTACIONES)
        self.assertTrue(tarea.SQL_ESTACIONES.startswith("update privado.ana_estacion e set "))
        for palabra in ("insert", "delete"):
            self.assertNotIn(palabra, tarea.SQL_ESTACIONES)

    def test_deshacer_solo_lo_del_relevo_comunitario(self):
        self.assertIn("c.origen = 'comunidad'", tarea.SQL_DESHACER)
        self.assertIn("set valor = null, estado = 's.d.'", tarea.SQL_DESHACER)
        self.assertIn("origen", guardar.SQL_CAUDAL_COMUNIDAD)
        self.assertIn("where lectura_caudal.origen = 'comunidad'", guardar.SQL_CAUDAL_COMUNIDAD)
        # ANA directo manda: la misma clave escrita por la ingesta queda de ANA directo (origen null)
        self.assertIn("origen=excluded.origen", guardar.SQL_CAUDAL)
        self.assertNotIn("origen", guardar.SQL_CAUDAL_SIN_ORIGEN)   # sin la migración, la ingesta sigue igual

    def test_las_atrasadas_solo_con_ana_directo_con_valor(self):
        # una fila del relevo comunitario (aunque tardía) o una sin valor no frenan a ANA directo
        self.assertIn("valor is not null and origen is null", guardar.SQL_FECHA_ULTIMA_LECTURA)
        self.assertIn("valor is not null", guardar.SQL_FECHA_ULTIMA_LECTURA_SIN_ORIGEN)
        self.assertNotIn("origen", guardar.SQL_FECHA_ULTIMA_LECTURA_SIN_ORIGEN)

    def test_las_formas_se_arman_en_la_base_de_una_vez(self):
        self.assertIn("count(*) as redes", tarea.SQL_FORMAS)
        self.assertIn("group by est, hora, valor, tendencia, red", tarea.SQL_FORMAS)
        # de una vez, sin subconsultas por forma (antes, con muchos votos, tardaba más que el tope de la tarea)
        for cte in ("mandaron", "votos", "estaciones", "vio", "vistas", "por_forma", "formas"):
            self.assertIn(f"{cte} as materialized (", tarea.SQL_FORMAS)
        # en contra: redes distintas, mirando cada origen por su lado (sus votos y lo que vio sin votar), que
        # mandaron el reporte de esa fecha con filas que calzaron o "[]" (de madrugada es lo único que trae ANA)
        self.assertIn("count(distinct red) filter (where despues) as contra", tarea.SQL_FORMAS)
        self.assertIn("count(distinct red) filter (where ya) as ya", tarea.SQL_FORMAS)
        self.assertIn("(filas = 0 or filas > descartadas) group by fecha, red, origen", tarea.SQL_FORMAS)
        self.assertIn("from privado.relevo_ana_vista s", tarea.SQL_FORMAS)
        self.assertIn("s.red = m.red and s.origen = m.origen", tarea.SQL_FORMAS)
        self.assertNotIn("filas > descartadas group by", tarea.SQL_FORMAS.replace("(filas = 0 or filas > descartadas)", ""))
        # el buzón: por fecha y red; el "[]" de hoy cuenta solo si la RPC lo anotó con_ayer
        self.assertIn("group by fecha, red", tarea.SQL_ENVIOS)
        self.assertIn("filter (where filas > descartadas)", tarea.SQL_ENVIOS)
        self.assertIn("filter (where filas = 0 and con_ayer)", tarea.SQL_ENVIOS)
        self.assertNotIn("red_ayer", tarea.SQL_ENVIOS)

    def test_el_tope_de_las_formas_solo_para_esa_sentencia(self):
        # set_config local a la transacción, y vuelve al de antes (o al savepoint, si se cortó)
        self.assertIn("current_setting('statement_timeout')", tarea.SQL_LIMITE)
        self.assertIn("set_config('statement_timeout', %s, true)", tarea.SQL_LIMITE)
        self.assertEqual(tarea.SQL_RESTAURAR, "select set_config('statement_timeout', %s, true)")
        self.assertEqual((tarea.SAVEPOINT_FORMAS, tarea.VOLVER_FORMAS, tarea.SOLTAR_FORMAS),
                         ("savepoint formas", "rollback to savepoint formas", "release savepoint formas"))

    def test_sin_dato_solo_la_mas_nueva_del_relevo_comunitario(self):
        self.assertIn("c.origen = 'comunidad'", tarea.SQL_SIN_DATO)
        self.assertIn("set valor = null, estado = 's.d.'", tarea.SQL_SIN_DATO)
        self.assertIn("c.valor is not null", tarea.SQL_SIN_DATO)
        self.assertIn("(n.fecha, n.hora) > (c.fecha, c.hora)", tarea.SQL_SIN_DATO)
        self.assertIn("select distinct on (estacion, coalesce(rio, ''))", tarea.SQL_GUARDADAS)
        self.assertIn("origen from public.lectura_caudal", tarea.SQL_GUARDADAS)

    def test_la_purga_no_borra_el_voto_mas_nuevo_de_cada_origen(self):
        self.assertIn("n.red = v.red and n.origen = v.origen and n.hora > v.hora", tarea.SQL_PURGA_INUTILES)
        self.assertIn("v.visto <= c.desde + make_interval(mins => %s)", tarea.SQL_PURGA_INUTILES)
        self.assertIn("delete from privado.relevo_ana_vista", tarea.SQL_PURGA_VISTAS)

    def test_mandadas_por_redes_distintas(self):
        self.assertIn("valor is not null", tarea.SQL_MANDADAS)
        self.assertIn("having count(distinct red) >= %s", tarea.SQL_MANDADAS)

    def test_las_que_esperan_no_pierden_su_alerta_por_vieja(self):
        self.assertIn("referencia = any(%s)", guardar.SQL_BORRAR_ALERTAS_COMUNIDAD)
        self.assertIn("referencia <> all(%s)", guardar.SQL_BORRAR_ALERTAS_COMUNIDAD)


if __name__ == "__main__":
    unittest.main()
