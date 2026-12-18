-- Глистограм: серверные операции для создания диалогов и управления участниками.
-- Выполнить ПОСЛЕ glistogram_messaging_schema.sql в Supabase SQL Editor.
create or replace function public.glistogram_create_direct(other_user uuid)
returns uuid
language plpgsql
security definer
set search_path = public
as $$
declare
  current_user_id uuid := auth.uid();
  result_id uuid;
begin
  if current_user_id is null then raise exception 'Authentication required'; end if;
  if other_user is null or other_user = current_user_id then raise exception 'Invalid recipient'; end if;
  if not exists (select 1 from public.glistogram_profiles p where p.user_id = other_user) then
    raise exception 'Recipient profile not found';
  end if;

  -- Serialize creation for this unordered user pair to avoid duplicate direct chats.
  perform pg_advisory_xact_lock(hashtextextended(
    least(current_user_id::text, other_user::text) || ':' || greatest(current_user_id::text, other_user::text), 0
  ));

  select c.id into result_id
  from public.glistogram_conversations c
  where c.kind = 'direct'
    and exists (select 1 from public.glistogram_participants a where a.conversation_id=c.id and a.user_id=current_user_id)
    and exists (select 1 from public.glistogram_participants b where b.conversation_id=c.id and b.user_id=other_user)
  order by c.created_at desc limit 1;

  if result_id is not null then return result_id; end if;

  insert into public.glistogram_conversations(kind,created_by)
  values ('direct',current_user_id) returning id into result_id;

  insert into public.glistogram_participants(conversation_id,user_id,role)
  values (result_id,current_user_id,'owner'),(result_id,other_user,'member');

  return result_id;
end;
$$;

create or replace function public.glistogram_create_group(group_title text, group_description text default '')
returns uuid
language plpgsql
security definer
set search_path = public
as $$
declare current_user_id uuid := auth.uid(); result_id uuid;
begin
  if current_user_id is null then raise exception 'Authentication required'; end if;
  if char_length(trim(group_title)) not between 1 and 128 then raise exception 'Invalid group title'; end if;
  insert into public.glistogram_conversations(kind,title,description,created_by)
  values ('group',trim(group_title),coalesce(left(group_description,255),''),current_user_id)
  returning id into result_id;
  insert into public.glistogram_participants(conversation_id,user_id,role)
  values (result_id,current_user_id,'owner');
  return result_id;
end;
$$;

create or replace function public.glistogram_create_channel(channel_title text, channel_description text default '')
returns uuid
language plpgsql
security definer
set search_path = public
as $$
declare current_user_id uuid := auth.uid(); result_id uuid;
begin
  if current_user_id is null then raise exception 'Authentication required'; end if;
  if char_length(trim(channel_title)) not between 1 and 128 then raise exception 'Invalid channel title'; end if;
  insert into public.glistogram_conversations(kind,title,description,created_by)
  values ('channel',trim(channel_title),coalesce(left(channel_description,255),''),current_user_id)
  returning id into result_id;
  insert into public.glistogram_participants(conversation_id,user_id,role)
  values (result_id,current_user_id,'owner');
  return result_id;
end;
$$;

create or replace function public.glistogram_add_participant(target_conversation uuid, new_user uuid)
returns void
language plpgsql
security definer
set search_path = public
as $$
declare current_role text; target_kind text;
begin
  if auth.uid() is null then raise exception 'Authentication required'; end if;
  select p.role,c.kind into current_role,target_kind
  from public.glistogram_participants p
  join public.glistogram_conversations c on c.id=p.conversation_id
  where p.conversation_id=target_conversation and p.user_id=auth.uid();

  -- COALESCE is essential: a missing membership row must deny, not pass via SQL NULL.
  if coalesce(current_role, '') not in ('owner','admin') or coalesce(target_kind, '') not in ('group','channel') then
    raise exception 'Not allowed to add participants';
  end if;
  if not exists (select 1 from public.glistogram_profiles where user_id=new_user) then
    raise exception 'User profile not found';
  end if;
  insert into public.glistogram_participants(conversation_id,user_id,role)
  values(target_conversation,new_user,'member') on conflict do nothing;
end;
$$;

revoke all on function public.glistogram_create_direct(uuid) from public;
revoke all on function public.glistogram_create_group(text,text) from public;
revoke all on function public.glistogram_create_channel(text,text) from public;
revoke all on function public.glistogram_add_participant(uuid,uuid) from public;
grant execute on function public.glistogram_create_direct(uuid) to authenticated;
grant execute on function public.glistogram_create_group(text,text) to authenticated;
grant execute on function public.glistogram_create_channel(text,text) to authenticated;
grant execute on function public.glistogram_add_participant(uuid,uuid) to authenticated;


alter table public.glistogram_chat_messages
  add column if not exists forwarded_from_name text;

create or replace function public.glistogram_forward_message(source_message uuid, target_conversation uuid)
returns uuid
language plpgsql
security definer
set search_path = public
as $$
declare
  current_user_id uuid := auth.uid();
  source_row public.glistogram_chat_messages%rowtype;
  source_name text;
  new_message uuid;
begin
  if current_user_id is null then raise exception 'Authentication required'; end if;

  if not exists (
    select 1 from public.glistogram_participants
    where conversation_id = target_conversation and user_id = current_user_id
  ) then raise exception 'You are not a member of the destination conversation'; end if;

  if not exists (
    select 1 from public.glistogram_participants p
    join public.glistogram_conversations c on c.id=p.conversation_id
    where p.conversation_id=target_conversation and p.user_id=current_user_id
      and (c.kind <> 'channel' or p.role in ('owner','admin'))
  ) then raise exception 'You cannot send messages to this destination'; end if;

  select * into source_row
  from public.glistogram_chat_messages m
  where m.id=source_message and m.deleted_at is null
    and exists (select 1 from public.glistogram_participants p
      where p.conversation_id=m.conversation_id and p.user_id=current_user_id);

  if source_row.id is null then raise exception 'Source message not found'; end if;
  if source_row.message_type <> 'text' then raise exception 'Only text messages can be forwarded for now'; end if;

  select coalesce(p.display_name,'Пользователь') into source_name
  from public.glistogram_profiles p where p.user_id=source_row.sender_id;

  insert into public.glistogram_chat_messages(
    conversation_id,sender_id,body,message_type,forwarded_from_name
  ) values (
    target_conversation,current_user_id,source_row.body,'text',coalesce(source_name,'Пользователь')
  ) returning id into new_message;

  return new_message;
end;
$$;
revoke all on function public.glistogram_forward_message(uuid,uuid) from public;
grant execute on function public.glistogram_forward_message(uuid,uuid) to authenticated;


-- Owner-controlled administrator roles and safe participant removal.
create or replace function public.glistogram_set_participant_role(
  target_conversation uuid, target_user uuid, new_role text
)
returns void language plpgsql security definer set search_path = public
as $$
declare actor_role text; target_role text; target_kind text;
begin
  if auth.uid() is null then raise exception 'Authentication required'; end if;
  if new_role not in ('admin','member') then raise exception 'Role must be admin or member'; end if;
  select actor.role, target.role, c.kind into actor_role,target_role,target_kind
  from public.glistogram_conversations c
  join public.glistogram_participants actor on actor.conversation_id=c.id and actor.user_id=auth.uid()
  join public.glistogram_participants target on target.conversation_id=c.id and target.user_id=target_user
  where c.id=target_conversation;
  if coalesce(target_kind,'') not in ('group','channel') or coalesce(actor_role,'') <> 'owner' then
    raise exception 'Only the owner can manage administrator roles';
  end if;
  if target_role='owner' then raise exception 'Owner role cannot be changed'; end if;
  update public.glistogram_participants set role=new_role
  where conversation_id=target_conversation and user_id=target_user;
  if not found then raise exception 'Participant not found'; end if;
end;
$$;

create or replace function public.glistogram_remove_participant(target_conversation uuid, target_user uuid)
returns void language plpgsql security definer set search_path = public
as $$
declare actor_role text; target_role text; target_kind text;
begin
  if auth.uid() is null then raise exception 'Authentication required'; end if;
  select actor.role, target.role, c.kind into actor_role,target_role,target_kind
  from public.glistogram_conversations c
  join public.glistogram_participants actor on actor.conversation_id=c.id and actor.user_id=auth.uid()
  join public.glistogram_participants target on target.conversation_id=c.id and target.user_id=target_user
  where c.id=target_conversation;
  if coalesce(target_kind,'') not in ('group','channel') then raise exception 'Invalid conversation'; end if;
  if target_user=auth.uid() then
    if target_role='owner' then raise exception 'Owner must transfer ownership before leaving'; end if;
  elsif actor_role='owner' then
    if target_role='owner' then raise exception 'Cannot remove owner'; end if;
  elsif actor_role='admin' then
    if target_role in ('owner','admin') then raise exception 'Admins cannot remove owners or other admins'; end if;
  else
    raise exception 'Not allowed to remove this participant';
  end if;
  delete from public.glistogram_participants where conversation_id=target_conversation and user_id=target_user;
  if not found then raise exception 'Participant not found'; end if;
end;
$$;
revoke all on function public.glistogram_set_participant_role(uuid,uuid,text) from public, anon;
revoke all on function public.glistogram_remove_participant(uuid,uuid) from public, anon;
grant execute on function public.glistogram_set_participant_role(uuid,uuid,text) to authenticated;
grant execute on function public.glistogram_remove_participant(uuid,uuid) to authenticated;


-- Record the authenticated participant's read position.
create or replace function public.glistogram_mark_conversation_read(target_conversation uuid)
returns void language plpgsql security definer set search_path = public
as $$
begin
  if auth.uid() is null then raise exception 'Authentication required'; end if;
  update public.glistogram_participants set last_read_at=now()
  where conversation_id=target_conversation and user_id=auth.uid();
  if not found then raise exception 'Conversation membership required'; end if;
end;
$$;
revoke all on function public.glistogram_mark_conversation_read(uuid) from public, anon;
grant execute on function public.glistogram_mark_conversation_read(uuid) to authenticated;


create or replace function public.glistogram_transfer_ownership(
  target_conversation uuid,
  new_owner uuid
)
returns void
language plpgsql
security definer
set search_path = public
as $$
declare
  current_user_id uuid := auth.uid();
  actor_role text;
  target_role text;
  target_kind text;
begin
  if current_user_id is null then raise exception 'Authentication required'; end if;
  if new_owner is null or new_owner = current_user_id then raise exception 'Choose another participant'; end if;

  select c.kind, actor.role, target.role
    into target_kind, actor_role, target_role
  from public.glistogram_conversations c
  join public.glistogram_participants actor
    on actor.conversation_id=c.id and actor.user_id=current_user_id
  join public.glistogram_participants target
    on target.conversation_id=c.id and target.user_id=new_owner
  where c.id=target_conversation
  for update of c;

  if coalesce(target_kind,'') not in ('group','channel') or coalesce(actor_role,'') <> 'owner' then
    raise exception 'Only the current owner can transfer ownership';
  end if;
  if target_role is null then raise exception 'New owner must be a participant'; end if;

  update public.glistogram_participants
    set role='admin'
    where conversation_id=target_conversation and user_id=current_user_id;

  update public.glistogram_participants
    set role='owner'
    where conversation_id=target_conversation and user_id=new_owner;
end;
$$;

revoke all on function public.glistogram_transfer_ownership(uuid,uuid) from public, anon;
grant execute on function public.glistogram_transfer_ownership(uuid,uuid) to authenticated;