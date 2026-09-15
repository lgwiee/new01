-- ============================================================================
-- T19 招聘方身份与岗位可信度 —— 测试集
--
-- 这份文件是断言脚本 EmployerCredibilitySelfCheck 的**唯一数据源**：
-- 脚本会执行本文件建表插数，再逐条读出来跑真实分类器与评估器做断言。
-- 之所以用"可执行的 SQL"而不是在 Java 里硬编码：这样同一份期望值
-- 既能被脚本消费，也能直接粘到 MySQL 客户端里人工核对，
-- 不会出现"脚本里的期望"和"文档里的期望"两份数据漂移。
--
-- 期望值的来源：全部是先查库拿到真实原文（title / company_name / industry /
-- description），人工按 T19 需求书 §2.1 与 §3.2 的规则推出来的，
-- **不是跑完代码之后照着结果填的**（那样断言就失去意义了）。
--
-- 用法：
--   mysql -uroot -p123456 smart_resume < employer_credibility_cases.sql
-- ============================================================================

DROP TABLE IF EXISTS t19_expected_case;

CREATE TABLE t19_expected_case (
    job_id                 BIGINT       NOT NULL PRIMARY KEY COMMENT '被测岗位 ID',
    expect_employer_type   VARCHAR(20)  NOT NULL             COMMENT '期望身份 DIRECT/HEADHUNTER/STAFFING/OUTSOURCING/UNKNOWN',
    expect_level           VARCHAR(2)   NULL                 COMMENT '期望等级 L1-L5，NULL 表示不断言等级',
    must_have_signals      VARCHAR(300) NULL                 COMMENT '必须命中的信号码，逗号分隔，空表示不校验',
    must_not_have_signals  VARCHAR(300) NULL                 COMMENT '必须不命中的信号码，逗号分隔，空表示不校验',
    case_purpose           VARCHAR(200) NULL                 COMMENT '这条 case 覆盖什么'
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'T19 招聘方身份与岗位可信度测试集';

-- ---------------------------------------------------------------------------
-- 【T23/P2 调参后的期望等级修订】
--
-- T23 把 HIGH -15→-20、MEDIUM -8→-10、L1 门槛 85→90，并新增硬闸门
-- （命中任意一条 HIGH → 等级不得高于 L3）。检测器一条没改，变的只有分值与闸门，
-- 因此期望等级按下列公式**手工重推**，不是跑完代码照抄结果：
--
--   分数 = 100 + Σdelta
--          HIGH -20 / MEDIUM -10 / LOW -3 / POSITIVE +5 / INDUSTRY_NULL -5
--   保底 = 负向信号只有 INDUSTRY_NULL 一条时，分数不低于 L3_MIN(55)
--   闸门 = 命中任意 HIGH 且档位优于 L3 时，压回 L3
--   档位 = L1≥90 / L2≥70 / L3≥55 / L4≥40 / 否则 L5
--
-- 本次改动的 8 条：
--   87  NULL→L3（60 分）   162 NULL→L3（77 分本为 L2，闸门压回）
--   167 NULL→L3（77 分，同 162）
--   178 NULL→L4（50 分）   209 L4→L5（22 分）
--   217 NULL→L3（62 分）   219 L3→L4（42 分）
--   246 NULL→L2（82 分，无 HIGH 故闸门不触发）
-- 未改动 7 条：46/111/113/195/198/211/265 仍为 L1。
--
-- 原来 6 条期望等级写 NULL（不断言）是为了"等参数定稿"；现在参数已定，
-- 全部补成真实等级 —— NULL 断言等于没断言，留着只是给自己留后路。
-- ---------------------------------------------------------------------------

-- ---------------------------------------------------------------------------
-- 一、企业直招 DIRECT
-- ---------------------------------------------------------------------------

-- 265：描述"招聘者：吴女士；职位：人事经理"，企业内 HR，无任何人力/猎头/外包信号
INSERT INTO t19_expected_case VALUES
(265, 'DIRECT', 'L1', '', 'ANON_COMPANY,HEADHUNTER_POST,OUTSOURCING_TITLE',
 '企业直招：职位=人事经理，无外包/猎头/人力信号');

-- 195：职位=执行董事，公司陕西幽默时代科技，规模 0-20 人，描述 123 字、13 个技能
INSERT INTO t19_expected_case VALUES
(195, 'DIRECT', 'L1', 'COMPLETE_PROFILE', 'ANON_COMPANY,HEADHUNTER_POST',
 '企业直招 + 资料完整正向项：融资阶段=不需要融资，四项齐全');

-- 198：职位=HR，公司西安旺火创科，规模 100-499 人，描述 155 字、16 个技能
INSERT INTO t19_expected_case VALUES
(198, 'DIRECT', 'L1', 'COMPLETE_PROFILE', 'ANON_COMPANY,HEADHUNTER_POST',
 '企业直招：职位=HR，四项齐全拿正向分');

-- 162：职位=总经理，但技能段里出现"高薪"——验证广告词信号不影响身份判定
INSERT INTO t19_expected_case VALUES
(162, 'DIRECT', 'L3', 'ADS_KEYWORDS', 'ANON_COMPANY,HEADHUNTER_POST',
 '企业直招 + 广告引流话术：身份与可信度是两套独立判断');

-- 167：职位=招聘经理，描述含"日结工资"
INSERT INTO t19_expected_case VALUES
(167, 'DIRECT', 'L3', 'ADS_KEYWORDS', 'ANON_COMPANY,HEADHUNTER_POST',
 '企业直招 + 广告引流话术（日结）');

-- ---------------------------------------------------------------------------
-- 二、猎头代招 HEADHUNTER
-- ---------------------------------------------------------------------------

-- 219：需求书 §2.4 指定样例。职位=猎头顾问 + 公司名"北京某中型人工智能公司"匿名
-- 双命中；描述仅 35 字、0 技能、无融资阶段
INSERT INTO t19_expected_case VALUES
(219, 'HEADHUNTER', 'L4',
 'ANON_COMPANY,HEADHUNTER_POST,SHORT_DESC,NO_SKILL_TAGS,NO_FINANCING_INFO', '',
 '需求书指定样例：猎头 + 匿名公司 + 描述过短 + 无技能标签');

-- 209：某小型互联网公司，规模 20-99 人却开 50-75K —— 规模薪资不匹配样例
INSERT INTO t19_expected_case VALUES
(209, 'HEADHUNTER', 'L5',
 'ANON_COMPANY,HEADHUNTER_POST,SALARY_SCALE_MISMATCH,SHORT_DESC,NO_SKILL_TAGS', '',
 '规模薪资不匹配：20-99 人公司薪资下限 50K，叠加匿名+猎头+短描述+无技能');

-- 178：某半导体公司，职位=猎头顾问，0 个技能标签，描述 44 字（不过短阈值）
INSERT INTO t19_expected_case VALUES
(178, 'HEADHUNTER', 'L4', 'ANON_COMPANY,HEADHUNTER_POST,NO_SKILL_TAGS', 'SHORT_DESC',
 '无技能标签信号：描述 44 字刚好不过短，验证两个信号能区分开');

-- 217：某小型自动化设备公司，20-99 人开 20-40K（下限 20K < 30K，不该判不匹配）
INSERT INTO t19_expected_case VALUES
(217, 'HEADHUNTER', 'L3', 'ANON_COMPANY,HEADHUNTER_POST', 'SALARY_SCALE_MISMATCH',
 '反向用例：规模薪资阈值边界，20K 下限不应触发不匹配');

-- 87：深圳某大型 ICT 公司，职位=猎头顾问，描述 88 字、6 技能、有融资阶段
INSERT INTO t19_expected_case VALUES
(87, 'HEADHUNTER', 'L3', 'ANON_COMPANY,HEADHUNTER_POST', 'SHORT_DESC,NO_SKILL_TAGS',
 '反向用例：猎头但资料齐全，不应被判描述过短或无技能');

-- ---------------------------------------------------------------------------
-- 三、人力服务 STAFFING
-- ---------------------------------------------------------------------------

-- 211：需求书 §2.4 指定样例。industry=人力资源服务（上海万宝盛华信息科技）
INSERT INTO t19_expected_case VALUES
(211, 'STAFFING', 'L1', '', 'ANON_COMPANY,HEADHUNTER_POST',
 '需求书指定样例：行业=人力资源服务');

-- 246：需求书 §2.4 指定样例。公司名"黔江区增塬人才信..."含"人才"
INSERT INTO t19_expected_case VALUES
(246, 'STAFFING', 'L2', 'SHORT_DESC,NO_SKILL_TAGS', 'ANON_COMPANY',
 '需求书指定样例：公司名含"人才"；描述 33 字过短、0 技能');

-- ---------------------------------------------------------------------------
-- 四、外包驻场 OUTSOURCING
-- ---------------------------------------------------------------------------

-- 113：需求书 §2.4 指定样例。标题"[华为外包东莞办公]" + 公司"武汉佰钧成"双命中
INSERT INTO t19_expected_case VALUES
(113, 'OUTSOURCING', 'L1', 'INDUSTRY_NULL', 'ANON_COMPANY',
 '需求书指定样例：标题含外包 + 已知外包商清单');

-- 111：需求书 §2.4 指定样例。标题"外包项目" + 公司"恩士迅"
INSERT INTO t19_expected_case VALUES
(111, 'OUTSOURCING', 'L1', 'INDUSTRY_NULL', '',
 '需求书指定样例：标题含外包项目 + 恩士迅');

-- 46：需求书 §2.4 指定样例。标题"外包岗位" + 公司"中软国际"
INSERT INTO t19_expected_case VALUES
(46, 'OUTSOURCING', 'L1', 'INDUSTRY_NULL,COMPLETE_PROFILE', '',
 '需求书指定样例：标题含外包岗位 + 中软国际；行业列空但描述里有行业与规模');

-- ---------------------------------------------------------------------------
-- 覆盖矩阵（14 条）
--   企业直招 5（265/195/198/162/167）
--   猎头代招 5（219/209/178/217/87）
--   人力服务 2（211/246）
--   外包驻场 3（113/111/46）
--   信号覆盖：匿名公司 / 猎头代招 / 规模薪资不匹配 / 描述过短 / 无技能标签 /
--             行业 NULL / 融资阶段缺失 / 广告引流话术 / 资料完整（正向）
--   未覆盖（库内无实例，如实说明）：CONTACT_IN_DESC、DUP_COMPANY_MANY_POSTS、
--             EXPERIENCE_CONFLICT —— 全库 249 条在招岗位里没有命中样本，
--             只能靠代码走查保证，不能编造数据凑数。
-- ---------------------------------------------------------------------------
