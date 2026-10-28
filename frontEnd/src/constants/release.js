/**
 * T145-B：发布包（App / Runtime）的命名与体积规则 —— **前端唯一一份**。
 *
 * <h3>为什么还要向服务端要正则</h3>
 * 包名规范本质上是服务端的事：`ReleaseService.APP_PACKAGE / RUNTIME_PACKAGE`
 * 决定了 upload 接口是接受还是回 400。前端如果自己抄一份，改一处忘一处就会出现
 * "页面放行、服务端拒绝"（或更糟："页面拦住、服务端其实接受"）。
 *
 * 所以：**服务端通过 `/api/admin/release` 的 `limits.patterns` 下发正则原文**
 * （见 `ReleaseService#limits()`，它取的就是那两个 Pattern 的 `pattern()`），
 * 页面拿到就用它编译。下面 `FALLBACK_PATTERNS` 只在"overview 还没加载完 /
 * 接口挂了"时兜底 —— 一旦拿到服务端值立刻以服务端为准。
 *
 * <h3>为什么兜底值不带 i 标志</h3>
 * 服务端用的是 `Pattern.compile("^TSG-UserTool-App-...$")`，**区分大小写**。
 * 前端若加 `i` 就会把 `tsg-usertool-app-1.0.0.zip` 判为合法，然后白传一遍再被 400
 * —— 前置校验的意义正是"不发这个请求"，所以必须和服务端一样严格。
 */

/** 兜底正则：与 ReleaseService 的两个常量逐字相同（含转义与捕获组）。 */
export const FALLBACK_PATTERNS = {
  app: '^TSG-UserTool-App-(\\d+\\.\\d+\\.\\d+)\\.zip$',
  runtime: '^TSG-UserTool-Runtime-(\\d+\\.\\d+\\.\\d+)\\.zip$'
}

/** 两个框的人话名字（提示语里要用）。 */
export const KIND_LABEL = { app: 'App 包', runtime: 'Runtime 包' }

/** 另一个框是谁 —— "拖错框"的提示要能直接指路。 */
export const OTHER_KIND = { app: 'runtime', runtime: 'app' }

/** 框在页面上的位置（当前布局 App 在左、Runtime 在右，提示语按这个说）。 */
const KIND_POSITION = { app: '左边', runtime: '右边' }

/** 包名前缀（提示语里拼"必须叫 XXX-<主>.<次>.<修订>.zip"用）。 */
export const KIND_PREFIX = { app: 'TSG-UserTool-App', runtime: 'TSG-UserTool-Runtime' }

/** 命名范例（提示语里照抄，别让人自己去猜尖括号里填什么）。 */
export const KIND_EXAMPLE = {
  app: 'TSG-UserTool-App-1.2.5.zip',
  runtime: 'TSG-UserTool-Runtime-1.2.3.zip'
}

/**
 * 把（可能来自服务端的）正则字符串编译成两个 matcher。
 *
 * @param {object|null|undefined} patterns 服务端下发的 { app, runtime }；缺项/非法时逐项退回兜底
 * @returns {{ app: RegExp, runtime: RegExp }}
 */
export function buildMatchers (patterns) {
  const out = {}
  for (const kind of ['app', 'runtime']) {
    const source = (patterns && patterns[kind]) || FALLBACK_PATTERNS[kind]
    try {
      out[kind] = new RegExp(source)
    } catch (e) {
      // 服务端下发的串要是坏了，宁可退回兜底也不让整页崩掉（校验失败最多多拒一个合法名，
      // 而抛异常会让上传区完全不可用）。
      out[kind] = new RegExp(FALLBACK_PATTERNS[kind])
    }
  }
  return out
}

/** 字节 → MB 文本（保留 1 位，和页面其它地方的 formatSize 口径一致）。 */
function mbText (bytes) {
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`
}

/**
 * 上传前的本地校验：**不发任何请求**，只回答"这个文件能不能进这个框"。
 *
 * <p>判定顺序刻意和服务端 `ReleaseService#upload` 一致（便宜的先判）：
 * ① 是不是拖错了框（文件名命中另一个 kind 的正则）→ ② 名字是否合规 → ③ 体积是否超限。
 * 把"拖错框"放在最前面，是因为它是唯一能给出**下一步动作**的错误：
 * Runtime 包 243.7MB 拖进 App 框，同时"名字不对"和"太大"都成立，
 * 但正确的提示只有一句 ——「这是 Runtime 包，请拖到右边的 Runtime 框」。
 *
 * @param {'app'|'runtime'} kind 目标框
 * @param {File} file 用户拖入/选中的文件（只用 name 与 size）
 * @param {object} limits 服务端下发的上限与正则（缺失时用兜底值）
 * @returns {{ ok: true } | { ok: false, reason: string, message: string }}
 */
export function checkPackageFile (kind, file, limits = {}) {
  const matchers = buildMatchers(limits.patterns)
  const maxApp = Number(limits.maxAppSizeMb) > 0 ? Number(limits.maxAppSizeMb) : 20
  const maxRuntime = Number(limits.maxRuntimeSizeMb) > 0 ? Number(limits.maxRuntimeSizeMb) : 400
  const maxMb = kind === 'app' ? maxApp : maxRuntime
  const name = file?.name || ''
  const size = Number(file?.size) || 0

  // ① 拖错框
  const other = OTHER_KIND[kind]
  if (matchers[other].test(name)) {
    return {
      ok: false,
      reason: 'wrong-box',
      message: `这是 ${KIND_LABEL[other]}，请拖到${KIND_POSITION[other]}的「${KIND_LABEL[other]}」框`
        + `（上限 ${other === 'app' ? maxApp : maxRuntime} MB）`
    }
  }

  // ② 名字不合规（两个正则都不命中）
  if (!matchers[kind].test(name)) {
    return {
      ok: false,
      reason: 'name',
      message: `文件名不符合规范：${name}；${KIND_LABEL[kind]}必须叫 `
        + `${KIND_PREFIX[kind]}-<主>.<次>.<修订>.zip（例如 ${KIND_EXAMPLE[kind]}）`
    }
  }

  // ③ 体积超限
  if (size > maxMb * 1024 * 1024) {
    return {
      ok: false,
      reason: 'size',
      message: `包太大：${mbText(size)}，超过 ${KIND_LABEL[kind]}上限 ${maxMb} MB`
        + '（没有上传，检查一下是不是拖错了框）'
    }
  }

  return { ok: true }
}
