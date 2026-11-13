# -*- coding: utf-8 -*-
"""T198 图 1：求职者用例图（sys_user.role = 0）。

按工单「图 1：求职者用例图」清单绘制，并按验收①做过两处**实事求是**的修正：
  1. 工单写「登录 include 邮箱验证码校验」——实测登录只有邮箱 + 密码
     （frontEnd/src/views/login/Login.vue:175 → POST /api/user/login），
     邮箱验证码通道只属于找回密码（POST /api/user/reset/code、/verify-code，
     frontEnd/src/views/login/ForgotPassword.vue）。因此这条 include 改挂到「找回密码」。
  2. 其余用例逐条对照接口/页面，全部有代码依据，见
     E:\\ds\\交付\\T198-用例图说明.md 的对照表；没有依据的一个都不补。

关系方向（验收②）：include 箭头指向被包含用例；extend 箭头指向基用例。
方向由 fig_t198_usecase_common.py 统一编码，本文件只声明清单。

运行（D:\\python\\python.exe 带 matplotlib 3.10）：
  D:/python/python.exe fig_t198_usecase_seeker.py
  D:/python/python.exe fig_t198_usecase_seeker.py --out E:/ds/.bak-t198/draft-seeker.png
  D:/python/python.exe fig_t198_usecase_seeker.py --list
"""
from __future__ import annotations

import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fig_t198_usecase_common import render  # noqa: E402

DEFAULT_OUT = r"E:\ds\交付\T198-用例图-求职者.png"

# 每个 band = 一个参与者直接关联的基用例 + 它的卫星用例。
# sats   : (用例名, include|extend)，放在第 2 列，自上而下
# nested : (用例名, 父用例名, include)，放在第 3 列，与父用例同一行
BANDS = [
    {"base": "注册 / 登录", "sats": [], "nested": []},
    {"base": "找回密码",
     "sats": [("邮箱验证码校验", "include")], "nested": []},
    {"base": "上传简历",
     "sats": [("AI 结构化解析", "include")],
     "nested": [("结构门校验", "AI 结构化解析", "include")]},
    {"base": "查看解析结果 / 编辑简历", "sats": [], "nested": []},
    {"base": "搜索岗位",
     "sats": [("省 / 市 / 区三级筛选", "extend"),
              ("最近 7/14/30 天筛选", "extend")], "nested": []},
    {"base": "查看岗位详情",
     "sats": [("查看企业主体核验", "include"),
              ("链接安全检查", "include")], "nested": []},
    {"base": "智能匹配推荐",
     "sats": [("五维打分排序", "include")], "nested": []},
    {"base": "投递岗位",
     "sats": [("生成投递记录", "include")], "nested": []},
    {"base": "标注「岗位已下架」",
     "sats": [("填写下架原因", "extend")], "nested": []},
    {"base": "面试题库自测",
     "sats": [("查看答案解析", "extend")], "nested": []},
    {"base": "经历素材管理", "sats": [], "nested": []},
    {"base": "查看站内通知",
     "sats": [("标记已读", "include")], "nested": []},
]


def main():
    ap = argparse.ArgumentParser(description="T198 求职者用例图")
    ap.add_argument("--out", default=DEFAULT_OUT, help="输出 PNG 路径")
    ap.add_argument("--list", action="store_true", help="只打印用例清单与自检结果")
    args = ap.parse_args()

    if args.list:
        nodes, rels, problems = render(BANDS, "求职者", "", "", args.out, list_only=True)
        print(f"用例数 {len(nodes)}，关系数 {len(rels)}")
        for name in nodes:
            print("  " + name)
        print("关系：")
        for src, dst, kind, *_ in rels:
            print(f"  {src} --{kind}--> {dst}")
        print("自检：" + ("通过" if not problems else " / ".join(problems)))
        return

    nodes, rels, problems = render(
        BANDS,
        actor_label="求职者",
        boundary_title="智能招聘系统 · 求职端",
        title="图 1　求职者用例图（sys_user.role = 0）",
        out_path=args.out,
    )
    print(f"已输出：{args.out}")
    print(f"用例 {len(nodes)} 个，include/extend 关系 {len(rels)} 条，自检："
          + ("通过" if not problems else " / ".join(problems)))


if __name__ == "__main__":
    main()
