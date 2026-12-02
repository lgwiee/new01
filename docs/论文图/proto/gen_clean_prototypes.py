# -*- coding: utf-8 -*-
"""T245：论文 3.2 节界面原型图（简洁版，老师反馈：去掉序号与多余文字）。

规则（按老师要求）：
  · 不画地址栏、不写「占位」解释文字、不画 ① ② ③ 图例；
  · 只保留控件名：邮箱、密码、登录、注册、搜索、筛选、投递、保存 等；
  · 线框风格：白底 + 浅灰描边 + 浅灰填充块，文字深灰；无品牌色、无真实插画。
输出到 docs/论文图/proto/clean/，1600×1000 PNG（2 倍超采样后缩小，线条清晰）。
"""
import os

from PIL import Image, ImageDraw, ImageFont

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "clean")
os.makedirs(OUT, exist_ok=True)

W, H, SS = 1600, 1000, 2
INK = (43, 52, 64)
LINE = (154, 167, 184)
FILL = (243, 245, 248)
FILL2 = (232, 236, 241)
HEAD = (226, 232, 240)
WHITE = (255, 255, 255)

FONT = r"C:\Windows\Fonts\msyh.ttc"
FONTB = r"C:\Windows\Fonts\msyhbd.ttc"


def font(size, bold=False):
    return ImageFont.truetype(FONTB if bold else FONT, int(size * SS))


def canvas():
    img = Image.new("RGB", (W * SS, H * SS), WHITE)
    return img, ImageDraw.Draw(img)


def rect(d, x, y, w, h, r=10, fill=None, outline=LINE, width=2, dash=False):
    box = [x * SS, y * SS, (x + w) * SS, (y + h) * SS]
    if dash:
        # 虚线：先画浅色底，再沿边画短线段
        d.rounded_rectangle(box, radius=r * SS, fill=fill, outline=None)
        step, seg = 14, 8
        for xx in range(int(box[0]), int(box[2]), step * SS):
            d.line([xx, box[1], min(xx + seg * SS, box[2]), box[1]], fill=outline, width=width * SS)
            d.line([xx, box[3], min(xx + seg * SS, box[2]), box[3]], fill=outline, width=width * SS)
        for yy in range(int(box[1]), int(box[3]), step * SS):
            d.line([box[0], yy, box[0], min(yy + seg * SS, box[3])], fill=outline, width=width * SS)
            d.line([box[2], yy, box[2], min(yy + seg * SS, box[3])], fill=outline, width=width * SS)
    else:
        d.rounded_rectangle(box, radius=r * SS, fill=fill, outline=outline, width=width * SS)


def text(d, x, y, s, size=24, bold=False, fill=INK, anchor="la"):
    d.text((x * SS, y * SS), s, font=font(size, bold), fill=fill, anchor=anchor)


def line(d, x1, y1, x2, y2, color=LINE, width=2):
    d.line([x1 * SS, y1 * SS, x2 * SS, y2 * SS], fill=color, width=width * SS)


def save(img, name):
    img = img.resize((W, H), Image.LANCZOS)
    path = os.path.join(OUT, name)
    img.save(path, "PNG")
    print(" ", name)


def page_frame(d):
    rect(d, 20, 20, W - 40, H - 40, r=14, fill=WHITE, outline=LINE, width=2)


def brand(d, x=64, y=64, w=640, h=790):
    rect(d, x, y, 44, 44, r=10, fill=FILL2, outline=LINE)
    text(d, x + 60, y + 8, "智能招聘系统", 28, bold=True)
    rect(d, x, y + 120, w, h - 120, r=16, fill=(248, 249, 251), outline=LINE, dash=True)
    # 插画区：只放抽象形状，不写字（老师说去掉多余文字）
    bx, by = x + 90, y + 250
    d.rounded_rectangle([bx * SS, by * SS, (bx + 300) * SS, (by + 300) * SS],
                        radius=24 * SS, fill=(236, 240, 245), outline=None)
    d.ellipse([(bx + 330) * SS, (by + 40) * SS, (bx + 470) * SS, (by + 180) * SS],
              fill=(226, 232, 240), outline=None)
    d.rounded_rectangle([(bx + 60) * SS, (by + 330) * SS, (bx + 420) * SS, (by + 420) * SS],
                        radius=18 * SS, fill=(230, 235, 242), outline=None)


def field(d, x, y, w, label, placehold=True):
    text(d, x, y - 34, label, 22)
    rect(d, x, y, w, 58, r=8, fill=FILL, outline=LINE)


def button(d, x, y, w, h, label, fill=FILL2, bold=True):
    rect(d, x, y, w, h, r=10, fill=fill, outline=LINE)
    text(d, x + w / 2, y + h / 2 - 2, label, 26, bold=bold, anchor="mm")


def login():
    img, d = canvas()
    page_frame(d)
    brand(d)
    rect(d, 860, 120, 620, 760, r=18, fill=WHITE, outline=LINE)
    text(d, 1170, 170, "登录", 34, bold=True, anchor="mm")
    line(d, 920, 215, 1420, 215, color=FILL2, width=2)
    field(d, 920, 300, 500, "邮箱")
    field(d, 920, 430, 500, "密码")
    text(d, 1420, 520, "忘记密码？", 20, anchor="ra")
    button(d, 920, 560, 500, 62, "登录")
    text(d, 1170, 660, "没有账号？立即注册", 22, anchor="mm")
    save(img, "fig3_3_login_clean.png")


def register():
    img, d = canvas()
    page_frame(d)
    brand(d)
    rect(d, 860, 100, 620, 800, r=18, fill=WHITE, outline=LINE)
    text(d, 1170, 150, "注册", 34, bold=True, anchor="mm")
    line(d, 920, 195, 1420, 195, color=FILL2, width=2)
    field(d, 920, 270, 500, "邮箱")
    field(d, 920, 390, 500, "密码")
    field(d, 920, 510, 500, "确认密码")
    button(d, 920, 620, 500, 62, "注册")
    text(d, 1170, 730, "已有账号？登录", 22, anchor="mm")
    save(img, "fig3_4_register_clean.png")


def jobs():
    img, d = canvas()
    page_frame(d)
    text(d, 64, 46, "智能招聘系统", 26, bold=True)
    nav = ["首页", "职位", "推荐", "计划", "简历"]
    x = 420
    for n in nav:
        text(d, x, 50, n, 22)
        x += 110
    text(d, 1480, 50, "我的", 22, anchor="ra")
    line(d, 40, 100, W - 40, 100)
    rect(d, 64, 130, 900, 60, r=8, fill=FILL, outline=LINE)
    text(d, 84, 148, "搜索职位、公司或技能", 22, fill=(120, 130, 145))
    button(d, 980, 130, 120, 60, "搜索")
    filt = ["城市", "薪资", "经验", "学历"]
    x = 64
    for f in filt:
        rect(d, x, 210, 120, 44, r=22, fill=FILL, outline=LINE)
        text(d, x + 60, 232, f, 20, anchor="mm")
        x += 136
    text(d, 1480, 222, "共 1,970 个岗位", 20, anchor="ra")
    y = 290
    for i in range(4):
        rect(d, 64, y, 1390, 140, r=12, fill=WHITE, outline=LINE)
        rect(d, 88, y + 22, 260, 26, r=6, fill=FILL2, outline=LINE)
        rect(d, 380, y + 22, 120, 26, r=6, fill=FILL2, outline=LINE)
        rect(d, 88, y + 70, 200, 20, r=5, fill=FILL, outline=LINE)
        for k in range(3):
            rect(d, 88 + k * 110, y + 100, 96, 22, r=11, fill=FILL, outline=LINE)
        y += 158
    save(img, "fig3_5_jobs_clean.png")


def match():
    img, d = canvas()
    page_frame(d)
    text(d, 64, 46, "智能招聘系统", 26, bold=True)
    text(d, 64, 130, "推荐岗位", 30, bold=True)
    # 左：分数
    cx, cy = 260, 420
    d.ellipse([(cx - 90) * SS, (cy - 90) * SS, (cx + 90) * SS, (cy + 90) * SS],
              outline=LINE, width=6 * SS)
    text(d, cx, cy, "匹配度", 22, anchor="mm")
    # 右：维度条
    dims = ["技能匹配", "薪资匹配", "城市匹配", "标题匹配"]
    y = 300
    for name in dims:
        text(d, 480, y, name, 22)
        rect(d, 620, y + 4, 520, 20, r=10, fill=FILL, outline=LINE)
        rect(d, 620, y + 4, 520 * (0.8 - 0.1 * dims.index(name)), 20, r=10, fill=FILL2, outline=LINE)
        y += 90
    text(d, 480, 700, "命中技能", 22)
    for k in range(4):
        rect(d, 620 + k * 120, 745, 100, 28, r=14, fill=FILL, outline=LINE)
    button(d, 620, 810, 260, 60, "投递")
    save(img, "fig3_6_match_clean.png")


def resume():
    img, d = canvas()
    page_frame(d)
    text(d, 64, 46, "智能招聘系统", 26, bold=True)
    text(d, 64, 130, "简历管理", 30, bold=True)
    rect(d, 64, 200, 640, 300, r=14, fill=(248, 249, 251), outline=LINE, dash=True)
    text(d, 384, 350, "点击或拖拽上传简历", 24, anchor="mm")
    rect(d, 64, 540, 640, 18, r=9, fill=FILL, outline=LINE)
    rect(d, 64, 540, 420, 18, r=9, fill=FILL2, outline=LINE)
    sections = ["基本信息", "教育经历", "工作经历", "技能标签"]
    y = 200
    for s in sections:
        text(d, 760, y, s, 24, bold=True)
        rect(d, 760, y + 44, 740, 120, r=10, fill=WHITE, outline=LINE)
        y += 190
    button(d, 1240, 900, 260, 58, "保存")
    save(img, "fig3_7_resume_clean.png")


def admin():
    img, d = canvas()
    page_frame(d)
    rect(d, 40, 40, 300, 920, r=12, fill=(248, 249, 251), outline=LINE)
    text(d, 70, 70, "智能招聘系统", 24, bold=True)
    menus = ["数据大盘", "岗位管理", "标注核实", "求职者管理", "采集控制", "审计日志"]
    y = 160
    for m in menus:
        text(d, 80, y, m, 22)
        y += 70
    # 顶部统计卡
    labels = ["在招岗位", "用户", "简历", "投递"]
    x = 400
    for l in labels:
        rect(d, x, 90, 260, 120, r=12, fill=WHITE, outline=LINE)
        text(d, x + 24, 120, l, 22)
        rect(d, x + 24, 160, 120, 24, r=6, fill=FILL2, outline=LINE)
        x += 290
    # 图表
    rect(d, 400, 270, 640, 330, r=14, fill=WHITE, outline=LINE)
    text(d, 424, 292, "企业行业", 24, bold=True)
    for k in range(5):
        rect(d, 440, 360 + k * 44, 160, 20, r=10, fill=FILL, outline=LINE)
        rect(d, 620, 360 + k * 44, 300 - k * 40, 20, r=10, fill=FILL2, outline=LINE)
    rect(d, 1080, 270, 480, 330, r=14, fill=WHITE, outline=LINE)
    text(d, 1104, 292, "投递漏斗", 24, bold=True)
    for k in range(4):
        rect(d, 1120, 350 + k * 56, 380 - k * 60, 34, r=8, fill=FILL, outline=LINE)
    rect(d, 400, 640, 1160, 280, r=14, fill=WHITE, outline=LINE)
    text(d, 424, 664, "采集任务", 24, bold=True)
    for k in range(3):
        line(d, 424, 730 + k * 56, 1530, 730 + k * 56, color=FILL2, width=2)
    save(img, "fig3_12_admin_clean.png")


if __name__ == "__main__":
    login()
    register()
    jobs()
    match()
    resume()
    admin()
    print("done ->", OUT)
