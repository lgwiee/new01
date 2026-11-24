-- T221 回滚：只删本单新建的 apply_action_log 与 apply_queue。
-- 可重复执行；不碰任何现有表。
--
-- 跑法：
--   mysql -uroot -p -D smart_resume < afterEnd/sql/t221_apply_queue_rollback.sql

DROP TABLE IF EXISTS `apply_action_log`;
DROP TABLE IF EXISTS `apply_queue`;
