import assert from 'node:assert/strict'
import test from 'node:test'
import { groupIndustries, rankDistribution } from '../src/utils/industryDistribution.js'

test('industry groups keep original labels and distinguish missing from unmatched', () => {
  const result = groupIndustries([
    { name: '计算机软件', value: 12 },
    { name: ' 人工智能 ', value: '8' },
    { name: '医疗健康', value: 4 },
    { name: '公共设施运营', value: 3 },
    { name: ' 新兴细分行业 ', value: 2 },
    { name: '', value: 9 },
    { name: '未知', value: 1 },
    { name: '建筑设计', value: -4 },
  ])

  assert.equal(result.total, 39)
  assert.equal(result.missing, 10)
  assert.deepEqual(result.groups.map(({ label, value }) => [label, value]), [
    ['互联网、软件与 AI', 20],
    ['医药与医疗', 4],
    ['公共服务与农业', 3],
    ['其他已填写行业', 2],
  ])
  assert.deepEqual(result.groups[0].items, [{ name: '计算机软件', value: 12 }, { name: '人工智能', value: 8 }])
  assert.deepEqual(result.groups.at(-1).items, [{ name: '新兴细分行业', value: 2 }])
})

test('frequent platform labels are grouped without losing their original names', () => {
  const rows = [
    { name: '软件/IT服务', value: 8 },
    { name: '人力资源', value: 7 },
    { name: '通信设备', value: 6 },
    { name: '基金/证券/期货', value: 5 },
    { name: 'ＩＶＤ（体外诊断）', value: 4 },
    { name: '其他行业', value: 2 },
  ]
  assert.deepEqual(groupIndustries(rows).groups.map(({ id, items }) => [id, items[0].name]), [
    ['tech', '软件/IT服务'],
    ['professional', '人力资源'],
    ['electronics', '通信设备'],
    ['finance', '基金/证券/期货'],
    ['health', 'ＩＶＤ（体外诊断）'],
    ['other', '其他行业'],
  ])
})

test('role counts retain the job-type labels and combine repeated names', () => {
  assert.deepEqual(rankDistribution([
    { name: ' Java开发 ', value: '4' }, { name: 'Java开发', value: 5 },
    { name: '算法/AI', value: 7 }, { name: '测试工程师', value: 0 },
  ]), [{ name: 'Java开发', value: 9 }, { name: '算法/AI', value: 7 }])
})
