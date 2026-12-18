-- Глистограм: основа личных чатов, групп и каналов.
-- Выполнить после glistogram_schema.sql в Supabase SQL Editor.
create extension if not exists pgcrypto;

create table if not exists public.glistogram_profiles (
  user_id uuid primary key references auth.users(id) on delete cascade,
  username text unique,
  display_name text not null default 'Пользователь' check (char_length(display_name) between 1 and 64),
  bio text not null default '' check (char_length(bio) <= 160),
  avatar_url text,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  constraint glistogram_username_format check (username is null or username ~ '^[A-Za-z0-9_]{5,32}$')
);

create table if not exists public.glistogram_conversations (
  id uuid primary key default gen_random_uuid(),
  kind text not null check (kind in ('direct','group','channel')),
  title text,
  description text not null default '' check (char_length(description) <= 255),
  created_by uuid not null references auth.users(id) on delete cascade,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  check ((kind = 'direct' and title is null) or (kind in ('group','channel') and title is not null and char_length(title) between 1 and 128))
);

create table if not exists public.glistogram_participants (
  conversation_id uuid not null references public.glistogram_conversations(id) on delete cascade,
  user_id uuid not null references auth.users(id) on delete cascade,
  role text not null default 'member' check (role in ('owner','admin','member')),
  joined_at timestamptz not null default now(),
  last_read_at timestamptz,
  primary key (conversation_id,user_id)
);

create table if not exists public.glistogram_chat_messages (
  id uuid primary key default gen_random_uuid(),
  conversation_id uuid not null references public.glistogram_conversations(id) on delete cascade,
  sender_id uuid not null references auth.users(id) on delete cascade,
  body text not null check (char_length(body) between 1 and 4000),
  message_type text not null default 'text' check (message_type in ('text','photo','video','file','voice','location')),
  reply_to uuid references public.glistogram_chat_messages(id) on delete set null,
  edited_at timestamptz,
  deleted_at timestamptz,
  created_at timestamptz not null default now()
);

create index if not exists glistogram_chat_messages_conversation_time_idx
  on public.glistogram_chat_messages(conversation_id, created_at desc);
create index if not exists glistogram_participants_user_idx
  on public.glistogram_participants(user_id, joined_at desc);
create index if not exists glistogram_profiles_display_name_idx
  on public.glistogram_profiles (lower(display_name));

-- Automatically create a public profile when a Supabase Auth user registers.
create or replace function public.glistogram_handle_new_user()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
begin
  insert into public.glistogram_profiles(user_id, display_name)
  values (
    new.id,
    left(coalesce(nullif(trim(new.raw_user_meta_data->>'display_name'), ''), nullif(split_part(coalesce(new.email, ''), '@', 1), ''), 'Пользователь'), 64)
  )
  on conflict (user_id) do nothing;
  return new;
end;
$$;
revoke all on function public.glistogram_handle_new_user() from public, anon, authenticated;

drop trigger if exists glistogram_on_auth_user_created on auth.users;
create trigger glistogram_on_auth_user_created
  after insert on auth.users
  for each row execute procedure public.glistogram_handle_new_user();

-- Backfill profiles for accounts that existed before this migration.
insert into public.glistogram_profiles(user_id, display_name)
select u.id,
  left(coalesce(nullif(trim(u.raw_user_meta_data->>'display_name'), ''), nullif(split_part(coalesce(u.email, ''), '@', 1), ''), 'Пользователь'), 64)
from auth.users u
on conflict (user_id) do nothing;

-- Keep RLS helper functions outside the exposed Data API schema.
create schema if not exists private;
revoke all on schema private from public;
grant usage on schema private to authenticated;

-- SECURITY DEFINER helper prevents recursive RLS evaluation on participants.
create or replace function private.glistogram_is_member(target_conversation uuid)
returns boolean
language sql stable security definer
set search_path = public
as $$
  select exists (
    select 1 from public.glistogram_participants p
    where p.conversation_id = target_conversation and p.user_id = (select auth.uid())
  );
$$;

create or replace function private.glistogram_can_send_message(target_conversation uuid)
returns boolean
language sql stable security definer
set search_path = public
as $$
  select exists (
    select 1
    from public.glistogram_participants p
    join public.glistogram_conversations c on c.id = p.conversation_id
    where p.conversation_id = target_conversation
      and p.user_id = (select auth.uid())
      and (c.kind <> 'channel' or p.role in ('owner', 'admin'))
  );
$$;
revoke all on function private.glistogram_is_member(uuid) from public;
revoke all on function private.glistogram_can_send_message(uuid) from public;
grant execute on function private.glistogram_is_member(uuid) to authenticated;
grant execute on function private.glistogram_can_send_message(uuid) to authenticated;

alter table public.glistogram_profiles enable row level security;
alter table public.glistogram_conversations enable row level security;
alter table public.glistogram_participants enable row level security;
alter table public.glistogram_chat_messages enable row level security;

drop policy if exists "profiles visible to signed in users" on public.glistogram_profiles;
create policy "profiles visible to signed in users" on public.glistogram_profiles
  for select to authenticated using (true);
drop policy if exists "users manage own profile" on public.glistogram_profiles;
drop policy if exists "users update own profile" on public.glistogram_profiles;
drop policy if exists "users insert own profile" on public.glistogram_profiles;
create policy "users update own profile" on public.glistogram_profiles
  for update to authenticated using (user_id = (select auth.uid())) with check (user_id = (select auth.uid()));
create policy "users insert own profile" on public.glistogram_profiles
  for insert to authenticated with check (user_id = (select auth.uid()));

drop policy if exists "members read conversations" on public.glistogram_conversations;
create policy "members read conversations" on public.glistogram_conversations
  for select to authenticated using ((select private.glistogram_is_member(id)));
drop policy if exists "signed in users create conversations" on public.glistogram_conversations;
create policy "signed in users create conversations" on public.glistogram_conversations
  for insert to authenticated with check (created_by = (select auth.uid()));

drop policy if exists "members read participants" on public.glistogram_participants;
create policy "members read participants" on public.glistogram_participants
  for select to authenticated using ((select private.glistogram_is_member(conversation_id)));
drop policy if exists "conversation creator adds first member" on public.glistogram_participants;
create policy "conversation creator adds first member" on public.glistogram_participants
  for insert to authenticated with check (
    user_id = (select auth.uid()) and exists (
      select 1 from public.glistogram_conversations c
      where c.id = conversation_id and c.created_by = (select auth.uid())
    )
  );

drop policy if exists "members read chat messages" on public.glistogram_chat_messages;
create policy "members read chat messages" on public.glistogram_chat_messages
  for select to authenticated using ((select private.glistogram_is_member(conversation_id)));
drop policy if exists "members send own chat messages" on public.glistogram_chat_messages;
create policy "members send own chat messages" on public.glistogram_chat_messages
  for insert to authenticated with check (
    sender_id = (select auth.uid()) and private.glistogram_can_send_message(conversation_id)
  );
drop policy if exists "senders edit own chat messages" on public.glistogram_chat_messages;
create policy "senders edit own chat messages" on public.glistogram_chat_messages
  for update to authenticated using (sender_id = (select auth.uid()) and (select private.glistogram_is_member(conversation_id)))
  with check (sender_id = (select auth.uid()) and (select private.glistogram_is_member(conversation_id)));

grant select, insert, update on public.glistogram_profiles to authenticated;
grant select, insert on public.glistogram_conversations to authenticated;
grant select, insert on public.glistogram_participants to authenticated;
grant select, insert on public.glistogram_chat_messages to authenticated;
revoke update on public.glistogram_chat_messages from authenticated;
grant update (body, deleted_at) on public.glistogram_chat_messages to authenticated;

-- Private chat creation, invitation flows, channel publishing and moderation
-- must be performed through validated server-side functions before production.

-- Link messages to public profiles so PostgREST can return sender display names.
do $$
begin
  if not exists (
    select 1 from pg_constraint where conname = 'glistogram_chat_messages_sender_profile_fkey'
      and conrelid = 'public.glistogram_chat_messages'::regclass
  ) then
    alter table public.glistogram_chat_messages
      add constraint glistogram_chat_messages_sender_profile_fkey
      foreign key (sender_id) references public.glistogram_profiles(user_id) on delete cascade;
  end if;
end;
$$;


-- Relate conversation members to their public profile for contact names.
do $$
begin
  if not exists (
    select 1 from pg_constraint where conname='glistogram_participants_user_profile_fkey'
      and conrelid='public.glistogram_participants'::regclass
  ) then
    alter table public.glistogram_participants
      add constraint glistogram_participants_user_profile_fkey
      foreign key (user_id) references public.glistogram_profiles(user_id) on delete cascade;
  end if;
end;
$$;

-- Keep conversation ordering in sync with its newest message.
create or replace function public.glistogram_touch_conversation()
returns trigger language plpgsql security definer set search_path = public
as $$
begin
  update public.glistogram_conversations set updated_at = now() where id = new.conversation_id;
  return new;
end;
$$;
revoke all on function public.glistogram_touch_conversation() from public, anon, authenticated;
drop trigger if exists glistogram_message_updates_conversation on public.glistogram_chat_messages;
create trigger glistogram_message_updates_conversation
after insert on public.glistogram_chat_messages
for each row execute procedure public.glistogram_touch_conversation();

create or replace function public.glistogram_mark_message_edited()
returns trigger language plpgsql set search_path = public
as $$
begin
  if new.body is distinct from old.body then
    new.edited_at := now();
  end if;
  return new;
end;
$$;
revoke all on function public.glistogram_mark_message_edited() from public, anon, authenticated;
drop trigger if exists glistogram_message_edited_at on public.glistogram_chat_messages;
create trigger glistogram_message_edited_at
before update of body on public.glistogram_chat_messages
for each row execute procedure public.glistogram_mark_message_edited();

-- Private conversation media: users can upload only into their own folder in a conversation they belong to.
alter table public.glistogram_chat_messages add column if not exists attachment_path text;
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values ('glistogram-media','glistogram-media',false,15728640,
  array['image/jpeg','image/png','image/webp','image/gif','application/pdf','text/plain','application/zip','application/octet-stream','audio/mpeg','audio/mp4','audio/ogg','audio/webm','video/mp4','video/webm'])
on conflict (id) do update set public=false,file_size_limit=excluded.file_size_limit,allowed_mime_types=excluded.allowed_mime_types;
drop policy if exists "Glistogram members upload own conversation files" on storage.objects;
create policy "Glistogram members upload own conversation files" on storage.objects for insert to authenticated
with check (bucket_id='glistogram-media' and array_length(storage.foldername(name),1)>=2
  and (storage.foldername(name))[1] ~* '^[0-9a-f-]{36}$'
  and (storage.foldername(name))[2]=(select auth.uid())::text
  and (select private.glistogram_is_member(((storage.foldername(name))[1])::uuid)));
drop policy if exists "Glistogram members download conversation files" on storage.objects;
create policy "Glistogram members download conversation files" on storage.objects for select to authenticated
using (bucket_id='glistogram-media' and array_length(storage.foldername(name),1)>=2
  and (storage.foldername(name))[1] ~* '^[0-9a-f-]{36}$'
  and (select private.glistogram_is_member(((storage.foldername(name))[1])::uuid)));
