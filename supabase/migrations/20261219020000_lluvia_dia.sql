-- Lluvia del día de SENAMHI aparte de la lluvia de 6 h (lluvia_senamhi.pp_dia), 19-12-2026.
--
-- Qué pasó: el campo pp_acum de la capa g_umbrales:umbrales_precipitacion era la lluvia de las
-- últimas 6 horas (verificado el 22-09-2026) y se guardaba en lluvia_senamhi.pp_6h. El 18-12-2026
-- ya era la lluvia acumulada en el día, desde la lectura de las 00:00 (hora de Perú): cerró así en
-- las 59 estaciones (de 70) que tenían su serie horaria completa, y con las últimas 6 h solo donde
-- toda la lluvia del día cayó en esas horas (CAÑAVERAL a las 22:00: 52,1 mm en el día, 0,1 en sus
-- últimas 6 h). La web, la app, el titular y las alertas lo mostraban y lo comparaban como lluvia
-- de 6 horas: esa noche las 10 alertas de lluvia del país eran de "6 horas" y salían del
-- acumulado del día (SAN JUAN DE LURIGANCHO con 89,7 mm y 0 en cada hora).
--
-- Desde ahora la tarea lluvia_nacional (backend/ingesta/lluvia_nacional.py) guarda:
--   pp_6h   la suma de las 6 lecturas horarias que terminan en medido_en, de la serie de
--           lectura_lluvia (que la tarea también llena con la hora de cada estación); null si falta
--           alguna hora. Nunca el acumulado del día.
--   pp_dia  (nueva) el acumulado del día de la capa, tal cual (pp_acum).
-- La vista lluvia_senamhi_actual agrega pp_dia al final (create or replace view solo puede agregar
-- columnas al final y reemplaza las opciones de la vista: por eso se repite security_invoker).
--
-- El worker funciona con o sin esta migración (sin la columna no guarda pp_dia y lo dice en el
-- latido). Idempotente: se puede volver a correr.

alter table public.lluvia_senamhi add column if not exists pp_dia double precision check (pp_dia >= 0);
comment on column public.lluvia_senamhi.pp_dia is
  'mm acumulados en el día hasta medido_en, desde la lectura de las 00:00 (hora de Perú; la de las 00:00 trae la lluvia de 23:00 a 00:00): el campo pp_acum de la capa de umbrales de SENAMHI. No es lluvia de 6 h';
comment on column public.lluvia_senamhi.pp_6h is
  'mm en las 6 horas que terminan en medido_en: suma de las 6 lecturas horarias de lectura_lluvia; null si falta alguna. Nunca el acumulado del día (pp_dia)';

create or replace view public.lluvia_senamhi_actual with (security_invoker = true) as
select clave, nombre, cod, departamento, provincia, distrito, cuenca, altitud_m,
       pp_1h, umbral_1h, pp_6h, umbral_6h, medido_en, ts_captura, lat, lon, pp_dia
from public.lluvia_senamhi
where medido_en >= now() - interval '3 hours';

revoke all on public.lluvia_senamhi_actual from anon, authenticated;
grant select on public.lluvia_senamhi_actual to anon, authenticated;
