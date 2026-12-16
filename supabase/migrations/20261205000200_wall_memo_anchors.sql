alter table public.memos
  add column cloud_anchor_id text
  check (cloud_anchor_id is null or char_length(cloud_anchor_id) between 1 and 512);

grant insert (cloud_anchor_id) on public.memos to authenticated;

create function public.nearby_wall_memos(lat double precision, lng double precision)
returns table (id uuid, body text, photo_path text, created_at timestamptz, cloud_anchor_id text)
language sql stable security definer set search_path = ''
as $$
  select m.id, m.body, m.photo_path, m.created_at, m.cloud_anchor_id
  from public.memos m
  where auth.uid() is not null
    and m.cloud_anchor_id is not null
    and lat between -90 and 90 and lng between -180 and 180
    and extensions.st_dwithin(m.position,
      extensions.st_setsrid(extensions.st_makepoint(lng, lat), 4326)::extensions.geography, 150)
  order by extensions.st_distance(m.position,
      extensions.st_setsrid(extensions.st_makepoint(lng, lat), 4326)::extensions.geography), m.id
  limit 30
$$;
revoke all on function public.nearby_wall_memos(double precision, double precision) from public, anon;
grant execute on function public.nearby_wall_memos(double precision, double precision) to authenticated;
