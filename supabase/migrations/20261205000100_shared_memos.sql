create schema if not exists extensions;
create extension if not exists postgis with schema extensions;

create table public.memos (
  id uuid primary key default gen_random_uuid(),
  author_id uuid not null default auth.uid() references auth.users(id) on delete cascade,
  body text not null check (char_length(btrim(body)) between 1 and 500),
  latitude double precision not null check (latitude between -90 and 90),
  longitude double precision not null check (longitude between -180 and 180),
  position extensions.geography(Point, 4326) generated always as
    (extensions.st_setsrid(extensions.st_makepoint(longitude, latitude), 4326)::extensions.geography) stored,
  photo_path text check (photo_path is null or split_part(photo_path, '/', 1) = author_id::text),
  created_at timestamptz not null default now()
);

create index memos_position_idx on public.memos using gist (position);
create index memos_author_idx on public.memos (author_id, created_at desc);
alter table public.memos enable row level security;
revoke all on public.memos from anon, authenticated;
grant select, delete on public.memos to authenticated;
grant insert (body, latitude, longitude, photo_path) on public.memos to authenticated;
create policy "Read own memos" on public.memos for select to authenticated using (author_id = (select auth.uid()));
create policy "Create own memos" on public.memos for insert to authenticated with check (author_id = (select auth.uid()));
create policy "Delete own memos" on public.memos for delete to authenticated using (author_id = (select auth.uid()));

create function public.nearby_memos(lat double precision, lng double precision)
returns table (id uuid, body text, photo_path text, created_at timestamptz)
language sql stable security definer set search_path = ''
as $$
  select m.id, m.body, m.photo_path, m.created_at
  from public.memos m
  where auth.uid() is not null and lat between -90 and 90 and lng between -180 and 180
    and extensions.st_dwithin(m.position,
      extensions.st_setsrid(extensions.st_makepoint(lng, lat), 4326)::extensions.geography, 150)
  order by extensions.st_distance(m.position,
      extensions.st_setsrid(extensions.st_makepoint(lng, lat), 4326)::extensions.geography), m.id
  limit 30
$$;
revoke all on function public.nearby_memos(double precision, double precision) from public, anon;
grant execute on function public.nearby_memos(double precision, double precision) to authenticated;

insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values ('memo-photos', 'memo-photos', true, 5242880,
  array['image/jpeg', 'image/png', 'image/webp', 'image/heic', 'image/heif', 'image/gif']);

create policy "Upload own memo photos" on storage.objects for insert to authenticated
with check (bucket_id = 'memo-photos' and (storage.foldername(name))[1] = (select auth.uid())::text);
create policy "Read own memo photo records" on storage.objects for select to authenticated
using (bucket_id = 'memo-photos' and (storage.foldername(name))[1] = (select auth.uid())::text);
create policy "Delete own memo photos" on storage.objects for delete to authenticated
using (bucket_id = 'memo-photos' and (storage.foldername(name))[1] = (select auth.uid())::text);
