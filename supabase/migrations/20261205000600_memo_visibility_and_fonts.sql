begin;

alter table public.memos
  add column font text not null default 'default' check (font in ('default', 'serif', 'mono', 'bold')),
  add column private_only boolean not null default false;

grant insert (font, private_only) on public.memos to authenticated;

insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values ('memo-photos-private', 'memo-photos-private', false, 5242880,
  array['image/jpeg', 'image/png', 'image/webp', 'image/heic', 'image/heif', 'image/gif']);

create policy "Upload private memo photos" on storage.objects for insert to authenticated
with check (bucket_id = 'memo-photos-private' and (storage.foldername(name))[1] = (select auth.uid())::text);
create policy "Read private memo photos" on storage.objects for select to authenticated
using (bucket_id = 'memo-photos-private' and (storage.foldername(name))[1] = (select auth.uid())::text);
create policy "Delete private memo photos" on storage.objects for delete to authenticated
using (bucket_id = 'memo-photos-private' and (storage.foldername(name))[1] = (select auth.uid())::text);

create or replace function public.nearby_memos(lat double precision, lng double precision)
returns table (id uuid, body text, photo_path text, created_at timestamptz)
language sql stable security definer set search_path = ''
as $$
  select m.id, m.body, m.photo_path, m.created_at
  from public.memos m
  where auth.uid() is not null
    and (not m.private_only or m.author_id = auth.uid()) and lat between -90 and 90 and lng between -180 and 180
    and extensions.st_dwithin(m.position,
      extensions.st_setsrid(extensions.st_makepoint(lng, lat), 4326)::extensions.geography, 150)
  order by extensions.st_distance(m.position,
      extensions.st_setsrid(extensions.st_makepoint(lng, lat), 4326)::extensions.geography), m.id
  limit 30
$$;
revoke all on function public.nearby_memos(double precision, double precision) from public, anon;
grant execute on function public.nearby_memos(double precision, double precision) to authenticated;

create or replace function public.nearby_wall_memos(lat double precision, lng double precision)
returns table (id uuid, body text, photo_path text, created_at timestamptz, cloud_anchor_id text)
language sql stable security definer set search_path = ''
as $$
  select m.id, m.body, m.photo_path, m.created_at, m.cloud_anchor_id
  from public.memos m
  where auth.uid() is not null
    and (not m.private_only or m.author_id = auth.uid())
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

create or replace function public.nearby_wall_memos_v2(lat double precision, lng double precision, mine_only boolean)
returns table (id uuid, body text, photo_path text, created_at timestamptz,
  cloud_anchor_id text, size_cm integer, design text)
language sql stable security definer set search_path = ''
as $$
  select m.id, m.body, m.photo_path, m.created_at, m.cloud_anchor_id, m.size_cm, m.design
  from public.memos m
  where auth.uid() is not null
    and (not m.private_only or m.author_id = auth.uid())
    and (mine_only is false or m.author_id = auth.uid())
    and m.cloud_anchor_id is not null
    and lat between -90 and 90 and lng between -180 and 180
    and extensions.st_dwithin(m.position,
      extensions.st_setsrid(extensions.st_makepoint(lng, lat), 4326)::extensions.geography,
      case when m.cloud_anchor_id like 'geo1:%' then 500 else 150 end)
  order by extensions.st_distance(m.position,
      extensions.st_setsrid(extensions.st_makepoint(lng, lat), 4326)::extensions.geography), m.id
  limit 30
$$;
revoke all on function public.nearby_wall_memos_v2(double precision, double precision, boolean) from public, anon;
grant execute on function public.nearby_wall_memos_v2(double precision, double precision, boolean) to authenticated;

create or replace function public.nearby_wall_memos_v3(lat double precision, lng double precision, mine_only boolean)
returns table (id uuid, body text, photo_path text, created_at timestamptz,
  cloud_anchor_id text, size_cm integer, design text, font text, private_only boolean)
language sql stable security definer set search_path = ''
as $$
  select m.id, m.body, m.photo_path, m.created_at, m.cloud_anchor_id, m.size_cm, m.design, m.font, m.private_only
  from public.memos m
  where auth.uid() is not null
    and (not m.private_only or m.author_id = auth.uid())
    and (mine_only is false or m.author_id = auth.uid())
    and m.cloud_anchor_id is not null
    and lat between -90 and 90 and lng between -180 and 180
    and extensions.st_dwithin(m.position,
      extensions.st_setsrid(extensions.st_makepoint(lng, lat), 4326)::extensions.geography,
      case when m.cloud_anchor_id like 'geo1:%' then 500 else 150 end)
  order by extensions.st_distance(m.position,
      extensions.st_setsrid(extensions.st_makepoint(lng, lat), 4326)::extensions.geography), m.id
  limit 30
$$;
revoke all on function public.nearby_wall_memos_v3(double precision, double precision, boolean) from public, anon;
grant execute on function public.nearby_wall_memos_v3(double precision, double precision, boolean) to authenticated;

commit;
