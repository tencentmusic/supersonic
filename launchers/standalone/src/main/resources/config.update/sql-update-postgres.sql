-- PostgreSQL 存量库升级脚本（与 sql-update-mysql.sql 对应，PostgreSQL 方言）。
-- 适用场景：旧版本数据卷 + 新版本代码。全新部署（由 db/schema-postgres.sql 建库）无需执行。
-- 执行方式（只执行一次，语句均为幂等写法，重复执行安全）：
--   psql -h <host> -p <port> -U <user> -d <database> -f sql-update-postgres.sql
-- 执行前可用 scripts/pg-schema-check.sh 校验当前库与 schema-postgres.sql 的差异。

--20251221
ALTER TABLE s2_domain ADD COLUMN IF NOT EXISTS description varchar(500) DEFAULT NULL;

--20261222
-- s2_chat_parse：一个问题可有多行解析（parse_id 0..n，is_candidate 区分候选/选中），
-- commonIndex 必须是普通索引而不是唯一约束，否则 PG 上多候选解析必现 duplicate key（见 issue #24）。
ALTER TABLE s2_chat_parse DROP CONSTRAINT IF EXISTS commonindex;
DROP INDEX IF EXISTS commonindex;
CREATE INDEX IF NOT EXISTS commonindex ON s2_chat_parse (question_id);

--20261223
-- s2_chat_query：持久化解析终态与失败原因（issue #53）。
-- parse_state 取 ParseResp.ParseState 名称（PENDING 已创建未完成 / COMPLETED / FAILED），
-- parse_error_msg 仅 FAILED 时写入真实原因（如大模型调用超时），历史记录据此展示而不是误报"数据库繁忙"。
ALTER TABLE s2_chat_query ADD COLUMN IF NOT EXISTS parse_state varchar(20) DEFAULT NULL;
ALTER TABLE s2_chat_query ADD COLUMN IF NOT EXISTS parse_error_msg varchar(2000) DEFAULT NULL;
