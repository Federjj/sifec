-- Aviso de corto plazo ante posible activación de quebradas de SENAMHI (huaicos): la capa WFS
-- g_acti_quebrada:view_av_activ_qdra de la GeoServer de IDESEP. Sale una vez al día (su número es
-- el día del año) y rige desde las 13:00 de Lima de su fecha hasta las 13:00 del día siguiente;
-- SENAMHI cambia la capa entre las ~11:15 y las ~13:50. La llena la tarea 'quebradas' del worker
-- (backend/ingesta/quebradas.py, cada 30 min) con backend/connectors/senamhi_quebradas.py.
--
--   aviso_quebrada_dia    una fila por aviso (fecha): 'con_zonas' o 'sin_zonas' (la capa siguió vacía
--                         desde las 15:00 de ese día con el aviso de lluvia de 24 h ya publicado; el de
--                         24 h sale antes que el de quebradas, así que antes de esa hora un día sin
--                         zonas queda sin fila). Si no hay fila para el aviso que rige, no se pudo leer
--                         o todavía no sale: nunca es calma. descartados: polígonos de SENAMHI sin
--                         geometría usable, que no se guardaron. visto_desde y visto_hasta: la
--                         primera y la última corrida que lo vieron así.
--   aviso_quebrada        las zonas por distrito: una fila por (fecha, nivel, departamento,
--                         provincia, distrito) con los polígonos de SENAMHI unidos, sin partes de
--                         menos de 1 ha (salvo la mayor de cada distrito: ninguno se pierde) y
--                         simplificados a 0,001 grados (~110 m); km2 es de antes de simplificar.
--   aviso_quebrada_nivel  las zonas por nivel para el mapa: unión de los distritos (antes de
--                         simplificarlos, sin las rendijas que dejan los bordes simplificados por
--                         separado) simplificada a 0,002 grados (~220 m). Se calcula al guardar: la
--                         unión del día más cargado (01-12-2026: 14 945 polígonos, 1574 distritos)
--                         tarda ~5 s y no cabe en cada lectura del mapa.
--   aviso_quebrada_mapa   (vista) el aviso que rige ahora, una fila por nivel con su GeoJSON: lo que
--                         dibujan la web y la app.
--   quebrada_en(lon, lat) (función) el nivel más alto a 1 km o menos de un punto en el aviso que
--                         rige y el estado de ese aviso: 'con_zonas', 'sin_zonas', 'pendiente' o
--                         'sin_lectura'.
--
-- Este aviso no sube el semáforo de ningún departamento (alerta, titular_zona y push no lo leen).
-- Niveles: 2 amarillo, 3 naranja, 4 rojo (el 1 no viene). No se guardan los textos de SENAMHI (el
-- de nivel 3 de la capa está mal) ni el nombre de quien elaboró el aviso: los textos de cada nivel
-- son de la web y la app. Se purga lo de más de 60 días.
--
-- Fuente: SENAMHI. Sus términos exigen mostrar la leyenda literal "Información recopilada y
-- trabajada por el Servicio Nacional de Meteorología e Hidrología del Perú. El uso que se le
-- da a esta información es de mi (nuestra) entera responsabilidad" (también viene en el
-- latido 'quebradas', campo atribucion).
--
-- Idempotente: se puede volver a correr.

create table if not exists public.aviso_quebrada_dia (
  fecha        date primary key,                 -- 'fecha' de la capa: el día en que sale el aviso
  estado       text not null check (estado in ('con_zonas', 'sin_zonas')),
  poligonos    integer not null check (poligonos >= 0),   -- polígonos de SENAMHI (totalFeatures)
  descartados  integer not null default 0,       -- de esos, los que no se guardaron (sin geometría usable)
  distritos    integer not null check (distritos >= 0),   -- filas de aviso_quebrada de esa fecha
  nivel_max    smallint check (nivel_max between 2 and 4),
  km2          real not null check (km2 >= 0),            -- suma de las zonas por distrito
  inicio       timestamptz generated always as ((fecha + time '13:00') at time zone 'America/Lima') stored,
  fin          timestamptz generated always as ((fecha + 1 + time '13:00') at time zone 'America/Lima') stored,
  visto_desde  timestamptz not null,             -- primera corrida que lo vio así (estado y polígonos)
  visto_hasta  timestamptz not null,             -- última corrida que lo confirmó
  check (visto_hasta >= visto_desde),
  check ((estado = 'sin_zonas') = (poligonos = 0)),
  check (descartados between 0 and poligonos),
  check (estado = 'con_zonas' or (distritos = 0 and nivel_max is null and km2 = 0))
);

create table if not exists public.aviso_quebrada (
  fecha         date not null,
  nivel         smallint not null check (nivel between 2 and 4),
  departamento  text not null,                   -- canónico ('Áncash', 'San Martín'); '' si no vino
  provincia     text not null,                   -- de SENAMHI, legible y sin tildes: 'Huarochiri'
  distrito      text not null,                   -- 'Santa Cruz de Toled' (SENAMHI lo trae cortado)
  km2           real not null check (km2 >= 0),
  geom          geometry(MultiPolygon, 4326) not null,
  ts_captura    timestamptz not null default now(),
  primary key (fecha, nivel, departamento, provincia, distrito)
);
create index if not exists aviso_quebrada_geom_idx on public.aviso_quebrada using gist (geom);

create table if not exists public.aviso_quebrada_nivel (
  fecha      date not null,
  nivel      smallint not null check (nivel between 2 and 4),
  distritos  integer not null check (distritos > 0),
  km2        real not null check (km2 >= 0),       -- de la unión, antes de simplificar
  geom       geometry(MultiPolygon, 4326) not null,
  ts_captura timestamptz not null default now(),
  primary key (fecha, nivel)
);

comment on table public.aviso_quebrada_dia is
  'Aviso de corto plazo ante posible activación de quebradas de SENAMHI, uno por fecha: con_zonas o sin_zonas. '
  'Rige de las 13:00 de Lima de fecha a las 13:00 del día siguiente (inicio, fin). Sin fila = no se pudo leer '
  'o todavía no sale (quebrada_en lo distingue). Lo escribe la tarea quebradas del worker. Fuente: SENAMHI '
  '(leyenda en latido.resumen->atribucion).';
comment on table public.aviso_quebrada is
  'Zonas del aviso de activación de quebradas de SENAMHI por distrito y nivel (2 amarillo, 3 naranja, 4 rojo): '
  'polígonos unidos, sin partes de menos de 1 ha salvo la mayor de cada distrito, simplificados a 0,001 grados; '
  'km2 de antes de simplificar. No sube el semáforo.';
comment on table public.aviso_quebrada_nivel is
  'Zonas del aviso de activación de quebradas de SENAMHI por nivel, simplificadas a 0,002 grados para el mapa '
  '(aviso_quebrada_mapa).';

-- Solo lectura para el Data API; escribe solo el worker (rol postgres, dueño de las tablas).
alter table public.aviso_quebrada_dia enable row level security;
alter table public.aviso_quebrada enable row level security;
alter table public.aviso_quebrada_nivel enable row level security;
revoke all on public.aviso_quebrada_dia, public.aviso_quebrada, public.aviso_quebrada_nivel from anon, authenticated;
grant select on public.aviso_quebrada_dia, public.aviso_quebrada, public.aviso_quebrada_nivel to anon, authenticated;
drop policy if exists "lectura publica aviso quebrada dia" on public.aviso_quebrada_dia;
create policy "lectura publica aviso quebrada dia" on public.aviso_quebrada_dia for select using (true);
drop policy if exists "lectura publica aviso quebrada" on public.aviso_quebrada;
create policy "lectura publica aviso quebrada" on public.aviso_quebrada for select using (true);
drop policy if exists "lectura publica aviso quebrada nivel" on public.aviso_quebrada_nivel;
create policy "lectura publica aviso quebrada nivel" on public.aviso_quebrada_nivel for select using (true);

-- El aviso que rige ahora, una fila por nivel. numero es el día del año (el número del aviso).
-- Vacía cuando el aviso que rige no marcó zonas, cuando no se pudo leer y cuando el de ayer ya
-- venció sin que salga el de hoy: un aviso vencido nunca se muestra. leido_en: la última corrida que
-- lo confirmó. security_invoker: respeta el RLS de las tablas.
create or replace view public.aviso_quebrada_mapa with (security_invoker = true) as
select n.fecha, extract(doy from n.fecha)::integer as numero, n.nivel,
       case n.nivel when 2 then 'amarillo' when 3 then 'naranja' when 4 then 'rojo' end as color,
       d.inicio, d.fin, n.distritos, n.km2, d.visto_hasta as leido_en,
       st_asgeojson(n.geom, 4)::json as geojson
from public.aviso_quebrada_nivel n
join public.aviso_quebrada_dia d on d.fecha = n.fecha
where d.inicio <= now() and now() < d.fin
order by n.nivel;

revoke all on public.aviso_quebrada_mapa from anon, authenticated;
grant select on public.aviso_quebrada_mapa to anon, authenticated;
comment on view public.aviso_quebrada_mapa is
  'El aviso de activación de quebradas de SENAMHI que rige ahora: una fila por nivel (2 amarillo, 3 naranja, '
  '4 rojo) con su GeoJSON simplificado a 0,002 grados. Vacía si no marcó zonas, si no se pudo leer o si venció. '
  'Para saber cuál de las tres: quebrada_en(). Mostrar la leyenda de SENAMHI.';

-- El aviso que rige ahora en un punto (lon, lat en grados WGS 84). Siempre una fila:
--   estado       'con_zonas': SENAMHI marcó zonas (y, si nivel no es null, una está a 1 km o menos);
--                'sin_zonas': SENAMHI no marcó ninguna;
--                'pendiente': el aviso que rige todavía no sale. SENAMHI cambia la capa hasta las
--                ~13:50 y un día sin zonas se da por 'sin_zonas' recién desde las 15:00: de las
--                13:00 a las 15:30, sin fila del aviso que rige y con la última corrida de la tarea
--                sin fallas y de hace 90 min o menos (latido 'quebradas');
--                'sin_lectura': no se pudo leer el aviso que rige. También cuando la última lectura
--                que lo confirmó tiene más de 90 min (tres corridas perdidas) y el punto no está
--                en ninguna zona: decir "no marcó tu zona" con un dato viejo sería afirmar calma.
--   nivel, color, distancia_m, departamento, provincia, distrito: la zona de nivel más alto a 1 km
--                o menos y, entre las de ese nivel, la más cercana; null si no hay. distancia_m es 0
--                dentro de la zona o a 225 m o menos de ella: el borde guardado está simplificado a
--                0,001 grados (~111 m) y, como al simplificar también se quita el vértice de inicio
--                de cada anillo, se corre hasta el doble del de SENAMHI (medido: hasta ~200 m).
--   fecha, numero, inicio, fin: los del aviso que rige (aunque no se haya podido leer).
--   leido_en     la última corrida que lo confirmó; null si no se pudo leer.
-- Sin punto (quebrada_en() o con null) devuelve solo el estado del aviso que rige.
create or replace function public.quebrada_en(lon double precision default null, lat double precision default null)
returns table (
  estado text, nivel smallint, color text, distancia_m integer,
  departamento text, provincia text, distrito text,
  fecha date, numero integer, inicio timestamptz, fin timestamptz, leido_en timestamptz
)
language sql stable set search_path = '' as $$
  with vigente as (
    -- el de hoy desde las 13:00 de Lima; antes, el de ayer
    select ((now() at time zone 'America/Lima') - interval '13 hours')::date as fecha
  ), dia as (
    select d.estado, d.visto_hasta, d.visto_hasta >= now() - interval '90 minutes' as al_dia
    from public.aviso_quebrada_dia d
    join vigente v on d.fecha = v.fecha
  ), corrida as (
    -- la última corrida de la tarea leyó la capa sin fallas hace 90 min o menos
    select l.ts >= now() - interval '90 minutes' and l.resumen -> 'fallas' = '[]' as al_dia
    from public.latido l
    where l.servicio = 'quebradas'
  ), punto as (
    select public.st_setsrid(public.st_makepoint(lon, lat), 4326) as g
    where lon between -180 and 180 and lat between -90 and 90
  ), cerca as (
    select q.nivel, q.departamento, q.provincia, q.distrito,
           public.st_distance(q.geom::public.geography, p.g::public.geography) as m
    from public.aviso_quebrada q
    join vigente v on q.fecha = v.fecha
    cross join punto p
    -- 0,01 grados es más de 1 km en todo el Perú (1,05 km de longitud a 18° S)
    where q.geom operator(public.&&) public.st_expand(p.g, 0.01)
      and public.st_dwithin(q.geom::public.geography, p.g::public.geography, 1000)
    order by q.nivel desc, m
    limit 1
  )
  select case when c.nivel is not null then 'con_zonas'
              when d.al_dia then d.estado
              -- hasta las 15:30: la primera corrida desde las 15:00 lo da por 'sin_zonas' o falla ('atrasado')
              when d.estado is null and r.al_dia
                   and now() < (v.fecha + time '15:30') at time zone 'America/Lima' then 'pendiente'
              else 'sin_lectura' end,
         c.nivel,
         case c.nivel when 2 then 'amarillo' when 3 then 'naranja' when 4 then 'rojo' end,
         case when c.m <= 225 then 0 else round(c.m)::integer end,
         nullif(c.departamento, ''), nullif(c.provincia, ''), nullif(c.distrito, ''),
         v.fecha, extract(doy from v.fecha)::integer,
         (v.fecha + time '13:00') at time zone 'America/Lima',
         (v.fecha + 1 + time '13:00') at time zone 'America/Lima',
         d.visto_hasta
  from vigente v
  left join dia d on true
  left join corrida r on true
  left join cerca c on true
$$;

revoke all on function public.quebrada_en(double precision, double precision) from public, anon, authenticated;
grant execute on function public.quebrada_en(double precision, double precision) to anon, authenticated;
comment on function public.quebrada_en(double precision, double precision) is
  'Aviso de activación de quebradas de SENAMHI que rige ahora en un punto (lon, lat): nivel más alto a 1 km o '
  'menos, distancia (0 dentro o a 225 m o menos) y distrito; estado con_zonas, sin_zonas, pendiente (todavía no '
  'sale: de 13:00 a 15:30, con la tarea al día) o sin_lectura (no se pudo leer, o la lectura tiene más de 90 min '
  'y el punto no está en una zona). Sin punto, solo el estado.';
