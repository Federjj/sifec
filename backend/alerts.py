"""
Motor de umbrales de SIFEC: decide qué lectura es una alerta. Puro y sin red.

- Caudal (ANA): usa los umbrales que la propia fuente entrega por estación
  (UALERTA / UEMERGENCIA), de crecida o de nivel bajo (vaciante) → el estado ya
  viene calculado en el conector. La alerta lleva la estación, el río y el punto: guardar.py
  decide con ellos si llega a la ciudad del departamento (alerta.en_capital).
- Lluvia (SENAMHI): la referencia de SENAMHI de cada estación, de la capa g_umbrales
  (umbral_1h, y umbral_6h = 3 x umbral_1h). Pasa si la lluvia de la última hora supera
  umbral_1h o la de las últimas 6 h supera umbral_6h (mayor estricto, como el mapa). SENAMHI
  no la documenta como umbral de alerta y, según sus curvas IDF, se supera casi cada año en
  2 de cada 3 estaciones: por eso el nivel es siempre 'aviso' y el texto dice que no es un
  aviso oficial. La evalúa la tarea lluvia_nacional (backend/ingesta/lluvia_nacional.py). La
  lluvia de 6 h es solo la suma de las 6 lecturas horarias guardadas (lectura_lluvia), con todas;
  el acumulado de la capa es la lluvia del día y nunca se compara con umbral_6h. La tarea
  descarta además las lecturas dudosas (serie_desmiente, lluvia_dudosa).

Se retiraron los umbrales provisionales de SIFEC para la lluvia (20 y 40 mm en 24 h, 15 mm
en 1 h): eran los mismos en todo el país y no se ajustaban a cada lugar (20 mm en 24 h es
lluvia normal en la selva).
"""
from __future__ import annotations

import re

from backend.connectors.senamhi import HORA_PERU

# Lo que publica una fuente oficial (ANA o SENAMHI): 'aviso_hidro' es el aviso hidrológico de
# SENAMHI (backend/ingesta/rios.py). 'lluvia' es lo que midió una estación frente a la
# referencia de SENAMHI: no es un aviso oficial.
TIPOS_OFICIALES = frozenset({"aviso", "aviso_hidro", "caudal", "nivel_bajo"})
NIVEL_LLUVIA = "aviso"   # la lluvia medida nunca sube de nivel (tampoco en la BD)

# Palabras que en el nombre de una provincia van en minúscula (salvo al inicio).
_MINUSCULAS = frozenset({"de", "del", "la", "las", "los", "y"})


def es_oficial(tipo) -> bool:
    return tipo in TIPOS_OFICIALES


def referencia_caudal(c) -> str:
    """Texto con el que se identifica la alerta de caudal de una estación ANA."""
    return f"{c.estacion} ({c.rio})"


_TENDENCIA = {"Ascendente": "subiendo", "Descendente": "bajando", "Estable": "estable"}


def evaluar_caudal(caudales: list) -> list[dict]:
    """
    `caudales`: lista de EstacionCaudal (conector ANA). Con umbrales de nivel bajo
    (vaciante) la alerta es de tipo 'nivel_bajo': el río está demasiado BAJO, no crecido.
    """
    out = []
    for c in caudales:
        if c.estado not in ("alerta", "emergencia"):
            continue
        tendencia = _TENDENCIA.get(c.tendencia, c.tendencia.lower() or "sin tendencia")
        if c.umbral_bajo:
            tipo, detalle = "nivel_bajo", f"Río bajo (vaciante): nivel {c.valor} {c.unidad}, {tendencia}"
        else:
            medida = "Caudal" if c.unidad == "m³/s" else "Nivel"
            tipo, detalle = "caudal", f"{medida} {c.valor} {c.unidad}, {tendencia}"
        out.append({
            "tipo": tipo,
            "referencia": referencia_caudal(c),
            "zona": c.departamento or None,
            "nivel": c.estado,
            "detalle": detalle,
            "valor": c.valor,
            "umbral": c.umbral_emergencia if c.estado == "emergencia" else c.umbral_alerta,
            # para el punto de la alerta y alerta.en_capital (guardar.py): rio_cauce se cruza
            # por el río y la estación, como la vista rio_cauce_senal (hay homónimas)
            "estacion": c.estacion,
            "rio": c.rio,
            "lat": c.lat,
            "lon": c.lon,
        })
    return out


def pasa(pp, umbral) -> bool:
    """La lluvia supera la referencia (igual no pasa; sin referencia o con 0, tampoco)."""
    return pp is not None and umbral is not None and umbral > 0 and pp > umbral


def lluvia_evaluable(pp_1h, umbral_1h) -> bool:
    """Hay lluvia de la hora y referencia (> 0). Sin eso la de 6 h tampoco se mira."""
    return pp_1h is not None and umbral_1h is not None and umbral_1h > 0


def _capitalizar(s: str) -> str:
    """Mayúscula en la primera letra y en la que sigue a un espacio, '(' o '-'."""
    return re.sub(r"(^|[\s(-])([a-záéíóúñü])", lambda m: m.group(1) + m.group(2).upper(), s)


def nombre_legible(nombre: str) -> str:
    """
    'CHOTA GORE' -> 'Chota GORE', 'BAMBAMARCA M' -> 'Bambamarca'. La misma regla que
    nombreEstacion (frontend/src/lib/lenguaje.js), para que el detalle y el mapa coincidan.
    """
    s = _capitalizar(re.sub(r"\s+[MH]$", "", nombre, flags=re.I).lower())
    return re.sub(r"\b(Unc|Gore|Senamhi)\b", lambda m: m.group(0).upper(), s)


def provincia_legible(provincia: str) -> str:
    """'LA UNION' -> 'La Union', 'RODRIGUEZ DE MENDOZA' -> 'Rodriguez de Mendoza'."""
    palabras = _capitalizar(" ".join(provincia.lower().split())).split(" ")
    return " ".join(p.lower() if i and p.lower() in _MINUSCULAS else p for i, p in enumerate(palabras))


def _mm(v) -> str:
    """12.4 -> '12.4', 8.0 -> '8' (punto decimal, como el mapa con es-PE)."""
    return f"{round(v, 1):g}"


def _detalle_lluvia(nombre, provincia, pp_1h, umbral_1h, pp_6h, umbral_6h, p1, p6, medido_en) -> str:
    donde = nombre_legible(nombre) + (f" (provincia de {provincia_legible(provincia)})" if provincia else "")
    hora = medido_en.astimezone(HORA_PERU).strftime("%H:%M")
    if p1 and p6:
        midio = (f"llovió {_mm(pp_1h)} mm en la hora que terminó a las {hora} y {_mm(pp_6h)} mm "
                 "en las 6 horas que terminaron a esa hora")
        referencia = f"{_mm(umbral_1h)} mm en una hora y {_mm(umbral_6h)} mm en 6 horas"
    elif p1:
        midio = f"llovió {_mm(pp_1h)} mm en la hora que terminó a las {hora}"
        referencia = f"{_mm(umbral_1h)} mm en una hora"
    else:
        midio = f"llovió {_mm(pp_6h)} mm en las 6 horas que terminaron a las {hora}"
        referencia = f"{_mm(umbral_6h)} mm en 6 horas"
    return (f"En {donde} {midio}. SENAMHI usa {referencia} como referencia para esta estación. "
            "Es lo que midió la estación, no un aviso oficial.")


def evaluar_lluvia_referencia(clave, nombre, provincia, zona, pp_1h, umbral_1h,
                              pp_6h, umbral_6h, medido_en) -> dict | None:
    """
    Una estación de lluvia_senamhi frente a la referencia de SENAMHI -> alerta o None. Una
    sola por estación: ventana_h 1 si pasó la de 1 h (aunque también pase la de 6 h), si no
    6; valor y umbral son los de esa ventana. referencia = clave de lluvia_senamhi, zona = su
    departamento (None = sin departamento), ts = hora de la medición. pp_6h tiene que ser lluvia
    de 6 horas de verdad (la suma completa de la serie) o None: el texto la llama así.
    """
    if not lluvia_evaluable(pp_1h, umbral_1h):
        return None
    p1, p6 = pasa(pp_1h, umbral_1h), pasa(pp_6h, umbral_6h)
    if not (p1 or p6):
        return None
    ventana, valor, umbral = (1, pp_1h, umbral_1h) if p1 else (6, pp_6h, umbral_6h)
    return {
        "tipo": "lluvia",
        "referencia": clave,
        "zona": zona,
        "nivel": NIVEL_LLUVIA,
        "detalle": _detalle_lluvia(nombre, provincia, pp_1h, umbral_1h, pp_6h, umbral_6h, p1, p6, medido_en),
        "valor": valor,
        "umbral": umbral,
        "ventana_h": ventana,
        "ts": medido_en,
    }


# Lluvia de 6 h y lecturas dudosas. Caso real: el 18-12-2026 por la noche las 10 alertas de lluvia
# eran de 6 h y salían del acumulado de la capa (pp_acum), que ya no era de 6 h sino la lluvia del
# día desde la lectura de las 00:00: cerró así en las 59 estaciones con serie horaria completa
# (CAÑAVERAL 52.1 mm en el día y 0.1 en sus últimas 6 h; MATAPALO 51.6 y 2.7; EL TIGRE 48 y 1.8), y
# SAN JUAN DE LURIGANCHO tenía 89.7 en el acumulado, 0 en cada hora guardada y una referencia de 3.
#   a) La lluvia de 6 h es la suma de las HORAS_SERIE lecturas horarias que terminan en la lectura,
#      con la serie que guardan la ingesta y lluvia_nacional (lectura_lluvia), y solo si están
#      todas. Sin esa suma no hay alerta de 6 h (la de 1 h sigue). El acumulado del día nunca se
#      compara con umbral_6h (= 3 x umbral_1h, que se pensó para el acumulado de 6 h que la capa
#      traía el 22-09-2026; nadie dice que sirva para un día).
#   b) En una alerta de 6 h, las lecturas de la serie que son del mismo día que la lectura (todas
#      desde las 05:00; antes, desde la de las 00:00) no pueden sumar más que el acumulado del día de
#      la capa, que SENAMHI calcula con esas mismas horas: si lo superan en más de
#      TOLERANCIA_SERIE_MM, la serie no es creíble (serie_desmiente; p. ej. una hora que SENAMHI
#      corrigió después de guardada). Al revés no: un acumulado mayor que la serie (SAN JUAN DE
#      LURIGANCHO) no da alerta, porque la alerta sale de la serie. En la de 1 h no se mira: su
#      valor es la lectura misma de la capa (y en la capa pp nunca pasó de pp_acum: 219 de 219).
#   c) Siempre (la serie y la capa son el mismo dato de SENAMHI: un pico falso guardado en la serie se
#      confirmaría solo): es dudosa si vale VECES_REFERENCIA o más veces su referencia y ninguna
#      estación a RADIO_VECINAS_KM o menos llegó a LLUVIA_VECINA_MM en la misma ventana
#      (lluvia_dudosa). Cuentan las vecinas medidas a la misma hora y, en la ventana de 6 h, las que
#      tienen su suma completa de 6 h medida hasta DESFASE_VECINAS_6H horas antes o después: la capa
#      se llena durante la hora y alguna estación se atrasa, y dos ventanas de 6 h a una hora de
#      distancia comparten 5 horas. Hace falta al menos una vecina: sin vecinas no hay con qué
#      contrastar y la lectura cuenta (mejor un aviso de más que callar una lluvia extrema verdadera).
HORAS_SERIE = 6
TOLERANCIA_SERIE_MM = 1.0
VECES_REFERENCIA = 10
RADIO_VECINAS_KM = 25.0
LLUVIA_VECINA_MM = 1.0
DESFASE_VECINAS_6H = 1   # horas


def serie_desmiente(pp_dia_capa, mm_del_dia, primera, ultima) -> str | None:
    """
    Por qué no es creíble la serie horaria de una alerta de 6 h frente al acumulado del día de la capa
    (pp_acum: desde la lectura de las 00:00, hora de Perú), o None si cabe en él (con
    TOLERANCIA_SERIE_MM) o si falta alguno de los dos. mm_del_dia: lo que suman las lecturas de la
    serie del mismo día dentro de la ventana, de la de `primera` a la de `ultima` (datetimes; son la
    misma si la ventana solo tiene del día la lectura de las 00:00).
    """
    if pp_dia_capa is None or mm_del_dia is None or mm_del_dia <= pp_dia_capa + TOLERANCIA_SERIE_MM:
        return None
    hasta = ultima.astimezone(HORA_PERU).strftime("%H:%M")
    if primera == ultima:
        lecturas = f"su lectura de las {hasta} trae {_mm(mm_del_dia)} mm"
    else:
        desde = primera.astimezone(HORA_PERU).strftime("%H:%M")
        lecturas = f"sus lecturas de las {desde} a las {hasta} suman {_mm(mm_del_dia)} mm"
    return f"{lecturas}, pero la capa acumula {_mm(pp_dia_capa)} mm en todo el día"


def lluvia_dudosa(alerta: dict, vecinas_mm: list[float]) -> str | None:
    """
    Por qué no es creíble la lectura que dio `alerta` (de evaluar_lluvia_referencia), o None si lo
    es: VECES_REFERENCIA o más veces su referencia con todas sus vecinas secas. vecinas_mm: lluvia en
    la ventana de la alerta de las estaciones a RADIO_VECINAS_KM o menos que cuentan (ver arriba: en
    la de 6 h, solo sumas completas de 6 h).
    """
    valor, umbral, ventana = alerta["valor"], alerta["umbral"], alerta["ventana_h"]
    if valor >= VECES_REFERENCIA * umbral and vecinas_mm and max(vecinas_mm) < LLUVIA_VECINA_MM:
        vecinas = "su vecina" if len(vecinas_mm) == 1 else f"sus {len(vecinas_mm)} vecinas"
        return (f"{_mm(valor)} mm en la ventana de {ventana} h, {_mm(valor / umbral)} veces su referencia "
                f"({_mm(umbral)} mm), y {vecinas} a {RADIO_VECINAS_KM:g} km o menos midieron menos de "
                f"{LLUVIA_VECINA_MM:g} mm")
    return None
