<script setup>
/**
 * 求职时间线（T212）
 *
 * <p>一句话定位：**一份静态知识表的阅读器**，不是求职流程的状态机。
 * 页面不写后端、不存用户选择 —— 12 条路径 × 9 个阶段的文案全部来自
 * `@/utils/careerTimeline.js`，那里面是工单原文，改文案改那个文件，不改这里。
 *
 * <p>为什么「当前阶段」只高亮不落库：
 * 学生的大几无法从前端得知（注册信息里没有入学年份），猜错比不猜更糟 ——
 * 一个错位的高亮会让人把「大三下该投夏令营」当成「还有一年」。
 * 所以按工单口径：**只按今天的月份推上/下学期**（9-1 月=上，2-8 月=下），
 * 年级一律按最低的「大一」起算，其余阶段交给用户自己点。
 */
import { ref, computed, watch } from 'vue'
import { STAGES, CATEGORIES, PATHS } from '@/utils/careerTimeline'

/** 筛选条：空串 = 全部。取值直接来自数据里的 `category`，不另立一套编码。 */
const activeCategory = ref('')
const categories = ['', ...CATEGORIES]

const filteredPaths = computed(() =>
  activeCategory.value
    ? PATHS.filter((p) => p.category === activeCategory.value)
    : PATHS
)

/** 右栏当前展开的路径。默认第一条（国考），保证首屏就有内容可看。 */
const activePathId = ref(PATHS[0].id)

const currentPath = computed(
  () => filteredPaths.value.find((p) => p.id === activePathId.value) || filteredPaths.value[0]
)

/**
 * 切换分组后，若原来选中的路径被筛掉了，落到新列表的第一条。
 *
 * <p>不这么做的话右栏会停在一条「已经不在左栏里」的路径上 ——
 * 用户看到的是「考公」筛选下的标题配着留学的时间轴。用 watch 而不是在
 * 点击处理里判断，是因为筛选状态将来还可能被别处（比如 URL query）改动。
 */
watch(filteredPaths, (list) => {
  if (!list.length) return
  if (!list.some((p) => p.id === activePathId.value)) {
    activePathId.value = list[0].id
  }
})

/**
 * 默认高亮的阶段下标（工单第三节「当前年级高亮」）。
 *
 * <p>9 月到次年 1 月算上学期 → 下标 0（大一上）；2-8 月算下学期 → 下标 1（大一下）。
 * 只给到「大一」这一档：大几不可知，就不猜。其余阶段由用户点卡片切换。
 */
const month = new Date().getMonth() + 1
const isFirstTerm = month >= 9 || month === 1
const activeStage = ref(isFirstTerm ? 0 : 1)

const isNowStage = (i) => i === activeStage.value
</script>

<template>
  <div class="career-map">
    <header class="page-head">
      <h2>求职时间线</h2>
      <p class="sub">从大一到毕业，12 条路径在每个阶段该做什么</p>
    </header>

    <!-- 分组筛选：全部 / 考公 / 考编 / 就业 / 升学 / 留学 -->
    <div class="chips">
      <button
        v-for="c in categories"
        :key="c || 'all'"
        class="chip"
        :class="{ active: activeCategory === c }"
        @click="activeCategory = c"
      >{{ c || '全部' }}</button>
      <span class="chips__count">{{ filteredPaths.length }} 条路径</span>
    </div>

    <div class="board">
      <!-- 左栏：路径列表（name + summary 一行） -->
      <aside class="paths">
        <button
          v-for="p in filteredPaths"
          :key="p.id"
          class="path"
          :class="{ active: currentPath && p.id === currentPath.id }"
          @click="activePathId = p.id"
        >
          <span class="path__top">
            <span class="path__name">{{ p.name }}</span>
            <span class="path__cat">{{ p.category }}</span>
          </span>
          <span class="path__summary">{{ p.summary }}</span>
        </button>
      </aside>

      <!-- 右栏：9 个阶段竖排时间轴 -->
      <section v-if="currentPath" class="timeline">
        <div class="timeline__head">
          <h2 class="timeline__title">{{ currentPath.name }}</h2>
          <p class="timeline__summary">{{ currentPath.summary }}</p>
        </div>

        <ol class="stages">
          <li
            v-for="(text, i) in currentPath.stages"
            :key="i"
            class="stage"
            :class="{ 'stage--now': isNowStage(i) }"
          >
            <button class="stage__hit" :title="'把「' + STAGES[i] + '」设为当前阶段'" @click="activeStage = i">
              <span class="stage__rail">
                <span class="stage__dot"></span>
              </span>
              <span class="stage__card">
                <span class="stage__name">
                  {{ STAGES[i] }}
                  <span v-if="isNowStage(i)" class="stage__badge">当前</span>
                </span>
                <span class="stage__text">{{ text }}</span>
              </span>
            </button>
          </li>
        </ol>
      </section>
    </div>

    <p class="disclaimer">时间节点以当年官方公告为准；本页是规划参考，不构成报考/申请建议</p>
  </div>
</template>

<style scoped>
.career-map {
  max-width: 1080px;
  margin: 0 auto;
  /* 与 QuestionBank / MyApplications 一致：固定导航栏 64px 高，
     上内边距压到 96px 让首个标题不被盖住。 */
  padding: 24px 24px 64px;
}

.page-head {
  margin-bottom: 18px;
}

.page-head h2 {
  font-size: 26px;
  color: #18181b;
  margin: 0 0 6px;
  letter-spacing: -0.01em;
}

.sub {
  color: #57534e;
  font-size: 14px;
  margin: 0;
  line-height: 1.6;
}

/* ---------- 筛选 ---------- */
.chips {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}

.chip {
  border: 1px solid #e7e5e4;
  background: #ffffff;
  color: #57534e;
  border-radius: 9999px;
  padding: 6px 14px;
  font-size: 13px;
  font-family: inherit;
  cursor: pointer;
  transition: all 0.15s;
}

.chip:hover {
  border-color: #d6d3d1;
}

.chip.active {
  background: #f97316;
  border-color: #f97316;
  color: #fff;
}

.chips__count {
  margin-left: auto;
  font-size: 12px;
  color: #a8a29e;
}

/* ---------- 两栏 ---------- */
.board {
  display: grid;
  /* minmax(0, 1fr) 而不是 1fr：右栏里的长串（如 "补录与调剂窗口"）
     在 1fr 下会把栅格撑过容器宽度，窄屏就横向溢出了。 */
  grid-template-columns: 300px minmax(0, 1fr);
  gap: 16px;
  align-items: start;
}

/* ---------- 左栏：路径 ---------- */
.paths {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
}

.path {
  display: flex;
  flex-direction: column;
  gap: 4px;
  width: 100%;
  text-align: left;
  padding: 10px 12px;
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 12px;
  font-family: inherit;
  cursor: pointer;
  transition: all 0.15s;
}

.path:hover {
  border-color: #fdba74;
}

.path.active {
  border-color: #f97316;
  background: #fffbf5;
  box-shadow: 0 2px 10px rgba(249, 115, 22, 0.1);
}

.path__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  min-width: 0;
}

.path__name {
  font-size: 14px;
  font-weight: 600;
  color: #18181b;
  line-height: 1.4;
}

.path__cat {
  flex: none;
  font-size: 11px;
  color: #a8a29e;
  background: #f5f5f4;
  border-radius: 9999px;
  padding: 1px 8px;
}

.path.active .path__cat {
  color: #ea580c;
  background: #ffedd5;
}

.path__summary {
  font-size: 12px;
  color: #78716c;
  line-height: 1.5;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  overflow-wrap: anywhere;
}

/* ---------- 右栏：时间轴 ---------- */
.timeline {
  min-width: 0;
  background: #ffffff;
  border: 1px solid #e7e5e4;
  border-radius: 14px;
  padding: 18px 18px 8px;
}

.timeline__head {
  padding-bottom: 14px;
  border-bottom: 1px solid #f5f5f4;
  margin-bottom: 14px;
}

.timeline__title {
  font-size: 18px;
  color: #18181b;
  margin: 0 0 4px;
}

.timeline__summary {
  font-size: 13px;
  color: #78716c;
  margin: 0;
  line-height: 1.6;
  overflow-wrap: anywhere;
}

.stages {
  list-style: none;
  margin: 0;
  padding: 0;
}

.stage {
  margin: 0;
}

/* 整张卡是一个按钮：点哪都能切换"当前阶段"，不必精确点到小圆点 */
.stage__hit {
  display: flex;
  align-items: stretch;
  gap: 12px;
  width: 100%;
  text-align: left;
  padding: 0;
  border: none;
  background: none;
  font-family: inherit;
  cursor: pointer;
}

/* 竖排轨道：一条竖线 + 一个点，最后一个点下面不再画线 */
.stage__rail {
  flex: none;
  width: 12px;
  display: flex;
  justify-content: center;
  padding-top: 16px;
  position: relative;
}

.stage__rail::after {
  content: '';
  position: absolute;
  top: 22px;
  bottom: -4px;
  left: 50%;
  width: 1px;
  transform: translateX(-50%);
  background: #e7e5e4;
}

.stage:last-child .stage__rail::after {
  display: none;
}

.stage__dot {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  background: #d6d3d1;
  position: relative;
  z-index: 1;
  transition: all 0.15s;
}

.stage--now .stage__dot {
  background: #f97316;
  box-shadow: 0 0 0 4px rgba(249, 115, 22, 0.16);
}

.stage__card {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 10px 12px;
  margin-bottom: 8px;
  border: 1px solid #f0efed;
  border-radius: 10px;
  background: #fcfcfb;
  transition: all 0.15s;
}

.stage__hit:hover .stage__card {
  border-color: #fdba74;
  background: #fffbf5;
}

.stage--now .stage__card {
  border-color: #f97316;
  background: #fff7ed;
}

.stage__name {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  font-weight: 600;
  color: #78716c;
  letter-spacing: 0.02em;
}

.stage--now .stage__name {
  color: #ea580c;
}

.stage__badge {
  font-size: 10px;
  font-weight: 600;
  color: #fff;
  background: #f97316;
  border-radius: 9999px;
  padding: 1px 7px;
  letter-spacing: 0;
}

.stage__text {
  font-size: 14px;
  color: #18181b;
  line-height: 1.6;
  /* 长英文/长串（LinkedIn、con-offer、9-12 月）不断行会顶破卡片 */
  overflow-wrap: anywhere;
}

/* ---------- 免责声明 ---------- */
.disclaimer {
  margin: 18px 0 0;
  padding-top: 14px;
  border-top: 1px solid #e7e5e4;
  font-size: 12px;
  color: #a8a29e;
  line-height: 1.6;
}

/* ---------- 窄屏：时间轴单列（左栏在上、时间轴在下） ---------- */
@media (max-width: 860px) {
  .career-map {
    padding: 88px 16px 48px;
  }

  .board {
    grid-template-columns: 1fr;
    gap: 12px;
  }

  /* 手机上 12 条路径全竖着排会把时间轴推到很远，改成横向滑动的一行 */
  .paths {
    flex-direction: row;
    overflow-x: auto;
    padding-bottom: 6px;
    scrollbar-width: thin;
  }

  .path {
    flex: none;
    width: 168px;
  }

  .chips__count {
    display: none;
  }

  .timeline {
    padding: 14px 12px 6px;
  }
}
</style>
