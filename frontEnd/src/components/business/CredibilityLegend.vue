<script setup>
/**
 * 信任度等级（L1–L5）解释悬窗 —— T104。
 *
 * <p><b>解决什么问题：</b>页面上到处是「L3 需留意」四个字，用户既不知道 L1 比 L5 好多少，
 * 也不知道这个分数怎么来的。这里把「怎么算的、每档什么意思、什么不算什么」一次说清。
 *
 * <p><b>交互口径（工单要求）：</b>
 * <ul>
 *   <li>桌面：<b>hover 打开、点击固定</b>（固定后鼠标移开不消失），Esc / 点外部关闭；</li>
 *   <li>窄屏（≤480px）：popover 会盖住主要内容，改为 el-dialog；</li>
 *   <li>内容区可聚焦（Tab 能进、读屏能读）。</li>
 * </ul>
 *
 * <p><b>为什么不用 el-popover 自带的 hover/click trigger：</b>
 * 它只支持单一 trigger —— 选了 hover 就点不住，选了 click 就不会 hover。
 * 这里走<b>受控模式</b>：只绑单向 `:visible`，自己接管全部事件。
 *
 * <p><b>坑（实测踩过，别改回去）：不能用 `v-model:visible`。</b>
 * Element Plus tooltip 判断"是否受控"的条件是
 * `isBoolean(props.visible) && !hasUpdateHandler` —— 只要挂了 `update:visible` 处理器
 * （`v-model` 就会挂），它就当非受控处理，自带的 click trigger 继续生效：
 * 点一下会先被它当成"关闭"，把刚置上的 pinned 冲掉，弹层在 ~300ms 后被关掉。
 * 只绑 `:visible` 之后 `controlled=true`，内部事件全部停用，开关只看本组件状态。
 * （props.visible 变化仍有 watch 同步到内部 indicator，所以开合照常生效。）
 *
 * <p><b>阈值一律来自 @/constants/credibility</b>，组件里不写任何数字 ——
 * 悬窗和后端算分口径一旦错位，它会变成最有说服力的错误信息。
 */
import { ref, watch, computed, onMounted, onBeforeUnmount } from 'vue'
import {
  CREDIBILITY_LEVELS,
  CREDIBILITY_BASE_SCORE,
  CREDIBILITY_SCORE_MIN,
  CREDIBILITY_SCORE_MAX,
  credibilityRangeText
} from '@/constants/credibility'

const props = defineProps({
  /**
   * 触发器形态：
   * - `link`：一行小字「L1–L5 是什么意思？」，用于筛选区/详情页标题旁；
   * - `icon`：16px ⓘ 圆形图标，用于卡片/徽标右侧的紧凑位置。
   */
  variant: {
    type: String,
    default: 'link',
    validator: (v) => ['link', 'icon'].includes(v)
  },
  /**
   * 覆盖默认弹出方向，T106 新增。
   *
   * <p>不传 = 沿用原行为（icon 向上、link 向下起），所以列表页/匹配页一个像素都不变。
   *
   * <p>为什么需要它：详情页投递区的 ⓘ 挂在页面很靠上的位置，向上弹需要 489px，
   * 上面只剩 300 多 —— 实测 popover 停在 top 且 top=-17，标题被视口裁掉一行。
   * 传 'bottom' 让它往下弹，那里空间足够。
   */
  placement: {
    type: String,
    default: ''
  }
})

/** 默认方向：icon 向上避免盖住卡片内容；link 从左侧展开。传了 placement 就以传的为准。 */
const effectivePlacement = computed(() => props.placement
  || (props.variant === 'icon' ? 'top' : 'bottom-start'))


const visible = ref(false)
/** 点击固定。固定后 hover 移开不关闭，直到 Esc / 点外部 / 再点一次。 */
const pinned = ref(false)
const triggerRef = ref(null)
const panelRef = ref(null)

/** 窄屏判定：<=480px 时 popover 换成 dialog（popover 在 320px 宽度下会溢出视口）。 */
const NARROW_QUERY = '(max-width: 480px)'
const isNarrow = ref(typeof window !== 'undefined' && window.matchMedia
  ? window.matchMedia(NARROW_QUERY).matches
  : false)

let closeTimer = null
let mql = null

function clearCloseTimer() {
  if (closeTimer) {
    clearTimeout(closeTimer)
    closeTimer = null
  }
}

function open() {
  clearCloseTimer()
  visible.value = true
}

function close() {
  clearCloseTimer()
  visible.value = false
  pinned.value = false
}

/** hover 进入：未固定时打开。窄屏没有 hover 语义，不处理。 */
function onTriggerEnter() {
  if (isNarrow.value) return
  clearCloseTimer()
  if (pinned.value) return
  visible.value = true
}

/** hover 离开：留 160ms 缓冲，让指针能跨过 trigger 与弹层之间的间距。 */
function onTriggerLeave() {
  if (isNarrow.value || pinned.value) return
  clearCloseTimer()
  closeTimer = setTimeout(() => {
    if (!pinned.value) visible.value = false
  }, 160)
}

/** 指针移到弹层上：取消关闭倒计时（否则"hover 打开后想看清内容"会被关掉）。 */
function onPanelEnter() {
  if (isNarrow.value) return
  clearCloseTimer()
}

function onPanelLeave() {
  if (isNarrow.value || pinned.value) return
  clearCloseTimer()
  closeTimer = setTimeout(() => {
    if (!pinned.value) visible.value = false
  }, 160)
}

/** 点击：固定；已固定时再点一次收起。 */
function onTriggerClick() {
  if (pinned.value) {
    close()
    return
  }
  pinned.value = true
  open()
  // 键盘用户点开之后，焦点要能落到内容里（内容 teleport 到 body 末尾，
  // 光靠 Tab 会绕很远）。鼠标用户点了也就是想读，不打断。
  requestAnimationFrame(() => {
    panelRef.value?.focus?.({ preventScroll: true })
  })
}

function isInside(el, node) {
  return !!el && !!node && (el === node || el.contains(node))
}

/** 点外部关闭：内容节点被 teleport 到 body，只能靠 class 认。 */
function onDocMousedown(e) {
  if (!visible.value) return
  const t = e.target
  if (!(t instanceof Element)) return
  if (isInside(triggerRef.value, t)) return
  if (t.closest('.cred-legend-popper') || t.closest('.cred-legend-dialog')) return
  close()
}

/** Esc 关闭。放在 document 上：焦点可能停在 trigger、面板或弹层任意位置。 */
function onDocKeydown(e) {
  if (e.key === 'Escape' && visible.value) close()
}

function syncNarrow(e) {
  isNarrow.value = e.matches
  if (e.matches) visible.value = false
  pinned.value = false
}

onMounted(() => {
  document.addEventListener('mousedown', onDocMousedown, true)
  document.addEventListener('keydown', onDocKeydown)
  if (window.matchMedia) {
    mql = window.matchMedia(NARROW_QUERY)
    mql.addEventListener ? mql.addEventListener('change', syncNarrow) : mql.addListener(syncNarrow)
  }
})

onBeforeUnmount(() => {
  clearCloseTimer()
  document.removeEventListener('mousedown', onDocMousedown, true)
  document.removeEventListener('keydown', onDocKeydown)
  if (mql) {
    mql.removeEventListener ? mql.removeEventListener('change', syncNarrow) : mql.removeListener(syncNarrow)
  }
})

// dialog 分支的关闭（遮罩 / 右上角 × ）走 el-dialog 的 update:modelValue，
// 这里把 pinned 复位，避免下次 hover 时还是"固定"状态。
watch(visible, (v) => {
  if (!v) pinned.value = false
})

const triggerLabel = 'L1–L5 是什么意思？'

/**
 * 让 popper 以**视口**为边界判断"翻不翻"。
 *
 * <p>为什么必须显式指定：Element Plus 默认 boundary = clippingParents（最近的裁剪祖先）。
 * 匹配详情页里，trigger 的裁剪祖先比视口高得多，popper 会误判"上方还有空间"，
 * 结果弹层顶到视口上方被切掉（实测 T104：L1/L2 两行直接看不见）。
 * 换成 viewport 之后空间不够会自动翻到下方。
 */
const POPPER_OPTIONS = {
  modifiers: [
    { name: 'flip', options: { boundary: 'viewport', padding: 8 } },
    { name: 'preventOverflow', options: { boundary: 'viewport', padding: 8 } }
  ]
}
</script>

<template>
  <!-- ============ 桌面：hover 打开 + 点击固定 ============ -->
  <el-popover
    v-if="!isNarrow"
    :visible="visible"
    :width="400"
    :placement="effectivePlacement"
    :offset="10"
    :popper-options="POPPER_OPTIONS"
    popper-class="cred-legend-popper"
    transition="el-fade-in-linear"
  >
    <template #reference>
      <button
        ref="triggerRef"
        type="button"
        class="cred-legend"
        :class="['cred-legend--' + props.variant]"
        :aria-label="props.variant === 'icon' ? '查看信任度 L1–L5 说明' : triggerLabel"
        :aria-expanded="visible"
        aria-haspopup="dialog"
        @mouseenter="onTriggerEnter"
        @mouseleave="onTriggerLeave"
        @click.stop="onTriggerClick"
      >
        <svg class="cred-legend__ico" viewBox="0 0 16 16" width="16" height="16" aria-hidden="true">
          <circle cx="8" cy="8" r="6.6" fill="none" stroke="currentColor" stroke-width="1.2" />
          <circle cx="8" cy="4.7" r="0.95" fill="currentColor" />
          <rect x="7.3" y="6.6" width="1.4" height="5.2" rx="0.7" fill="currentColor" />
        </svg>
        <span v-if="props.variant === 'link'" class="cred-legend__text">{{ triggerLabel }}</span>
      </button>
    </template>

    <div
      ref="panelRef"
      class="cred-legend__panel"
      tabindex="0"
      role="region"
      aria-label="信任度 L1–L5 说明"
      @mouseenter="onPanelEnter"
      @mouseleave="onPanelLeave"
    >
      <h4 class="cred-legend__title">信任度（信息可信度评分 {{ CREDIBILITY_SCORE_MIN }}–{{ CREDIBILITY_SCORE_MAX }}）</h4>
      <p class="cred-legend__intro">
        从 {{ CREDIBILITY_BASE_SCORE }} 分起算，每命中一条风险信号扣分，命中正向信号加分，上下限
        {{ CREDIBILITY_SCORE_MIN }}/{{ CREDIBILITY_SCORE_MAX }}。
      </p>

      <ul class="cred-legend__levels">
        <li
          v-for="lv in CREDIBILITY_LEVELS"
          :key="lv.level"
          class="cred-legend__row"
        >
          <span class="cred-legend__lv" :class="'cred-legend__lv--' + lv.level.toLowerCase()">{{ lv.level }}</span>
          <span class="cred-legend__range">{{ credibilityRangeText(lv) }}</span>
          <span class="cred-legend__label">{{ lv.label }}</span>
          <span class="cred-legend__hint">{{ lv.hint }}</span>
        </li>
      </ul>

      <p class="cred-legend__examples">
        举例：匿名化公司名 / 猎头代招 / 无技能标签 / 薪资与经验异常 / 可溯源到采集记录(+5)
      </p>

      <p class="cred-legend__boundary">
        <span class="cred-legend__warn" aria-hidden="true">⚠</span>
        边界：这是<b>信息完整度与可信度</b>评分，不是岗位好坏或公司是否真实的结论；
        分数低不代表骗局，分数高也不代表一定靠谱——投递前请自行核实。
      </p>
    </div>
  </el-popover>

  <!-- ============ 窄屏（≤480px）：换 dialog，避免 400px 宽弹层溢出 ============ -->
  <!-- 两份 body 结构必须保持一致（SFC 没有片段复用机制）；
       文案与数字的唯一来源是 @/constants/credibility，不在这里写死。 -->
  <template v-else>
    <button
      ref="triggerRef"
      type="button"
      class="cred-legend"
      :class="['cred-legend--' + props.variant]"
      :aria-label="props.variant === 'icon' ? '查看信任度 L1–L5 说明' : triggerLabel"
      :aria-expanded="visible"
      aria-haspopup="dialog"
      @click.stop="onTriggerClick"
    >
      <svg class="cred-legend__ico" viewBox="0 0 16 16" width="16" height="16" aria-hidden="true">
        <circle cx="8" cy="8" r="6.6" fill="none" stroke="currentColor" stroke-width="1.2" />
        <circle cx="8" cy="4.7" r="0.95" fill="currentColor" />
        <rect x="7.3" y="6.6" width="1.4" height="5.2" rx="0.7" fill="currentColor" />
      </svg>
      <span v-if="props.variant === 'link'" class="cred-legend__text">{{ triggerLabel }}</span>
    </button>

    <el-dialog
      v-model="visible"
      class="cred-legend-dialog"
      title="信任度等级说明"
      width="92%"
      align-center
      append-to-body
    >
      <div
        ref="panelRef"
        class="cred-legend__panel cred-legend__panel--dialog"
        tabindex="0"
        role="region"
        aria-label="信任度 L1–L5 说明"
      >
        <h4 class="cred-legend__title">信任度（信息可信度评分 {{ CREDIBILITY_SCORE_MIN }}–{{ CREDIBILITY_SCORE_MAX }}）</h4>
        <p class="cred-legend__intro">
          从 {{ CREDIBILITY_BASE_SCORE }} 分起算，每命中一条风险信号扣分，命中正向信号加分，上下限
          {{ CREDIBILITY_SCORE_MIN }}/{{ CREDIBILITY_SCORE_MAX }}。
        </p>

        <ul class="cred-legend__levels">
          <li
            v-for="lv in CREDIBILITY_LEVELS"
            :key="lv.level"
            class="cred-legend__row"
          >
            <span class="cred-legend__lv" :class="'cred-legend__lv--' + lv.level.toLowerCase()">{{ lv.level }}</span>
            <span class="cred-legend__range">{{ credibilityRangeText(lv) }}</span>
            <span class="cred-legend__label">{{ lv.label }}</span>
            <span class="cred-legend__hint">{{ lv.hint }}</span>
          </li>
        </ul>

        <p class="cred-legend__examples">
          举例：匿名化公司名 / 猎头代招 / 无技能标签 / 薪资与经验异常 / 可溯源到采集记录(+5)
        </p>

        <p class="cred-legend__boundary">
          <span class="cred-legend__warn" aria-hidden="true">⚠</span>
          边界：这是<b>信息完整度与可信度</b>评分，不是岗位好坏或公司是否真实的结论；
          分数低不代表骗局，分数高也不代表一定靠谱——投递前请自行核实。
        </p>
      </div>
    </el-dialog>
  </template>
</template>

<style scoped>
/* ===== 触发器 ===== */
/* 两个形态共用：不能被卡片/筛选行任何 flex 布局撑高，所以固定 16px 高。 */
.cred-legend {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 0;
  margin: 0;
  border: 0;
  background: none;
  color: #a8a29e;
  font-family: inherit;
  cursor: pointer;
  line-height: 1;
  vertical-align: middle;
  transition: color 0.15s ease;
}

.cred-legend:hover,
.cred-legend:focus-visible {
  color: #f97316;
}

.cred-legend:focus-visible {
  outline: 2px solid #fdba74;
  outline-offset: 2px;
  border-radius: 4px;
}

.cred-legend__ico {
  display: block;
  flex: none;
}

.cred-legend--link {
  font-size: 12px;
  height: 18px;
  color: #78716c;
}

.cred-legend--link .cred-legend__text {
  text-decoration: underline;
  text-decoration-style: dotted;
  text-underline-offset: 3px;
}

/* 图标形态：16px 见方，塞在徽标右侧不会把卡片顶高一行 */
.cred-legend--icon {
  width: 16px;
  height: 16px;
  justify-content: center;
}

/* ===== 弹层内容 ===== */
.cred-legend__panel {
  /* 56vh + 内部滚动：弹层自然高 ~470px，在 900px 视口里"上方放不下、下方也放不下"
     就会出现两侧都被切的情况（T104 在匹配详情页实测过）。压到 56vh 后，
     下方 520px 的空间一定放得下，popper 的 flip 才有的选。 */
  max-height: 56vh;
  overflow-y: auto;
  padding: 2px 2px 0;
  color: #1c1917;
  font-size: 12px;
  line-height: 1.7;
  outline: none;
}

.cred-legend__panel--dialog {
  max-height: 66vh;
  font-size: 13px;
}

.cred-legend__title {
  margin: 0 0 3px;
  font-size: 13px;
  font-weight: 600;
  color: #1c1917;
  line-height: 1.5;
}

.cred-legend__intro {
  margin: 0 0 6px;
  color: #57534e;
}

.cred-legend__levels {
  margin: 0 0 6px;
  padding: 0;
  list-style: none;
}

.cred-legend__row {
  display: grid;
  grid-template-columns: 26px 58px 1fr;
  gap: 2px 8px;
  padding: 4px 0;
  border-top: 1px solid #f5f5f4;
}

.cred-legend__row:first-child {
  border-top: 0;
}

.cred-legend__lv {
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}

/* 与列表页 cred-badge--l1..l5 同一套色，用户一眼能对上徽标 */
.cred-legend__lv--l1 { color: #15803d; }
.cred-legend__lv--l2 { color: #4d7c0f; }
.cred-legend__lv--l3 { color: #a16207; }
.cred-legend__lv--l4 { color: #c2410c; }
.cred-legend__lv--l5 { color: #b91c1c; }

.cred-legend__range {
  color: #78716c;
  font-variant-numeric: tabular-nums;
}

.cred-legend__label {
  font-weight: 600;
  color: #1c1917;
}

/* 说明文字换行时与 label 左对齐，不回到 L1 列下面 */
.cred-legend__hint {
  grid-column: 3 / 4;
  color: #78716c;
  line-height: 1.6;
}

.cred-legend__examples {
  margin: 0 0 6px;
  padding: 5px 8px;
  border-radius: 6px;
  background: #fafaf9;
  color: #57534e;
}

/* 边界声明是用户明确要的解释性内容，单独加底色强调，不混在正文里 */
.cred-legend__boundary {
  margin: 0;
  padding: 7px 8px;
  border-radius: 6px;
  border: 1px solid #fde68a;
  background: #fffbeb;
  color: #78350f;
}

.cred-legend__warn {
  margin-right: 2px;
}

.cred-legend__boundary b {
  font-weight: 700;
}
</style>

<style>
/* popover 内容被 teleport 到 body，scoped 样式打不到外层，这里只补外壳留白 */
.cred-legend-popper.el-popover.el-popper {
  padding: 12px 14px;
  border-radius: 10px;
  box-shadow: 0 8px 24px rgba(28, 25, 23, 0.12);
}
</style>
