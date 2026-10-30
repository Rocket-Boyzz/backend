-- 소비자 연령대를 6구간에서 5구간으로 바꾼다 (ROC-165, 공통 ADR-027)
-- 6구간(10대·20대·30대·40대·50대·60세 이상) → 5구간(10대·20대·30대·40대·50대+). 화면 표시값과 저장값이 같은 문자열이다(ADR-006).
-- 이미 저장된 '50대'·'60세 이상'은 consumer와 behaviorEvent 모두 '50대+'로 옮긴다(ADR-027 결정 4의 합산과 같은 결과).
-- behaviorEvent는 추가만 하는 표지만(ADR-006·015) 집계 구간을 맞추려고 이 마이그레이션에서 한 번만 고친다.
-- 옛 CHECK를 먼저 지워야 '50대+'로 고칠 수 있다. 제약 이름은 V1이 만든 자동 이름(<표>_<컬럼>_check)을 그대로 쓴다.

alter table consumer drop constraint "consumer_ageGroup_check";
update consumer set "ageGroup" = '50대+' where "ageGroup" in ('50대', '60세 이상');
alter table consumer add constraint "consumer_ageGroup_check"
  check ("ageGroup" in ('10대','20대','30대','40대','50대+'));

alter table "behaviorEvent" drop constraint "behaviorEvent_ageGroup_check";
update "behaviorEvent" set "ageGroup" = '50대+' where "ageGroup" in ('50대', '60세 이상');
alter table "behaviorEvent" add constraint "behaviorEvent_ageGroup_check"
  check ("ageGroup" in ('10대','20대','30대','40대','50대+'));

comment on column consumer."ageGroup" is '연령대 5구간(10대·20대·30대·40대·50대+, 공통 ADR-027)';
comment on column "behaviorEvent"."ageGroup" is '서버가 프로필에서 채운 연령대. V4 전에 저장된 50대·60세 이상은 50대+로 옮겼다';
