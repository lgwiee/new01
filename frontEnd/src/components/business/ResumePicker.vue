<script setup>
/**
 * 简历选择器（T105）——「智能匹配」和「经历素材库」共用。
 *
 * <p><b>为什么要抽成一个组件</b>：两个页面要的是同一个东西 ——
 * "从我的简历里挑一份"：都要列出文件名 / 上传时间 / 状态，都要把没解析完的置灰，
 * 都要默认选中第一份可用的。各写一遍的话，两处的"可用"判据迟早会走偏
 * （一处认 parseStatus=1，另一处忘了判，于是能把一份解析失败的简历送去匹配）。
 *
 * <p><b>组件负责取数</b>（{@code GET /api/resume/list}），页面只拿到
 * {@code update:modelValue} / {@code change} / {@code loaded} 三个事件。
 * 这样页面不必各自实现一遍"取列表 → 排序 → 转格式"。
 *
 * <p><b>{@code change} 只在用户手选时触发</b>，组件自己做的"默认选中第一份"
 * 不会触发它 —— 否则页面一进来就被当成用户操作，立刻发起一次匹配，
 * 正是 T105 要消灭的行为。
 */
import { ref, computed, onMounted } from 'vue'
import { getResumeList } from '@/api/resume'
import { RESUME_NOT_RECOGNIZED } from '@/constants/resume'

const props = defineProps({
  modelValue: { type: [Number, String], default: null },
  placeholder: { type: String, default: '选择一份简历' },
  /** 只想显示成紧凑的一行时用（素材库标题栏） */
  size: { type: String, default: 'default' },
  disabled: { type: Boolean, default: false },
  /** 路由 query 里带回来的 id：有效就优先选它，而不是第一份 */
  preferredId: { type: [Number, String], default: null }
})

const emit = defineEmits(['update:modelValue', 'change', 'loaded'])

const loading = ref(false)
const resumes = ref([])

/** 只有"已解析"的简历能拿去匹配 / 生成草稿 —— 没解析就没有结构化数据可用。 */
const isUsable = (r) => r.parseStatus === 1

/** 置灰时右侧显示的原因。 */
function statusText(r) {
  if (r.parseStatus === 1) return '已解析'
  if (r.parseStatus === 0) return '解析中'
  return r.errorCode === RESUME_NOT_RECOGNIZED ? '未识别' : '解析失败'
}

const options = computed(() =>
  resumes.value.map((r) => ({
    ...r,
    usable: isUsable(r),
    statusText: statusText(r)
  }))
)

const usableCount = computed(() => options.value.filter((o) => o.usable).length)

function normalize(r) {
  // 注意 fileUrl 是**磁盘路径**，Windows 下用反斜杠（.\uploads\resumes\xxx.png）。
  // 只按 '/' 切会把整条路径当文件名显示出来（T105 实测第一版就是这样）。
  const filename = r.fileUrl ? String(r.fileUrl).split(/[\\/]/).pop() : '未知文件'
  const created = r.createdAt ? new Date(r.createdAt) : null
  return {
    id: r.id,
    fileUrl: r.fileUrl,
    name: filename,
    // 文件名优先；解析出姓名的话，姓名更有辨识度，放前面
    label: r.fullName ? `${r.fullName}（${filename}）` : filename,
    uploadTime: created && !Number.isNaN(created.getTime())
      ? created.toLocaleString('zh-CN', { hour12: false })
      : '',
    parseStatus: r.parseStatus,
    errorCode: r.errorCode || null
  }
}

function pickDefault() {
  const usable = options.value.filter((o) => o.usable)
  const preferred = props.preferredId != null
    ? usable.find((o) => String(o.id) === String(props.preferredId))
    : null
  const chosen = preferred || usable[0] || null
  if (chosen && String(chosen.id) !== String(props.modelValue)) {
    // 只更新值，**不发 change**：这不是用户操作
    emit('update:modelValue', chosen.id)
  }
  return chosen
}

async function load() {
  loading.value = true
  try {
    const res = await getResumeList()
    if (res?.code === 200 && Array.isArray(res.data)) {
      resumes.value = res.data.map(normalize)
    } else {
      resumes.value = []
    }
  } catch (e) {
    console.warn('简历选择器：读取简历列表失败', e)
    resumes.value = []
  } finally {
    loading.value = false
    // 顺序很重要：先定默认选中，再通知页面。
    // 页面拿到 loaded 后会去看"当前选中的是哪一份"（比如据此决定要不要恢复
    // 本会话的匹配结果缓存）—— 反过来就会读到上一帧的 null，缓存永远恢复不了。
    pickDefault()
    emit('loaded', resumes.value)
  }
}

function onChange(id) {
  const target = options.value.find((o) => String(o.id) === String(id)) || null
  emit('update:modelValue', id ?? null)
  emit('change', id ?? null, target)
}

onMounted(load)

defineExpose({ reload: load, usableCount, total: computed(() => resumes.value.length) })
</script>

<template>
  <div class="resume-picker">
    <el-select
      :model-value="modelValue"
      :placeholder="usableCount === 0 && resumes.length > 0 ? '没有已解析的简历' : placeholder"
      :size="size"
      :disabled="disabled || loading"
      :loading="loading"
      class="resume-picker__select"
      popper-class="resume-picker__popper"
      @change="onChange"
    >
      <el-option
        v-for="r in options"
        :key="r.id"
        :label="r.label"
        :value="r.id"
        :disabled="!r.usable"
      >
        <div class="resume-picker__opt" :class="{ 'is-disabled': !r.usable }">
          <span class="resume-picker__opt-name" :title="r.label">{{ r.name }}</span>
          <span v-if="r.uploadTime" class="resume-picker__opt-time">{{ r.uploadTime }}</span>
          <span
            class="resume-picker__opt-status"
            :class="{
              'is-ok': r.parseStatus === 1,
              'is-bad': r.parseStatus === 2
            }"
          >{{ r.statusText }}</span>
        </div>
      </el-option>
    </el-select>
  </div>
</template>

<style scoped>
.resume-picker {
  display: inline-flex;
  align-items: center;
}

.resume-picker__select {
  min-width: 260px;
  max-width: 380px;
}

.resume-picker__opt {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.resume-picker__opt-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.resume-picker__opt-time {
  flex-shrink: 0;
  color: #a8a29e;
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}

.resume-picker__opt-status {
  flex-shrink: 0;
  font-size: 12px;
  padding: 0 6px;
  border-radius: 4px;
  line-height: 18px;
  color: #78716c;
  background: #f5f5f4;
}

.resume-picker__opt-status.is-ok {
  color: #16a34a;
  background: #f0fdf4;
}

.resume-picker__opt-status.is-bad {
  color: #b91c1c;
  background: #fef2f2;
}

.resume-picker__opt.is-disabled {
  opacity: 0.55;
}
</style>

<style>
/*
 * 下拉面板是 teleport 到 body 的，scoped 选择器命中不了，所以单独一段非 scoped 的。
 * el-select 会把 popper 的宽度锁成"选择框宽度"，而每行要放「文件名 + 时间 + 状态」
 * 三样东西，素材库那个窄选择框（220–300px）下状态标签会被切掉半个字
 * （T105 实测截图：右侧"解析中"被裁）。这里给面板一个下限宽度。
 */
.resume-picker__popper {
  min-width: 380px !important;
}
</style>
