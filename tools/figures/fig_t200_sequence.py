# -*- coding: utf-8 -*-
"""T200：项目 UML 顺序图（5 张）+ 顺序图说明文档，图与对照表同源生成。

事实来源：afterEnd/、frontEnd/、采集端 api_server.py 的只读核对结果，
逐条写在每条消息的 ref / basis 字段里；对照表由同一份 FIRE 数据生成，
改图上的字就必须改这张表，图和说明不会各说各话。

风格（5 张完全一致）：
* 2400 x 2100 px、白底、200dpi；微软雅黑。
* 顶部一排参与者/对象框，框下竖向虚线 = 生命线；浅蓝窄条 = 激活期。
* 实线箭头 = 调用，虚线箭头 = 返回；全部消息按时间顺序连续编号 1..N。
* 左侧火柴人 actor；图 2 用 UML 组合片段 alt 表达结构门的两条分支。

运行：
  D:/python/python.exe fig_t200_sequence.py
  D:/python/python.exe fig_t200_sequence.py --out-dir E:/ds/.bak-t200/draft
  D:/python/python.exe fig_t200_sequence.py --list      # 只做自检并打印消息清单
  D:/python/python.exe fig_t200_sequence.py --no-md     # 只出图，不重写说明文档

边界：只读源码、只写交付物与本脚本；不改业务代码、不触发采集、不启停服务。
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.font_manager import FontProperties
from matplotlib.lines import Line2D
from matplotlib.patches import FancyArrowPatch, FancyBboxPatch, Circle, Polygon, Rectangle

# ---------------------------------------------------------------- 画布 / 样式常量
W, H, DPI = 12.0, 10.5, 200         # 英寸 -> 2400 x 2100 px
PAPER = "#FFFFFF"
INK = "#1F3864"
BLUE = "#2E5C8A"
BLUE_D = "#1F4E79"
BLUE_F = "#DCE9F7"
BLUE_F2 = "#EAF1F9"
GRAY = "#6B7280"
GRAY_L = "#9BB4CC"
ORANGE = "#C55A11"
ORANGE_F = "#FDF1E7"
GREEN = "#4F7A28"
WHITE = "#FFFFFF"

FONT_REG = Path("C:/Windows/Fonts/msyh.ttc")
FONT_BOLD = Path("C:/Windows/Fonts/msyhbd.ttc")
FP = FontProperties(fname=str(FONT_REG)) if FONT_REG.exists() else FontProperties(family="Microsoft YaHei")
FPB = FontProperties(fname=str(FONT_BOLD)) if FONT_BOLD.exists() else FP

DEFAULT_OUT = Path("E:/ds/交付/T200-顺序图")
DEFAULT_MD = Path("E:/ds/交付/T200-顺序图说明.md")

HEAD_TOP = H - 0.30          # 标题
HEAD_SUB = H - 0.60          # 用例副标题
BOX_TOP = H - 1.48           # 参与者框底
BOX_H = 0.62                 # 参与者框高
LIFE_TOP = H - 1.56
LIFE_BOTTOM = 0.82
MSG_TOP = H - 1.98
MSG_BOTTOM = 0.98
ALT_GAP = 0.28               # 每个 alt 分区顶部额外留白
LEFT, RIGHT = 0.42, W - 0.42

# 交付文本里不允许出现的词（用码点写，脚本自身也不含字面词）
BAN_WORDS = ("\u8bba\u6587", "\u8bfe\u9898")


def M(kind, src, dst, label, ref, basis, sub="", frame=""):
    """一条消息。kind: call / ret / self；frame: alt 分区标识（A / B）。

    ref    -> 对照表「接口 / 方法 / 表」列
    basis  -> 对照表「代码依据」列
    """
    return dict(kind=kind, src=src, dst=dst, label=label, ref=ref,
                basis=basis, sub=sub, frame=frame)


def A(name, sub="", actor=False):
    return dict(name=name, sub=sub, actor=actor)


# ================================================================= 五张图的数据
FIGURES = [
    # ------------------------------------------------------------ 图 1 登录
    dict(
        file="01-登录.png",
        title="图 1　登录顺序图",
        case="用例：用户登录 / 身份认证　|　链：UI → 网关 → UserController → Service → Mapper → MySQL",
        actors=[
            A("求职者", "actor", True),
            A("登录页", "UI · Login.vue"),
            A("网关", ":8080"),
            A("UserController", "user-service:8081"),
            A("UserService", "UserServiceImpl"),
            A("Mapper", "UserMapper"),
            A("MySQL", "sys_user"),
            A("Redis", "本链路无写入"),
        ],
        msgs=[
            M("call", 0, 1, "输入邮箱 + 密码", "Login.vue 登录表单提交",
              "frontEnd/src/views/login/Login.vue:175"),
            M("call", 1, 2, "POST /api/user/login", "POST /api/user/login（LoginRequest）",
              "UserController.java:36-37"),
            M("call", 2, 3, "转发 user-service", "网关 /api/user/** → user-service:8081",
              "gateway/src/main/resources/application.yaml"),
            M("call", 3, 4, "login(LoginRequest)", "UserController#login → UserService#login",
              "UserController.java:38；UserServiceImpl.java:79"),
            M("call", 4, 5, "selectByEmail(email)", "UserMapper.selectByEmail → sys_user",
              "UserServiceImpl.java:80/172-173"),
            M("call", 5, 6, "SELECT * FROM sys_user", "sys_user（email 唯一索引）",
              "UserMapper / smart_resume.sys_user"),
            M("ret", 6, 5, "返回 User 记录（BCrypt 散列）", "sys_user.password = BCrypt 散列",
              "PasswordUtils.java:10"),
            M("ret", 5, 4, "返回 User 实体", "User（id / username / role / password）",
              "UserServiceImpl.java:80"),
            M("self", 4, 4, "PasswordUtils.matches(明文, 散列)", "BCryptPasswordEncoder#matches（bcrypt 校验）",
              "UserServiceImpl.java:85；PasswordUtils.java:10"),
            M("self", 4, 4, "JwtUtils.generateToken(...)", "JwtUtils#generateToken(userId, username, role)",
              "UserServiceImpl.java:94；JwtUtils.java:194"),
            M("ret", 4, 3, "返回 token 字符串", "String token（HS256 签名）",
              "UserServiceImpl.java:94"),
            M("ret", 3, 2, "Result.success({token})", "Result<Map<String,String>>",
              "UserController.java:38-41"),
            M("ret", 2, 1, "返回 token", "HTTP 200 + { code, data:{ token } }",
              "UserController.java:41"),
            M("self", 1, 1, "setToken(data.token)", "前端 setToken → localStorage 保存 token",
              "Login.vue:176；frontEnd/src/utils/auth.js"),
            M("ret", 1, 0, "登录态就绪 → 首页", "JWT 无状态；后续请求由 Authorization 头携带",
              "Login.vue:175-180；JwtUtils.HEADER_NAME"),
        ],
        alt=None,
        footer="注：登录态为 JWT + 前端 localStorage，本链路不写 Redis；Redis 在本项目用于验证码 / 一次性票据 / 岗位与推荐缓存。",
    ),

    # ------------------------------------------------------------ 图 2 上传 + AI 解析
    dict(
        file="02-上传简历与AI解析.png",
        title="图 2　上传简历 + AI 解析顺序图",
        case="用例：上传简历并解析　|　alt 分支：结构门本地判定不通过 / 通过",
        actors=[
            A("求职者", "actor", True),
            A("简历上传页", "Vue 3 页面"),
            A("网关", ":8080"),
            A("ResumeController", ":8082"),
            A("ResumeService", "ServiceImpl @Async"),
            A("结构门", "本地四项判定"),
            A("DeepSeek", "结构化解析 API"),
            A("Mapper", "ResumeMapper"),
            A("MySQL", "resume / 子表"),
        ],
        msgs=[
            M("call", 0, 1, "选择文件上传", "ResumeUpload.vue 文件选择（pdf/doc/docx/txt/图片）",
              "frontEnd/src/views/.../ResumeUpload.vue"),
            M("call", 1, 2, "POST /api/resume/upload", "POST /api/resume/upload（multipart/form-data）",
              "ResumeController.java:56-57"),
            M("call", 2, 3, "转发 resume-service", "网关 /api/resume/** → resume-service:8082",
              "gateway/src/main/resources/application.yaml"),
            M("call", 3, 4, "uploadResume(userId, file)", "ResumeServiceImpl#uploadResume；文件落 ./uploads/resumes/",
              "ResumeController.java:66；ResumeServiceImpl.java:138",
              sub="存原文件 + 建 resume 记录"),
            M("call", 4, 7, "INSERT resume(parse_status=0)", "resume（file_url / parse_status=0 解析中）",
              "ResumeServiceImpl.java:138"),
            M("call", 7, 8, "写 MySQL · resume", "INSERT INTO resume",
              "smart_resume.resume"),
            M("ret", 8, 1, "200 { resumeId }", "Result<Map<String,Long>>；上传先行返回，解析异步进行",
              "ResumeController.java:68-70/80-82"),
            M("self", 4, 4, "parseResumeAsync(resumeId, userId)", "ResumeServiceImpl#parseResumeAsync（@Async 解析链）",
              "ResumeController.java:93；ResumeParseServiceImpl.java:100+",
              sub="上传后自动触发，不阻塞上传响应"),
            M("self", 4, 4, "extractText(fileUrl) 提正文", "TextExtractor#extract（PDF / Word / 图片 OCR）",
              "ResumeParseServiceImpl.java:102/201"),
            M("call", 4, 5, "ResumeStructureGate.evaluate(text,200,3)", "ResumeStructureGate#evaluate（本地、零成本）",
              "ResumeParseServiceImpl.java:125-127",
              sub="四项：身份线索 / 经历线索 / 段落≥3 / 正文≥200 字"),
            M("ret", 5, 4, "返回 gate.resume() = true / false", "ResumeStructureGate.Result（missing 列出缺项）",
              "ResumeParseServiceImpl.java:128"),

            # ---- alt A：结构门不通过，流程结束 ----
            M("call", 4, 7, "rejectNotResume(resume, reason)", "ResumeParseServiceImpl#rejectNotResume",
              "ResumeParseServiceImpl.java:135/465",
              sub="置 parse_status=2 + error_message", frame="A"),
            M("call", 7, 8, "UPDATE resume SET parse_status=2", "resume.parse_status / resume.error_message",
              "ResumeParseServiceImpl.java:465；ResumeErrorCodes.java:29", frame="A"),
            M("ret", 8, 1, "轮询得到 status=2 → 提示重新上传", "GET /api/resume/status/{resumeId} → ParseStatusResponse",
              "ResumeController.java:188-204", frame="A"),

            # ---- alt B：结构门通过 ----
            M("call", 4, 6, "DeepSeekClient.parse(prompt,text,apiKey)", "DeepSeekClient#parse → DeepSeek v1/chat/completions",
              "ResumeParseServiceImpl.java:155；DeepSeekClient.java:55",
              sub="结构门通过后唯一的付费调用", frame="B"),
            M("ret", 6, 4, "返回 AiResumeParseResult", "结构化 JSON（姓名 / 技能 / 教育 / 工作经历）",
              "ResumeParseServiceImpl.java:155-158", frame="B"),
            M("call", 4, 7, "回填 resume + 3 张子表", "replaceEducations / replaceWorkExperiences / replaceSkills",
              "ResumeParseServiceImpl.java:182-187",
              sub="resume / resume_education / resume_skill / resume_work_experience", frame="B"),
            M("call", 7, 8, "UPDATE resume + INSERT 3 子表", "updateParseState(resume, 1, null) → parse_status=1",
              "ResumeParseServiceImpl.java:189", frame="B"),
            M("ret", 8, 1, "轮询 status=1 → 拉取结果渲染", "GET /api/resume/status/{id}、GET /api/resume/{id}",
              "ResumeController.java:188/223", frame="B"),
        ],
        alt=dict(
            guards=[("A", "[结构门不通过]　置 status=2 → 流程结束（不调 DeepSeek、不写子表、不产生费用）"),
                    ("B", "[结构门通过]　调 DeepSeek → 回填 4 张表 → 置 status=1")],
        ),
        footer="注：GET /api/resume/status/{id} 已实现；源码注明当前前端读简历列表的 parseStatus 字段，未轮询该端点。",
    ),

    # ------------------------------------------------------------ 图 3 智能匹配
    dict(
        file="03-智能匹配推荐.png",
        title="图 3　智能匹配推荐顺序图",
        case="用例：智能匹配推荐　|　链：UI → 网关 → MatchController → 打分引擎 → 留痕",
        actors=[
            A("求职者", "actor", True),
            A("匹配页", "Vue 3 页面"),
            A("网关", ":8080"),
            A("MatchController", ":8084"),
            A("MatchService", "ServiceImpl"),
            A("打分引擎", "五维权重常量"),
            A("Mapper", "ScoringDataMapper"),
            A("MySQL", "job / match_record"),
            A("Redis", "RecommendCache"),
        ],
        msgs=[
            M("call", 0, 1, "选择简历 + 条件", "MatchRecommend.vue 选择简历 / Top-N 等条件",
              "frontEnd/src/views/.../MatchRecommend.vue"),
            M("call", 1, 2, "POST /api/match/recommend", "POST /api/match/recommend（RecommendRequest）",
              "MatchController.java:136-137"),
            M("call", 2, 3, "转发 match-service", "网关 /api/match/** → match-service:8084",
              "gateway/src/main/resources/application.yaml"),
            M("call", 3, 4, "recommend(request, authorization)", "MatchController#recommend → MatchService#recommend",
              "MatchController.java:150-156"),
            M("call", 4, 8, "recommendCache.get(cacheKey)", "RecommendCacheService#get（T92 推荐结果缓存）",
              "MatchServiceImpl.java:183-191"),
            M("ret", 8, 4, "返回缓存未命中", "null → 继续走打分；命中则直接返回缓存列表",
              "MatchServiceImpl.java:188-191"),
            M("call", 4, 6, "查候选岗位 + 读结构化数据", "ScoringDataMapper；job(status=1) + 三张简历子表",
              "MatchServiceImpl.java:213+；ScoringDataMapper.java:52"),
            M("call", 6, 7, "SELECT job / resume_skill / ...", "job / resume_skill / resume_education / resume_work_experience",
              "ScoringDataMapper.java:52；job / resume 子表"),
            M("ret", 7, 4, "返回候选集 + 结构化数据", "ScoringData / ResumeDTO",
              "MatchController.java:150；MatchServiceImpl.java"),
            M("call", 4, 5, "五维加权打分", "MatchScoreConstants：技能40 / 城市20 / 薪资20 / 经验10 / 学历10",
              "MatchScoreConstants.java:34-57"),
            M("ret", 5, 4, "返回各维度得分 + 命中理由", "RecommendItem.scoreDetail（dimensions[].reason / highlights / gaps）",
              "MatchServiceImpl.java；RecommendItem"),
            M("self", 4, 4, "排序取 Top-N", "按 match_score 倒序 → limit / perSourceLimit",
              "MatchController.java:156；MatchServiceImpl.java"),
            M("call", 4, 8, "recommendCache.set(cacheKey, result)", "RecommendCacheService#set（仅默认口径 minScore=0）",
              "MatchServiceImpl.java:198-200"),
            M("ret", 4, 1, "返回 List<RecommendItem> + 命中理由", "Result<List<RecommendItem>>；只算不存",
              "MatchController.java:123/156-157"),
            M("ret", 1, 0, "渲染推荐列表", "推荐卡片（分数 / 分档 / 命中理由）",
              "MatchRecommend.vue"),
            M("call", 1, 2, "POST /api/match/save（留痕）", "POST /api/match/save → MatchController#saveMatch",
              "MatchController.java:106-116",
              sub="可选：接口已实现，当前前端未调用"),
            M("call", 2, 6, "saveOrUpdateMatch(request)", "MatchService#saveOrUpdateMatch → INSERT match_record",
              "MatchController.java:115；MatchRecord.java:13",
              sub="经 MatchController 转发 /save"),
            M("call", 6, 7, "写 MySQL · match_record", "match_record（match_score / score_detail）",
              "smart_resume.match_record"),
            M("ret", 7, 1, "返回 MatchResponse", "Result<MatchResponse>",
              "MatchController.java:116"),
        ],
        alt=None,
        footer="注：recommend 只算不存；写 match_record 由独立的 /save 完成，故留痕画在推荐返回之后。",
    ),

    # ------------------------------------------------------------ 图 4 标注 / 核实 / 通知
    dict(
        file="04-标注下架与核实通知.png",
        title="图 4　标注岗位下架 → 管理员核实 → 通知顺序图",
        case="用例：标注岗位下架 + 管理员核实　|　两段式：求职者标注不直接改 job.status",
        actors=[
            A("求职者", "actor", True),
            A("管理员", "actor", True),
            A("岗位详情 UI", "Vue 3 页面"),
            A("网关", ":8080"),
            A("JobController", ":8083"),
            A("OfflineReportService", "ServiceImpl"),
            A("通知写入", "notificationMapper"),
            A("Mapper", "Job / ReportMapper"),
            A("MySQL", "job / notification"),
        ],
        msgs=[
            M("call", 0, 2, "点「标注已下架」选原因", "岗位详情弹窗 → reportOffline",
              "frontEnd/src/views/.../JobDetail.vue"),
            M("call", 2, 3, "POST /api/job/{id}/offline-report", "POST /api/job/{jobId}/offline-report",
              "JobController.java:294-295"),
            M("call", 3, 4, "转发 job-service", "网关 /api/job/** → job-service:8083",
              "gateway/src/main/resources/application.yaml"),
            M("call", 4, 5, "report(jobId, userId, reason)", "JobOfflineReportServiceImpl#report；校验每日限额",
              "JobController.java:304；JobOfflineReportServiceImpl.java:128",
              sub="user_report_stat 每日限额 / 幂等"),
            M("call", 5, 7, "INSERT job_offline_report(status=0)", "job_offline_report（status=0 待核实）",
              "JobOfflineReportServiceImpl.java:128"),
            M("call", 7, 8, "写 MySQL · job_offline_report", "INSERT INTO job_offline_report",
              "smart_resume.job_offline_report"),
            M("call", 5, 6, "notifyReportReceived → RECEIVED", "notificationMapper.insertWithLink（标注人）",
              "JobOfflineReportServiceImpl.java:407-412"),
            M("call", 5, 6, "notifyAdminsPending → PENDING", "notificationMapper.insertWithLink（所有 role=1）",
              "JobOfflineReportServiceImpl.java:424-438"),
            M("call", 6, 8, "INSERT notification（回执 + 待办）", "notification（type / biz_id / link）",
              "NotificationType.java:94/111；smart_resume.notification"),
            M("ret", 5, 2, "返回「已标注，等待核实」", "Result<OfflineReportResponse>；此阶段 job.status 不变",
              "JobController.java:304-305/279-280"),
            M("call", 1, 3, "（管理员侧）confirm-offline", "POST /api/job/admin/offline-report/{id}/confirm-offline",
              "OfflineReportAdminController.java:41/87-94"),
            M("call", 3, 4, "转发 OfflineReportAdminController", "confirmOffline(id, adminId, note)",
              "OfflineReportAdminController.java:87-94"),
            M("call", 4, 5, "confirmOffline(...) → updateStatus()", "JobOfflineReportServiceImpl#confirmOffline → JobServiceImpl#updateStatus",
              "JobOfflineReportServiceImpl.java:216；JobServiceImpl.java:1191"),
            M("call", 5, 7, "UPDATE job SET status=0", "job.status=0 / offline_at / offline_reason=user_report",
              "JobOfflineReportServiceImpl.java:216；JobServiceImpl.java:1191"),
            M("call", 7, 8, "写 job + job_offline_report(status=1)", "job / job_offline_report",
              "smart_resume.job / job_offline_report"),
            M("call", 5, 6, "notifyReportAccepted → ACCEPTED", "notificationMapper.insertWithLink（标注人）",
              "JobOfflineReportServiceImpl.java:444-451"),
            M("call", 6, 8, "INSERT notification（结果通知）", "notification；读取走 GET /api/notification",
              "NotificationType.java:97；NotificationController.java"),
            M("ret", 5, 1, "返回核实结果", "Result<OfflineReportRow>；标注人收到 JOB_REPORT_ACCEPTED",
              "OfflineReportAdminController.java:94"),
        ],
        alt=None,
        footer="注：核实不成立走 /reject → JOB_REPORT_REJECTED、job.status 保持 1；通知由 job-service 直写 notification 表。",
    ),

    # ------------------------------------------------------------ 图 5 采集任务
    dict(
        file="05-采集任务.png",
        title="图 5　采集任务顺序图（额度预占 → 采集 → 结算）",
        case="用例：采集任务　|　链：管理端 → 网关 → AdminController → 采集端 → 三平台 → 入库",
        actors=[
            A("管理员", "actor", True),
            A("采集控制页", "Vue 3 页面"),
            A("网关", ":8080"),
            A("AdminController", "CrawlTaskServiceImpl"),
            A("CrawlBudgetService", "预算服务"),
            A("采集端", "FastAPI :8000"),
            A("平台", "BOSS / 猎聘 / 智联"),
            A("JobIngestService", "ServiceImpl / Mapper"),
            A("MySQL", "job / spider_log"),
        ],
        msgs=[
            M("call", 0, 1, "提交采集任务（关键词 / 城市 / 条数）", "CrawlStartRequest",
              "AdminController.java:102-103"),
            M("call", 1, 2, "POST /api/admin/spider/start", "POST /api/admin/spider/start（role=1）",
              "AdminController.java:102"),
            M("call", 2, 3, "startSpider(request, authorization)", "AdminController#startSpider → CrawlTaskServiceImpl#start",
              "AdminController.java:103-106"),
            M("call", 3, 4, "reserveBudget → reserveCrawlBudget", "CrawlTaskServiceImpl#reserveBudget → jobFeignClient",
              "CrawlTaskServiceImpl.java:269/1017-1029"),
            M("call", 4, 8, "reserve(platform, pages) 预占额度", "CrawlBudgetService#reserve；crawl_daily_budget / crawl_page_reservation",
              "CrawlBudgetController.java:68-74；CrawlBudgetServiceImpl.java:79"),
            M("ret", 8, 4, "返回 reservationId", "ReserveResponse（reservation_id / 预占页数）",
              "CrawlBudgetServiceImpl.java:79"),
            M("call", 3, 5, "GET /api/jobs/search?platform=...", "采集端 FastAPI 列表接口（Feign / httpx）",
              "CrawlTaskServiceImpl.java:156/406"),
            M("call", 5, 6, "请求平台列表页 / 逐条详情", "GET /api/jobs/detail；BOSS 走 CDP，猎聘 / 智联 httpx 直连",
              "CrawlTaskServiceImpl.java:88/239；api_server.py"),
            M("ret", 6, 5, "返回岗位列表 / 详情 JSON", "原始岗位数据（含 security_id / source_job_id）",
              "api_server.py；Platforms.java"),
            M("self", 5, 5, "清洗去重", "按 (source, source_job_id)，取不到 ID 退回 spider_log.url_hash",
              "JobIngestServiceImpl.java:88/441；SourceJobIdExtractor.java:25"),
            M("call", 3, 7, "ingest(items) → POST /api/job/ingest", "CrawlTaskServiceImpl#ingest → jobFeignClient.ingest（带管理员 token）",
              "CrawlTaskServiceImpl.java:948-953；JobController.java:192"),
            M("call", 7, 8, "去重 + INSERT job / job_skill", "JobIngestServiceImpl#ingest；job / job_skill / skill_tag",
              "JobIngestServiceImpl.java:323/441"),
            M("call", 7, 8, "spiderLogMapper.insert(url_hash, url, 1)", "写 spider_log（采集溯源指纹）",
              "JobIngestServiceImpl.java:473；SpiderLog.java:16"),
            M("ret", 8, 3, "返回 IngestResponse(inserted/updated)", "Result<Map<String,Object>>（入库统计）",
              "CrawlTaskServiceImpl.java:953；IngestResponse.java:24"),
            M("call", 3, 4, "按实际用量结算 finish(id, 0, actual)", "CrawlBudgetService#finish；失败 / 未启动退回 finish(id,0,0)",
              "CrawlTaskServiceImpl.java:1053+；CrawlBudgetServiceImpl.java:165"),
            M("call", 4, 8, "UPDATE crawl_page_reservation 状态=1", "crawl_page_reservation（0 预占中 → 1 已结算）",
              "CrawlPageReservation.java:15；CrawlBudgetServiceImpl.java:165"),
            M("ret", 3, 1, "返回采集统计", "CrawlTask（taskId / 进度 / 条数）",
              "AdminController.java:107/118-120"),
        ],
        alt=None,
        footer="注：spider_log 与 job 在同一入库事务里写入；额度结算走 finish 按实际用量冲抵预占，未启动的预占单结算成 0 页全额退回。",
    ),
]

# ---------------------------------------------------------------- 与工单措辞的差异（如实登记）
DIFFS = [
    ("图 1", "工单把「校验密码(bcrypt)」写在「查 sys_user」之前",
     "先查到 BCrypt 散列才能校验，源码顺序是 selectByEmail → PasswordUtils.matches → JwtUtils.generateToken；"
     "图按源码顺序画，编号 5~10。",
     "UserServiceImpl.java:80/85/94"),
    ("图 1", "工单列「写入登录态(可选 Redis)」",
     "login() 未写 Redis：登录态是 JWT + 前端 localStorage，Redis 只用于验证码 / 票据 / 岗位与推荐缓存。"
     "图上保留 Redis 生命线但不给它画任何消息（编的删掉）。",
     "UserServiceImpl.java:79-95；Login.vue:176"),
    ("图 2", "工单写「前端轮询 status 接口」",
     "GET /api/resume/status/{id} 真实存在（ResumeController.java:188），但同文件注释说明当前前端读"
     "简历列表的 parseStatus、无人调它。图上按接口画，说明里标注这条实现边界。",
     "ResumeController.java:185/188-204"),
    ("图 3", "工单把「写 match_record」放在 recommend 链内",
     "recommend 只算不存（MatchController.java:123），落库由 POST /api/match/save → saveOrUpdateMatch 完成；"
     "且源码注明当前前端并未调用 saveMatch。图上把留痕画成推荐返回之后的 16~19 号消息。",
     "MatchController.java:104/106-116/123/136-157"),
    ("图 4", "工单列参与者「NotificationService」",
     "match-service 有 NotificationService（读取侧），但标注链路的通知由 job-service 的 "
     "`notificationMapper.insertWithLink` 直写 notification 表。框名改为「通知写入 / notificationMapper」，"
     "消息指向真实方法。",
     "JobOfflineReportServiceImpl.java:411/437/449；NotificationServiceImpl.java:49"),
    ("图 5", "工单把「写 spider_log」放在结算之后",
     "spider_log 与 job 在 `JobIngestServiceImpl#ingest` 的同一入库环节写入（:473），结算是之后的 "
     "`CrawlBudgetService#finish`。图按源码顺序画 12~14 号消息。",
     "JobIngestServiceImpl.java:441/473；CrawlBudgetServiceImpl.java:165"),
]


# ================================================================= 渲染
def _text(ax, x, y, s, size=8.0, color=INK, bold=False, ha="center", va="center",
          bbox=None, zorder=6, style="normal"):
    ax.text(x, y, s, fontproperties=FPB if bold else FP, fontsize=size, color=color,
            ha=ha, va=va, zorder=zorder, style=style, linespacing=1.3, bbox=bbox)


def _fs_for(text, base, bw):
    """按框宽自动收缩字号：中文按 1em、西文按 0.56em 估算，五张图同一算法。

    长类名（OfflineReportService / CrawlBudgetService 等）若不收缩会串到相邻框。
    """
    em = sum(1.0 if ord(c) > 127 else 0.56 for c in text)
    if em <= 0:
        return base
    avail_pt = bw * 72 * 0.90
    return max(6.6, min(base, avail_pt / em))


def _columns(n):
    xs = []
    step = (RIGHT - LEFT) / n
    for i in range(n):
        xs.append(LEFT + step * (i + 0.5))
    return xs, step


def _layout_msgs(fig):
    """算每条消息的 y；alt 分区切换时额外留白。返回 [(msg, y), ...] 与 dy。"""
    msgs = fig["msgs"]
    gaps = 0
    prev = ""
    for m in msgs:
        f = m["frame"]
        if f and f != prev:
            gaps += ALT_GAP
        prev = f
    avail = MSG_TOP - MSG_BOTTOM - gaps
    dy = min(0.46, avail / len(msgs))
    out = []
    y = MSG_TOP
    prev = ""
    for m in msgs:
        f = m["frame"]
        if f and f != prev:
            y -= ALT_GAP
        out.append((m, y))
        y -= dy
        prev = f
    return out, dy


def render(fig, out_dir: Path):
    n = len(fig["actors"])
    cx, step = _columns(n)
    placed, dy = _layout_msgs(fig)
    y_of = {id(m): y for m, y in placed}

    figure = plt.figure(figsize=(W, H), facecolor=PAPER)
    ax = figure.add_axes([0, 0, 1, 1])
    ax.set_xlim(0, W)
    ax.set_ylim(0, H)
    ax.set_aspect("equal")
    ax.axis("off")

    # ---- 标题 ----
    _text(ax, W / 2, HEAD_TOP, fig["title"], 16.0, INK, True)
    _text(ax, W / 2, HEAD_SUB, fig["case"], 9.6, GRAY)
    _text(ax, W - 0.30, HEAD_TOP, "smart-recruit · UML 顺序图", 7.8, GRAY, ha="right")
    ax.add_line(Line2D([0.30, W - 0.30], [HEAD_SUB - 0.18, HEAD_SUB - 0.18],
                       color="#D9E2EC", lw=0.8, zorder=1))

    # ---- 参与者框 / 火柴人 / 生命线 ----
    bw = min(step * 0.88, 1.70)
    for i, a in enumerate(fig["actors"]):
        x = cx[i]
        if a["actor"]:
            s = 0.62
            foot = BOX_TOP + 0.02
            ax.add_patch(Circle((x, foot + 0.46 * s), 0.075 * s, facecolor=WHITE,
                                edgecolor=BLUE, lw=1.2, zorder=3))
            ax.add_line(Line2D([x, x], [foot + 0.385 * s, foot + 0.16 * s],
                               color=BLUE, lw=1.1, zorder=3))
            ax.add_line(Line2D([x - 0.14 * s, x + 0.14 * s], [foot + 0.32 * s, foot + 0.32 * s],
                               color=BLUE, lw=1.1, zorder=3))
            ax.add_line(Line2D([x, x - 0.12 * s], [foot + 0.16 * s, foot],
                               color=BLUE, lw=1.1, zorder=3))
            ax.add_line(Line2D([x, x + 0.12 * s], [foot + 0.16 * s, foot],
                               color=BLUE, lw=1.1, zorder=3))
            _text(ax, x, BOX_TOP - 0.16, a["name"], 9.6, INK, True)
        else:
            ax.add_patch(FancyBboxPatch((x - bw / 2, BOX_TOP), bw, BOX_H,
                                        boxstyle="round,pad=0,rounding_size=0.06",
                                        linewidth=1.0, edgecolor=BLUE_D,
                                        facecolor=BLUE_F, zorder=2))
            if a["sub"]:
                _text(ax, x, BOX_TOP + BOX_H - 0.17, a["name"], _fs_for(a["name"], 9.8, bw),
                      INK, True)
                _text(ax, x, BOX_TOP + 0.18, a["sub"], _fs_for(a["sub"], 7.4, bw), GRAY)
            else:
                _text(ax, x, BOX_TOP + BOX_H / 2, a["name"], _fs_for(a["name"], 9.8, bw),
                      INK, True)
        ax.add_line(Line2D([x, x], [LIFE_TOP, LIFE_BOTTOM], color=GRAY_L, lw=0.85,
                           linestyle=(0, (4, 3)), zorder=1))

    # ---- 激活条 ----
    for i, a in enumerate(fig["actors"]):
        if a["actor"]:
            continue
        ys = []
        for m, y in placed:
            if m["kind"] in ("call", "self") and m["dst"] == i:
                ys.append(y)
            if m["kind"] == "ret" and m["src"] == i:
                ys.append(y)
        if len(ys) < 2:
            continue
        top, bot = max(ys), min(ys)
        # 激活期只做很淡的底色提示：画粗边框会被误读成第二条生命线
        ax.add_patch(Rectangle((cx[i] - 0.022, bot - 0.045), 0.044, top - bot + 0.09,
                               facecolor="#EDF4FB", edgecolor="none", lw=0,
                               alpha=0.75, zorder=1.2))

    # ---- alt 组合片段 ----
    if fig["alt"]:
        framed = [(m, y) for m, y in placed if m["frame"]]
        top = max(y for _, y in framed) + 0.58
        bot = min(y for _, y in framed) - 0.26
        ax.add_patch(Rectangle((0.30, bot), W - 0.60, top - bot, facecolor="none",
                               edgecolor=ORANGE, lw=1.1, zorder=1.8))
        tag_w, tag_h = 0.58, 0.22
        ax.add_patch(Polygon([(0.30, top), (0.30 + tag_w, top),
                              (0.30 + tag_w - 0.10, top - tag_h), (0.30, top - tag_h)],
                             closed=True, facecolor=ORANGE_F, edgecolor=ORANGE,
                             lw=1.0, zorder=2.2))
        _text(ax, 0.30 + (tag_w - 0.10) / 2, top - tag_h / 2, "alt", 8.4, ORANGE, True, zorder=4)
        for k, (key, label) in enumerate(fig["alt"]["guards"]):
            group = [y for m, y in framed if m["frame"] == key]
            # 守卫标签必须在该分区首条消息的「主文字 + 副文字」之上，
            # 且水平方向让开左上角的 alt 五边形标签（0.30~0.88）
            gy = max(group) + 0.42
            _text(ax, 1.02, gy, label, 8.0, ORANGE, ha="left", zorder=5,
                  bbox=dict(facecolor=WHITE, edgecolor="none", pad=0.15, alpha=0.94))
            if k == 0:
                split = (min(group) + max([y for m, y in framed if m["frame"] != key])) / 2
                ax.add_line(Line2D([0.30, W - 0.30], [split, split], color=ORANGE,
                                   lw=0.8, linestyle=(0, (5, 3)), zorder=2.0))

    # ---- 消息 ----
    white_box = dict(facecolor=WHITE, edgecolor="none", pad=0.16, alpha=0.94)
    for idx, (m, y) in enumerate(placed, start=1):
        kind, src, dst = m["kind"], m["src"], m["dst"]
        color = GRAY if kind == "ret" else BLUE
        ls = (0, (4, 2)) if kind == "ret" else "-"
        label = "%d. %s" % (idx, m["label"])
        if kind == "self":
            x = cx[src]
            dw, dh = 0.30, 0.17
            ax.add_line(Line2D([x, x + dw], [y, y], color=color, lw=1.1, linestyle=ls, zorder=3))
            ax.add_line(Line2D([x + dw, x + dw], [y, y - dh], color=color, lw=1.1,
                               linestyle=ls, zorder=3))
            ax.add_patch(FancyArrowPatch((x + dw, y - dh), (x + 0.02, y - dh),
                                         arrowstyle="-|>", mutation_scale=9, color=color,
                                         linewidth=1.1, linestyle=ls, zorder=3,
                                         shrinkA=0, shrinkB=0))
            tx = min(x + dw + 0.10, W - 0.40)
            _text(ax, tx, y + 0.085, label, 9.0, INK if kind != "ret" else GRAY,
                  ha="left", bbox=white_box)
            if m["sub"]:
                _text(ax, tx, y + 0.225, m["sub"], 7.1, GRAY, ha="left",
                      bbox=white_box)
        else:
            ax.add_patch(FancyArrowPatch((cx[src], y), (cx[dst], y), arrowstyle="-|>",
                                         mutation_scale=10, color=color, linewidth=1.15,
                                         linestyle=ls, zorder=3, shrinkA=2, shrinkB=2))
            mid = (cx[src] + cx[dst]) / 2
            tx = max(1.10, min(mid, W - 1.10))
            _text(ax, tx, y + 0.085, label, 9.0, INK if kind != "ret" else GRAY,
                  bbox=white_box)
            if m["sub"]:
                _text(ax, tx, y + 0.225, m["sub"], 7.1, GRAY, bbox=white_box)

    # ---- 底部图例 ----
    ax.add_line(Line2D([0.30, W - 0.30], [0.70, 0.70], color="#D9E2EC", lw=0.8, zorder=1))
    _text(ax, W / 2, 0.50,
          "实线箭头 = 调用　│　虚线箭头 = 返回　│　编号按时间顺序连续　│　竖向虚线 = 生命线　│　浅蓝窄条 = 激活期　│　alt = 组合片段",
          8.4, INK)
    _text(ax, W / 2, 0.30, fig["footer"], 7.8, GRAY)
    _text(ax, W / 2, 0.11,
          "消息编号 → 接口 / 方法 / 表 对照见《T200-顺序图说明.md》　·　全部消息对应 afterEnd / frontEnd / 采集端源码",
          7.4, GRAY)

    out_dir.mkdir(parents=True, exist_ok=True)
    path = out_dir / fig["file"]
    figure.savefig(path, dpi=DPI, facecolor=PAPER)
    plt.close(figure)
    return path


# ================================================================= 自检 + 说明文档
def self_check():
    problems = []
    for f in FIGURES:
        n = len(f["actors"])
        for i, m in enumerate(f["msgs"], start=1):
            tag = "%s #%d" % (f["file"], i)
            if m["kind"] not in ("call", "ret", "self"):
                problems.append(tag + " 未知消息类型")
            for k in ("src", "dst"):
                if not (0 <= m[k] < n):
                    problems.append(tag + " 参与者下标越界 %s=%s" % (k, m[k]))
            if m["kind"] == "ret" and m["src"] == m["dst"]:
                problems.append(tag + " 返回箭头起止相同")
            for key in ("label", "ref", "basis"):
                if not m.get(key):
                    problems.append(tag + " 缺 " + key)
            for w in BAN_WORDS:
                if w in m["label"] or w in m["ref"] or w in m["basis"] or w in m["sub"]:
                    problems.append(tag + " 出现禁用词 " + w)
        if f["alt"]:
            frames = {x[0] for x in f["alt"]["guards"]}
            used = {m["frame"] for m in f["msgs"] if m["frame"]}
            if frames != used:
                problems.append(f["file"] + " alt 分区与 frame 标记不一致")
        for w in BAN_WORDS:
            if w in f["title"] or w in f["case"] or w in f["footer"]:
                problems.append(f["file"] + " 图内出现禁用词 " + w)
            for a in f["actors"]:
                if w in a["name"] or w in a["sub"]:
                    problems.append(f["file"] + " 参与者框出现禁用词 " + w)
        if f["alt"]:
            for _, label in f["alt"]["guards"]:
                for w in BAN_WORDS:
                    if w in label:
                        problems.append(f["file"] + " alt 守卫出现禁用词 " + w)
    for w in BAN_WORDS:
        for fixed in ("实线箭头 = 调用　│　虚线箭头 = 返回　│　编号按时间顺序连续　│　竖向虚线 = 生命线　│　浅蓝窄条 = 激活期　│　alt = 组合片段",):
            if w in fixed:
                problems.append("图例固定文字出现禁用词 " + w)
    return problems


def write_md(md_path: Path, out_dir: Path):
    lines = []
    add = lines.append
    add("# 项目顺序图说明（T200）")
    add("")
    add("配套图：`%s/01-登录.png` … `05-采集任务.png`，共 5 张，每张 2400 × 2100 px、白底。"
        % out_dir.name)
    add("")
    add("## 1. 读图约定")
    add("")
    add("| 图元 | 含义 |")
    add("| --- | --- |")
    add("| 顶部一排浅蓝框 | 参与者 / 对象；框下竖向虚线是生命线，浅蓝窄条是激活期 |")
    add("| 左侧火柴人 | 操作发起人（actor），图 4 有「求职者 / 管理员」两个 |")
    add("| 蓝色实线箭头 | 调用（消息名前带连续编号 1. 2. 3. …） |")
    add("| 灰色虚线箭头 | 返回，同样占用一个连续编号 |")
    add("| 橙色 alt 框 | UML 组合片段，两条互斥路径用水平虚线分隔（图 2） |")
    add("")
    add("编号按消息发生的先后顺序从 1 连续编到最后一条，调用与返回都在编号内，"
        "因此下表每行都能在图上找到同号箭头。")
    add("")
    add("一个用例图可以对应多个顺序图：本组按 5 条真实调用链各出 1 张，"
        "其中图 2 用 alt 把同一用例的两条路径合在一张里。五张使用同一套线宽、字号、"
        "参与者框样式与配色。")
    add("")
    add("| 图 | 文件 | 对应用例 | 参与者数 | 消息数 | alt |")
    add("| --- | --- | --- | --- | --- | --- |")
    cases = ["用户登录 / 身份认证", "上传简历并 AI 解析", "智能匹配推荐",
             "标注下架 → 管理员核实 → 通知", "采集任务（额度预占与结算）"]
    for f, c in zip(FIGURES, cases):
        add("| %s | `%s` | %s | %d | %d | %s |"
            % (f["title"].split("　")[0], f["file"], c, len(f["actors"]),
               len(f["msgs"]), "有" if f["alt"] else "—"))
    add("")
    add("## 2. 逐图「消息编号 → 接口 / 方法 / 表」对照表")
    add("")
    add("> 代码依据列路径相对 `afterEnd/<服务>/src/main/java/com/smartrecruit/`，"
        "前端相对 `frontEnd/`，采集端相对独立仓库 `boss-agent-cli/`；行号为只读核对时的实测行号。"
        "没有行号的方法名同样可在对应类中检索到。")
    add("")
    for f in FIGURES:
        add("### %s　`%s`" % (f["title"].replace("　", " "), f["file"]))
        add("")
        add("参与者（从左到右）：" + " ｜ ".join(a["name"] for a in f["actors"]) + "。")
        add("")
        add("| 编号 | 类型 | 图上消息 | 接口 / 方法 / 表 | 代码依据 |")
        add("| --- | --- | --- | --- | --- |")
        for i, m in enumerate(f["msgs"], start=1):
            kind = {"call": "调用·实线", "ret": "返回·虚线", "self": "自调用·实线"}[m["kind"]]
            label = m["label"] + ("（%s）" % m["sub"] if m["sub"] else "")
            label = label.replace("|", "\\|")
            ref = m["ref"].replace("|", "\\|")
            basis = m["basis"].replace("|", "\\|")
            # 编号列保持纯数字，alt 分区标记放到「图上消息」列，便于逐行核对连续性
            mark = "　**[alt %s]**" % m["frame"] if m["frame"] else ""
            add("| %d | %s | %s%s | %s | `%s` |" % (i, kind, label, mark, ref, basis))
        add("")
        add("> " + f["footer"])
        add("")

    add("## 3. alt 分支说明（图 2：结构门不通过那条）")
    add("")
    add("图 2 的 12~19 号消息被一个 `alt` 组合片段包住，条件来自 10~11 号消息 "
        "`ResumeStructureGate.evaluate(text, minChars=200, minSectionHits=3)` 的返回值 "
        "`gate.resume()`。四项条件须同时成立：身份线索（手机号 / 邮箱）、经历线索"
        "（教育或工作·项目段落）、段落词命中 ≥ 3 类、正文 ≥ 200 字。")
    add("")
    add("| 分支 | 条件 | 走向 | 落库 |")
    add("| --- | --- | --- | --- |")
    add("| **[alt A] 不通过** | `gate.resume() == false` | 12 `rejectNotResume` → "
        "13 置 `parse_status=2` + `error_message` → 14 前端看到 status=2 提示重新上传，**流程结束** | "
        "`resume` 主表两列；不写三张子表，不调用 DeepSeek，不产生费用 |")
    add("| **[alt B] 通过** | `gate.resume() == true` | 15 `DeepSeekClient.parse` → "
        "16 返回结构化 JSON → 17 回填主表与三张子表 → 18 置 `parse_status=1` → "
        "19 前端轮询到 status=1 后拉取结果渲染 | `resume`、`resume_education`、"
        "`resume_skill`、`resume_work_experience`，另补 `skill_tag` |")
    add("")
    add("结构门放在付费调用之前：它是纯本地字符串 / 正则判定，零成本、可解释，"
        "`error_message` 会写明缺的是哪一项（`NO_IDENTITY` / `NO_EXPERIENCE` / "
        "`INSUFFICIENT_SECTIONS` / `TOO_SHORT`）。两条分支互斥，编号仍按图上时间顺序连续。")
    add("")
    add("图 4 还有一个未画成 alt 的次要分支：管理员走 `/reject` 时写 "
        "`JOB_REPORT_REJECTED`、`job_offline_report.status=2`，`job.status` 保持 1；"
        "本图按工单要求只画 confirm-offline 成立的这条主线。")
    add("")

    add("## 4. 与工单措辞的差异（按源码核实后调整，未编造调用）")
    add("")
    add("工单五条链的主题与顺序照写，但以下 6 处「工单写法」与代码实况不一致，"
        "图上按真实接口 / 方法名画，避免答辩时对不上代码：")
    add("")
    add("| 图 | 工单措辞 | 代码实况与图上处理 | 依据 |")
    add("| --- | --- | --- | --- |")
    for g, wording, reality, basis in DIFFS:
        add("| %s | %s | %s | `%s` |" % (g, wording, reality, basis))
    add("")
    add("另外两处实现边界（接口在、调用方暂时没接）与一条 Redis 口径，一并如实登记：")
    add("")
    add("- `GET /api/resume/status/{resumeId}` 已实现（`ResumeController.java:188`），"
        "但同文件 `:185` 注明前端当前读简历列表的 `parseStatus`，未轮询该端点；图 2 按接口画。")
    add("- `POST /api/match/save` 已实现（`MatchController.java:106`），"
        "但同文件 `:104` 注明当前前端页面并未调用 `saveMatch`（只有 `api/match.js` 里的定义）；"
        "图 3 把留痕标成可选调用。")
    add("- 图 1 与图 3 保留 `Redis` 生命线：图 1 确实无写入（登录态是 JWT + localStorage），"
        "所以不给它画消息；图 3 的 `recommendCache.get/set` 是真实调用"
        "（`MatchServiceImpl.java:183-200`）。")
    add("")

    problems = self_check()
    add("## 5. 验收自检")
    add("")
    add("| 验收项 | 结果 |")
    add("| --- | --- |")
    add("| ① 每条消息能指到真实接口 / 方法 / 表 | 通过：共 %d 条消息，每条都有 `ref` + `basis`，"
        "见第 2 节对照表；与工单措辞不符的 6 处按源码改名并登记在第 4 节 |"
        % sum(len(f["msgs"]) for f in FIGURES))
    add("| ② 生命线 / 箭头方向 / 编号 | 通过：参与者下标、返回箭头起止、编号 1..N 连续由脚本 "
        "`--list` 自检；调用实线、返回虚线、生命线竖向虚线 |")
    add("| ③ 至少一张 alt | 通过：图 2 的 12~19 号消息在 `alt [结构门不通过 / 通过]` 内 |")
    add("| ④ 五张风格一致 | 通过：同一渲染器、同一套 2400×2100 画布 / 线宽 / 字号 / 配色 / 框样式 |")
    add("| ⑤ 不出现指定词 | 通过：脚本对图内文字与表格字段做禁用词自检，命中数 %d |" % len(problems))
    add("")
    add("## 6. 复现方式")
    add("")
    add("```bash")
    add("cd E:/TSG/final-project-training/tools/figures")
    add("D:/python/python.exe fig_t200_sequence.py            # 出 5 张图 + 重写本说明")
    add("D:/python/python.exe fig_t200_sequence.py --list     # 只自检并打印消息清单")
    add("D:/python/python.exe fig_t200_sequence.py --out-dir E:/ds/.bak-t200/draft --no-md")
    add("```")
    add("")
    add("脚本只读源码核对结论、只写 `E:/ds/交付/T200-顺序图/` 与本说明；"
        "不改业务代码、不触发采集、不启停服务、不提交版本库。")

    text = "\n".join(lines) + "\n"
    for w in BAN_WORDS:
        if w in text:
            raise RuntimeError("说明文档出现禁用词：" + w)
    md_path.parent.mkdir(parents=True, exist_ok=True)
    md_path.write_text(text, encoding="utf-8")
    return md_path, text


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out-dir", default=str(DEFAULT_OUT))
    ap.add_argument("--md", default=str(DEFAULT_MD))
    ap.add_argument("--no-md", action="store_true")
    ap.add_argument("--list", action="store_true")
    args = ap.parse_args()

    problems = self_check()
    if args.list:
        for f in FIGURES:
            print("\n%s  (%d 参与者 / %d 消息%s)"
                  % (f["title"], len(f["actors"]), len(f["msgs"]),
                     " / alt" if f["alt"] else ""))
            for i, m in enumerate(f["msgs"], start=1):
                print("  %2d. [%s%s] %s -> %s" %
                      (i, m["kind"], ("/" + m["frame"]) if m["frame"] else "",
                       m["label"], m["ref"]))
        print("\n自检问题：%d" % len(problems))
        for p in problems:
            print("  ! " + p)
        return 1 if problems else 0

    if problems:
        for p in problems:
            print("  ! " + p, file=sys.stderr)
        return 1

    out_dir = Path(args.out_dir)
    for f in FIGURES:
        p = render(f, out_dir)
        print("saved %-30s 2400 x 2100 px  (%d 消息)" % (p.name, len(f["msgs"])))
    if not args.no_md:
        md, text = write_md(Path(args.md), out_dir)
        print("saved %-30s (%d 字符)" % (md.name, len(text)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
