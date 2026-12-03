/*
 Navicat MySQL Data Transfer

 Source Server         : Qdy
 Source Server Type    : MySQL
 Source Server Version : 90001
 Source Host           : localhost:3306
 Source Schema         : smart_resume

 Target Server Type    : MySQL
 Target Server Version : 90001
 File Encoding         : 65001

 Date: 28/06/2026 16:29:57
*/

SET NAMES utf8mb4;
SET FOREIGN_KEY_CHECKS = 0;

-- ----------------------------
-- Table structure for job
-- ----------------------------
DROP TABLE IF EXISTS `job`;
CREATE TABLE `job`  (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '职位ID',
  `source` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '来源网站',
  `source_url` varchar(2048) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '原始链接',
  `title` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL COMMENT '职位名称',
  `company_name` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '公司名称',
  `city` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '城市',
  `salary_range` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '薪资范围',
  `experience_required` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '经验要求',
  `education_required` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '学历要求',
  `welfare` varchar(1000) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL,
  `description` text CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL COMMENT '职位描述',
  `raw_text` text CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL,
  `status` tinyint NOT NULL DEFAULT 1 COMMENT '状态：1=有效, 0=失效',
  `published_at` datetime(0) NULL DEFAULT NULL COMMENT '职位发布时间',
  `created_at` datetime(0) NOT NULL DEFAULT CURRENT_TIMESTAMP(0),
  `updated_at` datetime(0) NOT NULL DEFAULT CURRENT_TIMESTAMP(0) ON UPDATE CURRENT_TIMESTAMP(0),
  PRIMARY KEY (`id`) USING BTREE,
  INDEX `idx_source_url`(`source_url`(255)) USING BTREE,
  INDEX `idx_city_title`(`city`, `title`) USING BTREE,
  INDEX `idx_status_pub`(`status`, `published_at`) USING BTREE
) ENGINE = InnoDB AUTO_INCREMENT = 8 CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '职位表' ROW_FORMAT = Dynamic;

-- ----------------------------
-- Records of job
-- ----------------------------
INSERT INTO `job` VALUES (3, 'Boss直聘', NULL, 'Java开发工程师', '法本', '长沙', '8-9K', '3-5年', '大专', '节日福利,五险一金,零食下午茶,带薪年假,企业文化', 'Java开发工程师/8:30-17:30/周末双休，计算机软件行业，10000人以上规模，已上企业', 'warning: VIRTUAL_ENV=E:\\SHUJV\\demo\\.venv does not match the project environment path .venv and will be ignored; use --active to target the active environment instead\n(.venv) PS E:\\SHUJV\\demo\\boss-agent-cli> uv run boss --json search \"java工程师\" --city 长沙 --page 1\n(node:32060) [DEP0169] DeprecationWarning: url.parse() behavior is not standardized and prone to errors that have security implications. Use the WHATWG URL API instead. CVEs are not issued for url.parse() vulnerabilities.\n(Use node --trace-deprecation ... to show where the warning was created)\n{\"ok\": true, \"schema_version\": \"1.0\", \"command\": \"search\", \"data\": [{\"job_id\": \"2cb03faa430f45b50nd-3NS9EFJS\", \"title\": \"Java开发工程师/8:30-17:30/周末双休\", \"company\": \"法本\", \"salary\": \"8-9K\", \"city\": \"长沙\", \"district\": \"岳麓区\", \"experience\":\n \"3-5年\", \"education\": \"大专\", \"skills\": [\"Java\", \"不接受居家办公\", \"大型互联网项目\", \"MyBatis\", \"Redis\"], \"welfare\": [\"节日福利\", \"五险一金\", \"零食下午茶\", \"带薪年假\", \"企业文化\"], \"industry\": \"计算机软件\", \"scale\": \"10000人以上\", \"stage\": \"已上\n\", \"boss_name', 1, NULL, '2026-06-26 16:50:18', '2026-06-26 16:50:18');
INSERT INTO `job` VALUES (4, 'Boss直聘', NULL, 'Java /Python开发工程师  业务稳定', '华为', '长沙', '15-30K·15薪', '经验不限', '本科', '意外险,节日福利,法定节假日三薪,定期体检,补充医疗保险,员工旅游,保底工资,企业年金,免费班车,夜班补助,股票期权,绩效奖金,团建聚餐,带薪年假,年终奖,节假日加班费,交通补助,加班补助,零食下午茶,五险一金', 'Java /Python开发工程师  业务稳定，计算机软件行业，10000人以上规模，不需要融资企业', 'warning: VIRTUAL_ENV=E:\\SHUJV\\demo\\.venv does not match the project environment path .venv and will be ignored; use --active to target the active environment instead\n(.venv) PS E:\\SHUJV\\demo\\boss-agent-cli> uv run boss --json search \"java工程师\" --city 长沙 --page 1\n(node:32060) [DEP0169] DeprecationWarning: url.parse() behavior is not standardized and prone to errors that have security implications. Use the WHATWG URL API instead. CVEs are not issued for url.parse() vulnerabilities.\n(Use node --trace-deprecation ... to show where the warning was created)\n{\"ok\": true, \"schema_version\": \"1.0\", \"command\": \"search\", \"data\": [{\"job_id\": \"2cb03faa430f45b50nd-3NS9EFJS\", \"title\": \"Java开发工程师/8:30-17:30/周末双休\", \"company\": \"法本\", \"salary\": \"8-9K\", \"city\": \"长沙\", \"district\": \"岳麓区\", \"experience\":\n \"3-5年\", \"education\": \"大专\", \"skills\": [\"Java\", \"不接受居家办公\", \"大型互联网项目\", \"MyBatis\", \"Redis\"], \"welfare\": [\"节日福利\", \"五险一金\", \"零食下午茶\", \"带薪年假\", \"企业文化\"], \"industry\": \"计算机软件\", \"scale\": \"10000人以上\", \"stage\": \"已上\n\", \"boss_name', 1, NULL, '2026-06-26 16:50:18', '2026-06-26 16:50:18');
INSERT INTO `job` VALUES (5, 'Boss直聘', NULL, '初级java软件开发工程师', '优网', '长沙', '5-8K', '1-3年', '大专', '加班补助,意外险,五险一金,员工旅游,绩效奖金,团建聚餐', '初级java软件开发工程师，互联网行业，100-499人规模，未融资企业', 'warning: VIRTUAL_ENV=E:\\SHUJV\\demo\\.venv does not match the project environment path .venv and will be ignored; use --active to target the active environment instead\n(.venv) PS E:\\SHUJV\\demo\\boss-agent-cli> uv run boss --json search \"java工程师\" --city 长沙 --page 1\n(node:32060) [DEP0169] DeprecationWarning: url.parse() behavior is not standardized and prone to errors that have security implications. Use the WHATWG URL API instead. CVEs are not issued for url.parse() vulnerabilities.\n(Use node --trace-deprecation ... to show where the warning was created)\n{\"ok\": true, \"schema_version\": \"1.0\", \"command\": \"search\", \"data\": [{\"job_id\": \"2cb03faa430f45b50nd-3NS9EFJS\", \"title\": \"Java开发工程师/8:30-17:30/周末双休\", \"company\": \"法本\", \"salary\": \"8-9K\", \"city\": \"长沙\", \"district\": \"岳麓区\", \"experience\":\n \"3-5年\", \"education\": \"大专\", \"skills\": [\"Java\", \"不接受居家办公\", \"大型互联网项目\", \"MyBatis\", \"Redis\"], \"welfare\": [\"节日福利\", \"五险一金\", \"零食下午茶\", \"带薪年假\", \"企业文化\"], \"industry\": \"计算机软件\", \"scale\": \"10000人以上\", \"stage\": \"已上\n\", \"boss_name', 1, NULL, '2026-06-26 16:50:18', '2026-06-26 16:50:18');
INSERT INTO `job` VALUES (6, 'Boss直聘', NULL, 'Java开发实习工程师', '望桥', '长沙', '3-8K', '5-10年', '大专', '', 'Java开发实习工程师，计算机软件行业，20-99人规模，企业', 'warning: VIRTUAL_ENV=E:\\SHUJV\\demo\\.venv does not match the project environment path .venv and will be ignored; use --active to target the active environment instead\n(.venv) PS E:\\SHUJV\\demo\\boss-agent-cli> uv run boss --json search \"java工程师\" --city 长沙 --page 1\n(node:32060) [DEP0169] DeprecationWarning: url.parse() behavior is not standardized and prone to errors that have security implications. Use the WHATWG URL API instead. CVEs are not issued for url.parse() vulnerabilities.\n(Use node --trace-deprecation ... to show where the warning was created)\n{\"ok\": true, \"schema_version\": \"1.0\", \"command\": \"search\", \"data\": [{\"job_id\": \"2cb03faa430f45b50nd-3NS9EFJS\", \"title\": \"Java开发工程师/8:30-17:30/周末双休\", \"company\": \"法本\", \"salary\": \"8-9K\", \"city\": \"长沙\", \"district\": \"岳麓区\", \"experience\":\n \"3-5年\", \"education\": \"大专\", \"skills\": [\"Java\", \"不接受居家办公\", \"大型互联网项目\", \"MyBatis\", \"Redis\"], \"welfare\": [\"节日福利\", \"五险一金\", \"零食下午茶\", \"带薪年假\", \"企业文化\"], \"industry\": \"计算机软件\", \"scale\": \"10000人以上\", \"stage\": \"已上\n\", \"boss_name', 1, NULL, '2026-06-26 16:50:18', '2026-06-26 16:50:18');
INSERT INTO `job` VALUES (7, 'Boss直聘', NULL, '软件Java工程师', '拓保软件', '长沙', '9-10K', '5-10年', '大专', '生日福利,节日福利,餐补,意外险,全勤奖,带薪年假,加班补助,绩效奖金,五险一金,底薪加提成,定期体检,零食下午茶,员工旅游,有无线网,补充医疗保险,保底工资,体检,团建旅游', '软件Java工程师，计算机软件行业，1000-9999人规模，不需要融资企业', 'warning: VIRTUAL_ENV=E:\\SHUJV\\demo\\.venv does not match the project environment path .venv and will be ignored; use --active to target the active environment instead\n(.venv) PS E:\\SHUJV\\demo\\boss-agent-cli> uv run boss --json search \"java工程师\" --city 长沙 --page 1\n(node:32060) [DEP0169] DeprecationWarning: url.parse() behavior is not standardized and prone to errors that have security implications. Use the WHATWG URL API instead. CVEs are not issued for url.parse() vulnerabilities.\n(Use node --trace-deprecation ... to show where the warning was created)\n{\"ok\": true, \"schema_version\": \"1.0\", \"command\": \"search\", \"data\": [{\"job_id\": \"2cb03faa430f45b50nd-3NS9EFJS\", \"title\": \"Java开发工程师/8:30-17:30/周末双休\", \"company\": \"法本\", \"salary\": \"8-9K\", \"city\": \"长沙\", \"district\": \"岳麓区\", \"experience\":\n \"3-5年\", \"education\": \"大专\", \"skills\": [\"Java\", \"不接受居家办公\", \"大型互联网项目\", \"MyBatis\", \"Redis\"], \"welfare\": [\"节日福利\", \"五险一金\", \"零食下午茶\", \"带薪年假\", \"企业文化\"], \"industry\": \"计算机软件\", \"scale\": \"10000人以上\", \"stage\": \"已上\n\", \"boss_name', 1, NULL, '2026-06-26 16:50:19', '2026-06-28 16:26:19');
INSERT INTO `job` VALUES (8, 'Boss直聘', NULL, 'JAVA初级全栈工程师', '海新屹科技', '长沙', '4-6K·13薪', '1-3年', '本科', '年终奖,五险一金,节日福利,带薪年假', 'JAVA初级全栈工程师，计算机软件行业，0-20人规模，未融资企业', 'warning: VIRTUAL_ENV=E:\\SHUJV\\demo\\.venv does not match the project environment path .venv and will be ignored; use --active to target the active environment instead\n(.venv) PS E:\\SHUJV\\demo\\boss-agent-cli> uv run boss --json search \"java工程师\" --city 长沙 --page 1\n(node:32060) [DEP0169] DeprecationWarning: url.parse() behavior is not standardized and prone to errors that have security implications. Use the WHATWG URL API instead. CVEs are not issued for url.parse() vulnerabilities.\n(Use node --trace-deprecation ... to show where the warning was created)\n{\"ok\": true, \"schema_version\": \"1.0\", \"command\": \"search\", \"data\": [{\"job_id\": \"2cb03faa430f45b50nd-3NS9EFJS\", \"title\": \"Java开发工程师/8:30-17:30/周末双休\", \"company\": \"法本\", \"salary\": \"8-9K\", \"city\": \"长沙\", \"district\": \"岳麓区\", \"experience\":\n \"3-5年\", \"education\": \"大专\", \"skills\": [\"Java\", \"不接受居家办公\", \"大型互联网项目\", \"MyBatis\", \"Redis\"], \"welfare\": [\"节日福利\", \"五险一金\", \"零食下午茶\", \"带薪年假\", \"企业文化\"], \"industry\": \"计算机软件\", \"scale\": \"10000人以上\", \"stage\": \"已上\n\", \"boss_name', 1, NULL, '2026-06-26 16:50:19', '2026-06-26 16:50:19');

-- ----------------------------
-- Table structure for job_skill
-- ----------------------------
DROP TABLE IF EXISTS `job_skill`;
CREATE TABLE `job_skill`  (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `job_id` bigint NOT NULL COMMENT '职位ID',
  `skill_id` bigint NOT NULL COMMENT '技能ID',
  `weight` int NOT NULL DEFAULT 1 COMMENT '技能权重',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_job_skill`(`job_id`, `skill_id`) USING BTREE,
  INDEX `idx_skill_id`(`skill_id`) USING BTREE,
  CONSTRAINT `fk_js_job` FOREIGN KEY (`job_id`) REFERENCES `job` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_js_skill` FOREIGN KEY (`skill_id`) REFERENCES `skill_tag` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE = InnoDB AUTO_INCREMENT = 44 CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '职位-技能要求表' ROW_FORMAT = Dynamic;

-- ----------------------------
-- Records of job_skill
-- ----------------------------
INSERT INTO `job_skill` VALUES (7, 3, 1, 1);
INSERT INTO `job_skill` VALUES (8, 3, 3, 1);
INSERT INTO `job_skill` VALUES (9, 3, 5, 1);
INSERT INTO `job_skill` VALUES (10, 4, 1, 1);
INSERT INTO `job_skill` VALUES (11, 4, 80, 1);
INSERT INTO `job_skill` VALUES (12, 4, 79, 1);
INSERT INTO `job_skill` VALUES (13, 4, 114, 1);
INSERT INTO `job_skill` VALUES (14, 4, 35, 1);
INSERT INTO `job_skill` VALUES (15, 4, 115, 1);
INSERT INTO `job_skill` VALUES (16, 4, 102, 1);
INSERT INTO `job_skill` VALUES (17, 4, 25, 1);
INSERT INTO `job_skill` VALUES (18, 5, 1, 1);
INSERT INTO `job_skill` VALUES (19, 5, 11, 1);
INSERT INTO `job_skill` VALUES (20, 5, 23, 1);
INSERT INTO `job_skill` VALUES (21, 5, 29, 1);
INSERT INTO `job_skill` VALUES (22, 5, 116, 1);
INSERT INTO `job_skill` VALUES (23, 6, 1, 1);
INSERT INTO `job_skill` VALUES (24, 6, 3, 1);
INSERT INTO `job_skill` VALUES (25, 6, 12, 1);
INSERT INTO `job_skill` VALUES (26, 6, 11, 1);
INSERT INTO `job_skill` VALUES (27, 6, 4, 1);
INSERT INTO `job_skill` VALUES (28, 7, 1, 1);
INSERT INTO `job_skill` VALUES (29, 7, 18, 1);
INSERT INTO `job_skill` VALUES (30, 7, 12, 1);
INSERT INTO `job_skill` VALUES (31, 7, 4, 1);
INSERT INTO `job_skill` VALUES (32, 7, 5, 1);
INSERT INTO `job_skill` VALUES (33, 7, 27, 1);
INSERT INTO `job_skill` VALUES (34, 8, 1, 1);
INSERT INTO `job_skill` VALUES (35, 8, 20, 1);
INSERT INTO `job_skill` VALUES (36, 8, 12, 1);
INSERT INTO `job_skill` VALUES (37, 8, 94, 1);
INSERT INTO `job_skill` VALUES (38, 8, 5, 1);
INSERT INTO `job_skill` VALUES (39, 8, 11, 1);
INSERT INTO `job_skill` VALUES (40, 8, 18, 1);
INSERT INTO `job_skill` VALUES (41, 8, 4, 1);
INSERT INTO `job_skill` VALUES (42, 8, 91, 1);
INSERT INTO `job_skill` VALUES (43, 8, 3, 1);

-- ----------------------------
-- Table structure for match_record
-- ----------------------------
DROP TABLE IF EXISTS `match_record`;
CREATE TABLE `match_record`  (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '匹配ID',
  `user_id` bigint NOT NULL COMMENT '求职者ID',
  `resume_id` bigint NOT NULL COMMENT '简历ID',
  `job_id` bigint NOT NULL COMMENT '职位ID',
  `match_score` decimal(5, 2) NULL DEFAULT NULL COMMENT '匹配得分 0-100',
  `score_detail` json NULL COMMENT '评分详情',
  `is_favorite` tinyint NOT NULL DEFAULT 0 COMMENT '是否收藏',
  `is_ignored` tinyint NOT NULL DEFAULT 0 COMMENT '是否忽略',
  `created_at` datetime(0) NOT NULL DEFAULT CURRENT_TIMESTAMP(0),
  `updated_at` datetime(0) NOT NULL DEFAULT CURRENT_TIMESTAMP(0) ON UPDATE CURRENT_TIMESTAMP(0),
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_user_resume_job`(`user_id`, `resume_id`, `job_id`) USING BTREE,
  INDEX `idx_user_time`(`user_id`, `created_at`) USING BTREE,
  INDEX `fk_mr_resume`(`resume_id`) USING BTREE,
  INDEX `fk_mr_job`(`job_id`) USING BTREE,
  CONSTRAINT `fk_mr_job` FOREIGN KEY (`job_id`) REFERENCES `job` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_mr_resume` FOREIGN KEY (`resume_id`) REFERENCES `resume` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_mr_user` FOREIGN KEY (`user_id`) REFERENCES `sys_user` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE = InnoDB AUTO_INCREMENT = 1 CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '匹配记录表' ROW_FORMAT = Dynamic;

-- ----------------------------
-- Records of match_record
-- ----------------------------

-- ----------------------------
-- Table structure for password_reset_token
-- ----------------------------
DROP TABLE IF EXISTS `password_reset_token`;
CREATE TABLE `password_reset_token`  (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `user_id` bigint NOT NULL COMMENT '用户ID',
  `token` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL COMMENT '重置令牌',
  `expires_at` datetime(0) NOT NULL COMMENT '过期时间（建议1小时内）',
  `used` tinyint NOT NULL DEFAULT 0 COMMENT '是否已使用：0=否, 1=是',
  `created_at` datetime(0) NOT NULL DEFAULT CURRENT_TIMESTAMP(0),
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_token`(`token`) USING BTREE,
  INDEX `idx_user_id`(`user_id`) USING BTREE,
  CONSTRAINT `fk_rst_user` FOREIGN KEY (`user_id`) REFERENCES `sys_user` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE = InnoDB AUTO_INCREMENT = 6 CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '密码重置令牌表' ROW_FORMAT = Dynamic;

-- ----------------------------
-- Records of password_reset_token
-- ----------------------------
INSERT INTO `password_reset_token` VALUES (1, 4, '2c7b5b83e3c44f91832bb02f20e10a7c', '2026-06-21 23:32:32', 1, '2026-06-21 22:32:32');
INSERT INTO `password_reset_token` VALUES (2, 4, '2b9154ea53d345098ca3f3944d92e2a3', '2026-06-21 23:34:30', 0, '2026-06-21 22:34:30');
INSERT INTO `password_reset_token` VALUES (3, 4, '55bd1e6112024c1c92b98e3840672b79', '2026-06-21 23:39:42', 0, '2026-06-21 22:39:42');
INSERT INTO `password_reset_token` VALUES (4, 4, '3f178e42488e4fa0b2d582aae1bb5593', '2026-06-21 23:49:33', 0, '2026-06-21 22:49:33');
INSERT INTO `password_reset_token` VALUES (5, 4, '91849c75a98a4bc3adfd962acdb87ede', '2026-06-21 23:53:50', 0, '2026-06-21 22:53:50');
INSERT INTO `password_reset_token` VALUES (6, 4, '9fe88f19e9114dfb89888eacf1d1d96a', '2026-06-26 18:08:31', 1, '2026-06-26 17:08:31');

-- ----------------------------
-- Table structure for resume
-- ----------------------------
DROP TABLE IF EXISTS `resume`;
CREATE TABLE `resume`  (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '简历ID',
  `user_id` bigint NOT NULL COMMENT '所属用户ID',
  `version` int NOT NULL DEFAULT 1 COMMENT '版本号',
  `file_url` varchar(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '原始简历文件OSS地址',
  `parse_status` tinyint NOT NULL DEFAULT 0 COMMENT '解析状态：0=解析中, 1=成功, 2=失败',
  `error_message` varchar(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '解析失败原因',
  `full_name` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '姓名',
  `email` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '简历中的邮箱',
  `phone` varchar(11) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '简历中的电话',
  `summary` text CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL COMMENT '自我评价',
  `expected_city` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '期望城市',
  `expected_salary` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '期望薪资',
  `created_at` datetime(0) NOT NULL DEFAULT CURRENT_TIMESTAMP(0),
  `updated_at` datetime(0) NOT NULL DEFAULT CURRENT_TIMESTAMP(0) ON UPDATE CURRENT_TIMESTAMP(0),
  PRIMARY KEY (`id`) USING BTREE,
  INDEX `idx_user_id`(`user_id`) USING BTREE,
  INDEX `idx_parse_status`(`parse_status`) USING BTREE,
  CONSTRAINT `fk_resume_user` FOREIGN KEY (`user_id`) REFERENCES `sys_user` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE = InnoDB AUTO_INCREMENT = 21 CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '简历主表' ROW_FORMAT = Dynamic;

-- ----------------------------
-- Records of resume
-- ----------------------------
INSERT INTO `resume` (id,user_id,version,file_url,parse_status,full_name,email,phone,summary,expected_city,expected_salary,created_at,updated_at) VALUES (19, 5, 1, 'https://yujinnian.oss-cn-guangzhou.aliyuncs.com/resumes/22b53573-f6b5-478a-b0a3-9f6dfbf24943.pdf', 1, '范志豪', 'Qdy552618@163.com', '13800138001', '实践经验：丰富的领导，组织，策划，管理，沟通，合作，学习，创新能力。职业技能：精通Java，具备良好的面向对象编程思想；精通MySOL数据库管理，熟悉SOL语句的。', '湖南长沙市', NULL, '2026-06-25 21:03:06', '2026-06-25 21:03:25');
INSERT INTO `resume` (id,user_id,version,file_url,parse_status,full_name,email,phone,summary,expected_city,expected_salary,created_at,updated_at) VALUES (21, 2, 1, 'https://yujinnian.oss-cn-guangzhou.aliyuncs.com/resumes/84d61966-adac-4b17-9a47-318a38011f4c.pdf', 1, '范志豪', 'Qdy552618@163.com', '13800138001', '实践经验：丰富的领导、组织、策划、管理、沟通、合作、学习、创新能力。职业技能：精通Java，具备良好的面向对象编程思想，精通MySQL数据库管理，熟悉SQL语句的', '湖南长沙市', NULL, '2026-06-26 17:03:32', '2026-06-26 17:03:52');

-- ----------------------------
-- Table structure for resume_education
-- ----------------------------
DROP TABLE IF EXISTS `resume_education`;
CREATE TABLE `resume_education`  (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `resume_id` bigint NOT NULL COMMENT '简历ID',
  `school_name` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '学校名称',
  `degree` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '学历',
  `major` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '专业',
  `duration` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '就读时间',
  `description` text CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL COMMENT '在校经历描述',
  PRIMARY KEY (`id`) USING BTREE,
  INDEX `idx_resume_id`(`resume_id`) USING BTREE,
  CONSTRAINT `fk_edu_resume` FOREIGN KEY (`resume_id`) REFERENCES `resume` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE = InnoDB AUTO_INCREMENT = 6 CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '教育经历表' ROW_FORMAT = Dynamic;

-- ----------------------------
-- Records of resume_education
-- ----------------------------
INSERT INTO `resume_education` VALUES (4, 19, '湖南科技职业学院软件学院', '专科', '软件技术', '2024.09-2027.06', '主修课程：面向对象程序设计、软件建测试、Docker容器技术、Java EE企业开发。荣誉：获得校奖学金一次。');
INSERT INTO `resume_education` VALUES (6, 21, '湖南科技职业学院软件学院', '专科', '软件技术', '2024.09-2027.06', '主修课程：面向对象程序设计、软件建测试、Docker容器技术、Java EE企业开发。荣誉：获得校奖学金一次');

-- ----------------------------
-- Table structure for resume_skill
-- ----------------------------
DROP TABLE IF EXISTS `resume_skill`;
CREATE TABLE `resume_skill`  (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `resume_id` bigint NOT NULL COMMENT '简历ID',
  `skill_id` bigint NOT NULL COMMENT '技能ID',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_resume_skill`(`resume_id`, `skill_id`) USING BTREE,
  INDEX `idx_skill_id`(`skill_id`) USING BTREE,
  CONSTRAINT `fk_rs_resume` FOREIGN KEY (`resume_id`) REFERENCES `resume` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_rs_skill` FOREIGN KEY (`skill_id`) REFERENCES `skill_tag` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE = InnoDB AUTO_INCREMENT = 31 CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '简历-技能关联表' ROW_FORMAT = Dynamic;

-- ----------------------------
-- Records of resume_skill
-- ----------------------------
INSERT INTO `resume_skill` VALUES (11, 19, 1);
INSERT INTO `resume_skill` VALUES (12, 19, 2);
INSERT INTO `resume_skill` VALUES (13, 19, 3);
INSERT INTO `resume_skill` VALUES (14, 19, 4);
INSERT INTO `resume_skill` VALUES (15, 19, 5);
INSERT INTO `resume_skill` VALUES (16, 19, 6);
INSERT INTO `resume_skill` VALUES (17, 19, 7);
INSERT INTO `resume_skill` VALUES (25, 21, 1);
INSERT INTO `resume_skill` VALUES (26, 21, 2);
INSERT INTO `resume_skill` VALUES (27, 21, 3);
INSERT INTO `resume_skill` VALUES (28, 21, 4);
INSERT INTO `resume_skill` VALUES (29, 21, 5);
INSERT INTO `resume_skill` VALUES (30, 21, 6);
INSERT INTO `resume_skill` VALUES (31, 21, 7);

-- ----------------------------
-- Table structure for resume_work_experience
-- ----------------------------
DROP TABLE IF EXISTS `resume_work_experience`;
CREATE TABLE `resume_work_experience`  (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `resume_id` bigint NOT NULL COMMENT '简历ID',
  `company_name` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '公司名称',
  `position` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '职位',
  `duration` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '工作时间',
  `description` text CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL COMMENT '工作内容描述',
  PRIMARY KEY (`id`) USING BTREE,
  INDEX `idx_resume_id`(`resume_id`) USING BTREE,
  CONSTRAINT `fk_work_resume` FOREIGN KEY (`resume_id`) REFERENCES `resume` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE = InnoDB AUTO_INCREMENT = 13 CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '工作经历表' ROW_FORMAT = Dynamic;

-- ----------------------------
-- Records of resume_work_experience
-- ----------------------------
INSERT INTO `resume_work_experience` VALUES (8, 19, '云领睿派科技有限责任公司', '小程序全栈负责人', '2026.05-2026.07', '项目名称：校园代理与商品分销一体化平台（小程序）。技术栈：Java-阿里 EasyExcel。协作工具：飞书（项目文档进度协作版本控制）。个人职责：负责产品管理模块，实现多级分类、上下架管理的设计。小程序端全栈开发：独立完成该端从接口设计、后端开发到前端实现的全部接口及全部页面，实现微信授权、材料审核等完整功能；封装通用图片上传组件，支持预览、删除、重传与阿里对接，实现手机号、图片大小等前端实时校验；通过飞书同步进度、编写文档进行分支管理与代码协作。项目成果：项目按时通过甲方验收并正式上线，稳定运行至今（预计）。技术成果：完成性能压测，小程序端平均页面加载时间<1.5秒，核心接口响应时间<200ms，支持多用户同时在线；小程序端完成开发与自测，编写接口文档。');
INSERT INTO `resume_work_experience` VALUES (9, 19, '湖南省郴州市某水果店', '店员兼运营', '2024.06-2024.09', '负责门店日常销售与客户线上服务，承担线上运营工作，撰写朋友圈推广文案；负责线上订单全流程处理，从接单、打包到发货对接全程负责。');
INSERT INTO `resume_work_experience` VALUES (12, 21, '云领睿派科技有限责任公司', '小程序全栈负责人', '2026.05-2026.07', '项目名称：校园代理与商品分销一体化平台(小程序)。技术栈：Java-阿里 EasyExcel。协作工具：飞书（项目文档进度协作版本控制）。个人职责：张Y-产品管理模块，实现多级分类、上下架管理的设计。小程序端全栈开发：独立完成该端从接口设计、后端开发到前端实现的全部页面，实现微信授权、材料审核等完整功能，封装通用图片上传组件，支持预览、删除、重传与阿里对接，实现手机号、图片大小等前端实时校验；通过飞书同步进度、编写文档进行分支管理与代码协作。项目成果：项目按时通过甲方验收并正式上线，稳定运行至今；技术成果：完成性能压测，小程序端平均页面加载时间<1.5秒，核心接口响应时间<200ms，支持多用户同时在线；小程序端完成开发与自测，编写接口文档');
INSERT INTO `resume_work_experience` VALUES (13, 21, '湖南省郴州市某水果店', '店员兼运营', '2024.06-2024.09', '负责门店日常销售与客户线上服务，承担线上运营工作，撰写朋友圈推广文案；负责线上订单全流程处理，从接单、打包到发货对接全程负责');

-- ----------------------------
-- Table structure for skill_relation
-- ----------------------------
DROP TABLE IF EXISTS `skill_relation`;
CREATE TABLE `skill_relation`  (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '关系ID',
  `parent_skill_id` bigint NOT NULL COMMENT '父技能ID',
  `child_skill_id` bigint NOT NULL COMMENT '子技能ID',
  `relation_type` tinyint NOT NULL COMMENT '关系类型：1=属于, 2=相似',
  `weight` decimal(3, 2) NOT NULL DEFAULT 1.00 COMMENT '关联强度（0.00-1.00）',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_relation`(`parent_skill_id`, `child_skill_id`, `relation_type`) USING BTREE,
  INDEX `idx_child`(`child_skill_id`) USING BTREE,
  CONSTRAINT `fk_rel_child` FOREIGN KEY (`child_skill_id`) REFERENCES `skill_tag` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
  CONSTRAINT `fk_rel_parent` FOREIGN KEY (`parent_skill_id`) REFERENCES `skill_tag` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE = InnoDB AUTO_INCREMENT = 72 CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '技能关系表' ROW_FORMAT = Dynamic;

-- ----------------------------
-- Records of skill_relation
-- ----------------------------
INSERT INTO `skill_relation` VALUES (1, 11, 2, 1, 1.00);
INSERT INTO `skill_relation` VALUES (2, 11, 12, 1, 0.90);
INSERT INTO `skill_relation` VALUES (3, 11, 13, 1, 0.90);
INSERT INTO `skill_relation` VALUES (4, 2, 13, 2, 0.80);
INSERT INTO `skill_relation` VALUES (5, 25, 12, 1, 0.90);
INSERT INTO `skill_relation` VALUES (6, 25, 107, 1, 0.70);
INSERT INTO `skill_relation` VALUES (7, 25, 18, 1, 0.70);
INSERT INTO `skill_relation` VALUES (8, 25, 26, 2, 0.70);
INSERT INTO `skill_relation` VALUES (9, 26, 12, 2, 0.70);
INSERT INTO `skill_relation` VALUES (10, 3, 15, 2, 0.70);
INSERT INTO `skill_relation` VALUES (11, 3, 14, 2, 0.60);
INSERT INTO `skill_relation` VALUES (12, 15, 14, 2, 0.80);
INSERT INTO `skill_relation` VALUES (13, 16, 17, 2, 0.70);
INSERT INTO `skill_relation` VALUES (14, 17, 108, 2, 0.70);
INSERT INTO `skill_relation` VALUES (15, 16, 108, 2, 0.60);
INSERT INTO `skill_relation` VALUES (16, 18, 19, 2, 0.60);
INSERT INTO `skill_relation` VALUES (17, 18, 34, 1, 0.80);
INSERT INTO `skill_relation` VALUES (18, 33, 34, 1, 0.70);
INSERT INTO `skill_relation` VALUES (19, 21, 22, 2, 0.50);
INSERT INTO `skill_relation` VALUES (20, 4, 29, 2, 0.70);
INSERT INTO `skill_relation` VALUES (21, 4, 27, 2, 0.60);
INSERT INTO `skill_relation` VALUES (22, 4, 28, 2, 0.60);
INSERT INTO `skill_relation` VALUES (23, 5, 104, 2, 0.50);
INSERT INTO `skill_relation` VALUES (24, 30, 58, 2, 0.50);
INSERT INTO `skill_relation` VALUES (25, 35, 36, 1, 0.90);
INSERT INTO `skill_relation` VALUES (26, 35, 37, 1, 0.80);
INSERT INTO `skill_relation` VALUES (27, 35, 38, 1, 0.80);
INSERT INTO `skill_relation` VALUES (28, 36, 37, 2, 0.50);
INSERT INTO `skill_relation` VALUES (29, 37, 38, 2, 0.70);
INSERT INTO `skill_relation` VALUES (30, 35, 46, 1, 0.70);
INSERT INTO `skill_relation` VALUES (31, 40, 41, 2, 0.60);
INSERT INTO `skill_relation` VALUES (32, 35, 40, 1, 0.80);
INSERT INTO `skill_relation` VALUES (33, 35, 41, 1, 0.80);
INSERT INTO `skill_relation` VALUES (34, 43, 44, 2, 0.80);
INSERT INTO `skill_relation` VALUES (35, 35, 42, 1, 0.70);
INSERT INTO `skill_relation` VALUES (36, 42, 43, 2, 0.60);
INSERT INTO `skill_relation` VALUES (37, 47, 52, 1, 1.00);
INSERT INTO `skill_relation` VALUES (38, 47, 53, 1, 0.90);
INSERT INTO `skill_relation` VALUES (39, 47, 51, 1, 0.80);
INSERT INTO `skill_relation` VALUES (40, 47, 50, 1, 0.80);
INSERT INTO `skill_relation` VALUES (41, 47, 54, 1, 0.70);
INSERT INTO `skill_relation` VALUES (42, 47, 48, 2, 0.60);
INSERT INTO `skill_relation` VALUES (43, 48, 49, 2, 0.70);
INSERT INTO `skill_relation` VALUES (44, 17, 49, 2, 0.50);
INSERT INTO `skill_relation` VALUES (45, 59, 48, 1, 0.70);
INSERT INTO `skill_relation` VALUES (46, 60, 63, 1, 0.80);
INSERT INTO `skill_relation` VALUES (47, 60, 64, 1, 0.80);
INSERT INTO `skill_relation` VALUES (48, 61, 65, 1, 0.90);
INSERT INTO `skill_relation` VALUES (49, 61, 66, 1, 0.80);
INSERT INTO `skill_relation` VALUES (50, 61, 67, 1, 0.70);
INSERT INTO `skill_relation` VALUES (51, 61, 68, 1, 0.90);
INSERT INTO `skill_relation` VALUES (52, 61, 73, 1, 0.60);
INSERT INTO `skill_relation` VALUES (53, 67, 73, 2, 0.50);
INSERT INTO `skill_relation` VALUES (54, 70, 71, 1, 0.90);
INSERT INTO `skill_relation` VALUES (55, 60, 74, 1, 0.70);
INSERT INTO `skill_relation` VALUES (56, 60, 69, 1, 0.70);
INSERT INTO `skill_relation` VALUES (57, 75, 78, 1, 0.90);
INSERT INTO `skill_relation` VALUES (58, 76, 79, 1, 0.90);
INSERT INTO `skill_relation` VALUES (59, 75, 76, 2, 0.50);
INSERT INTO `skill_relation` VALUES (60, 75, 77, 2, 0.40);
INSERT INTO `skill_relation` VALUES (61, 75, 88, 1, 0.70);
INSERT INTO `skill_relation` VALUES (62, 86, 87, 2, 0.80);
INSERT INTO `skill_relation` VALUES (63, 83, 84, 2, 0.60);
INSERT INTO `skill_relation` VALUES (64, 94, 95, 2, 0.50);
INSERT INTO `skill_relation` VALUES (65, 95, 96, 2, 0.50);
INSERT INTO `skill_relation` VALUES (66, 91, 90, 1, 0.90);
INSERT INTO `skill_relation` VALUES (67, 94, 99, 2, 0.60);
INSERT INTO `skill_relation` VALUES (68, 95, 99, 2, 0.60);
INSERT INTO `skill_relation` VALUES (69, 100, 101, 2, 0.50);
INSERT INTO `skill_relation` VALUES (70, 102, 25, 1, 0.70);
INSERT INTO `skill_relation` VALUES (71, 102, 26, 1, 0.70);
INSERT INTO `skill_relation` VALUES (72, 102, 103, 1, 0.50);

-- ----------------------------
-- Table structure for skill_tag
-- ----------------------------
DROP TABLE IF EXISTS `skill_tag`;
CREATE TABLE `skill_tag`  (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '技能ID',
  `tag_name` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL COMMENT '技能名称',
  `category` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '技能类别',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_tag_name`(`tag_name`) USING BTREE
) ENGINE = InnoDB AUTO_INCREMENT = 116 CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '技能标签字典' ROW_FORMAT = Dynamic;

-- ----------------------------
-- Records of skill_tag
-- ----------------------------
INSERT INTO `skill_tag` VALUES (1, 'Java', NULL);
INSERT INTO `skill_tag` VALUES (2, 'Spring Boot', NULL);
INSERT INTO `skill_tag` VALUES (3, 'MyBatis', NULL);
INSERT INTO `skill_tag` VALUES (4, 'MySQL', NULL);
INSERT INTO `skill_tag` VALUES (5, 'Redis', NULL);
INSERT INTO `skill_tag` VALUES (6, 'UniApp', NULL);
INSERT INTO `skill_tag` VALUES (7, 'Vue3', NULL);
INSERT INTO `skill_tag` VALUES (8, '熟悉PS软件', NULL);
INSERT INTO `skill_tag` VALUES (9, 'CAD设计与制图', NULL);
INSERT INTO `skill_tag` VALUES (10, '熟练使用Office办公软件', NULL);
INSERT INTO `skill_tag` VALUES (11, 'Spring', '后端');
INSERT INTO `skill_tag` VALUES (12, 'Spring Cloud', '后端');
INSERT INTO `skill_tag` VALUES (13, 'Spring MVC', '后端');
INSERT INTO `skill_tag` VALUES (14, 'Hibernate', '后端');
INSERT INTO `skill_tag` VALUES (15, 'JPA', '后端');
INSERT INTO `skill_tag` VALUES (16, 'RabbitMQ', '中间件');
INSERT INTO `skill_tag` VALUES (17, 'Kafka', '中间件');
INSERT INTO `skill_tag` VALUES (18, 'Docker', '运维');
INSERT INTO `skill_tag` VALUES (19, 'Kubernetes', '运维');
INSERT INTO `skill_tag` VALUES (20, 'Nginx', '运维');
INSERT INTO `skill_tag` VALUES (21, 'Maven', '工具');
INSERT INTO `skill_tag` VALUES (22, 'Gradle', '工具');
INSERT INTO `skill_tag` VALUES (23, 'JVM', '后端');
INSERT INTO `skill_tag` VALUES (24, '多线程', '后端');
INSERT INTO `skill_tag` VALUES (25, '微服务', '后端');
INSERT INTO `skill_tag` VALUES (26, '分布式', '后端');
INSERT INTO `skill_tag` VALUES (27, 'SQL Server', '数据库');
INSERT INTO `skill_tag` VALUES (28, 'Oracle', '数据库');
INSERT INTO `skill_tag` VALUES (29, 'PostgreSQL', '数据库');
INSERT INTO `skill_tag` VALUES (30, 'Elasticsearch', '中间件');
INSERT INTO `skill_tag` VALUES (31, 'Linux', '运维');
INSERT INTO `skill_tag` VALUES (32, 'Git', '工具');
INSERT INTO `skill_tag` VALUES (33, 'Jenkins', '运维');
INSERT INTO `skill_tag` VALUES (34, 'CI/CD', '运维');
INSERT INTO `skill_tag` VALUES (35, 'Python', '后端');
INSERT INTO `skill_tag` VALUES (36, 'Django', '后端');
INSERT INTO `skill_tag` VALUES (37, 'Flask', '后端');
INSERT INTO `skill_tag` VALUES (38, 'FastAPI', '后端');
INSERT INTO `skill_tag` VALUES (39, 'Tornado', '后端');
INSERT INTO `skill_tag` VALUES (40, 'Pandas', '数据科学');
INSERT INTO `skill_tag` VALUES (41, 'NumPy', '数据科学');
INSERT INTO `skill_tag` VALUES (42, 'Scikit-learn', '数据科学');
INSERT INTO `skill_tag` VALUES (43, 'TensorFlow', 'AI');
INSERT INTO `skill_tag` VALUES (44, 'PyTorch', 'AI');
INSERT INTO `skill_tag` VALUES (45, 'Celery', '中间件');
INSERT INTO `skill_tag` VALUES (46, 'SQLAlchemy', '后端');
INSERT INTO `skill_tag` VALUES (47, 'Hadoop', '大数据');
INSERT INTO `skill_tag` VALUES (48, 'Spark', '大数据');
INSERT INTO `skill_tag` VALUES (49, 'Flink', '大数据');
INSERT INTO `skill_tag` VALUES (50, 'Hive', '大数据');
INSERT INTO `skill_tag` VALUES (51, 'HBase', '大数据');
INSERT INTO `skill_tag` VALUES (52, 'HDFS', '大数据');
INSERT INTO `skill_tag` VALUES (53, 'MapReduce', '大数据');
INSERT INTO `skill_tag` VALUES (54, 'Zookeeper', '大数据');
INSERT INTO `skill_tag` VALUES (55, '数据仓库', '大数据');
INSERT INTO `skill_tag` VALUES (56, '数据湖', '大数据');
INSERT INTO `skill_tag` VALUES (57, 'ETL', '大数据');
INSERT INTO `skill_tag` VALUES (58, 'ClickHouse', '大数据');
INSERT INTO `skill_tag` VALUES (59, 'Scala', '后端');
INSERT INTO `skill_tag` VALUES (60, '网络安全', '安全');
INSERT INTO `skill_tag` VALUES (61, '渗透测试', '安全');
INSERT INTO `skill_tag` VALUES (62, '漏洞扫描', '安全');
INSERT INTO `skill_tag` VALUES (63, 'WAF', '安全');
INSERT INTO `skill_tag` VALUES (64, 'IDS/IPS', '安全');
INSERT INTO `skill_tag` VALUES (65, 'Kali Linux', '安全');
INSERT INTO `skill_tag` VALUES (66, 'Burp Suite', '安全');
INSERT INTO `skill_tag` VALUES (67, 'Nmap', '安全');
INSERT INTO `skill_tag` VALUES (68, 'Metasploit', '安全');
INSERT INTO `skill_tag` VALUES (69, '密码学', '安全');
INSERT INTO `skill_tag` VALUES (70, 'SOC', '安全');
INSERT INTO `skill_tag` VALUES (71, 'SIEM', '安全');
INSERT INTO `skill_tag` VALUES (72, 'ISO 27001', '安全');
INSERT INTO `skill_tag` VALUES (73, 'Wireshark', '安全');
INSERT INTO `skill_tag` VALUES (74, '等保', '安全');
INSERT INTO `skill_tag` VALUES (75, 'Unity', '游戏开发');
INSERT INTO `skill_tag` VALUES (76, 'Unreal Engine', '游戏开发');
INSERT INTO `skill_tag` VALUES (77, 'Cocos', '游戏开发');
INSERT INTO `skill_tag` VALUES (78, 'C#', '语言');
INSERT INTO `skill_tag` VALUES (79, 'C++', '语言');
INSERT INTO `skill_tag` VALUES (80, 'C', '语言');
INSERT INTO `skill_tag` VALUES (81, 'Lua', '语言');
INSERT INTO `skill_tag` VALUES (82, '游戏设计', '游戏开发');
INSERT INTO `skill_tag` VALUES (83, '3D建模', '游戏开发');
INSERT INTO `skill_tag` VALUES (84, '动画', '游戏开发');
INSERT INTO `skill_tag` VALUES (85, 'Shader', '游戏开发');
INSERT INTO `skill_tag` VALUES (86, 'OpenGL', '游戏开发');
INSERT INTO `skill_tag` VALUES (87, 'DirectX', '游戏开发');
INSERT INTO `skill_tag` VALUES (88, '游戏AI', '游戏开发');
INSERT INTO `skill_tag` VALUES (89, '物理引擎', '游戏开发');
INSERT INTO `skill_tag` VALUES (90, 'TypeScript', '前端');
INSERT INTO `skill_tag` VALUES (91, 'JavaScript', '前端');
INSERT INTO `skill_tag` VALUES (92, 'Go', '后端');
INSERT INTO `skill_tag` VALUES (93, 'Node.js', '后端');
INSERT INTO `skill_tag` VALUES (94, 'Vue', '前端');
INSERT INTO `skill_tag` VALUES (95, 'React', '前端');
INSERT INTO `skill_tag` VALUES (96, 'Angular', '前端');
INSERT INTO `skill_tag` VALUES (97, 'HTML5', '前端');
INSERT INTO `skill_tag` VALUES (98, 'CSS', '前端');
INSERT INTO `skill_tag` VALUES (99, '小程序', '前端');
INSERT INTO `skill_tag` VALUES (100, 'iOS', '客户端');
INSERT INTO `skill_tag` VALUES (101, 'Android', '客户端');
INSERT INTO `skill_tag` VALUES (102, '架构设计', '架构');
INSERT INTO `skill_tag` VALUES (103, '数据结构', '基础');
INSERT INTO `skill_tag` VALUES (104, 'MongoDB', '数据库');
INSERT INTO `skill_tag` VALUES (105, 'Nacos', '中间件');
INSERT INTO `skill_tag` VALUES (106, 'Sentinel', '中间件');
INSERT INTO `skill_tag` VALUES (107, 'Dubbo', '后端');
INSERT INTO `skill_tag` VALUES (108, 'RocketMQ', '中间件');
INSERT INTO `skill_tag` VALUES (114, 'Golang', '未分类');
INSERT INTO `skill_tag` VALUES (115, '云计算', '未分类');
INSERT INTO `skill_tag` VALUES (116, 'SQL', '未分类');

-- ----------------------------
-- Table structure for spider_log
-- ----------------------------
DROP TABLE IF EXISTS `spider_log`;
CREATE TABLE `spider_log`  (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '日志ID',
  `url_hash` char(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL COMMENT 'URL的MD5',
  `url` varchar(2048) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '原始URL',
  `status` tinyint NULL DEFAULT NULL COMMENT '状态：1=成功入库, 0=重复',
  `created_at` datetime(0) NOT NULL DEFAULT CURRENT_TIMESTAMP(0),
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_url_hash`(`url_hash`) USING BTREE
) ENGINE = InnoDB CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '爬虫去重日志表' ROW_FORMAT = Dynamic;

-- ----------------------------
-- Table structure for crawl_task
-- ----------------------------
DROP TABLE IF EXISTS `crawl_task`;
CREATE TABLE `crawl_task`  (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '任务ID',
  `query` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL COMMENT '搜索关键词',
  `city` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '城市',
  `pages` int NULL DEFAULT 1 COMMENT '计划采集页数',
  `status` tinyint NOT NULL DEFAULT 0 COMMENT '状态：0=运行中, 1=成功, 2=失败, 3=已停止',
  `fetched` int NOT NULL DEFAULT 0 COMMENT '从采集端拉取条数',
  `inserted` int NOT NULL DEFAULT 0 COMMENT '新增入库条数',
  `duplicated` int NOT NULL DEFAULT 0 COMMENT '重复跳过条数',
  `failed` int NOT NULL DEFAULT 0 COMMENT '入库失败条数',
  `error_message` varchar(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '失败或中断原因',
  `started_at` datetime(0) NULL DEFAULT NULL COMMENT '开始时间',
  `finished_at` datetime(0) NULL DEFAULT NULL COMMENT '结束时间',
  `created_at` datetime(0) NOT NULL DEFAULT CURRENT_TIMESTAMP(0) COMMENT '创建时间',
  PRIMARY KEY (`id`) USING BTREE,
  INDEX `idx_status`(`status`) USING BTREE,
  INDEX `idx_created_at`(`created_at`) USING BTREE
) ENGINE = InnoDB CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '采集任务表' ROW_FORMAT = Dynamic;

-- ----------------------------
-- Records of crawl_task
-- ----------------------------

-- ----------------------------
-- Records of spider_log
-- ----------------------------

-- ----------------------------
-- Table structure for sys_user
-- ----------------------------
DROP TABLE IF EXISTS `sys_user`;
CREATE TABLE `sys_user`  (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '用户ID',
  `username` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL COMMENT '系统自动生成昵称（user_xxxxxx）',
  `password` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '加密密码，第三方登录为空',
  `role` tinyint NOT NULL DEFAULT 0 COMMENT '角色：0=求职者, 1=管理员',
  `email` varchar(50) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '邮箱（登录凭证，唯一）',
  `avatar_url` varchar(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '头像OSS地址',
  `status` tinyint NOT NULL DEFAULT 1 COMMENT '状态：1=正常, 0=禁用',
  `created_at` datetime(0) NOT NULL DEFAULT CURRENT_TIMESTAMP(0),
  `updated_at` datetime(0) NOT NULL DEFAULT CURRENT_TIMESTAMP(0) ON UPDATE CURRENT_TIMESTAMP(0),
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_username`(`username`) USING BTREE,
  UNIQUE INDEX `uk_email`(`email`) USING BTREE,
  INDEX `idx_role_status`(`role`, `status`) USING BTREE
) ENGINE = InnoDB AUTO_INCREMENT = 7 CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '用户表' ROW_FORMAT = Dynamic;

-- ----------------------------
-- Records of sys_user
-- ----------------------------
INSERT INTO `sys_user` VALUES (1, '于瑾年', '$2a$10$SOH3XhO/91haAAjtFe8xWOvAhp9FCu5XeeH.NCsgD3RZnRb2vXpvq', 0, 'test17@qq.com', NULL, 1, '2026-06-21 18:53:33', '2026-06-24 11:44:38');
INSERT INTO `sys_user` VALUES (2, 'user_b6a6c09f', '$2a$10$PPbIF9Si5DKSdN0FrjjIqew513SzYIPHlnKDKXWAvxpUnQ3KH8nfe', 1, 'test1@qq.com', NULL, 1, '2026-06-21 19:12:35', '2026-06-26 17:02:09');
INSERT INTO `sys_user` VALUES (3, 'user_5f9a88f7', '$2a$10$QjJZu/xpO6CLa/V/XyDuDelBgiGMVdocX/hzxrEG3TuZ1SgVped/q', 0, 'test2@qq.com', NULL, 1, '2026-06-21 21:35:36', '2026-06-21 21:35:36');
INSERT INTO `sys_user` VALUES (4, '秋刀鱼', '$2a$10$IscskNIeJAkODFVIZU69See2GPOvKDPSs5zkeb36RvUltPWL99OdG', 0, '2719307663@qq.com', NULL, 1, '2026-06-21 22:30:02', '2026-06-26 17:09:00');
INSERT INTO `sys_user` VALUES (5, 'user_ff363f15', NULL, 1, NULL, 'https://foruda.gitee.com/avatar/your-avatar.png', 1, '2026-06-22 09:18:27', '2026-06-28 16:10:44');
INSERT INTO `sys_user` VALUES (6, 'user_a276f4a3', '$2a$10$A7WMaYbA/ILa3p5g8x2XxeYqBYZujSwVB.ODcJPz8FjBurXea44UO', 0, 'test5@qq.com', NULL, 1, '2026-06-23 09:23:42', '2026-06-23 09:23:42');

-- ----------------------------
-- Table structure for user_oauth
-- ----------------------------
DROP TABLE IF EXISTS `user_oauth`;
CREATE TABLE `user_oauth`  (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '记录ID',
  `user_id` bigint NOT NULL COMMENT '用户ID',
  `provider` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL COMMENT '平台：gitee, github...',
  `open_id` varchar(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL COMMENT '平台用户唯一标识',
  `access_token` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '访问令牌',
  `refresh_token` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '刷新令牌',
  `expires_at` datetime(0) NULL DEFAULT NULL COMMENT '令牌过期时间',
  `created_at` datetime(0) NOT NULL DEFAULT CURRENT_TIMESTAMP(0),
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_provider_openid`(`provider`, `open_id`) USING BTREE,
  INDEX `idx_user_id`(`user_id`) USING BTREE,
  CONSTRAINT `fk_oauth_user` FOREIGN KEY (`user_id`) REFERENCES `sys_user` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE = InnoDB AUTO_INCREMENT = 2 CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '第三方账号绑定表' ROW_FORMAT = Dynamic;

-- ----------------------------
-- Records of user_oauth
-- ----------------------------
INSERT INTO `user_oauth` VALUES (1, 5, 'gitee', '15920912', 'a36987985371013897d2044bb26ac254', NULL, '2026-07-05 16:09:55', '2026-06-22 09:18:27');

-- ----------------------------
-- Table structure for user_ai_config
-- T16/P2 新增：每用户自带 DeepSeek API Key + 一次性免费额度。
-- 详细字段说明见 afterEnd/sql/archive/user_ai_config.sql。
-- ----------------------------
DROP TABLE IF EXISTS `user_ai_config`;
CREATE TABLE `user_ai_config`  (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键',
  `user_id` bigint NOT NULL COMMENT '用户ID（一用户一条）',
  `provider` varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL DEFAULT 'deepseek' COMMENT '服务商，默认 deepseek',
  `base_url` varchar(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL DEFAULT 'https://api.deepseek.com' COMMENT '接口地址（OpenAI 兼容）',
  `model` varchar(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL DEFAULT 'deepseek-chat' COMMENT '模型名',
  `api_key_cipher` varchar(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NULL DEFAULT NULL COMMENT '加密后的 API Key（Base64(IV||GCM密文)），绝不存明文；NULL=未填',
  `daily_quota` int NOT NULL DEFAULT 0 COMMENT '每日调用上限，0=不限',
  `used_today` int NOT NULL DEFAULT 0 COMMENT '当日已用次数',
  `last_used_date` date NULL DEFAULT NULL COMMENT '最近一次 AI 调用日期，用于跨天重置 used_today',
  `free_used` tinyint NOT NULL DEFAULT 0 COMMENT '平台免费额度是否已用：0=未用, 1=已用',
  `created_at` datetime(0) NOT NULL DEFAULT CURRENT_TIMESTAMP(0) COMMENT '创建时间',
  `updated_at` datetime(0) NOT NULL DEFAULT CURRENT_TIMESTAMP(0) ON UPDATE CURRENT_TIMESTAMP(0) COMMENT '更新时间',
  PRIMARY KEY (`id`) USING BTREE,
  UNIQUE INDEX `uk_user_id`(`user_id`) USING BTREE,
  CONSTRAINT `fk_ai_config_user` FOREIGN KEY (`user_id`) REFERENCES `sys_user` (`id`) ON DELETE CASCADE ON UPDATE RESTRICT
) ENGINE = InnoDB CHARACTER SET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '用户 AI Key 配置表' ROW_FORMAT = Dynamic;

SET FOREIGN_KEY_CHECKS = 1;
