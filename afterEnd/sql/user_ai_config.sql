-- ============================================================================
-- T16 / P2 —— 用户自带 DeepSeek API Key 配置表
-- ----------------------------------------------------------------------------
-- 用途：每用户一条，存「用户自己的 Key（AES/GCM 加密后的密文）」与
--       「平台内置 Key 的一次免费额度是否已用」。
--
-- 执行方式（二选一）：
--   1) mysql -uroot -p smart_resume < user_ai_config.sql
--   2) 直接在 Navicat / IDEA 里打开本文件整段执行
--
-- 说明：
--   * 用 CREATE TABLE IF NOT EXISTS，**可以重复执行**，不会清掉已有用户的 Key。
--   * 真要重建表请手工执行下面这行（会连同所有人的 Key 一起删掉）：
--       -- DROP TABLE IF EXISTS `user_ai_config`;
--   * api_key_cipher 存的是 Base64(IV ‖ GCM密文)，**永远不存明文**；
--     加解密密钥来自 user-service 的配置项 app.crypto.key（环境变量 APP_CRYPTO_KEY）。
--   * free_used 是「一次性免费额度」：0=未用，1=已用。用完必须用户自带 Key。
--   * 本表在 user-service 所在库（smart_resume），与 sys_user 同库。
-- ============================================================================

SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `user_ai_config` (
  `id`             bigint       NOT NULL AUTO_INCREMENT                COMMENT '主键',
  `user_id`        bigint       NOT NULL                               COMMENT '用户ID（一用户一条）',
  `provider`       varchar(32)  NOT NULL DEFAULT 'deepseek'            COMMENT '服务商，默认 deepseek',
  `base_url`       varchar(255) NOT NULL DEFAULT 'https://api.deepseek.com' COMMENT '接口地址（OpenAI 兼容）',
  `model`          varchar(64)  NOT NULL DEFAULT 'deepseek-chat'       COMMENT '模型名',
  `api_key_cipher` varchar(512) NULL     DEFAULT NULL                  COMMENT '加密后的 API Key（Base64(IV||GCM密文)），绝不存明文；NULL=未填',
  `daily_quota`    int          NOT NULL DEFAULT 0                     COMMENT '每日调用上限，0=不限（用户自带 Key 时默认不限）',
  `used_today`     int          NOT NULL DEFAULT 0                     COMMENT '当日已用次数（跨天按 last_used_date 重置）',
  `last_used_date` date         NULL     DEFAULT NULL                  COMMENT '最近一次 AI 调用日期，用于跨天重置 used_today',
  `free_used`      tinyint      NOT NULL DEFAULT 0                     COMMENT '平台免费额度是否已用：0=未用, 1=已用',
  `created_at`     datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP     COMMENT '创建时间',
  `updated_at`     datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_user_id` (`user_id`) USING BTREE,
  CONSTRAINT `fk_ai_config_user` FOREIGN KEY (`user_id`) REFERENCES `sys_user` (`id`) ON DELETE CASCADE ON UPDATE RESTRICT
) ENGINE = InnoDB CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '用户 AI Key 配置表' ROW_FORMAT = Dynamic;
