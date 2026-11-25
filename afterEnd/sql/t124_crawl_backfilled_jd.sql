-- T124：把「带 JD」拆成两个口径
--   with_jd_count        = 本次新增且带 JD 的条数（原语义，不变）
--   backfilled_jd_count  = 本次把 JD 补进「已有岗位」的条数（T112 判重分支产生的）
-- 为什么要拆：T119 实测 with_jd_count=0 但实际补了 4 条，
-- 运维/答辩看到 0 会以为"没补到"，两个口径混在一个字段里必然误读。
SET @ddl := IF(EXISTS (
    SELECT 1 FROM information_schema.columns
     WHERE table_schema = DATABASE() AND table_name = 'crawl_task' AND column_name = 'backfilled_jd_count'
), 'DO 0',
   'ALTER TABLE crawl_task ADD COLUMN backfilled_jd_count INT NOT NULL DEFAULT 0 AFTER with_jd_count');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;