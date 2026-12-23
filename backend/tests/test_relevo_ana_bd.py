"""
Relevo comunitario de ANA en la BD (supabase/migrations/20261222220000_relevo_ana_comunidad.sql y la sección L
de supabase/schema.sql), por su texto: sin BD ni red. Que la migración solo agregue objetos nuevos (de lo que
ya existía, la columna origen de lectura_caudal y caudal_actual con ella al final) y se pueda volver a correr,
la seguridad (security definer con search_path vacío, las funciones de una expresión sin search_path propio y
con todo calificado, nada abierto en el esquema privado, la IP que no se guarda), los límites y respuestas del
diseño, que las reglas de números y de espacios de la RPC digan lo mismo que ana._num, que schema.sql repita
la migración y que la prueba con Postgres corra tal cual las sentencias del worker. La prueba con Postgres
(cada rechazo, los votos y lo visto, los permisos, los límites, el techo, las sentencias del worker y la
segunda aplicación) es supabase/pruebas/relevo_ana.sql, en un Postgres de docker sin red: cómo correrla, en su
encabezado.
"""
import codecs
import inspect
import itertools
import math
import re
import unittest
from pathlib import Path

from backend.connectors import ana
from backend.ingesta import guardar, relevo_comunidad

RAIZ = Path(__file__).resolve().parents[2]
SUPABASE = RAIZ / "supabase"   # no está en la imagen del worker
NOMBRE = "20261222220000_relevo_ana_comunidad.sql"
TABLAS = ("relevo_sal", "ana_estacion", "relevo_ana_envio", "relevo_ana_voto", "relevo_ana_vista",
          "relevo_ana_rechazo", "relevo_ana_umbral", "relevo_ana_cuenta")
FUNCIONES = ("privado.relevo_ana_contar", "privado.relevo_ana_texto", "privado.relevo_ana_num",
             "privado.relevo_ana_legible", "privado.relevo_ana_tendencia", "privado.relevo_ana_cerca",
             "privado.relevo_ana_ya_paso", "privado.relevo_ana_rechazar", "public.relevo_ana")
CON_PRIVILEGIOS = {"public.relevo_ana", "privado.relevo_ana_contar"}   # security definer
# De una sola expresión: Postgres las pone dentro de la consulta de la RPC (sin search_path propio).
EN_LA_CONSULTA = {"privado.relevo_ana_texto", "privado.relevo_ana_num", "privado.relevo_ana_legible",
                  "privado.relevo_ana_tendencia", "privado.relevo_ana_cerca", "privado.relevo_ana_ya_paso"}
# Lo que se puede escribir sin esquema adentro de ellas: palabras de SQL, no funciones que se busquen.
PALABRAS_SQL = {"select", "nullif", "coalesce", "least", "greatest", "in"}
MOTIVOS = ("fuera_del_peru", "fecha", "formato", "tamano", "formato", "limite", "limite_red", "lleno", "fila")
HORA = "'^([01][0-9]|2[0-3]):[0-5][0-9]$'"
# Los bytes de un voto, como los cuenta la migración (la siembra y el trigger, al guardar y al borrar): 72 por
# la fila (con origen y red, enteros) más sus textos; los de un visto, igual sin la tendencia.
PESO = ("72 + octet_length({x}.estacion) + octet_length({x}.rio) + octet_length({x}.hora) + "
        "coalesce(octet_length({x}.tendencia), 0)")
PESO_VISTA = "72 + octet_length({x}.estacion) + octet_length({x}.rio) + octet_length({x}.hora)"


def _plano(sql: str) -> str:
    """Sin comentarios y con los espacios colapsados (ningún texto entre comillas de estos archivos lleva --)."""
    sql = re.sub(r"--[^\n]*", "", sql)
    return re.sub(r"\s+", " ", sql).strip()


def _cuerpos(sql: str) -> list[str]:
    """Los cuerpos de las funciones ($$ ... $$), tal cual y en orden."""
    return re.findall(r"\$\$(.*?)\$\$", sql, re.S)


def _sentencias(sql: str) -> list[str]:
    """Las sentencias, sin los cuerpos de las funciones ni los textos entre comillas (pueden llevar ';')."""
    plano = _plano(re.sub(r"\$\$.*?\$\$", "$$ $$", sql, flags=re.S))
    return [s.strip() for s in re.sub(r"'[^']*'", "''", plano).split(";") if s.strip()]


def _funcion(sql: str, nombre: str) -> tuple[str, str]:
    """(encabezado, cuerpo) de la función: el encabezado plano, de 'function' a 'as $$'; el cuerpo, plano."""
    m = re.search(r"\bfunction " + re.escape(nombre) + r"\(", sql)
    inicio = sql.index("$$", m.start())
    fin = sql.index("$$", inicio + 2)
    return _plano(sql[m.start():inicio]), _plano(sql[inicio + 2:fin])


def _con_numeros(sql: str) -> str:
    """Una sentencia de psycopg con los parámetros de un prepare de Postgres: %s → $1, $2..., %% → %."""
    partes = sql.split("%%")
    n = itertools.count(1)
    return "%".join(re.sub(r"%s", lambda _: f"${next(n)}", p) for p in partes)


@unittest.skipUnless(SUPABASE.is_dir(), "sin la carpeta supabase/")
class TestMigracion(unittest.TestCase):
    def setUp(self):
        [self.archivo] = (SUPABASE / "migrations").glob("*_relevo_ana_comunidad.sql")
        self.texto = self.archivo.read_text(encoding="utf-8")
        self.sql = _plano(self.texto)
        self.encabezado_rpc, self.rpc = _funcion(self.texto, "public.relevo_ana")
        schema = (SUPABASE / "schema.sql").read_text(encoding="utf-8")
        self.schema_completo = schema
        # la sección L, hasta la siguiente si alguna vez la hay
        inicio = schema.index("-- L) RELEVO COMUNITARIO DE ANA")
        siguiente = re.search(r"\n-- =+\n-- [A-Z]\) ", schema[inicio:])
        self.schema_texto = schema[inicio:inicio + siguiente.start()] if siguiente else schema[inicio:]
        self.prueba = (SUPABASE / "pruebas" / "relevo_ana.sql").read_text(encoding="utf-8")

    def test_nombre_y_orden(self):
        # va después de las que existían al escribirla (las que vengan después no importan)
        self.assertEqual(self.archivo.name, NOMBRE)
        self.assertGreater(NOMBRE, "20261222130000_rio_cauce_ancho_min.sql")
        self.assertTrue((SUPABASE / "migrations" / "20261222130000_rio_cauce_ancho_min.sql").is_file())

    def test_la_prueba_con_postgres_aplica_esta_migracion(self):
        # en seco (y se deshace), de verdad y una segunda vez: el archivo tal cual, sin copias
        self.assertEqual(self.prueba.count(f"\\ir ../migrations/{NOMBRE}"), 3)
        self.assertIn("--network none", self.prueba)
        self.assertIn("relevo_ana: :comprobaciones comprobaciones, todas bien", self.prueba)

    def test_idempotente_y_solo_objetos_nuevos(self):
        tablas = "|".join(TABLAS)
        permitidas = (r"set local lock_timeout = ''$",
                      r"create schema if not exists privado$",
                      r"revoke all on schema privado from public, anon, authenticated$",
                      r"alter table public\.lectura_caudal add column if not exists origen text$",
                      r"create or replace view public\.caudal_actual with \(security_invoker = true\) as select ",
                      rf"create table if not exists privado\.({tablas}) \(",
                      r"insert into privado\.(relevo_ana_cuenta|ana_estacion) \(.* "
                      r"on conflict \((id|estacion, rio)\) do nothing$",
                      r"create index if not exists relevo_ana_envio_(recibido|origen|red|fecha)_idx "
                      r"on privado\.relevo_ana_envio \([\w, ]+\)$",
                      r"create or replace function (privado\.relevo_ana_\w+|public\.relevo_ana)\(",
                      r"create or replace trigger relevo_ana_(voto|vista|envio)_contar_(nuevos|borrados|vaciado) "
                      r"after (insert|delete|truncate) on privado\.relevo_ana_(voto|vista|envio) ",
                      rf"alter table privado\.({tablas}) enable row level security$",
                      r"revoke all on (function )?[\w.(), ]+ from public, anon, authenticated$",
                      r"grant execute on function public\.relevo_ana\(date, jsonb, text\) to anon, authenticated$",
                      r"comment on (column public\.lectura_caudal\.origen|table privado\.\w+|"
                      r"function public\.relevo_ana\(date, jsonb, text\)) is [' ]+$")
        sentencias = _sentencias(self.texto)
        self.assertEqual(len(sentencias), 66)
        for s in sentencias:
            self.assertTrue(any(re.match(p, s) for p in permitidas), s[:100])
        # nada se borra ni se cambia; de lectura_caudal, solo la columna nueva (nula, sin valor por defecto: no
        # reescribe la tabla), la vista y la siembra
        sin_cuerpos = " ".join(sentencias).lower()
        self.assertNotRegex(sin_cuerpos, r"\bdrop\b|\bdelete from\b|\bupdate (public|privado)\.|"
                                         r"\btruncate (table )?(public|privado)\.|"
                                         r"\balter (?!table privado\.|table public\.lectura_caudal add column "
                                         r"if not exists origen text\b)")
        self.assertEqual(re.findall(r"\w+ (?:only )?public\.lectura_caudal", sin_cuerpos),
                         ["table public.lectura_caudal", "from public.lectura_caudal", "from public.lectura_caudal",
                          "column public.lectura_caudal"])
        self.assertIn("order by c.estacion, coalesce(c.rio, ''), c.fecha desc, c.hora desc, c.id desc", self.sql)
        self.assertIn("Idempotente", self.texto)

    def test_origen_en_lectura_caudal_y_caudal_actual(self):
        # la vista es la de schema.sql con origen al final (create or replace solo deja agregar al final)
        [vista_migracion] = re.findall(r"\ncreate or replace view public\.caudal_actual (.*?);", self.texto, re.S)
        [vista_schema] = re.findall(r"\ncreate view caudal_actual (.*?);", self.schema_completo, re.S)
        self.assertEqual(_plano(vista_migracion).replace("public.", ""), _plano(vista_schema))
        self.assertIn("lat, lon, ts_captura, origen from lectura_caudal", _plano(vista_schema))
        [tabla] = re.findall(r"\ncreate table lectura_caudal \((.*?)\n\);", self.schema_completo, re.S)
        self.assertRegex(tabla, r"\n  ts_captura +timestamptz default now\(\),\n  origen +text, ")
        # el worker la usa: la ingesta escribe origen null (ANA directo se queda con la lectura de la misma hora
        # del relevo comunitario) y, sin la migración, sin la columna; el relevo comunitario con 'comunidad' y
        # sin pisar una de ANA directo, y deshace solo las suyas
        self.assertIn("origen=excluded.origen", guardar.SQL_CAUDAL)
        self.assertNotIn("origen", guardar.SQL_CAUDAL_SIN_ORIGEN)
        self.assertIn("valor is not null and origen is null", guardar.SQL_FECHA_ULTIMA_LECTURA)
        self.assertIn("'comunidad') on conflict", guardar.SQL_CAUDAL_COMUNIDAD)
        self.assertIn("where lectura_caudal.origen = 'comunidad'", guardar.SQL_CAUDAL_COMUNIDAD)
        self.assertIn("where c.origen = 'comunidad'", relevo_comunidad.SQL_DESHACER)
        self.assertIn("and c.origen is null", relevo_comunidad.SQL_ESTACIONES)

    def test_una_sola_transaccion_y_sin_esperas(self):
        # sin begin/commit adentro: se aplica con psql -1 (y en seco con begin y rollback alrededor)
        self.assertFalse({"begin", "commit", "rollback", "end"} & set(_sentencias(self.texto)))
        self.assertEqual(_sentencias(self.texto)[0], "set local lock_timeout = ''")
        self.assertIn("set local lock_timeout = '5s';", self.sql)
        self.assertIn(f'psql "$SUPABASE_DB_URL" -1 -v ON_ERROR_STOP=1 -f supabase/migrations/{NOMBRE}', self.texto)
        self.assertRegex(self.texto, r'psql "\$SUPABASE_DB_URL" -X -v ON_ERROR_STOP=1 -c begin \\\n--\s+-f '
                                     rf"supabase/migrations/{re.escape(NOMBRE)} -c rollback\n")

    def test_seguridad(self):
        creadas = re.findall(r"create or replace function ([\w.]+)\(", self.sql)
        self.assertEqual(sorted(creadas), sorted(FUNCIONES))
        for nombre in FUNCIONES:
            encabezado, cuerpo = _funcion(self.texto, nombre)
            self.assertEqual("security definer" in encabezado, nombre in CON_PRIVILEGIOS, nombre)
            if nombre in EN_LA_CONSULTA:
                # una expresión de SQL, inmutable y sin search_path propio (con él, Postgres no la pondría
                # dentro de la consulta): todo lo que llama va con su esquema
                self.assertTrue(encabezado.endswith("language sql immutable parallel safe as"), nombre)
                self.assertNotIn("search_path", encabezado, nombre)
                sin_textos = re.sub(r"'[^']*'", "''", cuerpo)
                sueltas = set(re.findall(r"(?<![\w.])([a-z_]+)\s*\(", sin_textos)) - PALABRAS_SQL
                self.assertEqual(sueltas, set(), nombre)
            else:
                self.assertIn("set search_path = '' as", encabezado, nombre)
        # a ninguna se la puede llamar por omisión (public); la RPC, solo anon y authenticated
        revocadas = re.findall(r"revoke all on function ([\w.]+)\([^)]*\) from public, anon, authenticated;", self.sql)
        self.assertEqual(sorted(revocadas), sorted(FUNCIONES))
        self.assertEqual(re.findall(r"\bgrant [^;]*;", self.sql),
                         ["grant execute on function public.relevo_ana(date, jsonb, text) to anon, authenticated;"])
        # las tablas: en el esquema privado, con RLS, sin políticas ni permisos
        for tabla in TABLAS:
            self.assertIn(f"create table if not exists privado.{tabla} (", self.sql)
            self.assertIn(f"alter table privado.{tabla} enable row level security;", self.sql)
        self.assertIn("revoke all on " + ", ".join(f"privado.{t}" for t in TABLAS) + " from public, anon, authenticated;",
                      self.sql)
        self.assertNotIn("create policy", self.sql)
        self.assertIn("revoke all on schema privado from public, anon, authenticated;", self.sql)
        # todo nombre propio va calificado (con search_path vacío o el de quien llama)
        for cuerpo in _cuerpos(self.texto):
            cuerpo = _plano(cuerpo)
            self.assertEqual(re.findall(rf"(?<![\w.])({'|'.join(TABLAS)}|relevo_ana_\w+\()", cuerpo), [])
            self.assertEqual(re.findall(r"(?<![\w.])(gen_random_bytes|hmac)\b", cuerpo), [])

    def test_la_ip_no_se_guarda(self):
        # ninguna columna para la IP ni de tipo inet/cidr
        definiciones = " ".join(s for s in _sentencias(self.texto) if s.startswith("create table"))
        self.assertNotRegex(definiciones, r"\b(inet|cidr|ip)\b")
        # en la RPC, la IP solo sirve para los hashes: ningún insert la lleva y nada va al registro
        for sentencia in self.rpc.split(";"):
            if "insert into" in sentencia:
                self.assertNotIn("v_ip", sentencia)
        self.assertNotRegex(self.rpc, r"\braise (notice|log|info|warning|debug)\b")
        self.assertEqual(len(re.findall(r"\braise\b", self.rpc)), 3)
        self.assertEqual(len(re.findall(r"\braise exception '[^'%]*';", self.rpc)), 3)   # sin datos de la llamada
        # origen: la IPv4 o el /64 de la IPv6; red: su /24 o su /48; los primeros 8 y 16 bits del HMAC con la
        # sal de la fecha del reporte (una por fecha: de un día a otro, el mismo teléfono es otro origen). Con
        # 8 bits, aun con la sal y su /24 un origen calza con una o dos IP de cada 256, no con una sola
        self.assertIn("v_ip_texto := case family(v_ip) when 4 then host(v_ip) else network(set_masklen(v_ip, 64))::text "
                      "end;", self.rpc)
        self.assertIn("v_red_texto := network(set_masklen(v_ip, case family(v_ip) when 4 then 24 else 48 end))::text;",
                      self.rpc)
        self.assertIn("v_origen := ('x' || left(encode(extensions.hmac(convert_to(v_ip_texto, 'UTF8'), v_sal, 'sha256'), "
                      "'hex'), 2)) ::bit(8)::int;", self.rpc)
        self.assertIn("v_red := ('x' || left(encode(extensions.hmac(convert_to(v_red_texto, 'UTF8'), v_sal, 'sha256'), "
                      "'hex'), 4)) ::bit(16)::int;", self.rpc)
        # de un "[]" de hoy, solo si su red (con la sal de ayer) mandó el de ayer con filas que calzaron en las
        # 2 h anteriores: con_ayer, sin guardar la red de ayer (nada une los hashes de dos fechas)
        self.assertIn("if p_fecha = v_hoy and v_filas = 0 then select exists (select 1 from privado.relevo_sal s "
                      "join privado.relevo_ana_envio e on e.fecha = s.fecha and e.red = ('x' || left(encode("
                      "extensions.hmac(convert_to(v_red_texto, 'UTF8'), s.sal, 'sha256'), 'hex'), 4))::bit(16)::int "
                      "where s.fecha = v_hoy - 1 and e.filas > e.descartadas and e.recibido > now() - interval "
                      "'120 minutes') into v_con_ayer;", self.rpc)
        self.assertEqual(relevo_comunidad.VENTANA_HOY_MIN, 120)
        self.assertNotIn("red_ayer", self.texto)
        self.assertIn("8 primeros bits del HMAC-SHA256", self.texto)
        self.assertIn("if family(v_ip) = 6 and v_ip << inet '::ffff:0.0.0.0/96' then", self.rpc)
        self.assertIn("insert into privado.relevo_sal (fecha, sal) values (p_fecha, extensions.gen_random_bytes(32)) "
                      "on conflict (fecha) do nothing;", self.rpc)
        self.assertIn("select s.sal into v_sal from privado.relevo_sal s where s.fecha = p_fecha;", self.rpc)
        self.assertIn("fecha date primary key,", self.sql)
        for tabla in ("relevo_ana_envio", "relevo_ana_voto", "relevo_ana_vista"):
            [definicion] = [s for s in _sentencias(self.texto) if s.startswith(f"create table if not exists privado.{tabla} ")]
            self.assertIn("origen int not null check (origen between 0 and 255)", definicion)
            self.assertIn("red int not null check (red between 0 and 65535)", definicion)
        [envio] = [s for s in _sentencias(self.texto) if s.startswith("create table if not exists privado.relevo_ana_envio ")]
        self.assertIn("con_ayer boolean not null default false", envio)
        [umbral] = [s for s in _sentencias(self.texto) if s.startswith("create table if not exists privado.relevo_ana_umbral ")]
        self.assertIn("red int not null check (red between 0 and 65535)", umbral)
        # el worker borra las sales de antes de ayer: después ya no se puede saber de qué conexión salió un hash
        self.assertEqual(relevo_comunidad.SQL_PURGA_SALES, "delete from privado.relevo_sal where fecha < %s")

    def test_limites_y_respuestas_del_diseno(self):
        # los motivos del diseño, en el orden en que se revisan; cada rechazo pasa por relevo_ana_rechazar
        self.assertEqual(tuple(re.findall(r"privado\.relevo_ana_rechazar\('(\w+)'\)", self.rpc)), MOTIVOS)
        respuestas = re.findall(r"\breturn ([^;]+);", self.rpc)
        self.assertEqual([r for r in respuestas if not r.startswith("privado.relevo_ana_rechazar(")],
                         ["jsonb_build_object('ok', true, 'nuevos', v_nuevos)",
                          "jsonb_build_object('ok', true, 'repetido', true)"])
        _, rechazar = _funcion(self.texto, "privado.relevo_ana_rechazar")
        # una marca por minuto y motivo: si ya está, no escribe nada (una avalancha no escribe una fila por llamada)
        self.assertIn("insert into privado.relevo_ana_rechazo (minuto, motivo) values (date_trunc('minute', now()), "
                      "p_motivo) on conflict (minuto, motivo) do nothing;", rechazar)
        self.assertIn("primary key (minuto, motivo)", self.sql)
        self.assertIn("return jsonb_build_object('ok', false, 'motivo', p_motivo);", rechazar)
        for fragmento in ("v_hoy date := (now() at time zone 'America/Lima')::date",
                          "if v_pais is distinct from 'PE' or v_ip is null then",
                          "select h ->> 'cf-ipcountry', (h ->> 'cf-connecting-ip')::inet",
                          "current_setting('request.headers', true)",
                          "if p_fecha is null or p_fecha not in (v_hoy, v_hoy - 1) then",
                          "if v_filas > 200 or pg_column_size(p_filas) > 100 * 1024 then",
                          "f.fila ? 'ESTACION' and f.fila ? 'VALOR'",
                          f"privado.relevo_ana_texto(f.fila ->> 'HORA') ~ {HORA}",
                          # el origen, dentro de su red (con 8 bits, dos redes comparten números de origen)
                          "where e.red = v_red and e.origen = v_origen and e.fecha = p_fecha "
                          "and e.recibido > now() - interval '1 hour') >= 6 then",
                          "where e.red = v_red and e.fecha = p_fecha and e.recibido > now() - interval '1 hour') >= 60 then",
                          "select c.envios into v_envios from privado.relevo_ana_cuenta c where c.id = 1;",
                          "if v_envios >= 200000 then return privado.relevo_ana_rechazar('lleno');",
                          # los límites de votos nuevos, solo si el envío trae votos nuevos; si no dejan, el envío se
                          # guarda igual, sin votos nuevos (sus filas quedan como vistas), y responde el motivo
                          "if v_votos > 0 then select coalesce(sum(e.votos_nuevos), 0) into v_de_la_red "
                          "from privado.relevo_ana_envio e where e.red = v_red and e.fecha = p_fecha "
                          "and e.recibido > now() - interval '1 hour'; if v_de_la_red >= 2000 then v_motivo := 'limite_red';",
                          # entre todos, salvo los primeros 500 de cada red: una red con pocos teléfonos nunca queda afuera
                          "if v_de_la_red >= 500 and (select coalesce(sum(e.votos_nuevos), 0) from privado.relevo_ana_envio e "
                          "where e.recibido > now() - interval '1 hour') >= 40000 then v_motivo := 'limite_global';",
                          "else v_vistas := v_vistas || v_validas; end if;",
                          # lleno por los bytes no corta antes de guardar: sin votos nuevos ni vistos (no caben),
                          # pero con el envío (cuenta en lo que mandó su red) y lo ya votado como visto otra vez
                          "if v_bytes >= 32 * 1024 * 1024 then v_motivo := 'lleno'; end if; end if; "
                          "if v_motivo is null then with nuevos as ( insert into privado.relevo_ana_voto "):
            self.assertIn(fragmento, self.rpc)
        # el techo es el mismo que el worker avisa como lleno
        [techo] = re.findall(r"if v_bytes >= ([\d *]+) then", self.rpc)
        self.assertEqual(math.prod(int(n) for n in techo.split("*")), relevo_comunidad.TECHO_BYTES)
        [techo_envios] = re.findall(r"if v_envios >= (\d+) then", self.rpc)
        self.assertEqual(int(techo_envios), relevo_comunidad.TECHO_ENVIOS)
        # un rechazo esperado nunca es un error: el único bloque con excepción es el de las cabeceras
        self.assertEqual(re.findall(r"\bexception when (\w+)", self.rpc), ["data_exception"])
        # en orden: el candado de la red (con la fecha: la red cambia con la sal) antes de sus límites y del
        # techo de envíos; lo que se puede guardar, la marca 'fila' y lo ya votado antes del candado de todos (lo
        # que va en serie entre todos es corto); el límite de votos nuevos de la red, el candado de todos, el
        # global, el techo de bytes y recién ahí los votos y el envío
        posiciones = [self.rpc.index(x) for x in (
            "pg_advisory_xact_lock(hashtextextended('relevo_ana:' || p_fecha || ':' || v_red, 0))",
            "privado.relevo_ana_rechazar('limite')", "privado.relevo_ana_rechazar('limite_red')",
            "if v_envios >= 200000 then return privado.relevo_ana_rechazar('lleno')",
            "join privado.ana_estacion e on e.estacion = u.estacion and e.rio = u.rio",
            "insert into privado.relevo_ana_umbral", "perform privado.relevo_ana_rechazar('fila')",
            "update privado.relevo_ana_voto v set visto = now()", "if v_votos > 0 then",
            "if v_de_la_red >= 2000 then v_motivo := 'limite_red'",
            "pg_advisory_xact_lock(hashtextextended('relevo_ana', 0))", "v_motivo := 'limite_global'",
            "if v_bytes >= 32 * 1024 * 1024 then v_motivo := 'lleno'",
            "insert into privado.relevo_ana_voto", "update privado.relevo_ana_vista s set hora = greatest(s.hora, l.hora)",
            "insert into privado.relevo_ana_vista", "insert into privado.relevo_ana_envio",
            "if v_motivo is not null then return privado.relevo_ana_rechazar(v_motivo); end if;")]
        self.assertEqual(posiciones, sorted(posiciones))
        self.assertEqual(self.rpc.count("pg_advisory_xact_lock("), 2)
        # lo visto entra solo si cabe en el techo de bytes, y nunca baja la hora que ya tenía
        self.assertIn("if jsonb_array_length(v_vistas) > 0 and (select c.bytes from privado.relevo_ana_cuenta c "
                      "where c.id = 1) < 32 * 1024 * 1024 then", self.rpc)
        self.assertIn("primary key (fecha, estacion, rio, red, origen)", self.sql)
        self.assertIn("on conflict (fecha, estacion, rio, red, origen) do nothing;", self.rpc)
        # un voto por red, origen y lectura; lo ya votado solo cambia visto
        self.assertIn("primary key (fecha, estacion, rio, hora, red, origen)", self.sql)
        self.assertIn("on conflict (fecha, estacion, rio, hora, red, origen) do nothing returning 1", self.rpc)
        self.assertEqual(re.findall(r"update privado\.relevo_ana_voto v set (\w+)", self.rpc), ["visto"])
        # nada se actualiza por llamada fuera de visto: ni las marcas de rechazo ni las de umbral
        self.assertNotIn("do update", self.sql)
        self.assertIn("on conflict (hora, fecha, estacion, rio, red) do nothing", self.rpc)

    def test_solo_estaciones_conocidas(self):
        for fragmento in ("join privado.ana_estacion e on e.estacion = u.estacion and e.rio = u.rio",
                          "privado.relevo_ana_legible(u.valor) and privado.relevo_ana_legible(u.umbral_alerta) "
                          "and privado.relevo_ana_legible(u.umbral_emergencia)",
                          "privado.relevo_ana_cerca(privado.relevo_ana_num(u.lat), privado.relevo_ana_num(u.lon), "
                          "e.lat, e.lon)",
                          "e.lat, e.lon) as legible",
                          "privado.relevo_ana_ya_paso(p_fecha, u.hora, v_ahora) as paso",
                          "privado.relevo_ana_num(u.umbral_alerta) is not distinct from e.umbral_alerta "
                          "and privado.relevo_ana_num(u.umbral_emergencia) is not distinct from e.umbral_emergencia "
                          "as mismo_umbral",
                          "v_ahora timestamp := now() at time zone 'America/Lima'",
                          # de cada estación, una fila por envío: la de hora más nueva y, entre iguales, la primera
                          "select distinct on (r.estacion, r.rio) r.* from recibidas r order by r.estacion, r.rio, "
                          "r.hora desc, r.n",
                          "r.legible and r.paso and r.mismo_umbral as calza",
                          # lo que este origen ya votó a esa hora solo se anota como visto otra vez
                          "exists (select 1 from privado.relevo_ana_voto v where v.fecha = p_fecha "
                          "and v.estacion = r.estacion and v.rio = r.rio and v.hora = r.hora and v.red = v_red "
                          "and v.origen = v_origen) as propia",
                          # una red, un solo valor por lectura (null: su red no votó esa hora)
                          "(select bool_and(v.valor is not distinct from r.valor and v.tendencia is not distinct from "
                          "r.tendencia) from privado.relevo_ana_voto v where v.fecha = p_fecha and v.estacion = r.estacion "
                          "and v.rio = r.rio and v.hora = r.hora and v.red = v_red) as como_su_red",
                          # cada origen suma a lo más una hora nueva por estación en cada hora de reloj, y su red, tres
                          "exists (select 1 from privado.relevo_ana_voto v where v.fecha = p_fecha "
                          "and v.estacion = r.estacion and v.rio = r.rio and v.red = v_red and v.origen = v_origen "
                          "and v.hora <> r.hora and v.recibido >= date_trunc('hour', now())) as origen_con_otra",
                          "(select count(*) from (select 1 from privado.relevo_ana_voto v where v.fecha = p_fecha "
                          "and v.estacion = r.estacion and v.rio = r.rio and v.red = v_red and v.hora <> r.hora "
                          "group by v.hora having min(v.recibido) >= date_trunc('hour', now())) h) as horas_de_la_red",
                          "c.calza and c.propia as refresca",
                          # nunca null (una fila que no es voto ni visto se perdería): sin voto de su red a esa
                          # hora, la regla de las horas nuevas
                          "c.calza and not c.propia and coalesce(c.como_su_red, not c.origen_con_otra "
                          "and c.horas_de_la_red < 3) as vota",
                          # otros umbrales: una marca por hora, fecha, estación y red, a lo más 2 por hora, fecha y
                          # estación (el worker solo necesita saber si son dos redes o más); no se guardan como voto
                          "insert into privado.relevo_ana_umbral (hora, fecha, estacion, rio, red) "
                          "select date_trunc('hour', now()), p_fecha, d.estacion, d.rio, v_red from decididas d "
                          "where d.legible and d.paso and not d.mismo_umbral and (select count(*) from "
                          "privado.relevo_ana_umbral m where m.hora = date_trunc('hour', now()) and m.fecha = p_fecha "
                          "and m.estacion = d.estacion and m.rio = d.rio) < 2 "
                          "on conflict (hora, fecha, estacion, rio, red) do nothing",
                          # lo que no es voto ni ya estaba votado, con su hora ya pasada, queda como visto
                          "filter (where d.paso and not d.refresca and not d.vota)",
                          # las filas de estaciones conocidas que no se pueden leer (ilegibles, lejos o de una hora que
                          # no llega): una marca, sin contar cuántas; otros umbrales, otro valor o una hora de más, no
                          "count(*) filter (where not (d.legible and d.paso))",
                          "if v_ilegibles > 0 then perform privado.relevo_ana_rechazar('fila');"):
            self.assertIn(fragmento, self.rpc)
        _, cerca = _funcion(self.texto, "privado.relevo_ana_cerca")
        self.assertIn("pg_catalog.abs(lat - lat_estacion) < 0.01 and pg_catalog.abs(lon - lon_estacion) < 0.01", cerca)
        self.assertIn("2 * 6371008.8 * pg_catalog.asin(", cerca)
        self.assertIn("<= 500 else false end", cerca)
        # una hora que ya pasó, sin holgura
        _, ya_paso = _funcion(self.texto, "privado.relevo_ana_ya_paso")
        self.assertIn(f"case when p_hora ~ {HORA} then p_fecha + pg_catalog.make_time(pg_catalog.substr(p_hora, 1, 2)"
                      "::int, pg_catalog.substr(p_hora, 4, 2)::int, 0) <= p_ahora else false end", ya_paso)
        self.assertNotIn("interval", ya_paso)
        # la misma forma HH:MM en la RPC, en ya_paso y en el CHECK de los votos
        self.assertEqual(self.texto.count(HORA), 3)
        hora = re.compile(HORA.strip("'^$"))
        self.assertTrue(all(hora.fullmatch(h) for h in ("00:00", "08:00", "19:59", "23:59")))
        self.assertFalse(any(hora.fullmatch(h) for h in ("24:00", "7:00", "12:60", "08:00:00", "8 am", "")))

    def test_un_voto_solo_lleva_lo_que_usa_el_worker(self):
        # de un voto: el valor como número, la tendencia de ANA, su hora, origen, red y cuándo; los nombres,
        # el departamento, la provincia, la unidad, los umbrales y las coordenadas son los de ana_estacion
        [voto] = [s for s in _sentencias(self.texto) if s.startswith("create table if not exists privado.relevo_ana_voto ")]
        columnas = re.findall(r"[(,] (\w+) (?:date|text|int|double precision|timestamptz)\b", voto)
        self.assertEqual(columnas, ["fecha", "estacion", "rio", "hora", "origen", "red", "valor", "tendencia",
                                    "recibido", "visto"])
        self.assertIn("tendencia text check (tendencia in ('', '', ''))", voto)
        self.assertIn("tendencia text check (tendencia in ('Ascendente', 'Descendente', 'Estable'))", self.sql)
        self.assertIn("privado.relevo_ana_num(u.valor) as valor, privado.relevo_ana_tendencia(u.tendencia) as tendencia",
                      self.rpc)
        self.assertIn("jsonb_build_object('estacion', d.estacion, 'rio', d.rio, 'hora', d.hora, "
                      "'valor', d.valor, 'tendencia', d.tendencia)) filter (where d.vota)", self.rpc)
        # de lo visto, solo la hora más nueva y cuándo: ni el valor ni la tendencia
        [vista] = [s for s in _sentencias(self.texto) if s.startswith("create table if not exists privado.relevo_ana_vista ")]
        self.assertEqual(re.findall(r"[(,] (\w+) (?:date|text|int|double precision|timestamptz)\b", vista),
                         ["fecha", "estacion", "rio", "red", "origen", "hora", "visto"])
        self.assertIn("select p_fecha, x.estacion, x.rio, x.hora, v_origen, v_red, x.valor, x.tendencia "
                      "from jsonb_to_recordset(v_validas)", self.rpc)
        # de una fila solo se leen las claves que se comparan o se guardan: ningún texto libre
        self.assertEqual(sorted(set(re.findall(r"f\.fila ->> '(\w+)'", self.rpc))),
                         ["ESTACION", "HORA", "LATITUD", "LONGITUD", "RIO", "TENDENCIA", "UALERTA", "UEMERGENCIA",
                          "VALOR"])
        _, tendencia = _funcion(self.texto, "privado.relevo_ana_tendencia")
        self.assertIn("case pg_catalog.lower(privado.relevo_ana_texto(texto)) when 'ascendente' then 'Ascendente' "
                      "when 'descendente' then 'Descendente' when 'estable' then 'Estable' end", tendencia)
        # la versión de la app, hasta 20 caracteres
        self.assertIn("left(privado.relevo_ana_texto(p_version), 20)", self.rpc)
        self.assertIn("check (char_length(version) <= 20)", self.sql)

    def test_numeros_como_ana_num(self):
        # las marcas de "sin dato" son las de ana._num, en el mismo orden
        [marcas_py] = re.findall(r"s\.lower\(\) in \(([^)]*)\)", inspect.getsource(ana._num))
        _, legible = _funcion(self.texto, "privado.relevo_ana_legible")
        [marcas_sql] = re.findall(r"pg_catalog\.lower\(privado\.relevo_ana_texto\(texto\)\) in \(([^)]*)\)", legible)
        self.assertEqual(re.findall(r"'([^']*)'", marcas_sql), re.findall(r'"([^"]*)"', marcas_py))
        # la forma de número: lo que la RPC acepta, float() (ana._num) lo lee y es finito
        _, num = _funcion(self.texto, "privado.relevo_ana_num")
        [patron] = re.findall(r"~ '\^([^']*)\$'", num)
        [largo] = re.findall(r"char_length\(privado\.relevo_ana_texto\(texto\)\) <= (\d+)", num)
        forma = re.compile(patron)

        def acepta(s):
            return len(s) <= int(largo) and forma.fullmatch(s) is not None

        for s in ("600.00", "-3.652913", "17000.00", "8e2", ".5", "+1.", "1E-05", "0", "-0", "9" * 40, "1e99",
                  "." + "1" * 35 + "e-99"):
            self.assertTrue(acepta(s), s)
            self.assertEqual(ana._num(s), float(s))
            self.assertTrue(math.isfinite(float(s)), s)
        # Python lee estos, pero no como un número simple: la RPC los descarta (y "s.d." es una marca, no un número)
        for s in ("1_000", "nan", "NaN", "inf", "-Infinity", "1e999", "\u0661\u0662\u0664", "\u2003600", "0x10",
                  "1e100", "9" * 41):
            self.assertFalse(acepta(s), s)
        for s in ("1_000", "nan", "inf", "1e999", "\u0661\u0662\u0664", "\u2003600"):
            self.assertIsNotNone(ana._num(s), s)
        for s in ("", ".", "e5", "1e", "+", "--1", "1.2.3", "600 m", "s.d.", " 1"):
            self.assertFalse(acepta(s), s)
        # todas las cadenas de hasta 4 caracteres con cifras, signos, punto y exponente: si la RPC la acepta,
        # float() la lee y da un número finito
        for n in range(1, 5):
            for t in itertools.product("09.+-eE", repeat=n):
                s = "".join(t)
                if acepta(s):
                    self.assertTrue(math.isfinite(float(s)), s)

    def test_espacios_como_str_strip(self):
        # lo que relevo_ana_texto quita de los bordes, str.strip (ana.py, guardar.py) también lo quita
        _, texto = _funcion(self.texto, "privado.relevo_ana_texto")
        [quita] = re.findall(r"pg_catalog\.btrim\(texto, E'([^']*)'\)", texto)
        caracteres = codecs.decode(quita, "unicode_escape")
        self.assertEqual(set(caracteres), {" ", "\t", "\n", "\r", "\f", "\v", "\u00a0"})
        self.assertTrue(all(c.isspace() for c in caracteres))
        self.assertIn("nullif(pg_catalog.btrim(", texto)

    def test_cuenta_con_triggers(self):
        for tabla, nombre, evento in itertools.product(("voto", "vista", "envio"), ("nuevos", "borrados", "vaciado"),
                                                       ("insert", "delete", "truncate")):
            if ("nuevos", "borrados", "vaciado").index(nombre) == ("insert", "delete", "truncate").index(evento):
                self.assertIn(f"create or replace trigger relevo_ana_{tabla}_contar_{nombre} after {evento} "
                              f"on privado.relevo_ana_{tabla}", self.sql)
        self.assertIn("referencing new table as nuevos for each statement", self.sql)
        self.assertIn("referencing old table as borrados for each statement", self.sql)
        # volver a correr la migración no pisa la cuenta
        self.assertIn("where not exists (select 1 from privado.relevo_ana_cuenta) on conflict (id) do nothing;",
                      self.sql)
        # los bytes, con la misma cuenta al sembrar, al guardar y al borrar (no pg_column_size de la fila, que
        # cambia según el plan), con todas las columnas de largo variable del voto
        _, contar = _funcion(self.texto, "privado.relevo_ana_contar")
        self.assertIn(f"coalesce(sum({PESO.format(x='v')}), 0) + (select coalesce(sum({PESO_VISTA.format(x='s')}), 0) "
                      "from privado.relevo_ana_vista s), (select count(*) from privado.relevo_ana_envio) "
                      "from privado.relevo_ana_voto v", self.sql)
        # los de votos y los de vistos, cada uno con su cuenta
        for peso in (PESO, PESO_VISTA):
            self.assertIn(f"bytes = bytes + (select coalesce(sum({peso.format(x='n')}), 0) from nuevos n)", contar)
            self.assertIn(f"bytes = greatest(bytes - (select coalesce(sum({peso.format(x='b')}), 0) from borrados b), 0)",
                          contar)
        for tabla, peso in (("voto", PESO), ("vista", PESO_VISTA)):
            [definicion] = [s for s in _sentencias(self.texto) if s.startswith(f"create table if not exists privado.relevo_ana_{tabla} ")]
            variables = re.findall(r"[(,] (\w+) (?:text|bytea)\b", definicion)
            self.assertNotIn("bytea", definicion)
            self.assertEqual(sorted(variables), sorted(re.findall(r"octet_length\(v\.(\w+)\)", peso.format(x="v"))))
        self.assertNotRegex(contar, r"pg_column_size")
        self.assertIn("set votos = votos + (select count(*) from nuevos)", contar)
        self.assertIn("set votos = greatest(votos - (select count(*) from borrados), 0)", contar)
        # vaciar una de las dos tablas de bytes deja los de la otra
        self.assertIn(f"set votos = 0, bytes = (select coalesce(sum({PESO_VISTA.format(x='s')}), 0) "
                      "from privado.relevo_ana_vista s)", contar)
        self.assertIn(f"set bytes = (select coalesce(sum({PESO.format(x='v')}), 0) from privado.relevo_ana_voto v)",
                      contar)
        self.assertIn("elsif tg_relid = 'privado.relevo_ana_vista'::regclass then", contar)
        self.assertIn("set envios = envios + (select count(*) from nuevos)", contar)
        self.assertIn("set envios = greatest(envios - (select count(*) from borrados), 0)", contar)
        self.assertIn("set envios = 0", contar)
        self.assertIn("if tg_relid = 'privado.relevo_ana_envio'::regclass then", contar)
        # los techos leen la cuenta: la RPC nunca cuenta los votos ni los envíos guardados (de los votos solo
        # busca, por la clave, los de la misma estación y red)
        self.assertIn("select c.bytes into v_bytes from privado.relevo_ana_cuenta c where c.id = 1;", self.rpc)
        self.assertIn("select c.envios into v_envios from privado.relevo_ana_cuenta c where c.id = 1;", self.rpc)
        self.assertNotRegex(self.rpc, r"count\(\*\) from privado\.relevo_ana_voto\b")
        self.assertEqual(re.findall(r"from privado\.relevo_ana_voto v where (v\.fecha = p_fecha and v\.estacion = "
                                    r"r\.estacion and v\.rio = r\.rio)", self.rpc), ["v.fecha = p_fecha and v.estacion = "
                                                                                     "r.estacion and v.rio = r.rio"] * 4)
        self.assertEqual(relevo_comunidad.SQL_CUENTA,
                         "select votos, bytes, envios from privado.relevo_ana_cuenta where id = 1")

    def test_la_prueba_corre_las_sentencias_del_worker(self):
        # cada bloque "-- sql: módulo.NOMBRE" es la sentencia del código con %s → $n, y la prueba la ejecuta
        bloques = re.findall(r"^-- sql: (\w+)\.(SQL_\w+)\nprepare (\w+) as (.*?);\n", self.prueba, re.M | re.S)
        modulos = {"relevo_comunidad": relevo_comunidad, "guardar": guardar}
        vistos = set()
        for modulo, constante, nombre, sql in bloques:
            with self.subTest(constante):
                esperado = _con_numeros(getattr(modulos[modulo], constante))
                self.assertEqual(re.sub(r"\s+", " ", sql).strip(), re.sub(r"\s+", " ", esperado).strip())
                self.assertRegex(self.prueba, rf"\bexecute {nombre}\b")
                vistos.add(f"{modulo}.{constante}")
        # todas las del relevo comunitario (las suyas, no las que importa de guardar) y las de guardar que
        # dependen de la migración o que usa el relevo
        propias = re.findall(r"^(SQL_\w+) = ", inspect.getsource(relevo_comunidad), re.M)
        self.assertEqual(len(propias), 22)
        self.assertEqual(vistos, {f"relevo_comunidad.{c}" for c in propias}
                         | {"guardar.SQL_CAUDAL_COMUNIDAD", "guardar.SQL_CAUDAL", "guardar.SQL_HAY_ORIGEN",
                            "guardar.SQL_BORRAR_ALERTAS_COMUNIDAD", "guardar.SQL_FECHA_ULTIMA_LECTURA"})
        self.assertEqual(len(bloques), len(vistos))

    def test_schema_igual_a_la_migracion(self):
        # las mismas sentencias en el mismo orden (sin el plazo de espera, el esquema privado, que ya existe, ni
        # la columna origen y la vista caudal_actual, que en schema.sql están en la sección A) y los mismos
        # cuerpos de función
        def comparable(sql):
            sql = re.sub(r"\bif not exists |\bor replace ", "", sql)
            return [s for s in _sentencias(sql)
                    if not re.match(r"set local |create schema |revoke all on schema |alter table public\.lectura_caudal |"
                                    r"create view public\.caudal_actual ", s)]

        self.assertEqual(comparable(self.texto), comparable(self.schema_texto))
        self.assertEqual(_cuerpos(self.texto), _cuerpos(self.schema_texto))
        self.assertEqual(len(_cuerpos(self.texto)), len(FUNCIONES))
        self.assertIn("--   L) relevo comunitario de ANA", self.schema_completo)
        self.assertRegex(self.schema_completo, r"\n--   20261222220000 relevo_ana_comunidad +\(pendiente de aplicar\) +"
                                               r"privado\.relevo_ana_voto, relevo_ana_vista, ")
        lista = re.findall(r"\n--   (\d{14}) \w+", self.schema_completo)
        self.assertEqual(lista, sorted(lista))
        self.assertIn("20261222220000", lista)
        # lo que dice la cabecera de la sección, como la migración
        cabecera = _plano(self.schema_texto[:self.schema_texto.index("create table privado.relevo_sal")].replace("--", ""))
        for dato in ("sin holgura", "HMAC-SHA256", "los 8 y los 16 primeros bits", "6 envíos por hora por origen y 60 por red",
                     "2 000 votos nuevos por hora por red y 40 000 entre todos (salvo los primeros 500 de cada red)",
                     "32 MiB", "dos redes", "privado.relevo_ana_vista"):
            self.assertIn(dato, cabecera)
