# archive —— 一次性数据脚本（部署不使用）

这些脚本没有被 `E:\ds\deploy\compose.yml` 的 MySQL 初始化挂载引用，也没有被
`upgrade-schema.sh` 应用；它们是某次数据修复/回填的现场脚本，留档备查。

- `t100_liepin_jd_backfill.sql`：猎聘 JD 回填（一次性数据修复）
- `t116_job_dedup_soft.sql`：岗位软去重（一次性）
- `t169_seed_options.sql`：面试题选项种子（手工执行过）
- `user_ai_config.sql`：用户 AI Key 配置示例数据

需要重新执行时，请先备份目标库，再手工 `mysql < 文件`。
