"""
Conector SENAMHI — red de estaciones hidrometeorológicas.

Dos productos:
  1. inventario_estaciones(dp)  -> lista de estaciones de un departamento.
  2. datos_horarios(est)        -> serie horaria (precip/temp) de una estación,
                                   de las últimas ~48 h (tiempo real, sin CAPTCHA).

Origen de los datos (ver docs/README-tecnico.md):
  - Inventario:  https://www.senamhi.gob.pe/mapas/mapa-estaciones-2/?dp=<dp>
                 (array JS `PruebaTest` embebido en el HTML)
  - Serie:       https://www.senamhi.gob.pe/mapas/mapa-estaciones-2/map_red_graf.php
                 (config de Highcharts embebida en el HTML)

www.senamhi.gob.pe solo responde desde el Perú: desde Railway (EE. UU.) y desde São Paulo la conexión
no llega a abrirse (comprobado el 21-12-2026), mientras que desde una PC en el Perú cada página tarda
menos de medio segundo. sin_respuesta() separa esa falla (y un servidor colgado o caído) de una página
que respondió con otra forma.
"""
from __future__ import annotations

import http.client
import json
import re
import urllib.error
from dataclasses import dataclass, field
from datetime import datetime, timedelta, timezone

from . import _http

SERVIDOR = "www.senamhi.gob.pe"
BASE = f"https://{SERVIDOR}/mapas/mapa-estaciones-2"

# Las horas de las series son hora local de Perú: UTC-5 fijo, sin horario de verano.
HORA_PERU = timezone(timedelta(hours=-5), "America/Lima")


@dataclass
class Estacion:
    cod: str
    nombre: str
    lat: float
    lon: float
    tipo: str          # "M" meteorológica | "H" hidrológica
    categoria: str     # CO, PLU, EMA, EHA, MAP, HLG, ...
    estado: str        # REAL | DIFERIDO | AUTOMATICA
    cod_old: str = ""

    @property
    def es_automatica(self) -> bool:
        return self.estado == "AUTOMATICA"


@dataclass
class SerieHoraria:
    estacion: str
    codigo: str
    # "AAAA/MM/DD - HH" (hora de Perú), o "AAAA/MM/DD - HH:MM" si algún día llega un dato que no
    # cae en la hora en punto. Es la clave (cod, ts) de lectura_lluvia: lleva año para no chocar.
    timestamps: list[str] = field(default_factory=list)
    precip_mm: list[float | None] = field(default_factory=list)
    temp_c: list[float | None] = field(default_factory=list)
    # horas que SENAMHI mandó en un formato que no se entiende (se descartan y se avisan)
    sin_formato: int = 0

    @property
    def ultimo(self) -> dict | None:
        if not self.timestamps:
            return None
        return {
            "ts": self.timestamps[-1],
            "precip_mm": self.precip_mm[-1] if self.precip_mm else None,
            "temp_c": self.temp_c[-1] if self.temp_c else None,
        }

    def precip_acumulada(self, horas: int = 24) -> float:
        vals = [v for v in self.precip_mm[-horas:] if isinstance(v, (int, float))]
        return round(sum(vals), 2)


# Formatos de hora de map_red_graf.php (siempre hora de Perú):
#   - "AAAA/MM/DD - HH" hasta mediados de noviembre de 2026 (y "AAAA/MM/DD - HH:MM", la clave
#     que se guarda para un dato fuera de la hora en punto);
#   - "DD/MM HH:MM" desde ~19-11-2026: sin año y con casillas cada 10 min en algunas estaciones
#     (en esas solo la hora en punto trae valor; las demás llegan en null).
_TS_CON_ANIO = re.compile(r"\s*(\d{4})/(\d{1,2})/(\d{1,2})\s*-\s*(\d{1,2})(?::(\d{2}))?\s*")
_TS_SIN_ANIO = re.compile(r"\s*(\d{1,2})/(\d{1,2})\s+(\d{1,2}):(\d{2})\s*")
# Las series cubren las últimas ~48 h: una fecha sin año que cae más allá de esto en el
# futuro es del año anterior (el 31/12 leído el 1 de enero).
_FUTURO_MAX = timedelta(days=2)


def parse_ts(ts: str, ahora: datetime | None = None) -> datetime | None:
    """Hora de una serie de SENAMHI -> datetime con zona horaria de Perú; None si no se entiende.

    Acepta "AAAA/MM/DD - HH", "AAAA/MM/DD - HH:MM" y "DD/MM HH:MM". En el formato sin año, el
    año sale de `ahora` (por defecto, la hora actual de Perú)."""
    if not isinstance(ts, str):
        return None
    try:
        m = _TS_CON_ANIO.fullmatch(ts)
        if m:
            anio, mes, dia, hora, minuto = m.groups()
            return datetime(int(anio), int(mes), int(dia), int(hora), int(minuto or 0), tzinfo=HORA_PERU)
        m = _TS_SIN_ANIO.fullmatch(ts)
        if not m:
            return None
        dia, mes, hora, minuto = (int(x) for x in m.groups())
        ref = (ahora or datetime.now(HORA_PERU)).astimezone(HORA_PERU)
        for anio in (ref.year, ref.year - 1):
            try:
                dt = datetime(anio, mes, dia, hora, minuto, tzinfo=HORA_PERU)
            except ValueError:      # 29/02 en un año que no es bisiesto
                continue
            if dt <= ref + _FUTURO_MAX:
                return dt
        return None
    except ValueError:              # 31/02, 24:00, minuto 75...
        return None


def clave_ts(dt: datetime) -> str:
    """Clave de lectura_lluvia.ts: "AAAA/MM/DD - HH" (la de siempre) o con ":MM" fuera de la hora en punto."""
    dt = dt.astimezone(HORA_PERU)
    return dt.strftime("%Y/%m/%d - %H") if dt.minute == 0 else dt.strftime("%Y/%m/%d - %H:%M")


def normalizar_serie(categorias: list[str], precip: list[float | None], temp: list[float | None],
                     ahora: datetime | None = None) -> tuple[list[str], list, list, int]:
    """Lleva las horas de la serie a la clave con año y descarta las casillas vacías.

    Devuelve (timestamps, precip_mm, temp_c, sin_formato). Una casilla fuera de la hora en punto
    sin lluvia ni temperatura no es un dato (SENAMHI solo llena la hora en punto) y se omite; si
    trae algún valor se guarda con sus minutos. Las horas que no se entienden se cuentan en
    sin_formato para que el worker lo avise en vez de guardar filas sin fecha."""
    def en(lista, i):
        return lista[i] if i < len(lista) else None
    ts_out: list[str] = []
    p_out: list[float | None] = []
    t_out: list[float | None] = []
    sin_formato = 0
    vistos: set[str] = set()
    for i, crudo in enumerate(categorias):
        dt = parse_ts(crudo, ahora)
        if dt is None:
            sin_formato += 1
            continue
        p, t = en(precip, i), en(temp, i)
        if dt.minute and p is None and t is None:
            continue
        clave = clave_ts(dt)
        if clave in vistos:         # la misma hora dos veces: vale la última
            j = ts_out.index(clave)
            p_out[j], t_out[j] = p, t
            continue
        vistos.add(clave)
        ts_out.append(clave)
        p_out.append(p)
        t_out.append(t)
    return ts_out, p_out, t_out, sin_formato


def sin_respuesta(e: Exception) -> bool:
    """
    ¿El pedido falló porque el servidor no respondió (no dejó conectar, se colgó, cortó la respuesta o
    devolvió un 5xx)? Un 4xx (403, 404) o una página sin lo que se busca respondieron: no lo son.
    """
    if isinstance(e, urllib.error.HTTPError):
        return e.code >= 500
    return isinstance(e, (OSError, http.client.HTTPException))


def _json_de_senamhi(texto: str):
    # SENAMHI escribe algunas coordenadas sin el 0 inicial ("lat": -.1172), que no es
    # JSON válido: un solo caso así hacía fallar el departamento entero.
    return json.loads(re.sub(r'("(?:lat|lon)"\s*:\s*)(-?)\.', r"\g<1>\g<2>0.", texto))


def inventario_estaciones(dp: str = "cajamarca") -> list[Estacion]:
    """
    Estaciones de un departamento (por defecto Cajamarca). `dp` es el slug de SENAMHI,
    con guiones: "la-libertad", "madre-de-dios", "san-martin". Ojo: con un slug que no
    reconoce, SENAMHI no da error, devuelve TODAS las estaciones del país. Un solo intento:
    la ingesta sigue con el inventario guardado si no responde (recolectar.py).
    """
    html = _http.get(f"{BASE}/?dp={dp}")
    m = re.search(r"var\s+PruebaTest\s*=\s*(\[.*?\]);", html, re.S)
    if not m:
        raise RuntimeError("No se encontró el array PruebaTest en el HTML de SENAMHI")
    registros = _json_de_senamhi(m.group(1))
    out: list[Estacion] = []
    for r in registros:
        out.append(Estacion(
            cod=str(r.get("cod", "")),
            nombre=str(r.get("nom", "")).strip(),
            lat=float(r["lat"]),
            lon=float(r["lon"]),
            tipo=str(r.get("ico", "")),
            categoria=str(r.get("cate", "")),
            estado=str(r.get("estado", "")),
            cod_old=str(r.get("cod_old", "")),
        ))
    return out


def _parse_num_array(texto: str) -> list[float | None]:
    vals: list[float | None] = []
    for tok in texto.split(","):
        tok = tok.strip()
        if not tok:
            continue
        vals.append(None if tok == "null" else float(tok))
    return vals


def _serie_por_nombre(html: str, palabra_clave: str) -> list[float | None]:
    m = re.search(
        r"name:\s*'[^']*" + re.escape(palabra_clave) + r"[^']*'.*?data:\s*\[([^\]]*)\]",
        html, re.S,
    )
    return _parse_num_array(m.group(1)) if m else []


def datos_horarios(est: Estacion) -> SerieHoraria:
    """Serie horaria (últimas ~48 h) de una estación. Gratis, sin CAPTCHA."""
    html = _http.get(
        f"{BASE}/map_red_graf.php",
        {
            "cod": est.cod,
            "estado": est.estado,
            "tipo_esta": est.tipo,
            "cate": est.categoria,
            "cod_old": est.cod_old,
        },
    )
    mcat = re.search(r"categories:\s*\[([^\]]+)\]", html)
    cats = re.findall(r"'([^']+)'", mcat.group(1)) if mcat else []
    ts, precip, temp, sin_formato = normalizar_serie(
        cats, _serie_por_nombre(html, "Precipitaci"), _serie_por_nombre(html, "Temperatura"))
    return SerieHoraria(
        estacion=est.nombre,
        codigo=est.cod,
        timestamps=ts,
        precip_mm=precip,
        temp_c=temp,
        sin_formato=sin_formato,
    )


def estaciones_automaticas(dp: str = "cajamarca") -> list[Estacion]:
    """Solo las estaciones con telemetría horaria (las útiles para alertas)."""
    return [e for e in inventario_estaciones(dp) if e.es_automatica]
