# -*- coding: utf-8 -*-
"""图3.9 岗位搜索与检索顺序图（T177：内容按代码复核，只统一画法）。

事实来源：
* GET /api/job/search —— JobController#search
* JobService#searchJobs（多条件 + 分页）
* JobCacheService：Redis 读穿缓存；Redis 不可用时降级为直查，不影响正确性
  —— job-service/cache/JobCacheService.java
* SELECT ... LIMIT 分页 —— JobMapper
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from figlib import *  # noqa

s = Seq(16.0, [
    ("求职者", ""),
    ("Gateway", ":8080"),
    ("Job\nController", ""),
    ("Job\nService", ""),
    ("Job\nCacheService", ""),
    ("Redis", ":6379"),
    ("MySQL", ":3306"),
])
s.name = "fig3_9_seq_search"

s.call(0, 1, "GET /api/job/search?k=Java&city=…&page=1")
s.call(1, 2, "路由（带 X-User-Id）")
s.call(2, 3, "searchJobs(query)")
s.call(3, 4, "getListKey(query)")
s.call(4, 5, "GET job:list:{hash}")
s.ret(5, 4, "命中 → 直接反序列化；未命中 → null", dy=0.80)
s.ret(4, 3, "cached / null", dy=0.72)
s.call(3, 6, "SELECT … WHERE status = 1 ORDER BY 发布时间 LIMIT ?, ?")
s.ret(6, 3, "岗位列表 rows + total", dy=0.80)
s.call(3, 4, "setList(key, rows, ttl)", dy=0.72)
s.note(4, "缓存是加速件不是依赖件：Redis 连不上时 JobCacheService\n"
          "吞掉异常退化为不缓存，接口照常返回正确结果。", w=6.4)
s.ret(3, 2, "Result<Page<Job>>", dy=0.76)
s.ret(2, 1, "Result<Page<Job>>", dy=0.66)
s.ret(1, 0, "展示分页结果（前端渲染）", dy=0.70)
s.render()
