alter table public.memos
  add column size_cm integer not null default 18 check (size_cm in (18, 28, 40, 60)),
  add column design text not null default 'yellow' check (design in ('yellow', 'mint', 'pink', 'blue', 'paper'));

grant insert (size_cm, design) on public.memos to authenticated;

create function public.nearby_wall_memos_v2(lat double precision, lng double precision, mine_only boolean)
returns table (id uuid, body text, photo_path text, created_at timestamptz,
  cloud_anchor_id text, size_cm integer, design text)
language sql stable security definer set search_path = ''
as $$
  select m.id, m.body, m.photo_path, m.created_at, m.cloud_anchor_id, m.size_cm, m.design
  from public.memos m
  where auth.uid() is not null
    and (mine_only is false or m.author_id = auth.uid())
    and m.cloud_anchor_id is not null
    and lat between -90 and 90 and lng between -180 and 180
    and extensions.st_dwithin(m.position,
      extensions.st_setsrid(extensions.st_makepoint(lng, lat), 4326)::extensions.geography, 150)
  order by extensions.st_distance(m.position,
      extensions.st_setsrid(extensions.st_makepoint(lng, lat), 4326)::extensions.geography), m.id
  limit 30
$$;
revoke all on function public.nearby_wall_memos_v2(double precision, double precision, boolean) from public, anon;
grant execute on function public.nearby_wall_memos_v2(double precision, double precision, boolean) to authenticated;
