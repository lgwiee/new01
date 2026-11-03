# T165 报告：智联 JD 走本地提取（平台请求 0 次）

日期：2026-11-03　｜　工单：`E:\ds\_msg-t165-zhilian-local-jd.md`　｜　状态：**完成（未 commit）**

---

## 0. 一句话结论

智联 448 条缺 JD 的在招岗位，正文本来就在 `job.raw_text` 里。
`backfillJd` 新增一条**本地提取**分支（`detailCalls=0`、`searchCalls=0`、平台请求 0 次），
跑完 **439 条入库**（`jd_source='raw_fallback'`），覆盖率 **82/530 = 15.5% → 521/530 = 98.3%**，
剩余 9 条全部是"正文本身不足 80 字"，按 `isJdLike` 如实拒绝，没拿整条报文冒充正文。

| 指标 | 前 | 后 |
|---|---|---|
| 智联在招 | 530 | 530 |
| 有合格 JD（≥80 字） | 82（15.5%） | **521（98.3%）** |
| `jd_source='detail'` | 55 | 55（未动） |
| `jd_source='raw_fallback'` | 27 | **466（+439）** |
| 仍缺 JD | 448 | **9** |

---

## 1. 改了什么（3 个文件，均在 `afterEnd/job-service`）

| 文件 | 改动 |
|---|---|
| `service/impl/JobIngestServiceImpl.java` | ① `extractJdFromRawText()` 加智联两条口径；② 新增 `jdFromRawText()`（入库与回填共用同一套"提取+质量门"）；③ `runBatch` 新增 `localExtractTargets` 分流 + `runLocalRawExtraction()`；④ `platformBoundCount()`，预占只算"真会出网"的条数 |
| `mapper/JobMapper.java` | 新增 `selectRawTextById()`、`backfillJdFromRawById()`（后者多一条 `jd_source <> 'detail'` 的降级保护） |
| `test/.../JdBackfillT165Test.java` | 新增 5 条单测（JSON 分支 / 尾部块分支 / 标记缺失返回 null / 幂等不覆盖 / 短正文不过门） |

备份：`afterEnd/.bak-t165/`（job-service 两个 java + admin 的 `source-capabilities.json` + 采集端 `platforms.py` 两份副本）。

### 1.1 智联 JSON 键路径——先打印再写，没有猜

在库里 3 条合法 JSON 的智联行（id=305）上逐层打键：

```
JSON_KEYS(raw_text)                                   -> 122 个键，含 jobDetailData
JSON_KEYS($.jobDetailData)                            -> 20 个键，含 position
JSON_KEYS($.jobDetailData.position)                   -> 9 个键，含 desc
JSON_KEYS($.jobDetailData.position.desc)              -> 8 个键，含 description
JSON_TYPE($.jobDetailData.position.desc.description)  -> STRING
```

与 `ZhilianPlatformScraper` 类注释里的路径一致，代码里落成常量 `ZHILIAN_DESC_PATH`。

### 1.2 非 JSON：只认尾部块标记，标记缺失返回 null

标记本体 `--- 职位描述正文（平台返回）---` 收成常量 `PLATFORM_DESC_MARKER`，
`mergeRawText()` 写出去时也引用它（两边各写一份字面量 = 改一处忘一处，提取会静默失效）。

**分支顺序**：JSON（`jd` → 智联四层键）→ 正则抠 `"jd":"…"` → 尾部块标记。
标记**排在正则之后**是为了不改猎聘口径；实测这 448 行 raw_text 里 `"jd":` 出现 **0** 次
（`SELECT COUNT(*) ... raw_text LIKE '%"jd":%'` = 0），两者不会打架。

### 1.3 为什么把智联分流成一支、而不是接进 `runDirectDetails`

`DetailCapability.NONE`（智联）在任何采集分支之前就被分流到 `runLocalRawExtraction`，
判据是**能力**不是平台名（T151 的规矩）。`runDirectDetails` / `BY_PLATFORM_ID` 一个字没动——
那条路挂 `ExpiredOfflineGuard`，连续 404 会被当成下架硬证据，把 448 条在招岗位标 `status=0` 且不可逆。

---

## 2. 验收（每条给原始输出）

### 2.1 覆盖率 before / after

```
-- before（跑批前实测）
在招            530
有合格JD(>=80)   82          → 15.5%
缺JD            448
其中含jobDetailData 448
其中 JSON_VALID=1    3
其中含尾部块标记     445

-- after
在招            530
有JD>=80        521          → 98.3%
jd_source=raw_fallback 466
jd_source=detail        55
detail但<80字            0
raw_fallback但<80字      0
仍缺JD                   9
```

### 2.2 实际写入条数

```sql
SELECT COUNT(*) FROM job WHERE source='zhilian' AND jd_source='raw_fallback';
-- 466  （T165 之前是 27 → 本单写进 439 条）
```

### 2.3 抽 5 条（id / 长度 / 前 40 字）

```
907  679  岗位职责： 1、负责 UWB 雷达信号算法方案设计、算法开发与仿真验证，输出可落
913  819  1、负责业务平台的全生命周期开发与迭代，涵盖前端交互、后端服务、数据库设计及基础
915  597  工作职责 1. 负责人力资源服务相关业务系统（含招聘管理、客户管理、数据看板等模
917  491  工作职责 1.按照项目工作任务要求，制定开发组的开发计划，并进行有效的监督执行保
920  884  岗位职责 1. 负责核心业务系统的架构设计、开发与优化，保障系统高可用、高性能的
```

### 2.4 幂等：连跑两次第二次 `updated=0`

```
[batch 9]  requested=9 updated=0 skipped=0 notFound=0 failed=9 detailCalls=0 searchCalls=0
[batch 10] requested=9 updated=0 skipped=0 notFound=0 failed=9 detailCalls=0 searchCalls=0
```

（第一次修复前的 batch 6/7/8 都是 `updated=1`，原因是踩到一个真 bug，见 §3.2，已修。）

### 2.5 不许被覆盖（断言，两条都实测）

**(a) 已有 JD 的行**——点名 5 条（2 条 `detail`、3 条早期 `raw_fallback`）：

```
mode=ids requested=5 updated=0 skipped=5 failed=0 detailCalls=0 detailMode=none
  id=297 skipped  jdLen=384 已有 JD（384 字符），不覆盖
  id=298 skipped  jdLen=121 已有 JD（121 字符），不覆盖
  id=909 skipped  jdLen=149 已有 JD（149 字符），不覆盖
  id=910 skipped  jdLen=479 已有 JD（479 字符），不覆盖
  id=912 skipped  jdLen=660 已有 JD（660 字符），不覆盖
```

**(b) `jd_source='detail'` 行**——长度那条闸兜不住它（detail 正文可能不足 80 字），
所以做了可逆实验：把 id=909 的正文临时改成 19 字（仍标 detail），跑一次，再原样恢复。

```
-- 临时缩短
UPDATE job SET jd_text='岗位职责 临时缩短（T165 断言用）', jd_source='detail' WHERE id=909;
-- 跑批
mode=ids requested=1 updated=0 skipped=1 detailCalls=0
  id=909 result=skipped err=写入 0 行：处理期间该行已被补过 JD，或它已是 detail 正文（本地回退不降级覆盖）
-- 从备份表恢复并核对
恢复后 id=909 detail len=149 md5一致=1
备份表 job_t165_jd_bak 已 DROP（information_schema 复查 = 0）
```

这条证明 `backfillJdFromRawById` 的 `AND (jd_source IS NULL OR jd_source <> 'detail')` 真的生效，
不是只在 mock 里生效。

### 2.6 `detailCalls=0` / `searchCalls=0` / 平台请求 0 次

13 次**留档**跑批（1 次 5 条小跑 + 10 次全量批次 + 2 次断言）每一次输出都是：

```
detailCalls=0 searchCalls=0 markedOffline=0 detailMode=local_raw_text
```

§3.2 那 6 次意外跑里最后一份留档（`out.txt`，已清理）同样是 `detailCalls=0 searchCalls=0`。

账本侧同时核对（跑前 / 跑后完全一致，证明连额度预占都没发生）：

```
                跑前        跑后
crawl_daily_budget(2026-11-03)  list=7 detail=18   list=7 detail=18
crawl_page_reservation 行数     24               24
```

> 预占为 0 是**故意的**：`platformBoundCount()` 只数"真会打平台详情页"的条数，
> 智联这一支恒为 0 → `reserveForBackfill` 直接返回 null，连空预占单都不产生。
> 改造前若按条数预占，一批 50 条会先占掉 50 页详情额度 —— 而它一次请求都不发。

### 2.7 单测（5 条，要求 ≥4）

```
Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- JdBackfillT165Test
  T165-1 合法 JSON：从 jobDetailData.position.desc.description 取正文，零请求
  T165-2 非 JSON：取「职位描述正文（平台返回）」标记之后的文本，不含报文
  T165-3 标记缺失：返回 null（不拿整条 raw_text 冒充），记 failed 且不写库
  T165-4 幂等：写入 0 行记 skipped，已有合格 JD 的行连 raw_text 都不读
  T165-5 短正文不过质量门：记 failed（不写库），且不许每批重写同一行
```

### 2.8 `mvn -o -pl :job-service,:admin-service test`

```
job-service  ........................................ SUCCESS
admin-service ....................................... SUCCESS
BUILD SUCCESS

job-service 用例 216 条，0 失败（32 个 surefire 报告文件）
admin-service 用例  75 条，0 失败
```

---

## 3. 过程中踩到 / 发现的三个坑（如实记录）

### 3.1 8083 不许重启，跑批怎么落地

8083 上跑的还是旧 class。验收要求"真写进库"，所以用了一个**免注册的临时 Spring 上下文**：
`WebApplicationType.NONE` + `spring.cloud.nacos.discovery.enabled=false` +
`register-enabled=false`，直接调 `JobIngestService.backfillJd()`（controller 后面那一个方法），
跑完 `ctx.close()`。**没有**占用端口、**没有**注册进 Nacos、**没有**动 8083/8085 进程。
跑批器放在仓库外：`E:\ds\_t165\T165BackfillRunner.java`（不进工程、不影响 `mvn test`）。

### 3.2 踩坑一：`spring-boot-devtools` 把 `main` 又调了一遍，参数丢光，5 条小跑变成 6×50

第一次"5 条小跑"的输出是 `requested=50`，且分不清是哪 50 条。查因：`target/cp.txt` 里含
`spring-boot-devtools-3.2.11.jar`，devtools 会重启上下文并**再次调用 `main`**——第二次调用
`args` 为空，于是落到默认的 `source + limit=50`。实证：跑批器把 `args` 写进调试文件，
关掉 `-Dspring.devtools.restart.enabled=false` 前后分别是 `argc=0` / `argc=3`。

**后果（不掩饰）**：在发现之前，已经以"默认 50 条"的口径跑了 6 轮（每轮的输出文件互相覆盖，
只留下最后一份），原计划的"先 5 条小跑、再全量"顺序被打断。之后补做了真正的 5 条小跑
（id 907/908/913/915/916，`updated=5 detailCalls=0`），再按 50 条一批跑完剩余。
**数据没有写坏**：每条走的是同一个 `backfillJdFromRawById`，带"只在没有 JD 时写"的 WHERE，
不存在重复覆盖；库里最终 439 条落库、9 条被质量门拒，448 = 439 + 9 自洽。

> 说明：留档的 13 次跑批 `updated` 合计 193，加上意外跑写入的部分即为总数。
> 我没法把它和"净增 439 条"做逐条对账 —— 那 6 次的输出被覆盖了，且修复前 id=333 被重写了 3 次。
> 所以本节以**库里的净增量（27 → 466）为准**，不去凑一个看起来整齐的加法。

### 3.3 踩坑二：62 字的短正文被反复重写，`第二次 updated=0` 永远不成立

`isJdLike` 命中关键词（岗位职责/任职要求/工作职责/职位描述）时**不看长度**，
于是 id=333 一条 62 字、含"职位描述"的正文被判合格并写库；而下一批的取数条件是
`CHAR_LENGTH(jd_text) < 80`，它又被选中、又被重写 —— 实测 batch 6/7/8 连续三次 `updated=1`。

修法：回填侧补一道长度闸（`jd.text().length() < JD_MIN_LENGTH → failed`），
与既有 `applyJd()` 的口径逐字一致；单测 T165-5 就是拿"62 字含关键词"这个真实样本锁的。
修完后 batch 9/10 `updated=0`。
id=333 那一行被写进去的 62 字已回退成 NULL（`WHERE id=333 AND jd_source='raw_fallback' AND CHAR_LENGTH(jd_text)=62`，改前改后都已核对）。

### 3.4 踩坑三：采集端有**两份**副本，第一次改错了

`E:\SHUJV\demo\tool\boss-agent-cli`（用户档案里记的路径）与
`E:\SHUJV\demo\boss-agent-cli` 是两份不同进度的副本。
venv 实际加载的是后者（`boss_agent_cli.__file__` 指向 `E:\SHUJV\demo\boss-agent-cli\src\...`），
`E:\ds\_t39-gen-capabilities.py` 里的 `REPO` 也写的是它 —— **后者才是权威副本**。
第一次改的是 `tool\` 那副本，验证时发现输出没变才察觉；已还原 `tool\` 副本（`diff` 为空），
改动落到权威副本上。

---

## 4. 验收第 3 条（能力矩阵）——做了什么、没做什么

**没做**：`admin-service` 的 `SourceCapabilityController` 用的是
`source-capabilities.json`，那份 JSON 是 `boss schema`（35 条命令级契约）的生成期快照，
**没有"每平台 × detail"这个维度**。按工单"矩阵没有 detail 维度就写报告说明、别硬造字段"，
**没有**给它加字段、**没有**改 controller。

**做了**：真正的"每平台能力矩阵"在采集端 `commands/platforms.py::_PLATFORM_CAPABILITY_STATUS`，
那里智联的 `detail` 一直写着 `available`（对外宣称能用，实际 404）——本单把它改成
`not_supported`，并在 `_PLATFORM_NOTES` 里写清原因码：

```
{"capability":"detail","status":"not_supported","raw_status":"not_supported"}
候选者侧只读链路已接入（search / recommend / me / status）；detail 不可用：
ZHILIAN_DETAIL_ENDPOINT_GONE（原 /api/c/jobs/{id}/info 已 404，求职者侧需 x-zp-fe-sign 签名），
正文改用检索响应自带的 jobDetailData.position.desc.description；招聘者侧暂不可用。

-- 全平台 detail 分组（改后）
available: ["zhipin"]    not_supported: ["liepin", "qiancheng", "zhilian"]
```

- **不加死分支**：`platform=zhilian` 的 detail 分支一个字符没加，只改元数据（该命令只读本地元数据，0 网络请求）。
- 为什么复用 `not_supported` 而不新增状态值：状态值同时是 `--capability` 分组键与 legend 键，
  新增一个值要改三处结构、并让既有调用方解析到没见过的状态；精确原因码放在 notes 里能 grep 到。
- 该仓库 `tests/test_platforms_cmd.py`：**4 条失败是改动前就有的**（断言 `count==3`，而该副本已加入
  liepin 共 4 个平台）。用改动前的文件跑同一组测试，失败清单**一模一样**（4 failed, 8 passed），
  本单改动**没有新增失败** —— 这份证据也留在这里，免得被误认为是本次引入的。

---

## 5. 约束核对

| 约束 | 状态 |
|---|---|
| 平台请求 0 次 | ✅ 13 次跑批全部 `detailCalls=0 searchCalls=0`；额度账本 7/18 与预占单 24 条前后一致 |
| 不改采集端采集逻辑 | ✅ 只改 `platforms.py` 的能力矩阵元数据（一行状态 + 一条备注），无任何分支/请求 |
| 不动 `jobListColumns` / 前端 | ✅ `git status` 只有 3 个 job-service 文件（2 改 1 新增） |
| 不重启 8083/8085 | ✅ 未重启；跑批用免注册临时上下文，跑完退出，未占用端口 |
| 不 commit | ✅ 未提交 |
| 备份 `.bak-t165/` | ✅ 已建 |
| 先小跑再全量 | ⚠️ 被 devtools 打断过一次（§3.2），之后补做了真正的 5 条小跑 |

`git status --porcelain`：

```
 M afterEnd/job-service/src/main/java/com/smartrecruit/job/mapper/JobMapper.java
 M afterEnd/job-service/src/main/java/com/smartrecruit/job/service/impl/JobIngestServiceImpl.java
?? afterEnd/job-service/src/test/java/com/smartrecruit/job/service/impl/JdBackfillT165Test.java
```

---

## 6. 剩余 9 条为什么还是没 JD

| id | 形态 | 正文长度 | 原因 |
|---|---|---|---|
| 305 / 314 / 325 | 合法 JSON | 68 / 40 / 78 | `<80` 字且不含关键词 → `isJdLike` 拒 |
| 332 / 334 / 1079 / 1256 / 1347 | 尾部块 | 48 / 14 / 58 / 66 / 35 | 同上 |
| 333 | 尾部块 | 63 | 含"职位描述"关键词但只有 63 字 → 被回填的长度闸拒（§3.3） |

这 9 条**不是故障**，是平台返回的正文本身太短，凑不出可用的 JD。台账上记 `failed`（不是 `notFound`：
一条请求都没发，平台没说岗位没了）。

---

## 7. 回滚方式

```bash
# 代码
cp .bak-t165/job-service/JobIngestServiceImpl.java  job-service/src/main/java/com/smartrecruit/job/service/impl/
cp .bak-t165/job-service/JobMapper.java             job-service/src/main/java/com/smartrecruit/job/mapper/
rm    job-service/src/test/java/com/smartrecruit/job/service/impl/JdBackfillT165Test.java

# 采集端能力矩阵
cp .bak-t165/collector-live/platforms.py "E:/SHUJV/demo/boss-agent-cli/src/boss_agent_cli/commands/platforms.py"

# 数据（只回退本单写进去的批次）
# 前置：本单跑批前**没有**把原有 27 条 raw_fallback 的 id 落盘（这是本单的疏漏）。
# 因此"只退新增的 439 条"需要先用下面的近似判定把旧 27 条挑出来复核：
#   旧 27 条是 T103 时代从 raw_text.jd 回退写的，新 439 条是从尾部块/jobDetailData 提取的，
#   可用"jd_text 是否等于尾块文本"做近似区分，但**不保证 100% 正确**，务必人工抽查后再执行。
UPDATE job SET jd_text=NULL, jd_source=NULL
 WHERE source='zhilian' AND jd_source='raw_fallback'
   AND id NOT IN (/* 人工复核后的旧 27 条 id */);

# 若不做区分、整批回退（会把原有 27 条也一起退回"无 JD"）：
UPDATE job SET jd_text=NULL, jd_source=NULL
 WHERE source='zhilian' AND jd_source='raw_fallback';
```
