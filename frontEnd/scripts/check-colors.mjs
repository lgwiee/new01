#!/usr/bin/env node
/**
 * T114：硬编码颜色检查。
 *
 * 用法：
 *   node scripts/check-colors.mjs                 # 校验（有新增就非 0 退出）
 *   node scripts/check-colors.mjs --report        # 只看统计，永远退出 0
 *   node scripts/check-colors.mjs --verbose       # 连被 baseline 覆盖的也打出来
 *   node scripts/check-colors.mjs --update-baseline  # 重写配额（改好之后用）
 *
 * ── 为什么需要 baseline（按文件冻结配额）────────────────────────────
 * 全仓现存 1500+ 处硬编码色，一次改完不现实（也不该在这次做）。
 * 但"因为历史存量多，所以谁都能继续写"是更坏的结果 —— 那样这条检查
 * 除了消耗 CI 时间之外毫无作用。
 *
 * 折中：每个文件在 color-baseline.json 里冻结一个**上限**。
 *   · 老文件 ≤ 上限 → 放过（存量不动）
 *   · 老文件 > 上限 → 报错（你在老文件里又写了一个）
 *   · 新文件（不在 baseline 里）→ 上限 0，写一个就报错
 * 这样"新增代码受约束"是真的成立的，而不是写在报告里好看。
 *
 * ── 为什么 baseline 记的不是"条数"而是"色值计数"─────────────────
 * 第一版曾按文件记总条数，然后拿 `hits.slice(quota)` 显示"多出来的"。
 * 实测发现这会把维护者引到**错误的行**上去：在文件第 2 行新增一个色值，
 * 报出来的却是该文件第 178 处（历史上最后一处），人照着改了半天，改的是
 * 一个本来就没问题的行。
 *
 * 现在每个文件记成 { "#f97316": 4, "#fff": 12, ... }：
 *   · 某个色值的**出现次数**超过配额 → 只有这个色值被判为新增，位置精确
 *   · 行号漂移（改了上文几十行）不会误报，因为不存行号
 *   · 同色值"删一个又加一个"不误报 —— 数量没变、种类没变，谈不上新增负担
 *
 * ── 白名单（不需要理由跳过）──────────────────────────────────────
 *   1. src/assets/styles/variables.scss —— 色值的老家，它不写色值就没色值了
 *   2. src/assets/styles/global.scss    —— CSS 变量镜像层，同样引用 scss 变量
 *   3. <svg> … </svg> 之内的内容       —— 内联图标。品牌 logo 的固定用色
 *      （比如 Gitee 的 #C71D23）属于第三方标识，按设计系统改色反而是错的。
 *
 * ── 不豁免的东西（故意的）────────────────────────────────────────
 *   · 注释里的色值：不豁免。注释写 "#fff 是背景" 和代码里写 #fff，
 *     在 review 时一样让人以为那里有维护中的色值。
 *   · .css / .scss 文件：一起扫。登录页那套 teal 就是躲在 .css 里活下来的，
 *     只扫 .vue 等于给它留后门。
 */

import { readFileSync, writeFileSync, readdirSync, statSync, existsSync } from 'node:fs'
import { dirname, join, relative, resolve, sep } from 'node:path'
import { fileURLToPath } from 'node:url'

const HERE = dirname(fileURLToPath(import.meta.url))
const ROOT = resolve(HERE, '..')
const SRC = join(ROOT, 'src')
const BASELINE_PATH = join(HERE, 'color-baseline.json')

/** 文件级白名单（相对 ROOT 的 posix 路径）。 */
const FILE_ALLOWLIST = new Set([
  'src/assets/styles/variables.scss',
  'src/assets/styles/global.scss'
])

/** 扫描的扩展名。.scss 里除了变量文件也会写色值，所以要扫。 */
const EXTS = ['.vue', '.css', '.scss', '.js']

/** 备份/产物目录与文件不扫。`.bak-t113` 这种是上一单的手工备份，不该算进配额。 */
const SKIP_DIRS = new Set(['node_modules', 'dist', '.git'])
const SKIP_FILE_RE = /\.bak(-|$)/

// 有序：长的先试，否则 #ffffff 会被 #fff 截断成一次"3 位色值"匹配
const HEX_RE = /#(?:[0-9a-fA-F]{8}|[0-9a-fA-F]{6}|[0-9a-fA-F]{4}|[0-9a-fA-F]{3})\b/g

const args = process.argv.slice(2)
const flag = (name) => args.includes(name)

/** 递归收集待扫文件。 */
function collect(dir, out) {
  for (const name of readdirSync(dir)) {
    const full = join(dir, name)
    const st = statSync(full)
    if (st.isDirectory()) {
      if (!SKIP_DIRS.has(name)) collect(full, out)
      continue
    }
    if (SKIP_FILE_RE.test(name)) continue
    if (EXTS.some((e) => name.endsWith(e))) out.push(full)
  }
  return out
}

const toPosix = (p) => relative(ROOT, p).split(sep).join('/')

/**
 * 扫一个文件，返回 [{line, col, hex, text}]。
 *
 * <svg> 块用"进出计数"处理：图标常常跨十几行，而 <svg> 与 </svg>
 * 可能落在同一行（自闭合或多个图标挤一行），所以按 opens-closes 净变化算深度。
 */
function scanFile(full) {
  const rel = toPosix(full)
  if (FILE_ALLOWLIST.has(rel)) return []

  const src = readFileSync(full, 'utf8')
  const hits = []
  let svgDepth = 0

  src.split(/\r?\n/).forEach((line, i) => {
    const opens = (line.match(/<svg[\s>]/g) || []).length
    const closes = (line.match(/<\/svg>/g) || []).length
    const startsInSvg = svgDepth > 0 || opens > 0
    svgDepth = Math.max(0, svgDepth + opens - closes)
    if (startsInSvg) return

    HEX_RE.lastIndex = 0
    let m
    while ((m = HEX_RE.exec(line)) !== null) {
      hits.push({
        line: i + 1,
        col: m.index + 1,
        hex: m[0].toLowerCase(),
        text: line.trim().slice(0, 110)
      })
    }
  })
  return hits
}

function loadBaseline() {
  if (!existsSync(BASELINE_PATH)) return {}
  try {
    return JSON.parse(readFileSync(BASELINE_PATH, 'utf8'))
  } catch {
    console.error('✗ color-baseline.json 不是合法 JSON，先修好它')
    process.exit(2)
  }
}

/** 把一个文件的命中压成 { hex: 次数 }。 */
function countByHex(hits) {
  const m = {}
  for (const h of hits) m[h.hex] = (m[h.hex] || 0) + 1
  return m
}

/**
 * 找出该文件里"超出配额"的色值。
 *
 * @returns [{hex, allowed, actual, hits}] —— hits 只含这个色值的出现位置
 */
function overQuota(hits, allowance) {
  const actual = countByHex(hits)
  const over = []
  for (const [hex, count] of Object.entries(actual)) {
    const allowed = allowance?.[hex] ?? 0
    if (count > allowed) {
      over.push({ hex, allowed, actual: count, hits: hits.filter((h) => h.hex === hex) })
    }
  }
  return over
}

function main() {
  const files = collect(SRC, [])
  const perFile = new Map()
  for (const f of files) {
    const hits = scanFile(f)
    if (hits.length) perFile.set(toPosix(f), hits)
  }

  const baseline = loadBaseline()
  const total = [...perFile.values()].reduce((n, h) => n + h.length, 0)
  const uniqueHex = new Set([...perFile.values()].flat().map((h) => h.hex))
  const top5 = [...perFile.entries()]
    .sort((a, b) => b[1].length - a[1].length)
    .slice(0, 5)

  if (flag('--update-baseline')) {
    const next = {}
    for (const [file, hits] of [...perFile.entries()].sort()) next[file] = countByHex(hits)
    writeFileSync(BASELINE_PATH, JSON.stringify(next, null, 2) + '\n', 'utf8')
    console.log(`✓ 已重写配额：${Object.keys(next).length} 个文件，共 ${total} 处`)
    console.log('  注意：这个文件要跟代码一起提交，否则别人机器上配额对不上。')
    return 0
  }

  if (flag('--report')) {
    printSummary({ total, uniqueHex, top5, fileCount: perFile.size })
    return 0
  }

  // 超配额 = 本次新增（或改坏）。这是唯一会让命令失败的条件。
  const over = []
  for (const [file, hits] of perFile) {
    const bad = overQuota(hits, baseline[file])
    if (bad.length) over.push({ file, bad })
  }

  // 配额只降不升：改好了没更新 baseline，提示一声，免得配额虚高、以后还能偷偷塞。
  const shrunk = []
  for (const [file, allowance] of Object.entries(baseline)) {
    const now = perFile.get(file)?.length ?? 0
    const was = Object.values(allowance).reduce((a, b) => a + b, 0)
    if (now < was) shrunk.push({ file, was, now })
  }

  if (flag('--verbose')) {
    for (const [file, hits] of perFile) {
      console.log(`\n  ${file}  (${hits.length} 处)`)
      for (const h of hits) console.log(`    ${h.line}:${h.col}  ${h.hex}  ${h.text}`)
    }
  }

  if (over.length === 0) {
    console.log('✓ 颜色检查通过：没有新增硬编码颜色')
    printSummary({ total, uniqueHex, top5, fileCount: perFile.size })
    if (shrunk.length) {
      console.log(`\n  提示：${shrunk.length} 个文件的存量比配额少，可以跑 --update-baseline 把配额收紧`)
    }
    return 0
  }

  console.log('✗ 发现新增的硬编码颜色：\n')
  for (const { file, bad } of over) {
    console.log(`  ${file}`)
    for (const item of bad) {
      const where = item.allowed === 0 ? '该色值配额 0（此前没出现过）' : `配额 ${item.allowed}`
      console.log(`    ${item.hex}  ${where}，实际 ${item.actual} 处`)
      for (const h of item.hits) console.log(`      ${h.line}:${h.col}  ${h.text}`)
    }
    console.log('')
  }
  console.log('  改用语义变量：')
  console.log('    .vue 的 <style lang="scss">  → $text-strong / $text-muted / $border / $accent-primary')
  console.log('    .css 文件或内联样式          → var(--sr-text-strong) / var(--sr-accent) …')
  console.log('    定义位置：src/assets/styles/variables.scss（值），global.scss（CSS 变量镜像）')
  printSummary({ total, uniqueHex, top5, fileCount: perFile.size })
  return 1
}

function printSummary({ total, uniqueHex, top5, fileCount }) {
  console.log(`\n  存量：${total} 处 / ${uniqueHex.size} 种色值 / ${fileCount} 个文件`)
  console.log('  最集中的 5 个文件：')
  for (const [file, hits] of top5) console.log(`    ${String(hits.length).padStart(5)}  ${file}`)
}

process.exit(main())
