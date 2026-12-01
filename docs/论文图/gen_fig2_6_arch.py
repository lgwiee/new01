# -*- coding: utf-8 -*-
"""T237 任务一：生成图 2.6 系统总体架构图（分层色带样式）。

输出 SVG（1600x1000），再由 Chrome 按 1600x1000 视口渲染为 PNG。
坐标按 1600x1000 硬预算：竖向 18 + 7 层(752) + 6 间隔(72) + 底条(136) + 余量 = 1000。
"""

W, H = 1600, 1000
TOTAL_H = 1000

C_USER_BAND, C_USER_BD = '#E6EFFA', '#C3D6EC'
C_AUTH_BAND, C_AUTH_BD = '#EEF4FC', '#D2E0F1'
C_APP_BAND,  C_APP_BD = '#E7F3E9', '#C4DFC8'
C_BASE_BAND, C_BASE_BD = '#EFF3F7', '#D3DEE8'
C_DAO_BAND,  C_DAO_BD = '#F4F6F8', '#DDE3E9'
C_DATA_BAND, C_DATA_BD = '#EFF3F7', '#D3DEE8'
C_TOOL_BAND, C_TOOL_BD = '#F4F6F8', '#DDE3E9'
C_BOX, C_BOX_BD = '#FFFFFF', '#9DB2C6'
C_DATA_BOX_BD = '#7FA6CC'
C_LABEL, C_DUTY = '#2C4A66', '#55677A'
C_EXT_BAND, C_EXT_BD = '#F4F2EC', '#D9D3C5'
C_GW_BAND, C_GW_BD = '#D8E7F6', '#A9C4DE'
C_BOTTOM, C_BOTTOM_BD = '#E6EFFA', '#C3D6EC'

svg = []
add = svg.append
add(f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" '
    f'viewBox="0 0 {W} {H}" font-family="Microsoft YaHei, SimHei, sans-serif">')
add(f'<rect width="{W}" height="{H}" fill="#FFFFFF"/>')
add('<defs><marker id="ah" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" '
    'markerHeight="7" orient="auto-start-reverse">'
    '<path d="M 0 0 L 10 5 L 0 10 z" fill="#8FA6BC"/></marker></defs>')


def esc(s):
    return s.replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;')


def rect(x, y, w, h, fill, stroke, rx=6, sw=1.6):
    add(f'<rect x="{x:.1f}" y="{y:.1f}" width="{w:.1f}" height="{h:.1f}" rx="{rx}" '
        f'fill="{fill}" stroke="{stroke}" stroke-width="{sw}"/>')


def text(x, y, s, size, color, weight='normal', anchor='middle'):
    add(f'<text x="{x:.1f}" y="{y:.1f}" font-size="{size}" fill="{color}" '
        f'font-weight="{weight}" text-anchor="{anchor}">{esc(s)}</text>')


def vtext(cx, cy, s, size, color, weight='bold'):
    add(f'<text transform="translate({cx:.1f},{cy:.1f}) rotate(-90)" x="0" y="0" '
        f'font-size="{size}" fill="{color}" font-weight="{weight}" '
        f'text-anchor="middle">{esc(s)}</text>')


def box(x, y, w, h, name, duty, ns, ds, stroke=C_BOX_BD):
    rect(x, y, w, h, C_BOX, stroke, rx=5)
    cx = x + w / 2
    if duty:
        text(cx, y + h / 2 + ns * 0.36 - ds * 0.30, name, ns, C_LABEL, 'bold')
        text(cx, y + h / 2 + ns * 0.36 + ds * 0.72, duty, ds, C_DUTY)
    else:
        text(cx, y + h / 2 + ns * 0.36, name, ns, C_LABEL, 'bold')


def band(x, y, w, h, label, fill, stroke, lw):
    rect(x, y, w, h, fill, stroke, rx=8, sw=1.8)
    text(x + lw / 2, y + h / 2 + 10, label, 26, C_LABEL, 'bold')


def arrow(x1, y1, x2, y2):
    add(f'<line x1="{x1:.1f}" y1="{y1:.1f}" x2="{x2:.1f}" y2="{y2:.1f}" '
        f'stroke="#8FA6BC" stroke-width="2.4" marker-end="url(#ah)"/>')


# ================= 横向分区 =================
EXT_X, EXT_W = 14, 216
GW_X, GW_W = 262, 92
MX = 366
MW = W - MX - 18                 # 1260
LBL = 134
BX = MX + LBL + 6
BW = MW - LBL - 22

TOP = 16
BANDS_H = 824          # 7 层 752 + 6 间隔 72
GAP = 12

# ================= 左侧第三方 =================
rect(EXT_X, TOP, EXT_W, BANDS_H, C_EXT_BAND, C_EXT_BD, rx=8, sw=1.8)
vtext(EXT_X + 28, TOP + BANDS_H / 2, '第三方系统或服务', 23, C_LABEL)
ext_items = [
    ('DeepSeek 大模型', '简历解析、匹配说明'),
    ('BOSS/智联/猎聘', '经采集端与扩展接入'),
    ('SMTP 邮件', '验证码、找回密码'),
]
EB_X, EB_W, EB_H, EB_GAP = EXT_X + 56, EXT_W - 68, 120, 30
EB_Y0 = TOP + 78
for i, (n, d) in enumerate(ext_items):
    box(EB_X, EB_Y0 + i * (EB_H + EB_GAP), EB_W, EB_H, n, d, 18, 15)

# ================= 中间网关竖条 =================
rect(GW_X, TOP, GW_W, BANDS_H, C_GW_BAND, C_GW_BD, rx=8, sw=1.8)
vtext(GW_X + GW_W / 2, TOP + BANDS_H / 2, '接口服务 · API 网关', 25, C_LABEL)

# ================= 主区七层 =================
LAYERS = [
    ('用户层', 104, C_USER_BAND, C_USER_BD,
     [('求职者 Web', 'Vue 3 + Element Plus'),
      ('管理员后台', '岗位治理 · 操作审计'),
      ('采集端控制台', '采集任务与额度')], (30, 21)),
    ('身份认证层', 96, C_AUTH_BAND, C_AUTH_BD,
     [('JWT 令牌校验', '网关统一验签与转发'),
      ('RBAC 角色', '求职者 / 管理员')], (30, 21)),
    ('应用服务层', 186, C_APP_BAND, C_APP_BD, None, (28, 20)),
    ('基础服务层', 108, C_BASE_BAND, C_BASE_BD,
     [('Nacos', '注册与配置'), ('Redis 缓存', '验证码 · 检索'),
      ('定时任务', '额度结算 · 清理'), ('日志', '运行与审计'),
      ('文件存储', '简历原始文件'), ('消息通知', '站内通知')], (24, 18)),
    ('数据访问层', 86, C_DAO_BAND, C_DAO_BD,
     [('MyBatis-Plus + HikariCP', 'ORM 映射与连接池')], (30, 21)),
    ('数据层', 100, C_DATA_BAND, C_DATA_BD,
     [('MySQL 8', 'smart_resume'), ('Redis', '缓存与令牌'),
      ('简历文件存储', '本地磁盘 / 对象存储')], (30, 21)),
    ('基础工具层', 72, C_TOOL_BAND, C_TOOL_BD,
     [('JDK 17', ''), ('Maven 3.9', ''), ('Docker', ''), ('Nginx', ''),
      ('Windows / Linux', '')], (24, 0)),
]

y = TOP
for name, h, fill, stroke, boxes, (ns, ds) in LAYERS:
    band(MX, y, MW, h, name, fill, stroke, LBL)
    if name == '应用服务层':
        svc = [
            ('gateway', '统一入口 · 路由转发'),
            ('user-service', '注册登录 · 账号状态 · 审计'),
            ('resume-service', '上传 · 异步解析 · 结构门'),
            ('job-service', '采集 · 入库 · 去重 · 详情补全'),
            ('match-service', '匹配打分 · AI 投递 · 清单确认'),
            ('admin-service', '仪表盘 · 岗位治理 · 审计查询'),
        ]
        g = 12
        bw, bh = (BW - 2 * g) / 3, (h - 3 * g) / 2
        for i, (n, d) in enumerate(svc):
            r, c = divmod(i, 3)
            box(BX + c * (bw + g), y + g + r * (bh + g), bw, bh, n, d, ns, ds)
    elif boxes:
        n = len(boxes)
        g = 11
        bw, bh = (BW - (n - 1) * g) / n, h - 22
        for i, (nm, d) in enumerate(boxes):
            stroke2 = C_DATA_BOX_BD if name == '数据层' else C_BOX_BD
            ns_i = ns - 3 if len(nm) > 12 else ns
            box(BX + i * (bw + g), y + 11, bw, bh, nm, d, ns_i, ds, stroke2)
    y += h + GAP

# ================= 底部三条横条 =================
by = TOP + BANDS_H + 14
bars = [('安全保障体系', 'JWT 鉴权 · 角色权限 · 操作审计 · 敏感操作留痕'),
        ('运维管理体系', '一键启动 · 启动自检 · 服务健康检查 · 日志告警'),
        ('数据标准体系', '命名规范 · 字段口径统一 · 迁移与回滚留痕')]
bar_h = (TOTAL_H - 12 - by - 2 * 8) / 3
for i, (n, d) in enumerate(bars):
    yy = by + i * (bar_h + 8)
    rect(MX, yy, MW, bar_h, C_BOTTOM, C_BOTTOM_BD, rx=6)
    text(MX + 22, yy + bar_h / 2 + 8, n, 24, C_LABEL, 'bold', 'start')
    text(MX + 208, yy + bar_h / 2 + 8, d, 21, C_DUTY, 'normal', 'start')

# ================= 箭头 =================
for i in range(3):
    cy = EB_Y0 + i * (EB_H + EB_GAP) + EB_H / 2
    arrow(EXT_X + EXT_W + 3, cy, GW_X - 4, cy)
arrow(GW_X + GW_W + 3, 300, MX - 6, 300)

add('</svg>')

open(r'E:\TSG\final-project-training\docs\论文图\fig2_6_architecture.svg',
     'w', encoding='utf-8').write('\n'.join(svg))

# 同时写一个定尺 HTML，Chrome 截图不吃窗口 UI 误差
open(r'E:\TSG\final-project-training\docs\论文图\_fig2_6.html', 'w', encoding='utf-8').write(
    '<!doctype html><meta charset="utf-8">'
    '<style>html,body{margin:0;padding:0;background:#fff;overflow:hidden}'
    'svg{display:block}</style>' + '\n'.join(svg))
print('ok')
