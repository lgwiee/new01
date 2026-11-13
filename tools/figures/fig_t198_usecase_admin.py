# -*- coding: utf-8 -*-
"""T198 图 2：管理员用例图（sys_user.role = 1）。

按工单「图 2：管理员用例图」清单绘制，并按验收①删掉工单里两个**代码里不存在**的用例：
  * 「岗位管理 include 新增」：管理端没有新增岗位页面；JobManage.vue 只导入
    getJobManageList / deleteJob / updateJobStatus / getJobDetail；
  * 「岗位管理 include 编辑」：JobController 没有 PUT /api/job/{id} 编辑端点，
    只有 PUT /api/job/{id}/status（上下架）与 DELETE /api/job/{id}。
  删掉后保留「上下架岗位」这一条真实 include，并保留 extend「投稿审核」
  （JobManage.vue:412 的 source=user_submit 待审队列 + :338 状态切换）。

另外「登录 include 角色校验」：登录接口 /api/user/login 对两种角色通用、不判角色；
role=1 的校验在 common 的 AdminOnlyAuthFilter（admin-service SecurityConfig.java:33）
对 /api/admin/** 生效。因此基用例写成「登录管理端」，表示进入管理端这一完整过程，
在说明文档里写明校验发生的真实位置，不假装它发生在登录接口内部。

关系方向（验收②）：include 箭头指向被包含用例；extend 箭头指向基用例。

运行（D:\\python\\python.exe 带 matplotlib 3.10）：
  D:/python/python.exe fig_t198_usecase_admin.py
  D:/python/python.exe fig_t198_usecase_admin.py --out E:/ds/.bak-t198/draft-admin.png
  D:/python/python.exe fig_t198_usecase_admin.py --list
"""
from __future__ import annotations

import argparse
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from fig_t198_usecase_common import render  # noqa: E402

DEFAULT_OUT = r"E:\ds\交付\T198-用例图-管理员.png"

BANDS = [
    {"base": "登录管理端",
     "sats": [("管理员角色校验（role=1）", "include")], "nested": []},
    {"base": "岗位管理",
     "sats": [("上下架岗位", "include"),
              ("投稿审核", "extend")], "nested": []},
    {"base": "标注核实",
     "sats": [("确认下架", "include"),
              ("驳回标注", "include")],
     "nested": [("通知标注人", "确认下架", "include")]},
    {"base": "采集控制",
     "sats": [("采集任务管理", "include"),
              ("平台额度管理", "include"),
              ("采集失败额度退回", "extend")], "nested": []},
    {"base": "发布管理", "sats": [], "nested": []},
    {"base": "用户管理", "sats": [], "nested": []},
    {"base": "数据看板", "sats": [], "nested": []},
    {"base": "通知发放",
     "sats": [("全员发放", "include"),
              ("按角色发放", "include"),
              ("指定用户发放", "include"),
              ("撤回公告", "extend")], "nested": []},
]


def main():
    ap = argparse.ArgumentParser(description="T198 管理员用例图")
    ap.add_argument("--out", default=DEFAULT_OUT, help="输出 PNG 路径")
    ap.add_argument("--list", action="store_true", help="只打印用例清单与自检结果")
    args = ap.parse_args()

    if args.list:
        nodes, rels, problems = render(BANDS, "管理员", "", "", args.out, list_only=True)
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
        actor_label="管理员",
        boundary_title="智能招聘系统 · 管理端",
        title="图 2　管理员用例图（sys_user.role = 1）",
        out_path=args.out,
    )
    print(f"已输出：{args.out}")
    print(f"用例 {len(nodes)} 个，include/extend 关系 {len(rels)} 条，自检："
          + ("通过" if not problems else " / ".join(problems)))


if __name__ == "__main__":
    main()
