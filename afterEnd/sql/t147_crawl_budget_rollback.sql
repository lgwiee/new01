-- T147 回滚：只删本单新建的两张表，不触碰任何既有业务表。
-- 执行前确认没有 DROP 以外的诉求；DROP 不可逆，如需保留历史额度数据先导出。
DROP TABLE IF EXISTS crawl_page_reservation;
DROP TABLE IF EXISTS crawl_daily_budget;
