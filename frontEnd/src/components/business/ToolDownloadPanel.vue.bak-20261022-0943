<script setup>
import { ref } from 'vue'

// T85-P3：下载采集工具面板（Profile tab）。
// 纯静态内容 + 两个 nginx 静态文件直链（zip / sha256），不经过后端 API。
// 版本号与哈希提为常量：发新版时只改这三行，模板不用动。
const TOOL_VERSION = '1.0.0'
const TOOL_FILE = `TSG-UserTool-${TOOL_VERSION}.zip`
const TOOL_SHA256 = 'CA035AFD54811235ED77CB98EC88168559CA6FA9E05747394C9DF2924B3A78E4'
const TOOL_SIZE_MB = '18.9'

const downloadUrl = `/downloads/${TOOL_FILE}`
const sha256Url = `/downloads/${TOOL_FILE}.sha256`

const copied = ref(false)

const copyHash = async () => {
  try {
    await navigator.clipboard.writeText(TOOL_SHA256)
    copied.value = true
    setTimeout(() => { copied.value = false }, 2000)
  } catch (e) {
    // 剪贴板权限被拒时降级：让用户手动选中复制
  }
}
</script>

<template>
  <div class="tool-dl">
    <!-- ① 这是什么 -->
    <section class="tool-dl__card">
      <h3 class="tool-dl__title">这是什么</h3>
      <p class="tool-dl__text">
        <b>岗位采集 / 投稿工具</b>的 Windows 一键安装包。安装完成后，你可以在本机采集招聘网站的岗位，
        并一键投稿到本平台（对应「我的 → 投稿岗位」）。安装器会自动完成前置检测、独立环境搭建、
        浏览器桥接配置和自检体检表，<b>不会改动系统 Python 和其他软件</b>。
      </p>
      <ul class="tool-dl__list">
        <li>适用系统：Windows 10 及以上</li>
        <li>需要：Python 3.11+、磁盘剩余 ≥ 3 GB、Google Chrome（采集需要）</li>
        <li>包大小：约 {{ TOOL_SIZE_MB }} MB（不含运行环境，安装时自动下载依赖）</li>
      </ul>
    </section>

    <!-- ② 下载 -->
    <section class="tool-dl__card">
      <h3 class="tool-dl__title">下载</h3>
      <div class="tool-dl__actions">
        <a class="tool-dl__btn" :href="downloadUrl" download>
          下载安装包（v{{ TOOL_VERSION }} · {{ TOOL_SIZE_MB }} MB）
        </a>
        <a class="tool-dl__btn tool-dl__btn--ghost" :href="sha256Url" download>下载校验文件（.sha256）</a>
      </div>
      <p class="tool-dl__hint">如果浏览器没有开始下载，请检查网络后重试；安装包由本站服务器直接提供。</p>
    </section>

    <!-- ③ 怎么校验 sha256 -->
    <section class="tool-dl__card">
      <h3 class="tool-dl__title">怎么校验文件完整性（sha256）</h3>
      <p class="tool-dl__text">
        下载完成后，建议先校验文件没被篡改或截断，再执行安装。打开 PowerShell（按 Win 键输入 powershell），
        进入下载目录执行：
      </p>
      <pre class="tool-dl__code">Get-FileHash .\{{ TOOL_FILE }} -Algorithm SHA256</pre>
      <p class="tool-dl__text">把输出的哈希与下面的值<b>逐字符比对</b>，完全一致才继续：</p>
      <div class="tool-dl__hashRow">
        <code class="tool-dl__hash">{{ TOOL_SHA256 }}</code>
        <button class="tool-dl__copy" type="button" @click="copyHash">{{ copied ? '已复制' : '复制' }}</button>
      </div>
      <p class="tool-dl__hint">也可以直接下载上面的 .sha256 校验文件，用文本编辑器打开比对。</p>
    </section>

    <!-- ④ 怎么安装 -->
    <section class="tool-dl__card">
      <h3 class="tool-dl__title">怎么安装（三步）</h3>
      <ol class="tool-dl__steps">
        <li>
          解压 zip 到<b>不含中文和空格</b>的目录（例如 <code>D:\tsg\</code>）；
        </li>
        <li>
          打开 PowerShell，进入解压目录，执行（把路径换成你的实际解压位置）：
          <pre class="tool-dl__code">cd D:\tsg\TSG-UserTool-{{ TOOL_VERSION }}
.\install.ps1 -VendorRoot D:\tsg\TSG-UserTool-{{ TOOL_VERSION }}\vendor\boss-agent-cli</pre>
        </li>
        <li>等安装器跑完，最后输出 <b>14 行体检表</b>，全部显示 UP 即安装成功。</li>
      </ol>
      <p class="tool-dl__hint">更多开关与说明见包内 README.md 和「下载后怎么装.md」；卸载执行包内 uninstall.ps1，默认保留个人数据。</p>
    </section>
  </div>
</template>

<style scoped>
.tool-dl {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.tool-dl__card {
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 16px;
  padding: 18px 20px;
}

.tool-dl__title {
  font-size: 14px;
  font-weight: 600;
  color: #18181b;
  margin: 0 0 8px;
}

.tool-dl__text {
  font-size: 13px;
  color: #57534e;
  line-height: 1.7;
  margin: 0 0 8px;
}

.tool-dl__list {
  margin: 0;
  padding-left: 18px;
  font-size: 13px;
  color: #78716c;
  line-height: 1.9;
}

.tool-dl__actions {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  margin: 4px 0 8px;
}

.tool-dl__btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 9px 18px;
  border-radius: 10px;
  background: linear-gradient(135deg, #f97316 0%, #ea580c 100%);
  color: #fff;
  font-size: 13px;
  font-weight: 600;
  text-decoration: none;
  transition: transform 0.15s ease, box-shadow 0.15s ease;
  box-shadow: 0 2px 8px rgba(249, 115, 22, 0.25);
}

.tool-dl__btn:hover {
  transform: translateY(-1px);
  box-shadow: 0 4px 14px rgba(249, 115, 22, 0.35);
  color: #fff;
}

.tool-dl__btn--ghost {
  background: #fff;
  color: #57534e;
  border: 1px solid #e7e5e4;
  box-shadow: none;
}

.tool-dl__btn--ghost:hover {
  border-color: #f97316;
  color: #f97316;
  box-shadow: none;
}

.tool-dl__code {
  background: #fafaf9;
  border: 1px solid #e7e5e4;
  border-radius: 8px;
  padding: 10px 12px;
  font-size: 12px;
  color: #44403c;
  line-height: 1.7;
  overflow-x: auto;
  margin: 6px 0;
  font-family: Consolas, Monaco, monospace;
}

.tool-dl__hashRow {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.tool-dl__hash {
  flex: 1;
  min-width: 0;
  background: #fafaf9;
  border: 1px dashed #d6d3d1;
  border-radius: 8px;
  padding: 8px 10px;
  font-size: 12px;
  color: #44403c;
  word-break: break-all;
  font-family: Consolas, Monaco, monospace;
}

.tool-dl__copy {
  flex-shrink: 0;
  border: 1px solid #e7e5e4;
  background: #fff;
  border-radius: 8px;
  padding: 7px 14px;
  font-size: 12px;
  color: #57534e;
  cursor: pointer;
  transition: all 0.15s ease;
}

.tool-dl__copy:hover {
  border-color: #f97316;
  color: #f97316;
}

.tool-dl__steps {
  margin: 0;
  padding-left: 18px;
  font-size: 13px;
  color: #57534e;
  line-height: 1.8;
}

.tool-dl__hint {
  font-size: 12px;
  color: #a8a29e;
  line-height: 1.6;
  margin: 8px 0 0;
}
</style>
