/**
 * T86 P3：首页「更新公告」数据源。
 *
 * ⚠️ 内容必须真实 —— 只写确实已经在这版里的（工单给了 DSH 提供的真实清单，
 * 日期与提交号都可核），不许编造。版本号从 package.json 取，不在这里硬编码。
 */
import pkg from '../../package.json'

export const appVersion = pkg.version

export const changelog = [
  {
    date: '2026-10-17',
    type: '新增',
    title: '采集工具一键安装包（可下载）',
    detail: '个人中心/工具页可直接下载 TSG-UserTool-1.0.0.zip（18.9 MB），附 sha256 校验与三步安装说明。'
  },
  {
    date: '2026-10-17',
    type: '新增',
    title: '岗位弹窗补「去官网投递」',
    detail: '列表弹窗里现在也能看到岗位原文链接 —— 之前只有独立详情页有。'
  },
  {
    date: '2026-10-17',
    type: '修复',
    title: '数据大盘：岗位类型分布不再重叠',
    detail: '分类名与数值移入右侧竖排图例，1366 与 1440 宽度均可读。'
  },
  {
    date: '2026-10-17',
    type: '修复',
    title: '采集端修复 [Errno 22]',
    detail: '失败一律带完整堆栈并落盘（search-failures.log）；桥接扩展重连 bug 与 CDP 的 IPv6 URL 解析也一并修好。'
  },
  {
    date: '2026-10-16',
    type: '新增',
    title: '扫描件 / 图片简历也能解析了',
    detail: '文本层抽不出内容时自动转 OCR（Tess4J，中英混排），简历上传支持 jpg/png。'
  },
  {
    date: '2026-10-16',
    type: '新增',
    title: '岗位可信度分级 L1–L4',
    detail: '每条信号都附原文依据（匿名公司 / 猎头代招 / 可溯源…），只标"需留意"，不替你判断真假。'
  }
]
