-- ============================================================
-- T16 P0 演示数据：一份可复现的求职者简历
-- ------------------------------------------------------------
-- 为什么需要这个文件：
--   `resume` 表在 T16 开始前是 **0 行**，而 P0 的核心接口
--   `POST /api/match/recommend` 必须以 resumeId 为入口。
--   没有简历数据，这个接口无法被真实验证，MatchRecommend.vue
--   也永远只会显示"还没有上传简历"。所以这里造一份可复现的
--   演示简历，把链路打通。
--
-- 数据来源：完全依据真实用户（湖南科技职业学院 / Java 方向）
--   的背景构造，技能标签全部取自 `skill_tag` 表里已存在的行，
--   不新造任何标签。
--
-- 幂等：重复执行会先删掉 resume_id=1 的关联行再重建，可反复跑。
-- 执行：mysql -uroot -p123456 smart_resume < t16_demo_resume_seed.sql
--
-- 回滚（T16 演示结束后如需清空）：
--   DELETE FROM resume_skill          WHERE resume_id = 1;
--   DELETE FROM resume_education      WHERE resume_id = 1;
--   DELETE FROM resume_work_experience WHERE resume_id = 1;
--   DELETE FROM resume                WHERE id = 1;
-- ============================================================

SET NAMES utf8mb4;

DELETE FROM resume_skill           WHERE resume_id = 1;
DELETE FROM resume_education       WHERE resume_id = 1;
DELETE FROM resume_work_experience WHERE resume_id = 1;
DELETE FROM resume                 WHERE id = 1;

-- ---------- 简历主表 ----------
-- parse_status=1 表示"解析成功"，前端 MatchRecommend.vue 会校验这个状态。
-- 之所以直接写成已解析，是因为走真实上传 + DeepSeek 解析会消耗 AI 额度，
-- 而 T16 P0 只关心匹配链路，不关心解析链路（解析链路已有 /upload 覆盖）。
INSERT INTO resume
    (id, user_id, version, file_url, parse_status, full_name, email, phone,
     summary, expected_city, expected_salary, created_at, updated_at)
VALUES
    (1, 5, 1, NULL, 1, '龙威屹', 'longweiyi@demo.local', '13800138000',
     'Java 后端开发方向。熟练掌握 Java、Spring、SpringCloud、MyBatis，熟悉 MySQL 数据库设计与 SQL 优化，'
     '了解 Redis 缓存、Kafka 消息队列与 Docker、Nginx 的部署运维，具备 Vue 前端开发能力。'
     '在校期间完成外卖点餐平台、图书管理系统、蛋糕商城三个项目，其中外卖平台采用 Spring Cloud Alibaba 微服务架构。'
     '期望在长沙从事 Java 后端开发工作。',
     '长沙', '15-30K', NOW(), NOW());

-- ---------- 技能关联 ----------
-- skill_id 全部引用 skill_tag 现有行：
--   1=Java 2=MySQL 3=Spring 10=SpringCloud 11=Kafka 12=Redis 14=MyBatis
--   19=Python 64=vue 76=Nginx 77=Docker
INSERT INTO resume_skill (resume_id, skill_id) VALUES
    (1, 1), (1, 2), (1, 3), (1, 10), (1, 11), (1, 12),
    (1, 14), (1, 19), (1, 64), (1, 76), (1, 77);

-- ---------- 教育经历 ----------
INSERT INTO resume_education (resume_id, school_name, degree, major, duration, description)
VALUES
    (1, '湖南科技职业学院', '大专', 'Java 企业应用开发', '2024-09 ~ 2027-06',
     '主修 Java 程序设计、数据库原理、Spring 框架、Linux 系统管理等课程。');

-- ---------- 工作/实习经历 ----------
-- 只写一段在校实训经历，保证 P1 的"经验匹配"维度有可解释的输入。
INSERT INTO resume_work_experience (resume_id, company_name, position, duration, description)
VALUES
    (1, '校内实训基地', 'Java 开发实习生', '2025-09 ~ 2026-01',
     '参与云外卖平台的后端开发，负责订单、用户两个微服务的接口实现与联调，使用 SpringBoot + MyBatis-Plus + MySQL。');
