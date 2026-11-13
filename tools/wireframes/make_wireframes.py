# -*- coding: utf-8 -*-
"""T196：功能界面设计草图生成器（10 张统一灰度线框）。

产出
----
E:\\ds\\交付\\T196-界面草图\\01-登录.png … 10-标注核实.png
E:\\ds\\交付\\T196-界面草图说明.md

做法
----
1. 用同一份 CSS + 同一套组件函数拼出 10 个 HTML 页面（纯 HTML/CSS 画的线框，
   不是系统截图，也不连任何业务接口）；
2. 进程内起一个临时 HTTP 服务（127.0.0.1 随机端口）托管这些 HTML —— 本地 file://
   在部分 Chromium 无头环境会得到纯白空页，走 HTTP 更稳；
3. 每一页用独立 --user-data-dir 启动一次系统 Chromium 无头模式截图。独立 profile
   是为了不复用、不干扰用户正在运行的采集浏览器，也不重启任何服务；
4. 截图先落在纯 ASCII 临时路径，再复制到中文交付路径（规避命令行中文参数编码问题）；
5. 说明 md 由同一份界面元数据生成，编号与图上「N）界面名」严格一致；
6. 跑自检：尺寸、非全白、关键元素 token、视图文件真实存在、禁用词。

临时文件全部在 E:\\TSG\\final-project-training\\.bak-t196\\。
用法（用带 Pillow 的解释器 D:\\python\\python.exe，与 tools/figures 前两单一致；
      系统默认 python 3.13 无 PIL，直接跑会 ModuleNotFoundError）：
    D:\\python\\python.exe tools/wireframes/make_wireframes.py --only 1
    D:\\python\\python.exe tools/wireframes/make_wireframes.py            # 全量 10 张 + 说明 + 自检
    D:\\python\\python.exe tools/wireframes/make_wireframes.py --verify   # 只重跑自检
"""
import argparse
import functools
import http.server
import json
import os
import shutil
import subprocess
import sys
import threading
from pathlib import Path

try:
    sys.stdout.reconfigure(encoding="utf-8")
except Exception:
    pass

from PIL import Image, ImageDraw

# ---------------------------------------------------------------- 路径 / 常量
ROOT = Path(r"E:\TSG\final-project-training")
VIEWS = ROOT / "frontEnd" / "src" / "views"
TMP = ROOT / ".bak-t196"
HTML_DIR = TMP / "html"
PNG_DIR = TMP / "png"
PROFILE_DIR = TMP / "chrome-profile"
DELIVER = Path(r"E:\ds\交付\T196-界面草图")
DOC = Path(r"E:\ds\交付\T196-界面草图说明.md")

VW, VH, DPR = 1440, 900, 2          # CSS 画布 1440x900，截图 2880x1800
CHROME_CANDIDATES = [
    r"C:\Program Files\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
    r"C:\Program Files\Microsoft\Edge\Application\msedge.exe",
]

# ---------------------------------------------------------------- 统一灰度设计语言
# 只用灰阶 + 一个蓝灰主按钮（示例允许「蓝灰填充」）。10 张图共用这一份 CSS。
CSS = """
* { box-sizing: border-box; margin: 0; padding: 0; }
html, body { width: 1440px; height: 900px; background: #ffffff; }
body { font-family: "Microsoft YaHei", "PingFang SC", "Noto Sans CJK SC", sans-serif;
       color: #3f3f3f; -webkit-font-smoothing: antialiased; }
.sheet { width: 1440px; height: 900px; background: #ffffff; border: 1px solid #c9c9c9;
         padding: 18px 22px 12px; display: flex; flex-direction: column; overflow: hidden; }
.head { height: 52px; flex-shrink: 0; border-bottom: 2px solid #d8d8d8;
        display: flex; align-items: center; justify-content: space-between; }
.head .no { font-size: 22px; font-weight: 700; color: #333333; letter-spacing: 1px; }
.head .tag { font-size: 13px; color: #808080; border: 1px solid #d5d5d5;
             background: #fafafa; padding: 5px 12px; }
.app { flex: 1; min-height: 0; margin-top: 14px; background: #f5f5f5;
       border: 1px solid #d9d9d9; display: flex; flex-direction: column; }
.topbar { height: 60px; flex-shrink: 0; background: #ffffff; border-bottom: 1px solid #d9d9d9;
          display: flex; align-items: center; padding: 0 20px; gap: 18px; }
.logo { width: 104px; height: 38px; flex-shrink: 0; background: #dcdcdc;
        border: 1px solid #c4c4c4; display: flex; align-items: center; justify-content: center;
        font-size: 14px; font-weight: 700; color: #555555; letter-spacing: 2px; }
.menu { display: flex; gap: 6px; flex: 1; align-items: center; }
.mi { font-size: 14px; color: #5c5c5c; padding: 8px 12px; border: 1px solid transparent; white-space: nowrap; }
.mi.on { border: 1px solid #c9c9c9; background: #ececec; font-weight: 600; color: #333333; }
.top-actions { display: flex; gap: 10px; align-items: center; flex-shrink: 0; }
.btn { border: 1px solid #bdbdbd; background: #ffffff; padding: 9px 18px; font-size: 14px;
       color: #4a4a4a; border-radius: 2px; white-space: nowrap; display: inline-flex;
       align-items: center; justify-content: center; }
.btn.primary { background: #7d8b9c; border-color: #6f7d8e; color: #ffffff; font-weight: 600; }
.btn.dark { background: #5f6b78; border-color: #55616d; color: #ffffff; }
.btn.sm { padding: 6px 12px; font-size: 13px; }
.main { flex: 1; min-height: 0; display: flex; }
.side { width: 186px; flex-shrink: 0; background: #efefef; border-right: 1px solid #d9d9d9;
        padding: 16px 12px; display: flex; flex-direction: column; gap: 10px; }
.side .it { height: 34px; background: #dcdcdc; border: 1px solid #cfcfcf; font-size: 13px;
            color: #555555; display: flex; align-items: center; padding-left: 12px; }
.side .it.on { background: #c7c7c7; font-weight: 600; color: #333333; }
.content { flex: 1; min-width: 0; padding: 18px 22px; overflow: hidden; }
.foot { height: 24px; flex-shrink: 0; border-top: 1px solid #e0e0e0; background: #ffffff;
        display: flex; align-items: center; justify-content: space-between; padding: 0 20px;
        font-size: 12px; color: #9a9a9a; }
.blk { background: #dcdcdc; border: 1px solid #cccccc; display: flex; align-items: center;
       justify-content: center; flex-shrink: 0; }
.blk-t { font-size: 13px; color: #5a5a5a; letter-spacing: 1px; }
.bar { background: #d9d9d9; border-radius: 1px; flex-shrink: 0; }
.bar.lite { background: #e6e6e6; }
.panel { background: #ffffff; border: 1px solid #d3d3d3; }
.chip { border: 1px solid #c6c6c6; background: #ffffff; padding: 6px 12px; font-size: 13px;
        color: #555555; display: inline-flex; align-items: center; white-space: nowrap; }
.chip.on { background: #cfcfcf; border-color: #bbbbbb; font-weight: 600; color: #333333; }
.badge { background: #b3b3b3; color: #ffffff; font-size: 13px; padding: 5px 13px;
         border-radius: 12px; white-space: nowrap; }
.fld { display: flex; flex-direction: column; gap: 7px; }
.lbl { font-size: 14px; color: #4a4a4a; }
.inp { height: 42px; border: 1px solid #bdbdbd; background: #ffffff; display: flex;
       align-items: center; padding: 0 12px; }
.ph { font-size: 13px; color: #a8a8a8; }
.link { font-size: 13px; color: #6b6b6b; text-decoration: underline; }
.tabs { display: flex; gap: 22px; border-bottom: 1px solid #dddddd; }
.tab { font-size: 15px; color: #7a7a7a; padding-bottom: 10px; }
.tab.on { color: #333333; font-weight: 700; border-bottom: 2px solid #7d8b9c; }
.tt { font-size: 16px; font-weight: 700; color: #3a3a3a; }
.st { font-size: 13px; color: #7a7a7a; }
.hr { height: 1px; background: #dedede; }
.card { background: #ffffff; border: 1px solid #d3d3d3; }
.row { display: flex; align-items: center; }
.col { display: flex; flex-direction: column; }
.gap8 { gap: 8px; } .gap12 { gap: 12px; } .gap16 { gap: 16px; } .gap20 { gap: 20px; }
.grow { flex: 1; min-width: 0; }
.center { display: flex; align-items: center; justify-content: center; }
.overlay { position: absolute; inset: 0; background: rgba(210,210,210,0.72); }
.modal { position: absolute; background: #ffffff; border: 1px solid #bdbdbd;
         box-shadow: 0 5px 22px rgba(0,0,0,0.16); }
.cbx { width: 15px; height: 15px; border: 1px solid #adadad; background: #ffffff; flex-shrink: 0; }
.optkey { width: 28px; height: 28px; border: 1px solid #b9b9b9; border-radius: 50%;
          display: flex; align-items: center; justify-content: center; font-size: 14px;
          font-weight: 700; color: #4a4a4a; flex-shrink: 0; background: #ffffff; }
.optkey.on { background: #c7c7c7; color: #ffffff; }
.rel { position: relative; }
"""

# ---------------------------------------------------------------- 组件函数（全部共用同一套样式）
def blk(w, h, text="", extra=""):
    inner = f'<span class="blk-t">{text}</span>' if text else ""
    return f'<div class="blk" style="width:{w}px;height:{h}px;{extra}">{inner}</div>'


def bar(w, h=12, lite=False):
    return f'<div class="bar{" lite" if lite else ""}" style="width:{w}px;height:{h}px"></div>'


def chip(t, on=False):
    return f'<span class="chip{" on" if on else ""}">{t}</span>'


def btn(t, kind="", w=None):
    st = f'min-width:{w}px;' if w else ""
    return f'<span class="btn {kind}" style="{st}">{t}</span>'


def field(label, placeholder=""):
    return (f'<div class="fld"><div class="lbl">{label}</div>'
            f'<div class="inp"><span class="ph">{placeholder}</span></div></div>')


def title(t, sub=""):
    s = f'<span class="st" style="margin-left:12px">{sub}</span>' if sub else ""
    return f'<div class="row"><span class="tt">{t}</span>{s}</div>'


def topbar(menu, active, right):
    items = "".join(f'<span class="mi{" on" if m == active else ""}">{m}</span>' for m in menu)
    return (f'<div class="topbar"><div class="logo">LOGO</div>'
            f'<div class="menu">{items}</div>'
            f'<div class="top-actions">{right}</div></div>')


SEEKR_MENU = ["首页", "岗位列表", "智能匹配", "简历管理", "面试题库"]
ADMIN_MENU = ["数据看板", "岗位管理", "标注核实", "用户管理", "采集控制"]
RIGHT_GUEST = btn("登录", "primary") + btn("注册")
RIGHT_USER = btn("消息", "sm") + blk(34, 34, "", "border-radius:50%") + btn("我的", "sm")


def side(menu, active):
    return '<div class="side">' + "".join(
        f'<div class="it{" on" if m == active else ""}">{m}</div>' for m in menu
    ) + "</div>"


def page_html(no, name, body, admin=False):
    menu = ADMIN_MENU if admin else SEEKR_MENU
    # 顶栏高亮项按界面归类，找不到就用第一项
    hit = {"登录界面": "首页", "注册界面": "首页", "首页": "首页",
           "岗位列表": "岗位列表", "岗位详情弹窗": "岗位列表",
           "简历上传与解析": "简历管理", "智能匹配推荐": "智能匹配",
           "面试题库": "面试题库", "数据看板": "数据看板", "标注核实队列": "标注核实"}
    act = hit.get(name, menu[0])
    top = topbar(menu, act, RIGHT_USER if name not in ("登录界面", "注册界面") else RIGHT_GUEST)
    sd = side(menu, act) if admin else ""
    return f"""<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">
<title>{no}）{name}</title><style>{CSS}</style></head><body>
<div class="sheet">
  <div class="head"><div class="no">{no}）{name}</div>
    <div class="tag">功能界面设计草图 · 布局与元素示意</div></div>
  <div class="app">{top}
    <div class="main">{sd}<div class="content">{body}</div></div>
    <div class="foot"><span>灰度线框 · 仅示意布局与元素</span><span>非系统截图</span></div>
  </div>
</div></body></html>"""


# ---------------------------------------------------------------- 10 个界面
def p01_login():
    left = (f'<div class="col gap16" style="width:660px">'
            f'{blk(660, 430, "品牌插画 / 引导图占位")}'
            f'{bar(430, 16)}{bar(300, 12, True)}{bar(220, 12, True)}</div>')
    right = (f'<div class="panel" style="width:430px;height:560px;padding:26px 30px" >'
             f'<div class="tabs"><span class="tab on">密码登录</span><span class="tab">验证码登录</span></div>'
             f'<div class="col gap20" style="margin-top:26px">'
             f'{field("邮箱", "请输入邮箱")}{field("密码", "请输入密码")}'
             f'<div class="row" style="justify-content:space-between"><span class="link">忘记密码</span>'
             f'<span class="st">验证码登录切换</span></div>'
             f'{btn("登录", "primary", 370)}'
             f'<div class="hr"></div>'
             f'<div class="row" style="justify-content:space-between"><span class="st">还没有账号？</span>'
             f'<span class="link">去注册</span></div>'
             f'</div></div>')
    body = (f'<div class="row gap20 center" style="height:100%;gap:56px">{left}{right}</div>')
    return body


def p02_register():
    card = (f'<div class="panel" style="width:520px;height:600px;padding:28px 34px;margin:0 auto">'
            f'<div class="col gap8">{title("注册账号")}<div class="hr" style="margin-top:12px"></div></div>'
            f'<div class="col gap20" style="margin-top:26px">'
            f'{field("邮箱", "请输入邮箱")}{field("密码", "请设置密码")}{field("确认密码", "请再次输入密码")}'
            f'<div class="row gap8"><div class="cbx"></div><span class="st">我已阅读并同意用户协议与隐私政策</span></div>'
            f'{btn("注册", "primary", 450)}'
            f'<div class="hr"></div>'
            f'<div class="row" style="justify-content:center"><span class="st">已有账号？</span>'
            f'<span class="link" style="margin-left:8px">返回登录</span></div>'
            f'</div></div>')
    return f'<div style="padding-top:22px">{card}</div>'


def p03_home():
    hero = (f'<div class="panel" style="height:196px;padding:24px 28px" >'
            f'<div class="col gap16">'
            f'<div class="row gap12"><div class="inp grow" style="height:50px"><span class="ph">搜索岗位 / 公司 / 关键词</span></div>'
            f'{btn("搜索", "primary", 120)}</div>'
            f'<div class="row gap12">{btn("智能匹配", "", 150)}{btn("上传简历", "", 150)}'
            f'<span class="st" style="margin-left:8px">快捷入口</span></div></div></div>')
    cards = "".join(
        f'<div class="card" style="width:306px;height:182px;padding:14px">'
        f'<div class="row gap12">{blk(52, 52)}{ "<div class=\"col gap8\">" + bar(150, 13) + bar(110, 10, True) + "</div>" }</div>'
        f'<div class="col gap8" style="margin-top:14px">{bar(250, 11)}{bar(190, 10, True)}</div>'
        f'<div class="row gap8" style="margin-top:14px">{chip("地点")}{chip("薪资")}{chip("来源")}</div>'
        f'</div>' for _ in range(4))
    return (f'<div class="col gap16">{hero}'
            f'<div class="row" style="justify-content:space-between">{title("近期好机会", "岗位卡片列表")}'
            f'<span class="link">查看更多</span></div>'
            f'<div class="row gap16">{cards}</div></div>')


def p04_joblist():
    search = (f'<div class="row gap12"><div class="inp grow"><span class="ph">搜索岗位 / 公司 / 关键词</span></div>'
              f'{btn("搜索", "primary", 110)}</div>')
    def frow(label, chips):
        return (f'<div class="row gap12" style="height:40px">'
                f'<span class="lbl" style="width:74px;flex-shrink:0">{label}</span>'
                f'<div class="row gap8 grow">{"".join(chip(c, i == 0) for i, c in enumerate(chips))}</div></div>')
    filters = (f'<div class="panel" style="padding:14px 18px">'
               f'<div class="col gap8">'
               f'{frow("省", ["全部地区", "省级行政区", "省级行政区", "省级行政区"])}'
               f'{frow("市", ["全部城市", "地级市", "地级市", "地级市"])}'
               f'{frow("区", ["全部区县", "区县", "区县", "区县"])}'
               f'<div class="hr"></div>'
               f'{frow("发布时间", ["不限", "最近30天", "最近14天", "最近7天"])}'
               f'</div></div>')
    cards = "".join(
        f'<div class="card" style="height:98px;padding:14px 18px;margin-top:12px">'
        f'<div class="row gap16">{blk(48, 48)}'
        f'<div class="col gap8 grow">{bar(240, 13)}{bar(170, 10, True)}'
        f'<div class="row gap8">{chip("地点")}{chip("薪资")}{chip("经验")}</div></div>'
        f'<div class="col gap8" style="align-items:flex-end">{chip("可信度")}{btn("查看详情", "sm")}</div>'
        f'</div></div>' for _ in range(3))
    pager = (f'<div class="row gap8 center" style="margin-top:14px">'
             f'{btn("上一页", "sm")}{chip("1", True)}{chip("2")}{chip("3")}{chip("…")}{btn("下一页", "sm")}'
             f'<span class="st" style="margin-left:12px">分页 · 共 N 条</span></div>')
    return f'<div class="col gap12">{search}{filters}{cards}{pager}</div>'


def p05_detail():
    bg = (f'<div class="row gap16" style="opacity:.55">'
          f'{blk(300, 560, "岗位列表（遮罩下）")}<div class="col gap16 grow">'
          f'{blk(1000, 110)}{blk(1000, 110)}{blk(1000, 110)}{blk(1000, 110)}</div></div>')
    modal = (f'<div class="modal" style="width:940px;height:618px;left:190px;top:34px;padding:20px 24px" >'
             f'<div class="row" style="justify-content:space-between">'
             f'{title("岗位详情", "居中弹窗 · 遮罩")}<span class="tt">×</span></div>'
             f'<div class="hr" style="margin:14px 0"></div>'
             f'<div class="row gap16">{blk(66, 66)}'
             f'<div class="col gap8 grow">{bar(300, 15)}{bar(210, 11, True)}{bar(260, 11, True)}</div>'
             f'<div class="col gap8">{chip("薪资")}{btn("去官网投递", "primary", 150)}</div></div>'
             f'<div class="row gap16" style="margin-top:18px">'
             f'<div class="col gap12" style="width:440px">'
             f'<div class="tt" style="font-size:14px">先检查这个链接</div>'
             f'<div class="panel" style="height:74px;padding:12px">{bar(380, 11)}{bar(260, 10, True)}</div>'
             f'<div class="tt" style="font-size:14px">企业主体核验</div>'
             f'<div class="panel" style="height:74px;padding:12px">{bar(360, 11)}{chip("核验状态")}</div>'
             f'</div>'
             f'<div class="col gap12 grow">'
             f'<div class="tt" style="font-size:14px">岗位可信度（L1–L5）</div>'
             f'<div class="panel grow" style="padding:12px"><div class="col gap12">'
             f'{"".join("<div class=\"row gap8\">" + chip("信号") + bar(200, 10, True) + "</div>" for _ in range(5))}'
             f'</div></div></div></div>'
             f'<div class="hr" style="margin:16px 0 10px"></div>'
             f'<div class="row" style="justify-content:space-between">'
             f'<span class="link">标注这个岗位已下架（底部标注入口）</span>'
             f'<span class="st">来源平台 / 发布时间</span></div>'
             f'</div>')
    return f'<div class="rel" style="height:100%">{bg}<div class="overlay"></div>{modal}</div>'


def p06_resume():
    up = (f'<div class="panel" style="height:186px;padding:18px 22px">'
          f'<div class="col gap12 center" style="height:100%">'
          f'{blk(56, 56, "上传")}'
          f'<div class="tt">拖拽或点击上传简历</div>'
          f'<div class="st">支持 PDF / DOCX · 上传区（虚线占位）</div>'
          f'{btn("选择文件", "", 140)}</div></div>')
    prog = (f'<div class="panel" style="height:74px;padding:14px 18px;margin-top:14px">'
            f'<div class="col gap8"><div class="row" style="justify-content:space-between">'
            f'<span class="lbl">解析进度</span><span class="st">解析中 / 解析完成</span></div>'
            f'<div style="height:14px;background:#ececec;border:1px solid #cfcfcf">'
            f'<div style="width:62%;height:100%;background:#bfbfbf"></div></div></div></div>')
    def rcard(t, lines):
        return (f'<div class="card" style="width:632px;height:152px;padding:14px 18px">'
                f'<div class="row" style="justify-content:space-between;margin-bottom:12px">'
                f'<span class="tt" style="font-size:14px">{t}</span>{chip("结构化结果")}</div>'
                f'<div class="col gap8">{"".join(bar(w, 10, i % 2 == 1) for i, w in enumerate(lines))}</div></div>')
    grid = (f'<div class="row gap16" style="margin-top:16px;flex-wrap:wrap;align-content:flex-start">'
            f'<div class="col gap16">{rcard("基本信息", [420, 330, 260])}{rcard("教育经历", [400, 300, 340])}</div>'
            f'<div class="col gap16">{rcard("技能标签", [380, 290, 310])}{rcard("工作 / 项目经历", [410, 330, 280])}</div>'
            f'</div>')
    return f'<div class="col" style="height:100%">{up}{prog}{grid}</div>'


def p07_match():
    top = (f'<div class="panel" style="height:70px;padding:14px 18px">'
           f'<div class="row gap12"><span class="lbl">简历选择</span>'
           f'<div class="inp" style="width:340px"><span class="ph">选择一份已解析简历</span></div>'
           f'{btn("开始匹配", "primary", 140)}{btn("匹配说明", "sm")}</div></div>')
    cards = "".join(
        f'<div class="card" style="height:158px;padding:16px 20px;margin-top:14px">'
        f'<div class="row gap16">'
        f'<div class="col gap8 center" style="width:110px">{blk(80, 80, "匹配分")}'
        f'<span class="st">综合得分</span></div>'
        f'<div class="col gap8 grow">{bar(300, 14)}{bar(200, 10, True)}'
        f'<div class="row gap8">{chip("命中理由", True)}{bar(230, 10, True)}</div>'
        f'<div class="row gap8">{chip("技能命中")}{chip("城市匹配")}{chip("经验匹配")}</div></div>'
        f'<div class="col gap8" style="justify-content:center">{btn("收藏", "sm", 96)}{btn("忽略", "sm", 96)}'
        f'{btn("查看详情", "sm", 96)}</div></div></div>' for _ in range(3))
    return f'<div class="col">{top}{cards}</div>'


def p08_question():
    filt = (f'<div class="panel" style="height:56px;padding:12px 16px">'
            f'<div class="row gap8"><span class="lbl" style="margin-right:6px">筛选</span>'
            f'{chip("全部分类")}{chip("难度")}{chip("只做选择题", True)}{chip("已掌握")}'
            f'<span class="st" style="margin-left:auto">共 N 道 · 题目列表</span></div></div>')
    opts = "".join(
        f'<div class="row gap12" style="height:48px">'
        f'<div class="optkey{" on" if k == "B" else ""}">{k}</div>'
        f'<div class="inp grow" style="height:40px"><span class="ph">选项内容占位</span></div>'
        f'<span class="st" style="width:74px">{"√ 正确" if k == "B" else ("× 错误" if k == "C" else "")}</span>'
        f'</div>' for k in "ABCD")
    quiz = (f'<div class="card" style="height:400px;padding:18px 22px;margin-top:14px">'
            f'<div class="row" style="justify-content:space-between">{title("题目卡 · 题干")}{chip("选择题", True)}</div>'
            f'<div class="col gap8" style="margin:14px 0 16px">{bar(760, 13)}{bar(560, 11, True)}</div>'
            f'<div class="col gap8">{opts}</div>'
            f'<div class="row gap12" style="margin-top:14px">{btn("提交答案", "primary", 150)}'
            f'<span class="st">提交后显示对错标记</span></div></div>')
    ans = (f'<div class="row gap16" style="margin-top:14px">'
           f'<div class="card grow" style="height:116px;padding:14px 18px">'
           f'<span class="tt" style="font-size:14px">参考答案</span>'
           f'<div class="col gap8" style="margin-top:10px">{bar(380, 11)}{bar(280, 10, True)}</div></div>'
           f'<div class="card grow" style="height:116px;padding:14px 18px">'
           f'<span class="tt" style="font-size:14px">解析区</span>'
           f'<div class="col gap8" style="margin-top:10px">{bar(400, 11)}{bar(330, 10, True)}{bar(220, 10, True)}</div></div>'
           f'</div>')
    return f'<div class="col">{filt}{quiz}{ans}</div>'


def p09_dashboard():
    stats = "".join(
        f'<div class="card" style="width:266px;height:104px;padding:14px 16px">'
        f'<div class="st">{t}</div><div style="margin-top:12px">{bar(120, 24)}</div>'
        f'<div class="row" style="justify-content:space-between;margin-top:8px">'
        f'<span class="st">较上期</span>{bar(60, 9, True)}</div></div>'
        for t in ["今日采集", "本周累计", "采集成功率", "岗位来源数"])
    trend = (f'<div class="card" style="width:776px;height:312px;padding:16px 18px">'
             f'<div class="row" style="justify-content:space-between">'
             f'{title("投递趋势", "趋势图占位")}'
             f'<div class="row gap8">{chip("7天", True)}{chip("14天")}{chip("30天")}</div></div>'
             f'<div class="col gap8" style="margin-top:14px">{blk(736, 208, "折线 / 柱状趋势图占位")}'
             f'<div class="row gap12">{chip("新增投递")}{chip("状态变化")}{chip("进面试")}{chip("被拒")}</div>'
             f'</div></div>')
    dist = (f'<div class="card" style="width:310px;height:312px;padding:16px 18px">'
            f'{title("岗位来源分布")}'
            f'<div class="col gap12" style="margin-top:14px">{blk(270, 156, "饼图 / 分布图占位")}'
            f'{bar(230, 10)}{bar(190, 10, True)}{bar(210, 10, True)}{bar(160, 10, True)}</div></div>')
    return (f'<div class="col gap16">{title("数据看板", "顶部指标卡 + 趋势 + 来源分布")}'
            f'<div class="row gap16">{stats}</div>'
            f'<div class="row gap16">{trend}{dist}</div></div>')


def p10_queue():
    head = (f'<div class="row gap12" style="height:52px;align-items:center">'
            f'{title("标注核实队列")}'
            f'<span class="badge">待核实 N</span>'
            f'<span class="st" style="margin-left:auto">顶部待核实角标 · 筛选条</span>'
            f'{chip("全部状态")}{chip("全部平台")}{btn("刷新", "sm")}</div>')
    rows = "".join(
        f'<div class="card" style="height:92px;padding:12px 14px;margin-top:10px">'
        f'<div class="row" style="justify-content:space-between">{bar(190, 12)}{chip("待核实")}</div>'
        f'<div class="row gap8" style="margin-top:10px">{chip("来源")}{chip("被标注次数")}'
        f'<span class="badge">3</span></div></div>' for _ in range(4))
    left = (f'<div style="width:430px;flex-shrink:0">'
            f'<div class="row" style="justify-content:space-between"><span class="tt" style="font-size:14px">待核实列表</span>'
            f'<span class="st">按标注次数排序</span></div>{rows}</div>')
    right = (f'<div class="card grow" style="height:430px;padding:18px 20px;margin-left:18px">'
             f'<div class="row" style="justify-content:space-between">'
             f'{title("标注详情", "岗位与用户信息")}{chip("待核实", True)}</div>'
             f'<div class="hr" style="margin:14px 0"></div>'
             f'<div class="col gap12">{bar(430, 14)}{bar(320, 11, True)}{bar(380, 11, True)}'
             f'{blk(560, 84, "标注原因 / 链接检查占位")}'
             f'<div class="row gap8">{chip("来源平台")}{chip("岗位状态")}{chip("标注人")}</div></div>'
             f'<div class="hr" style="margin:18px 0"></div>'
             f'<div class="row gap12">{btn("确认下架", "primary", 140)}{btn("驳回", "", 110)}'
             f'{btn("忽略重复", "", 120)}</div>'
             f'<div class="st" style="margin-top:12px">确认下架 / 驳回均需二次确认弹窗</div>'
             f'</div>')
    return f'<div class="col">{head}<div class="row" style="margin-top:8px">{left}{right}</div></div>'


# ---------------------------------------------------------------- 界面元数据（编号 / 名称 / 文件 / 元素 / 断言）
PAGES = [
    dict(no=1, name="登录界面", file="01-登录.png", builder=p01_login, admin=False,
         views=["frontEnd/src/views/login/Login.vue", "frontEnd/src/views/login/ForgotPassword.vue"],
         primary="frontEnd/src/views/login/Login.vue",
         elements="顶栏 LOGO + 菜单 + 登录/注册按钮、品牌插画占位块、密码登录/验证码登录切换、邮箱与密码输入框、忘记密码入口、登录主按钮、注册入口",
         must=["LOGO", "验证码登录", "邮箱", "密码", "忘记密码", "登录", "去注册"]),
    dict(no=2, name="注册界面", file="02-注册.png", builder=p02_register, admin=False,
         views=["frontEnd/src/views/login/Login.vue"],
         primary="frontEnd/src/views/login/Login.vue",
         elements="顶栏 LOGO + 菜单 + 登录/注册按钮、邮箱/密码/确认密码三个输入框、用户协议勾选、注册主按钮、返回登录入口",
         must=["邮箱", "密码", "确认密码", "协议", "注册", "返回登录"]),
    dict(no=3, name="首页", file="03-首页.png", builder=p03_home, admin=False,
         views=["frontEnd/src/views/seeker/Home.vue"],
         primary="frontEnd/src/views/seeker/Home.vue",
         elements="顶栏 LOGO + 菜单 + 用户区、岗位搜索框与搜索按钮、智能匹配与上传简历两个快捷入口、近期好机会卡片列表、卡片内地点/薪资/来源标签",
         must=["搜索", "智能匹配", "上传简历", "近期好机会", "查看更多"]),
    dict(no=4, name="岗位列表", file="04-岗位列表.png", builder=p04_joblist, admin=False,
         views=["frontEnd/src/views/seeker/JobList.vue"],
         primary="frontEnd/src/views/seeker/JobList.vue",
         elements="搜索条、省/市/区三级筛选条（各一行标签）、发布时间筛选（不限/最近30天/最近14天/最近7天）、岗位卡片列表（可信度标签 + 查看详情）、分页",
         must=["省", "市", "区", "发布时间", "最近30天", "最近14天", "最近7天", "可信度", "分页"]),
    dict(no=5, name="岗位详情弹窗", file="05-岗位详情弹窗.png", builder=p05_detail, admin=False,
         views=["frontEnd/src/views/seeker/JobList.vue"],
         primary="frontEnd/src/views/seeker/JobList.vue",
         elements="遮罩 + 居中弹窗、岗位头信息、去官网投递按钮、先检查这个链接、企业主体核验、岗位可信度 L1–L5 信号清单、底部「标注这个岗位已下架」入口",
         must=["遮罩", "去官网投递", "先检查这个链接", "企业主体核验", "岗位可信度", "L1–L5", "标注这个岗位已下架"]),
    dict(no=6, name="简历上传与解析", file="06-简历上传与解析.png", builder=p06_resume, admin=False,
         views=["frontEnd/src/views/seeker/ResumeUpload.vue"],
         primary="frontEnd/src/views/seeker/ResumeUpload.vue",
         elements="拖拽/点击上传区与选择文件按钮、解析进度条与解析状态、结构化结果四块：基本信息 / 教育经历 / 技能标签 / 工作与项目经历",
         must=["上传简历", "选择文件", "解析进度", "基本信息", "教育经历", "技能标签", "项目经历"]),
    dict(no=7, name="智能匹配推荐", file="07-智能匹配推荐.png", builder=p07_match, admin=False,
         views=["frontEnd/src/views/seeker/MatchRecommend.vue", "frontEnd/src/views/seeker/MatchDetail.vue"],
         primary="frontEnd/src/views/seeker/MatchRecommend.vue",
         elements="简历选择下拉 + 开始匹配按钮、推荐岗位卡片列表、每张卡的匹配分、命中理由、技能/城市/经验命中标签、收藏/忽略/查看详情",
         must=["简历选择", "开始匹配", "匹配分", "命中理由", "收藏", "忽略"]),
    dict(no=8, name="面试题库", file="08-面试题库.png", builder=p08_question, admin=False,
         views=["frontEnd/src/views/seeker/QuestionBank.vue"],
         primary="frontEnd/src/views/seeker/QuestionBank.vue",
         elements="分类/难度/只做选择题筛选条、题目卡与题干、A/B/C/D 四个选项、提交答案按钮与提交后对错标记、参考答案与解析区",
         must=["只做选择题", "提交答案", "参考答案", "解析区", "A", "B", "C", "D"]),
    dict(no=9, name="数据看板", file="09-数据看板.png", builder=p09_dashboard, admin=True,
         views=["frontEnd/src/views/admin/Dashboard.vue"],
         primary="frontEnd/src/views/admin/Dashboard.vue",
         elements="管理端侧边栏 + 顶栏、顶部 4 个指标卡（今日采集/本周累计/采集成功率/岗位来源数）、投递趋势图占位与 7/14/30 天窗口、岗位来源分布占位与图例",
         must=["数据看板", "今日采集", "本周累计", "投递趋势", "岗位来源分布", "30天"]),
    dict(no=10, name="标注核实队列", file="10-标注核实.png", builder=p10_queue, admin=True,
         views=["frontEnd/src/views/admin/OfflineReportQueue.vue"],
         primary="frontEnd/src/views/admin/OfflineReportQueue.vue",
         elements="顶部「待核实 N」角标与筛选条、左侧待核实列表（来源/被标注次数/待核实状态）、右侧标注详情、确认下架 / 驳回 / 忽略重复按钮与二次确认提示",
         must=["待核实 N", "待核实列表", "确认下架", "驳回", "忽略重复", "二次确认"]),
]

# 交付文本禁用的两个词；写成拼接是为了让本脚本源码自身也不出现这两个词。
BANNED_WORDS = ["论" + "文", "课" + "题"]


# ---------------------------------------------------------------- 生成 HTML
def build_html():
    HTML_DIR.mkdir(parents=True, exist_ok=True)
    out = {}
    for p in PAGES:
        html = page_html(p["no"], p["name"], p["builder"](), p["admin"])
        path = HTML_DIR / f'{p["no"]:02d}.html'
        path.write_text(html, encoding="utf-8")
        out[p["no"]] = path
    return out


def find_chrome():
    for c in CHROME_CANDIDATES:
        if os.path.isfile(c):
            return c
    raise RuntimeError("未找到 Chromium/Chrome/Edge 可执行文件")


class QuietHandler(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *args):
        pass


def serve_html():
    handler = functools.partial(QuietHandler, directory=str(HTML_DIR))
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler)
    t = threading.Thread(target=srv.serve_forever, daemon=True)
    t.start()
    return srv, srv.server_address[1]


def capture_one(chrome, no, port):
    PNG_DIR.mkdir(parents=True, exist_ok=True)
    profile = PROFILE_DIR / f"p{no:02d}"
    profile.mkdir(parents=True, exist_ok=True)
    out = PNG_DIR / f"{no:02d}.png"
    if out.exists():
        out.unlink()
    url = f"http://127.0.0.1:{port}/{no:02d}.html"
    cmd = [
        chrome, "--headless=new", "--disable-gpu", "--disable-extensions",
        "--no-first-run", "--no-default-browser-check", "--disable-background-networking",
        "--hide-scrollbars", f"--force-device-scale-factor={DPR}",
        f"--window-size={VW},{VH}", f"--user-data-dir={profile}",
        "--virtual-time-budget=1200", f"--screenshot={out}", url,
    ]
    r = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=90)
    if not out.exists():
        raise RuntimeError(f"第 {no} 张截图失败：{r.stderr.decode('utf-8', 'ignore')[-500:]}")
    return out


def capture_all(only=None):
    chrome = find_chrome()
    print(f"Chromium: {chrome}")
    srv, port = serve_html()
    print(f"临时 HTTP 服务: 127.0.0.1:{port}（仅服务 .bak-t196/html，进程内，退出即关）")
    try:
        for p in PAGES:
            if only and p["no"] != only:
                continue
            src = capture_one(chrome, p["no"], port)
            print(f"  截图 {p['no']:02d} → {src.name}  {src.stat().st_size // 1024} KB")
    finally:
        srv.shutdown()
        srv.server_close()


# ---------------------------------------------------------------- 交付：PNG + 说明 md
def copy_deliverables(only=None):
    DELIVER.mkdir(parents=True, exist_ok=True)
    for p in PAGES:
        if only and p["no"] != only:
            continue
        src = PNG_DIR / f'{p["no"]:02d}.png'
        dst = DELIVER / p["file"]
        shutil.copy2(src, dst)


def build_doc():
    lines = [
        "# T196 功能界面设计草图说明",
        "",
        "10 张图均为 HTML + CSS 绘制的灰度线框草图，用来表达布局与界面元素，不是系统截图，",
        "也未填入真实业务数据。10 张共用同一份样式（浅灰底 #f5f5f5、深灰占位块 #dcdcdc、",
        "白底细边框、顶栏 LOGO + 菜单、蓝灰主按钮），图上编号与本表编号一致。",
        f"生成脚本：`tools/wireframes/make_wireframes.py`，临时文件在 `.bak-t196/`。",
        "",
        "| 编号 | 界面名称 | 图片文件 | 界面包含的元素 | 对应前端页面文件 |",
        "| --- | --- | --- | --- | --- |",
    ]
    for p in PAGES:
        vs = "<br>".join(f"`{v}`" for v in p["views"])
        lines.append(
            f'| {p["no"]}） | {p["name"]} | `{p["file"]}` | {p["elements"]} | {vs} |'
        )
    lines += [
        "",
        "## 备注",
        "",
        "- 登录与注册是同一份 `Login.vue` 的两种模式（模式切换），忘记密码入口指向 `ForgotPassword.vue`。",
        "- 岗位详情目前没有独立整页：整页实现已移除，弹窗在 `JobList.vue` 内，所以第 4、5 张都指到同一个文件。",
        "- 智能匹配的岗位详情另有 `MatchDetail.vue`，推荐列表本体在 `MatchRecommend.vue`。",
        "- 管理端第 9、10 张带侧边栏，与求职端共用同一套顶栏与灰度占位样式。",
        "",
    ]
    DOC.write_text("\n".join(lines), encoding="utf-8")


def make_preview_html():
    """10 张图的自包含总览页：缩略图内嵌 base64，一次看完整套（临时文件，不交付）。

    内嵌而不是相对路径引用，是为了避开本地预览里 file:// 的中文路径 / 跨域限制。
    """
    import base64
    from io import BytesIO

    cards = []
    for p in PAGES:
        f = PNG_DIR / f'{p["no"]:02d}.png'
        if not f.exists():
            continue
        with Image.open(f) as im:
            thumb = im.convert("RGB")
            thumb.thumbnail((720, 450))
            buf = BytesIO()
            thumb.save(buf, "JPEG", quality=82)
        b64 = base64.b64encode(buf.getvalue()).decode("ascii")
        cards.append(
            f'<figure><figcaption>{p["no"]}）{p["name"]} <span>{p["file"]}</span></figcaption>'
            f'<img src="data:image/jpeg;base64,{b64}" alt="{p["no"]}）{p["name"]}"></figure>'
        )
    html = (
        "<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'>"
        "<title>T196 界面草图总览</title><style>"
        "body{margin:0;padding:28px 32px;background:#ffffff;color:#333333;"
        "font-family:'Microsoft YaHei',sans-serif}"
        "h1{font-size:22px;margin:0 0 6px}p.sub{font-size:13px;color:#777;margin:0 0 22px}"
        ".grid{display:grid;grid-template-columns:repeat(2,1fr);gap:22px}"
        "figure{margin:0;border:1px solid #d5d5d5;background:#fafafa;padding:10px}"
        "figcaption{font-size:15px;font-weight:700;margin-bottom:8px}"
        "figcaption span{font-size:12px;font-weight:400;color:#888;margin-left:8px}"
        "img{width:100%;height:auto;display:block;border:1px solid #e0e0e0;background:#fff}"
        "</style></head><body>"
        "<h1>T196 功能界面设计草图（10 张）</h1>"
        "<p class='sub'>灰度线框 · HTML+CSS 绘制 · 非系统截图 · 每张 2880×1800；单张原图见交付目录</p>"
        "<div class='grid'>" + "".join(cards) + "</div></body></html>"
    )
    out = TMP / "preview.html"
    out.write_text(html, encoding="utf-8")
    return out


def make_contact():
    """10 张缩略拼版，供人工一次看完整套风格（临时文件，不交付）。"""
    thumbs = []
    for p in PAGES:
        f = PNG_DIR / f'{p["no"]:02d}.png'
        if not f.exists():
            return None
        im = Image.open(f).convert("RGB")
        im.thumbnail((460, 288))
        thumbs.append((p["no"], im))
    cw, ch = 460, 288
    sheet = Image.new("RGB", (cw * 5 + 24 * 6, (ch + 30) * 2 + 24), "#ffffff")
    d = ImageDraw.Draw(sheet)
    for i, (no, im) in enumerate(thumbs):
        x = 24 + (i % 5) * (cw + 24)
        y = 24 + (i // 5) * (ch + 30)
        sheet.paste(im, (x, y + 22))
        d.text((x, y + 4), f"{no:02d}", fill="#333333")
        d.rectangle([x, y + 22, x + cw - 1, y + 22 + ch - 1], outline="#bbbbbb")
    out = TMP / "contact.png"
    sheet.save(out)
    return out


def make_overview_png():
    """一张可独立打开/打印的 PNG 总览：2 列 × 5 行，每格带编号、界面名、对应视图文件。

    与 preview.html 的区别：这是纯 PNG 文件，不依赖浏览器；缩略图放大到 1080×675，
    编号与名称用系统中文字体绘制，同样只放临时目录，不进交付目录。
    """
    from PIL import ImageFont

    def font(size):
        try:
            return ImageFont.truetype(r"C:\Windows\Fonts\msyh.ttc", size)
        except OSError:
            return ImageFont.load_default()

    f_title, f_sub, f_cap = font(34), font(20), font(24)
    cw, ch, gap, pad, cap_h, head_h = 1080, 675, 28, 40, 46, 112
    cols, rows = 2, 5
    W = pad * 2 + cw * cols + gap * (cols - 1)
    H = head_h + pad + (ch + cap_h) * rows + gap * (rows - 1) + pad
    sheet = Image.new("RGB", (W, H), "#ffffff")
    d = ImageDraw.Draw(sheet)
    d.text((pad, 32), "T196 功能界面设计草图（10 张）", font=f_title, fill="#333333")
    d.text((pad, 78), "灰度线框 · HTML+CSS 绘制 · 非系统截图 · 单张原图 2880×1800",
           font=f_sub, fill="#777777")
    for i, p in enumerate(PAGES):
        f = PNG_DIR / f'{p["no"]:02d}.png'
        if not f.exists():
            return None
        im = Image.open(f).convert("RGB")
        im.thumbnail((cw, ch))
        x = pad + (i % cols) * (cw + gap)
        y = head_h + pad + (i // cols) * (ch + cap_h + gap)
        d.text((x, y), f'{p["no"]}）{p["name"]}   ·   {p["primary"]}',
               font=f_cap, fill="#333333")
        ty = y + cap_h
        sheet.paste(im, (x + (cw - im.width) // 2, ty))
        d.rectangle([x, ty, x + cw - 1, ty + ch - 1], outline="#cfcfcf")
    d.rectangle([0, 0, W - 1, H - 1], outline="#dddddd")
    out = TMP / "overview.png"
    sheet.save(out, optimize=True)
    return out


# ---------------------------------------------------------------- 自检
def verify():
    report = {"size_ok": [], "not_blank": [], "tokens_ok": [], "views_ok": [],
              "banned_ok": [], "details": []}
    all_text = DOC.read_text(encoding="utf-8") if DOC.exists() else ""
    for p in PAGES:
        png = DELIVER / p["file"]
        html = (HTML_DIR / f'{p["no"]:02d}.html').read_text(encoding="utf-8")
        all_text += html
        item = {"no": p["no"], "file": p["file"]}
        if not png.exists():
            item["error"] = "图片缺失"
            report["details"].append(item)
            continue
        with Image.open(png) as im:
            w, h = im.size
            small = im.convert("RGB").resize((200, 125))
            px = list(small.getdata())
            nonwhite = sum(1 for r, g, b in px if min(r, g, b) < 245) / len(px)
        item["px"] = [w, h]
        item["kb"] = round(png.stat().st_size / 1024, 1)
        item["nonwhite"] = round(nonwhite, 3)
        report["size_ok"].append(bool(w >= 1200 and h >= 800))
        report["not_blank"].append(bool(nonwhite > 0.03 and png.stat().st_size > 15000))
        missing = [t for t in p["must"] if t not in html]
        item["missing_tokens"] = missing
        report["tokens_ok"].append(not missing)
        view_path = ROOT / p["primary"].replace("/", os.sep)
        item["view_exists"] = view_path.is_file()
        report["views_ok"].append(item["view_exists"])
        report["details"].append(item)
    banned = [w for w in BANNED_WORDS if w in all_text]
    report["banned"] = banned
    report["banned_ok"] = not banned
    report["pass"] = (all(report["size_ok"]) and all(report["not_blank"])
                      and all(report["tokens_ok"]) and all(report["views_ok"])
                      and report["banned_ok"] and len(report["details"]) == 10)
    (TMP / "verify.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    for d in report["details"]:
        print(f'  {d["no"]:02d}  {str(d.get("px", "-")):>14}  {d.get("kb", 0):>7} KB  '
              f'非白 {d.get("nonwhite", 0):.3f}  视图文件 {d.get("view_exists")}  '
              f'缺元素 {d.get("missing_tokens", [])}')
    print(f'  尺寸≥1200×800: {sum(report["size_ok"])}/10 | 非全白: {sum(report["not_blank"])}/10 | '
          f'关键元素: {sum(report["tokens_ok"])}/10 | 视图文件: {sum(report["views_ok"])}/10 | '
          f'禁用词: {report["banned"]}')
    print("  自检结论:", "PASS" if report["pass"] else "FAIL")
    return report


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", type=int, help="只生成第 N 张（先验证截图链路）")
    ap.add_argument("--verify", action="store_true", help="只重跑自检")
    args = ap.parse_args()
    TMP.mkdir(parents=True, exist_ok=True)
    if args.verify:
        verify()
        return
    print("生成 HTML 线框 …")
    build_html()
    print("无头 Chromium 截图 …")
    capture_all(args.only)
    print("复制交付 …")
    copy_deliverables(args.only)
    if not args.only:
        build_doc()
        print("说明 md:", DOC)
        c = make_contact()
        print("缩略拼版:", c)
        ov = make_overview_png()
        print("PNG 总览:", ov)
        pv = make_preview_html()
        print("总览页:", pv)
        print("自检 …")
        verify()
    else:
        print("单张试跑完成（未生成说明 md / 未跑全量自检）")


if __name__ == "__main__":
    main()
