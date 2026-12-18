-- Глистограм: безопасная базовая схема общего чата.
-- Выполнить целиком в Supabase -> SQL Editor -> New query.
create extension if not exists pgcrypto;

create table if not exists public.glistogram_messages (
  id uuid primary key default gen_random_uuid(),
  author_id uuid not null references auth.users(id) on delete cascade,
  author_name text not null check (char_length(author_name) between 1 and 40),
  content text not null check (char_length(content) between 1 and 4000),
  created_at timestamptz not null default now()
);

create index if not exists glistogram_messages_created_at_idx
  on public.glistogram_messages (created_at asc);

alter table public.glistogram_messages enable row level security;

drop policy if exists "glistogram messages readable" on public.glistogram_messages;
drop policy if exists "users read own glistogram messages" on public.glistogram_messages;
create policy "users read own glistogram messages"
  on public.glistogram_messages for select
  to authenticated using (author_id = (select auth.uid()));

drop policy if exists "users insert own glistogram messages" on public.glistogram_messages;
create policy "users insert own glistogram messages"
  on public.glistogram_messages for insert
  to authenticated with check ((select auth.uid()) = author_id);

-- Не разрешаем клиентам изменять или удалять чужие сообщения.
revoke all on public.glistogram_messages from anon;
revoke select on public.glistogram_messages from anon;
grant select on public.glistogram_messages to anon, authenticated;
grant insert on public.glistogram_messages to authenticated;
