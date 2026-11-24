<script setup>
/**
 * 系统能力清单页（T214 P1-5b）
 *
 * 纯静态页：数据只有一个来源 —— utils/capabilities.js 的 MCP_TOOLS，
 * 而那份数据又通过 tools/mcp_server/verify_capabilities.py 与 MCP Server 的 TOOLS 对拍。
 * 所以本页**不写死任何工具字段**：表里 3 行全部 v-for 出来，服务端多一个工具／权限一变，
 * 页面自动跟着变，不会出现「页面和服务端说法不一致」。
 */
import { MCP_TOOLS } from '@/utils/capabilities'

/** 宿主接入命令（TSG_API_BASE / 凭据走环境变量，见下方第二张卡）。 */
const HOST_COMMAND = 'claude mcp add tsg-job -- python E:/TSG/final-project-training/tools/mcp_server/tsg_mcp_server.py'

/** 环境变量：三个变量都给默认值说明，便于答辩时讲清「不配也能跑」。 */
const ENV_VARS = [
  { name: 'TSG_API_BASE', value: '后端网关地址，默认 http://127.0.0.1:8080' },
  { name: 'TSG_MCP_EMAIL', value: '登录邮箱，默认 admin_demo@example.com' },
  { name: 'TSG_MCP_PASSWORD', value: '登录密码，默认演示账号口令' }
]

/** 实测摘要：stdio 冒烟的结论 + 三条示例输出（静态文案，来自提交 b050e1a 的冒烟记录）。 */
const SMOKE_RESULT = 'stdio 冒烟 5/5 通过'
const SAMPLES = [
  { tool: 'job_search', out: '按「Java」检索 → 返回岗位列表 + 总数，含标题/公司/城市/薪资/来源/发布时间' },
  { tool: 'resume_diagnose', out: '给一份简历 + 一个岗位 → 返回覆盖率、命中/缺失技能；无技能岗位给 reason=no_job_skill' },
  { tool: 'question_pick', out: '按「索引」抽 3 题 → 返回题干/方向/难度/标签，全部只读、不消耗 AI 额度' }
]
</script>

<template>
  <div class="capabilities">
    <header class="page-head">
      <h1>系统能力（MCP）</h1>
      <p class="sub">
        本系统把能力以 MCP 工具的形式暴露，任何 Agent 宿主都可调用；当前全部为<strong>只读</strong>
      </p>
    </header>

    <!-- ---------- 主表：工具名 / 所属模块 / 入参 / 出参 / 权限 ---------- -->
    <section class="table-wrap">
      <table class="cap-table">
        <thead>
          <tr>
            <th>工具名</th>
            <th>所属模块</th>
            <th>入参</th>
            <th>出参</th>
            <th>权限</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="tool in MCP_TOOLS" :key="tool.name">
            <td><code class="tool-name">{{ tool.name }}</code></td>
            <td>{{ tool.module }}</td>
            <td><code class="param">{{ tool.params }}</code></td>
            <td>{{ tool.returns }}</td>
            <td>
              <span class="perm-chip" :class="'perm-chip--' + tool.permission">{{ tool.permission }}</span>
            </td>
          </tr>
        </tbody>
      </table>
      <p class="table-note">共 {{ MCP_TOOLS.length }} 个工具，与 MCP Server 的 TOOLS 逐字段一致（由对拍脚本校验）。</p>
    </section>

    <!-- ---------- 三块小卡：接入命令 / 环境变量 / 实测结果 ---------- -->
    <section class="cards">
      <article class="info-card">
        <h2>① 宿主接入命令</h2>
        <p class="card-sub">把下面这行交给支持 stdio MCP 的 Agent 宿主即可注册。</p>
        <pre class="code-block"><code>{{ HOST_COMMAND }}</code></pre>
      </article>

      <article class="info-card">
        <h2>② 环境变量</h2>
        <p class="card-sub">可选；不设置时走默认值，改账号只需换邮箱/口令。</p>
        <ul class="env-list">
          <li v-for="env in ENV_VARS" :key="env.name">
            <code class="env-name">{{ env.name }}</code>
            <span class="env-desc">{{ env.value }}</span>
          </li>
        </ul>
      </article>

      <article class="info-card">
        <h2>③ 实测结果</h2>
        <p class="smoke"><span class="smoke__pass">{{ SMOKE_RESULT }}</span></p>
        <ul class="sample-list">
          <li v-for="s in SAMPLES" :key="s.tool">
            <code class="tool-name">{{ s.tool }}</code>
            <span class="sample-out">{{ s.out }}</span>
          </li>
        </ul>
      </article>
    </section>
  </div>
</template>

<style scoped>
.capabilities {
  max-width: 1120px;
  margin: 0 auto;
  /* T71 §B：站内页统一 96px 上内边距，避开 64px 固定导航栏 */
  padding: 96px 24px 64px;
}

.page-head {
  margin-bottom: 20px;
}

.page-head h1 {
  font-size: 26px;
  color: #18181b;
  margin: 0 0 8px;
}

.sub {
  color: #57534e;
  font-size: 14px;
  margin: 0;
  line-height: 1.7;
  max-width: 760px;
}

.sub strong {
  color: #15803d;
}

.table-wrap {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 14px;
  overflow-x: auto;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.03);
}

.cap-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
  min-width: 860px;
}

.cap-table th {
  text-align: left;
  padding: 13px 16px;
  background: #fafaf9;
  color: #78716c;
  font-weight: 600;
  border-bottom: 1px solid #e7e5e4;
  white-space: nowrap;
}

.cap-table td {
  padding: 14px 16px;
  color: #292524;
  line-height: 1.6;
  border-bottom: 1px solid #f5f5f4;
  vertical-align: top;
}

.cap-table tbody tr:last-child td {
  border-bottom: none;
}

.cap-table tbody tr:hover {
  background: #fffbf5;
}

.tool-name {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  font-weight: 600;
  color: #ea580c;
  background: #fff7ed;
  padding: 2px 7px;
  border-radius: 6px;
  white-space: nowrap;
}

.param {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  color: #57534e;
  word-break: break-word;
}

.perm-chip {
  display: inline-block;
  font-size: 12px;
  font-weight: 600;
  padding: 3px 10px;
  border-radius: 9999px;
  line-height: 1.5;
}

/* 权限 chip：read 用绿色，和「只读」语义一致 */
.perm-chip--read {
  color: #15803d;
  background: #dcfce7;
  border: 1px solid #86efac;
}

.table-note {
  margin: 0;
  padding: 10px 16px;
  font-size: 12px;
  color: #a8a29e;
  border-top: 1px solid #f5f5f4;
  background: #fafaf9;
}

.cards {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin-top: 18px;
}

.info-card {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 14px;
  padding: 18px;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.03);
  min-width: 0;
}

.info-card h2 {
  font-size: 15px;
  color: #18181b;
  margin: 0 0 6px;
}

.card-sub {
  font-size: 12px;
  color: #a8a29e;
  margin: 0 0 12px;
  line-height: 1.5;
}

.code-block {
  margin: 0;
  padding: 12px;
  background: #1c1917;
  border-radius: 8px;
  overflow-x: auto;
}

.code-block code {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 11px;
  color: #fed7aa;
  white-space: pre-wrap;
  word-break: break-all;
  line-height: 1.6;
}

.env-list,
.sample-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.env-list li,
.sample-list li {
  display: flex;
  flex-direction: column;
  gap: 3px;
  font-size: 12px;
  line-height: 1.5;
}

.env-name {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
  font-weight: 600;
  color: #0e7490;
}

.env-desc,
.sample-out {
  color: #57534e;
}

.smoke {
  margin: 0 0 12px;
}

.smoke__pass {
  display: inline-block;
  font-size: 12px;
  font-weight: 600;
  color: #15803d;
  background: #dcfce7;
  border: 1px solid #86efac;
  border-radius: 9999px;
  padding: 3px 10px;
}

@media (max-width: 900px) {
  .cards {
    grid-template-columns: 1fr;
  }
}
</style>
