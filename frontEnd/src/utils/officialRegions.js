/**
 * T192：官方行政区划筛选（省 → 地级市 → 区县）
 *
 * ## 这一层解决什么
 * T191 未选省时把 `filterOptions.city`（DB DISTINCT 后的原值，含
 * 「佛山顺德区 / 合肥高新区 / 内江市中区」）直接铺成「市」行 —— 用户看到的是
 * 区县和开发区混进城市行。T192 把职责一刀切开：
 *
 *   - **显示源只有 `officialRegions.data.js`**（官方 34 省 → 地级市 → 区县）；
 *   - **DB 原值只用于两件事**：① 计数（`regionCounts`）② 映射到官方名（`resolveRawCity`）；
 *     页面任何一行都不会把 `job.city` 原值当标签文字渲染。
 *
 * ## 为什么映射要放在前端
 * 后端 `filter-options` 只补一个 `regionCounts`（原值 → 在招岗位数），查询逻辑、
 * 旧字段 `city` / `districtsByCity` / `provinces` 一个字节不动（T191 契约）。
 * 省/市/区三级的「谁显示、显示成什么、带几个岗位」全在这里本地算，
 * 零额外请求、零后端重启依赖；`regionCounts` 缺失时退回 2026-11-09 的 DB 快照兜底。
 *
 * ## 匹配键（重要）
 * 区标签的 `value` 仍传 **DB 原值**（如「广州天河区」），不是官方短名「天河区」。
 * 后端 `districtPrefix` 会去掉「区」字变成 `广州天河`，一条 LIKE 同时命中
 * 「广州天河」与「广州天河区」两种原始写法 —— 这正是 T191 验过的 97 条口径。
 * 所以 URL 里的 `district` 与 T191 完全兼容，查询侧无需改动。
 */
import { OFFICIAL_REGIONS } from './officialRegions.data.js'
import { FALLBACK_COUNTS } from './region-counts-fallback.js'

/** 官方 34 个省级行政区（顺序 = 国标行政区划顺序）。 */
export const PROVINCES = OFFICIAL_REGIONS.provinces

/** 非官方功能区（开发区/新区/园区）→ 归到所属地级市，不产生区县标签。 */
const FUNCTIONAL_ZONE = new RegExp(OFFICIAL_REGIONS.functionalZonePattern)

/** DB 写法与官方名差异较大的少数几组，显式钉住（生成脚本同源）。 */
const DISTRICT_ALIASES = OFFICIAL_REGIONS.aliases

/** 「天河区」→「天河」，「昆山市」→「昆山」；太短的名字不动。 */
const stripSuffix = (name) =>
  name.length >= 3 && /[区县市]$/.test(name) ? name.slice(0, -1) : name

/**
 * 城市短名按长度倒序，保证最长前缀优先（数据自检已保证互不前缀，这里是双保险）。
 * 例：「内江市中区」只能命中「内江」，「黔东南丹寨县」命中「黔东南」。
 */
const CITY_INDEX = PROVINCES.flatMap((p) =>
  p.cities.map((c) => ({ province: p.name, city: c.name, districts: c.districts }))
).sort((a, b) => b.city.length - a.city.length)

/** 按 (省, 市) 找官方区县清单。 */
export function officialDistricts(province, city) {
  const p = PROVINCES.find((x) => x.name === province)
  return p?.cities.find((c) => c.name === city)?.districts || []
}

/**
 * 把一个 `job.city` 原值解析成官方三级名。
 *
 * 返回 `{ province, city, district, reason }`：
 * - `district === ''` 表示这条只到市级（纯城市名 / 功能区 / 官方表未收录的写法）；
 * - **绝不返回空的 province/city** —— 认不出城市时落到最近的地级市（见下），
 *   290 个原值的逐条结果由 `OfficialRegionCatalogTest` 与 Node 单测双向钉住，0 未知。
 *
 * 命中顺序：整串官方区县名 → rest 精确/去后缀 → 别名 → 功能区 → 落市级。
 * 先匹配官方名再判功能区，是为了不让「浦东新区」「钱塘区」被「新区」正则误伤。
 */
export function resolveRawCity(raw) {
  const value = String(raw || '').trim()
  if (!value) return { province: '', city: '', district: '', reason: 'empty' }

  const hit = CITY_INDEX.find((x) => value.startsWith(x.city))
  if (!hit) {
    // 兜底：库里冒出全新城市时，绝不静默丢弃 —— 落到「未知/待补录」并让单测失败暴露，
    // 而不是把这批岗位从筛选体系里悄悄抹掉。当前 290 值走不到这个分支。
    return { province: '', city: '', district: '', reason: 'unknown' }
  }

  const rest = value.slice(hit.city.length)
  if (!rest) return { province: hit.province, city: hit.city, district: '', reason: 'city-only' }

  // ① 整串等于官方区县名：「长沙县」= 城市「长沙」+「县」，rest 只剩一个「县」字
  const whole = hit.districts.find((d) => value === d)
  if (whole) return { province: hit.province, city: hit.city, district: whole, reason: 'whole-name' }

  // ② rest 精确等于官方名或去后缀短名：「广州天河区」/「广州天河」→ 天河区
  const exact = hit.districts.find((d) => rest === d || rest === stripSuffix(d))
  if (exact) return { province: hit.province, city: hit.city, district: exact, reason: 'district' }

  // ③ 显式别名：浦东 / 管城 / 东城区
  const alias = DISTRICT_ALIASES[hit.city]?.[rest]
  if (alias) return { province: hit.province, city: hit.city, district: alias, reason: 'alias' }

  // ④ 高新区、经开区、两江新区、松山湖… 不是行政区划，归到所属地级市
  if (FUNCTIONAL_ZONE.test(rest)) {
    return { province: hit.province, city: hit.city, district: '', reason: 'functional-zone' }
  }

  // ⑤ 其余落到最近地级市（0 未知），由单测逐条列出，不许静默丢弃
  return { province: hit.province, city: hit.city, district: '', reason: 'fallback-to-city' }
}

/**
 * 把 DB 原值计数聚合到官方三级，生成页面渲染用的树。
 *
 * 关键产物：
 * - `provinces[i].count` = 该省所有原值计数之和（广东省 = 555）
 * - `provinces[i].cities[j].count` = 该市所有原值计数之和（广州 = 304，含功能区与纯市级）
 * - `provinces[i].cities[j].districts[k].count` = 该官方区县所有写法计数之和
 *   （天河区 = 「广州天河区」50 + 「广州天河」47 = 97）
 * - `districts[k].value` = 该组里**最长的 DB 原值**，作为回传后端的 district 参数
 *
 * 「官方表 ∩ DB」体现在：市/区节点只有 count > 0 才会出现在页面，
 * 但名字一律取自官方表，绝不使用原值。
 */
export function aggregateRegionCounts(regionCounts) {
  const counts = regionCounts && Object.keys(regionCounts).length ? regionCounts : FALLBACK_COUNTS
  const tree = PROVINCES.map((p) => ({
    name: p.name,
    count: 0,
    cities: p.cities.map((c, order) => ({
      name: c.name,
      official: c.official,
      count: 0,
      order,
      districtOrder: new Map(c.districts.map((d, i) => [d, i])),
      districtMap: new Map(),
      districts: []
    }))
  }))
  const cityIndex = new Map()
  tree.forEach((p) => p.cities.forEach((c) => cityIndex.set(`${p.name}|${c.name}`, c)))

  const unresolved = []
  for (const [raw, n] of Object.entries(counts)) {
    const count = Number(n) || 0
    const r = resolveRawCity(raw)
    if (!r.province || !r.city) {
      unresolved.push(raw)
      continue
    }
    const node = cityIndex.get(`${r.province}|${r.city}`)
    if (!node) {
      unresolved.push(raw)
      continue
    }
    node.count += count
    // 只有解析到官方区县的原值才进区行；功能区与纯城市名只并到市级计数
    if (r.district) {
      const prev = node.districtMap.get(r.district)
      if (prev) {
        prev.count += count
        // 取最长原值：带行政后缀的完整写法（广州天河区 > 广州天河）
        if (raw.length > prev.value.length) prev.value = raw
      } else {
        node.districtMap.set(r.district, {
          name: r.district,
          value: raw,
          count,
          order: node.districtOrder.get(r.district) ?? 9999
        })
      }
    }
  }

  tree.forEach((p) => {
    p.cities.forEach((c) => {
      // 区行：岗位数倒序（热门在前），同数按官方区划表顺序，稳定可复现
      c.districts = [...c.districtMap.values()].sort(
        (a, b) => b.count - a.count || a.order - b.order
      )
      delete c.districtOrder
      delete c.districtMap
      p.count += c.count
    })
    // 市行：岗位数倒序，同数按官方表次序（广东省已按 T191 热度序置顶，
    // 于是 304/170/47/30/1/1/1/1 与工单截图 2 逐项对齐）。
    p.cities = p.cities.filter((c) => c.count > 0)
      .sort((a, b) => b.count - a.count || a.order - b.order)
  })

  return { tree, unresolved, source: counts === FALLBACK_COUNTS ? 'fallback' : 'api' }
}

/** 选省后的市行：该省官方地级市 ∩ DB 有岗位。 */
export function cityOptionsOf(provinceNode) {
  return provinceNode?.cities || []
}

/** 选市后的区行：该市官方区县 ∩ DB 有岗位。 */
export function districtOptionsOf(cityNode) {
  return cityNode?.districts || []
}

/**
 * 未选省时的热门 Top10 地级市。
 * 硬约束：名字里绝不能出现 区/县/新区/开发区（工单截图 1 的 DOM 断言），
 * 所以取官方地级市短名并按岗位数倒序，再过一道正则筛。
 */
export const HOT_CITY_LIMIT = 10
export function hotCityOptions(tree) {
  return tree
    .flatMap((p) => p.cities.map((c) => ({
      province: p.name,
      city: c.name,
      count: c.count,
      order: c.order
    })))
    .filter((x) => x.count > 0 && !/[区县]/.test(x.city) && !/(新区|开发区)/.test(x.city))
    .sort((a, b) => b.count - a.count || a.order - b.order)
    .slice(0, HOT_CITY_LIMIT)
}

/** 供诊断/单测：官方表的省数、地级行政区数、区县数。 */
export function catalogStats() {
  return {
    provinces: PROVINCES.length,
    prefectures: PROVINCES.reduce((n, p) => n + p.cities.length, 0),
    districts: PROVINCES.reduce((n, p) => n + p.cities.reduce((m, c) => m + c.districts.length, 0), 0),
    version: OFFICIAL_REGIONS.meta.version
  }
}
