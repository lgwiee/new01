-- ============================================================================
-- T98 —— 多 Provider（DeepSeek / 智谱 / ChatGPT）AI 通道表
-- ----------------------------------------------------------------------------
-- 背景：user_ai_config 的设计是「每用户一行」，只有一组 provider/base_url/model/
--       api_key_cipher，换服务商只能覆盖上一组 Key —— 用户明确要求同时保留多家。
--
-- 本脚本做两件事：
--   1) 建 user_ai_provider：每用户 × 每 provider 一行，唯一键 (user_id, provider)；
--   2) 把 user_ai_config 里现存的 Key 搬进来，并置 is_default=1。
--
-- 执行方式（二选一）：
--   1) mysql -uroot -p smart_resume < afterEnd/sql/t98_user_ai_provider.sql
--   2) Navicat / IDEA 里打开本文件整段执行
--
-- 可重复执行：建表用 IF NOT EXISTS，迁移用 INSERT IGNORE（靠 uk_user_provider 去重）。
-- 重复执行不会覆盖用户后来改过的 Key / 默认标记，也不会产生重复行。
--
-- user_ai_config 的处置（重要）：
--   * 保留，继续存**每用户额度状态**：free_used / used_today / daily_quota / last_used_date。
--   * 它的 provider/base_url/model 三列继续由应用「跟随默认 provider 同步写」，
--     好处是历史查询、报表以及回滚后的旧代码看到的仍是正确值。
--   * 它的 api_key_cipher **原值保留不清空**：它是回滚兜底 —— 万一要退回单 Provider 版本，
--     删掉新表就能恢复。改后的代码不再读这一列（Key 只从 user_ai_provider 解）。
--
-- api_key_cipher 存的是 Base64(IV ‖ GCM密文)，**永远不存明文**；
-- 加解密密钥仍是 user-service 的 app.crypto.key（环境变量 APP_CRYPTO_KEY），
-- 与 user_ai_config.api_key_cipher 同一套 KeyCipherService，新表不需要新密钥。
--
-- 本表在 user-service 所在库（smart_resume），与 sys_user / user_ai_config 同库。
-- ============================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------------
-- 1. 建表
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `user_ai_provider` (
  `id`             bigint       NOT NULL AUTO_INCREMENT                      COMMENT '主键',
  `user_id`        bigint       NOT NULL                                     COMMENT '用户ID',
  `provider`       varchar(20)  NOT NULL                                     COMMENT '服务商：deepseek / zhipu / openai',
  `base_url`       varchar(200) NOT NULL                                     COMMENT '接口地址（OpenAI 兼容，必须 https）',
  `model`          varchar(80)  NOT NULL                                     COMMENT '模型名，如 deepseek-chat / glm-4-flash / gpt-4o-mini',
  `api_key_cipher` varchar(255) NULL     DEFAULT NULL                        COMMENT '加密后的 Key（Base64(IV||GCM密文)），绝不存明文；NULL=未配置',
  `enabled`        tinyint      NOT NULL DEFAULT 1                           COMMENT '该通道是否启用：0=停用, 1=启用',
  `is_default`     tinyint      NOT NULL DEFAULT 0                           COMMENT '是否默认通道：0=否, 1=是（同一用户应用层保证最多一行=1）',
  `created_at`     datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP           COMMENT '创建时间',
  `updated_at`     datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_user_provider` (`user_id`, `provider`) USING BTREE
) ENGINE = InnoDB CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '用户多 Provider AI 通道表（T98）' ROW_FORMAT = Dynamic;

-- ---------------------------------------------------------------------------
-- 2. 迁移存量：user_ai_config 里已有的 Key → user_ai_provider（置默认）
--    * 只迁「有 Key 的行」：没 Key 的行搬过去只会多一条空记录，没有意义；
--    * is_default 一律给 1：迁移前每用户只有一家，它天然就是默认；
--    * LOWER(provider) 归一化，避免历史数据里出现 DeepSeek/deepseek 两行；
--    * INSERT IGNORE 让脚本可重复执行（已有 (user_id,provider) 就跳过，不覆盖新值）。
-- ---------------------------------------------------------------------------
INSERT IGNORE INTO `user_ai_provider`
  (`user_id`, `provider`, `base_url`, `model`, `api_key_cipher`, `enabled`, `is_default`, `created_at`, `updated_at`)
SELECT
  c.`user_id`,
  LOWER(TRIM(c.`provider`)),
  c.`base_url`,
  c.`model`,
  c.`api_key_cipher`,
  1,
  1,
  NOW(),
  NOW()
FROM `user_ai_config` c
WHERE c.`api_key_cipher` IS NOT NULL
  AND c.`api_key_cipher` <> ''
  AND c.`provider` IS NOT NULL
  AND c.`provider` <> '';

-- ---------------------------------------------------------------------------
-- 3. 迁移自检（只读，两条都应该是 0 行）
-- ---------------------------------------------------------------------------
-- 3.1 同一用户出现两个默认通道 → 应用层会以「最新切换的那个」为准，但库里不该有
-- SELECT user_id, COUNT(*) AS defaults FROM user_ai_provider
--  WHERE is_default = 1 GROUP BY user_id HAVING COUNT(*) > 1;
-- 3.2 有 Key 却没被迁过来的存量行
-- SELECT c.user_id, c.provider FROM user_ai_config c
--  LEFT JOIN user_ai_provider p
--         ON p.user_id = c.user_id AND p.provider = LOWER(TRIM(c.provider))
--  WHERE c.api_key_cipher IS NOT NULL AND p.id IS NULL;

-- ---------------------------------------------------------------------------
-- 4. 回滚 SQL（改回去用单 Provider 版本时执行）
-- ---------------------------------------------------------------------------
-- user_ai_config 全程没被删列、没被清空 Key，所以回滚只需丢掉新表：
--   DROP TABLE IF EXISTS `user_ai_provider`;
-- 回滚后旧代码读 user_ai_config.api_key_cipher / provider / base_url / model，
-- 看到的仍是迁移前那套值（迁移只做拷贝，没有改动源表）。
--
-- 注意两个不可逆点（真要回滚前先想清楚）：
--   1) 迁移之后在**新表**里新增/更换的 Key 会随 DROP 一起消失；
--   2) 用户切换过的默认通道也会丢失（旧表里永远是迁移前那一家）。
-- 如果只想停用而不是回滚：UPDATE user_ai_provider SET enabled = 0 WHERE ...;
