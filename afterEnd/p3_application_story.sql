-- ============================================================================
-- T16 / P3 —— 求职管理面（投递流水线 + 经历素材库）建表脚本
-- ----------------------------------------------------------------------------
-- 需求出处：`E:\Ai记忆\9-14\T16-代码拓展-需求.md` 第 6 节（P3）
--
-- 执行方式（二选一）：
--   1) mysql -uroot -p123456 smart_resume < p3_application_story.sql
--   2) Navicat / IDEA 打开本文件整段执行
--
-- 说明：
--   * 全部用 CREATE TABLE IF NOT EXISTS，**可重复执行**，不会清掉已有数据。
--   * 库 = smart_resume（6 个服务共用同一个库）。
--   * 时间统一用 datetime；status_changed_at 是「本次状态何时变的」，平均停留时长靠它算。
--   * 状态列存**英文码**（PENDING/APPLIED/...），中文标签由 Java 常量类
--     com.smartrecruit.common.enums.ApplicationStatus 提供。
--     这样做的理由：中文直接进 WHERE / GROUP BY 容易踩连接层字符集的坑，
--     而「状态只能是这 7 个」这条约束由常量类统一收口，前端拿 label、库里存 code。
--
--   * 外键语义（有意不同，不是写错）：
--       - user_id → sys_user：ON DELETE CASCADE。删用户就该把他的投递一起清掉，
--         否则会留下指向已删用户的孤儿行，而管理端的「删除用户」也会被外键挡住。
--       - job_id  → job     ：ON DELETE RESTRICT。岗位被删不能让某个人的投递记录
--         **静默消失** —— 那是用户自己攒的流水线，不能因为后台删了个岗位就没了。
--         代价是删一个已有人投递的岗位会失败（与既有表 match_record 的行为一致）。
--
--   * 【为什么 application 上没有 (user_id, job_id) 唯一键】—— 这是有意为之，不是漏了：
--     去重分两层。第一层是**写入时拦截**（ApplicationService.create 发现同岗位
--     已存在就直接拒绝，返回"该岗位已在投递流水线中"）；第二层是**健康检查**
--     （GET /api/application/health 扫出同岗位重复行）。
--     如果加了唯一键，第二层就永远不会命中，也就无法证明它真的在工作；
--     而且真实场景里重复行往往来自"绕过接口直接写库/历史迁移"，
--     恰恰是唯一键建表之后才出现的。所以这里只建**普通**索引兜住查询。
-- ============================================================================

SET NAMES utf8mb4;

-- ----------------------------------------------------------------------------
-- 1. 投递流水线
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `application` (
  `id`                bigint       NOT NULL AUTO_INCREMENT                COMMENT '投递ID',
  `user_id`           bigint       NOT NULL                               COMMENT '求职者ID（sys_user.id）',
  `job_id`            bigint       NOT NULL                               COMMENT '岗位ID（job.id）',
  `match_id`          bigint       NULL     DEFAULT NULL                  COMMENT '来源匹配记录ID（match_record.id），手动加的投递为 NULL',
  `status`            varchar(16)  NOT NULL DEFAULT 'PENDING'             COMMENT '状态码：PENDING/APPLIED/VIEWED/INTERVIEWING/OFFER/REJECTED/IGNORED，只允许这 7 个',
  `source`            varchar(16)  NOT NULL DEFAULT 'MANUAL'              COMMENT '来源渠道码：RECOMMEND/FAVORITE/MANUAL，用于算各来源通过率',
  `applied_at`        datetime     NULL     DEFAULT NULL                  COMMENT '实际投出简历的时间；仍是"待投递"时为 NULL',
  `status_changed_at` datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP     COMMENT '当前状态是何时变成的（算平均停留时长的起点）',
  `note`              varchar(500) NULL     DEFAULT NULL                  COMMENT '备注（面试时间、联系方式等）',
  `created_at`        datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`        datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`) USING BTREE,
  KEY `idx_app_user_job` (`user_id`,`job_id`) USING BTREE              COMMENT '给去重查询与健康检查用；故意不是唯一键，理由见文件头',
  KEY `idx_app_user_status` (`user_id`,`status`) USING BTREE,
  KEY `idx_app_status` (`status`) USING BTREE                          COMMENT '漏斗 GROUP BY status 走这条',
  KEY `idx_app_source` (`source`) USING BTREE,
  KEY `idx_app_status_changed` (`status_changed_at`) USING BTREE        COMMENT '健康检查扫"长时间无更新"走这条',
  KEY `fk_app_job` (`job_id`) USING BTREE,
  CONSTRAINT `fk_app_user` FOREIGN KEY (`user_id`) REFERENCES `sys_user` (`id`) ON DELETE CASCADE ON UPDATE RESTRICT,
  CONSTRAINT `fk_app_job`  FOREIGN KEY (`job_id`)  REFERENCES `job` (`id`)      ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC COMMENT='投递流水线表（T16/P3）';

-- ----------------------------------------------------------------------------
-- 2. 经历素材库（STAR）
-- ----------------------------------------------------------------------------
-- 定位：**面向在校生**的个人经历素材库 —— 课程项目 / 竞赛 / 实习 / 毕设本身，
--       每个素材用 STAR（Situation-Task-Action-Result）+ Reflection 结构化存下来，
--       求职时按"要回答哪类问题"取用。它**不是**"面试故事库"，
--       所以 question_type 的取值围绕"在校经历能被问到的角度"来定，
--       而不是"你面试过几次"。
--
-- 关于 AI 草稿：
--   * 允许从简历的工作/项目经历**半自动生成草稿**（调 DeepSeek），
--     但草稿只存在于接口响应里，**不入库**；
--   * 只有用户在前端确认提交后，才走 POST /api/story 落库，
--     并且必须带 confirmed=true，否则接口直接拒绝 —— 库里 **不存在**未经确认的内容。
--   * origin 记来源（AI_DRAFT / MANUAL），confirmed_at 记确认时刻，
--     两者一起让"这条是我写的还是 AI 编的"永远可追溯。
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `interview_story` (
  `id`               bigint       NOT NULL AUTO_INCREMENT               COMMENT '素材ID',
  `user_id`          bigint       NOT NULL                              COMMENT '所属用户（sys_user.id）',
  `title`            varchar(80)  NOT NULL                              COMMENT '素材标题，如"毕设：岗位筛选与推荐系统"',
  `question_type`    varchar(32)  NOT NULL                              COMMENT '能回答哪类问题，取值见 StoryQuestionType 常量类',
  `situation`        text         NULL     DEFAULT NULL                 COMMENT 'STAR - S 情境：当时是什么背景',
  `task`             text         NULL     DEFAULT NULL                 COMMENT 'STAR - T 任务：你要解决什么问题',
  `action`           text         NULL     DEFAULT NULL                 COMMENT 'STAR - A 行动：你具体做了什么（关键，不许空）',
  `result`           text         NULL     DEFAULT NULL                 COMMENT 'STAR - R 结果：可量化的产出',
  `reflection`       text         NULL     DEFAULT NULL                 COMMENT '复盘：重来一次会怎么改',
  `tags`             varchar(255) NULL     DEFAULT NULL                 COMMENT '标签，逗号分隔，如"Java,微服务,团队协作"',
  `origin`           varchar(16)  NOT NULL DEFAULT 'MANUAL'             COMMENT '来源：MANUAL=用户手写，AI_DRAFT=AI 草稿经用户确认后采纳',
  `source_resume_id` bigint       NULL     DEFAULT NULL                 COMMENT 'AI 草稿取自哪份简历（resume.id），手写为 NULL',
  `confirmed_at`     datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP     COMMENT '用户确认入库的时刻（AI 草稿必须经确认才可能出现在本表）',
  `created_at`       datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at`       datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`) USING BTREE,
  KEY `idx_story_user_type` (`user_id`,`question_type`) USING BTREE,
  KEY `idx_story_user_updated` (`user_id`,`updated_at`) USING BTREE,
  CONSTRAINT `fk_story_user` FOREIGN KEY (`user_id`) REFERENCES `sys_user` (`id`) ON DELETE CASCADE ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC COMMENT='经历素材库 STAR（T16/P3，面向在校生）';
