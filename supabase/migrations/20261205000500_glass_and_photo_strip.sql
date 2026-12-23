alter table public.memos
  drop constraint if exists memos_design_check,
  drop constraint if exists memos_size_cm_check,
  add constraint memos_design_check
    check (design in ('yellow', 'mint', 'pink', 'blue', 'paper', 'glass', 'strip')),
  add constraint memos_size_cm_check
    check (size_cm between (case when design = 'strip' then 5 else 18 end) and 10000);
