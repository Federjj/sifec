-- Red hidrométrica de SENAMHI (API del Observatorio, "Monitoreo hidrológico"): respaldo de los
-- caudales de ANA. Desde el 02-12-2026 snirh.ana.gob.pe no le responde al worker en Railway
-- (us-east) y, como caudal_actual solo mira ayer y hoy, todas las ciudades quedaron "Sin medición".
-- La llena la tarea 'hidrometria' del worker (backend/ingesta/hidrometria.py, cada hora) con
-- backend/connectors/senamhi_hidrometria.py.
--
--   hidro_senamhi_estacion  catálogo: una fila por estación de la lista de monitoreo (~144). El río,
--                           la cuenca y el departamento salen del reporte diario (76 estaciones); para
--                           las demás, el río sale del detalle de la estación (se pide una vez y queda
--                           guardado: una corrida sin el dato no borra lo que ya se sabía) y el
--                           departamento, de la tabla estacion (mismo código o la más cercana a menos
--                           de 11 km).
--   hidro_senamhi_lectura   una fila por estación y hora de lectura (lastDate de la lista): su nivel
--                           de alerta y, si el reporte de ese día trae el valor y se puede fechar, el
--                           valor con su unidad, umbral rojo, tendencia y anomalía. Un null nunca pisa
--                           un valor guardado. Se purgan las de más de 30 días.
--   hidro_senamhi_actual    (vista) por estación, su última lectura de las últimas 48 h (el nivel de
--                           alerta) con el valor más nuevo de hasta 6 h antes, y su catálogo: lo que
--                           leen la web y la app.
--
-- Solo agrega objetos nuevos: no toca lectura_caudal ni caudal_actual (ANA).
--
-- Fuente: SENAMHI. Sus términos exigen mostrar la leyenda literal "Información recopilada y
-- trabajada por el Servicio Nacional de Meteorología e Hidrología del Perú. El uso que se le
-- da a esta información es de mi (nuestra) entera responsabilidad" (también viene en el
-- latido 'hidrometria', campo atribucion).

create table public.hidro_senamhi_estacion (
  codigo         text primary key check (codigo ~ '^[0-9A-Z]{4,12}$'),
                                                -- '105136' (convencional), '47E01126' (automática)
  nombre         text not null,                 -- como viene: 'SAUZAL', 'PTE. INT. MACARA'
  rio            text,                          -- al estilo de lectura_caudal.rio (ANA): 'Tumbes',
                                                -- 'Chancay Lambayeque', 'Chancay Huaral', 'Marañón',
                                                -- 'Titicaca' (el lago); null = aún no se sabe
  rio_crudo      text,                          -- waterBody literal: 'RÍO CHANCAY-HUARAL'
  cuenca         text,                          -- basin literal: 'Cuenca Tumbes' (solo las del reporte)
  departamento   text,                          -- canónico ('San Martín'): el del reporte o, si no está
                                                -- en él, el de la tabla estacion (mismo código o la
                                                -- más cercana a menos de 11 km); null si no hay
  zona           text,                          -- Dirección Zonal de SENAMHI ('01' a '13')
  sector         text,                          -- 'NORTE' | 'CENTRO' | 'SUR'
  variable       text check (variable in ('LEVEL', 'FLOW', 'BOTH')),
                                                -- lo que mide según la lista; manda la unidad de
                                                -- cada lectura (hay LEVEL que reportan m3/s)
  lat            double precision check (lat between -18.5 and 0.1),
  lon            double precision check (lon between -81.5 and -68.5),
  detalle_en     timestamptz,                   -- cuándo se pidió su detalle (null: nunca hizo falta)
  actualizado_en timestamptz not null default now(),   -- última corrida que la trajo en la lista
  check ((lat is null) = (lon is null))
);

create table public.hidro_senamhi_lectura (
  codigo       text not null references public.hidro_senamhi_estacion(codigo) on delete cascade,
  fecha_hora   timestamptz not null,            -- lastDate de la lista (hora de Perú): hora de la lectura
  valor        double precision,                -- null: el reporte no lo trae, falló o no se pudo fechar
  unidad       text check (unidad in ('m3/s', 'm', 'm.s.n.m')),
                                                -- m3/s caudal; m nivel en la regla; m.s.n.m nivel
                                                -- del lago Titicaca
  umbral_rojo  double precision,                -- umbral rojo de SENAMHI, en la unidad del valor
  tendencia    text check (tendencia in ('ascenso', 'ligero_ascenso', 'estable', 'ligero_descenso', 'descenso')),
                                                -- frente al día anterior
  anomalia_pct double precision,                -- % frente a la normal histórica (solo caudales)
  nivel_alerta text check (nivel_alerta in ('normal', 'amarillo', 'naranja', 'rojo')),
                                                -- alertLevel de la lista (NORMAL, YELLOW, ORANGE, RED)
  ts_captura   timestamptz not null default now(),   -- última vez que la tarea cambió la fila
  primary key (codigo, fecha_hora),
  check (valor is null or unidad is not null),
  check (unidad is distinct from 'm3/s' or valor is null or valor >= 0)
);
create index hidro_senamhi_lectura_fecha_idx on public.hidro_senamhi_lectura (fecha_hora);   -- vista y purga

comment on table public.hidro_senamhi_estacion is
  'Catálogo de la red hidrométrica de SENAMHI (lista de monitoreo del Observatorio). Lo escribe la tarea '
  'hidrometria del worker; rio sigue el estilo de lectura_caudal.rio (ANA) y rio_crudo es el nombre literal.';
comment on table public.hidro_senamhi_lectura is
  'Lecturas de la red hidrométrica de SENAMHI, una por estación y hora (lastDate). Respaldo de los caudales de '
  'ANA. Fuente: SENAMHI (leyenda literal en latido.resumen->atribucion del servicio hidrometria).';

-- Solo lectura para el Data API; escribe solo el worker (rol postgres, dueño de las tablas).
alter table public.hidro_senamhi_estacion enable row level security;
alter table public.hidro_senamhi_lectura enable row level security;
revoke all on public.hidro_senamhi_estacion, public.hidro_senamhi_lectura from anon, authenticated;
grant select on public.hidro_senamhi_estacion, public.hidro_senamhi_lectura to anon, authenticated;
create policy "lectura publica hidro senamhi estacion" on public.hidro_senamhi_estacion for select using (true);
create policy "lectura publica hidro senamhi lectura" on public.hidro_senamhi_lectura for select using (true);

-- Lo que se muestra, por estación con alguna lectura de las últimas 48 h:
--   - nivel_alerta: el de su última lectura (el estado de ahora según SENAMHI);
--   - valor, unidad, umbral_rojo, tendencia y anomalia_pct: los de su lectura con valor más nueva,
--     si es de hasta 6 h antes que la última. Una corrida con el reporte caído (o un valor que no se
--     pudo fechar) deja la lectura nueva solo con el nivel: sin esto la web se quedaría una hora sin
--     el valor de la hora anterior, que sí está guardado. Más de 6 h: el valor ya no se muestra;
--   - fecha_hora: la hora de la lectura cuyo valor se muestra o, si valor es null, la de la última
--     lectura (la del nivel de alerta).
-- 48 h y no 24: las estaciones convencionales se leen una vez al día (06:00 o 07:00) y a veces la
-- lectura del día llega tarde o no llega; con 48 h siguen visibles hasta la siguiente (como
-- caudal_actual, que mira ayer y hoy), y una estación caída hace días deja de mostrarse. valor null =
-- solo hay nivel de alerta (la estación no está en el reporte diario, o hace más de 6 h que no se
-- puede fechar su valor): la web debe mostrar fecha_hora junto al valor.
-- security_invoker: respeta el RLS de las tablas.
create view public.hidro_senamhi_actual with (security_invoker = true) as
with ultima as (
  select distinct on (codigo) codigo, fecha_hora, nivel_alerta
  from public.hidro_senamhi_lectura
  where fecha_hora >= now() - interval '48 hours'
  order by codigo, fecha_hora desc
), con_valor as (
  select distinct on (codigo) codigo, fecha_hora, valor, unidad, umbral_rojo, tendencia, anomalia_pct
  from public.hidro_senamhi_lectura
  where valor is not null and fecha_hora >= now() - interval '48 hours'
  order by codigo, fecha_hora desc
)
select u.codigo, e.nombre as estacion, e.rio, e.cuenca, e.departamento, e.lat, e.lon,
       coalesce(v.fecha_hora, u.fecha_hora) as fecha_hora, v.valor, v.unidad, v.umbral_rojo, v.tendencia,
       v.anomalia_pct, u.nivel_alerta, e.variable
from ultima u
join public.hidro_senamhi_estacion e on e.codigo = u.codigo
left join con_valor v on v.codigo = u.codigo and v.fecha_hora >= u.fecha_hora - interval '6 hours';

revoke all on public.hidro_senamhi_actual from anon, authenticated;
grant select on public.hidro_senamhi_actual to anon, authenticated;
comment on view public.hidro_senamhi_actual is
  'Por estación hidrométrica de SENAMHI con lecturas de las últimas 48 h: nivel_alerta de su última lectura '
  'y el valor más nuevo de hasta 6 h antes (fecha_hora es la hora de ese valor; si valor es null, la de la '
  'última lectura), con su catálogo. Respaldo de caudal_actual de ANA. Mostrar fecha_hora y la leyenda de '
  'SENAMHI.';
