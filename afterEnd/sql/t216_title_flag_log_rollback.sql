-- T216 回滚：只删本单新建的 title_flag_log。
-- 可重复执行；不碰 job / spider_log / title_filter_rule。
--
-- 跑法：
--   mysql -uroot -p -D smart_resume < afterEnd/sql/t216_title_flag_log_rollback.sql

DROP TABLE IF EXISTS `title_flag_log`;
