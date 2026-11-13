#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""生成 docs/03-接口清单.md。

问题背景：这份文档的标题写着「自动从代码生成」，但仓库里一直没有生成脚本，
于是它悄悄过期了（137 个接口 / 26 个控制器 → 实际 148 / 27）。本脚本把这句话变成真的。

用法：
    python tools/gen_api_doc.py            # 覆盖写 docs/03-接口清单.md
    python tools/gen_api_doc.py --check    # 只比对，不一致则 exit 1（CI / 提交前用）

来源：解析 afterEnd/<service>/src/main/java/**/*Controller.java
  - 类级 @RequestMapping("...") 作为路径前缀（可缺省）
  - 方法级 @GetMapping / @PostMapping / @PutMapping / @DeleteMapping / @PatchMapping
  - 鉴权标记的判定规则见 AUTH_ANON / AUTH_INTERNAL
"""
import io
import os
import re
import sys

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
AFTER = os.path.join(REPO, 'afterEnd')
OUT = os.path.join(REPO, 'docs', '03-接口清单.md')

# 匿名可访问（与网关 / 服务白名单一致；新增匿名端点时同步这里）
AUTH_ANON = {
    '/api/user/login',
    '/api/user/register',
    '/api/user/reset/send',
    '/api/user/reset/verify',
    '/api/user/reset/confirm',
    '/api/user/reset/code',
    '/api/user/reset/verify-code',
    '/api/user/reset/confirm-by-code',
    '/api/admin/collector/health',
    '/api/application/health',
}

METHODS = ('Get', 'Post', 'Put', 'Delete', 'Patch')
CONTROLLER_RE = re.compile(r'@(Get|Post|Put|Delete|Patch)Mapping(?:\(\s*(?:value\s*=\s*)?"([^"]*)"[^)]*\))?')


def auth_mark(path):
    if path.startswith('/internal/'):
        return '⚙️'
    return '🌐' if path in AUTH_ANON else '🔒'


def parse_controller(full_path):
    src = io.open(full_path, encoding='utf-8', errors='ignore').read()
    if '@RestController' not in src and '@Controller' not in src:
        return None
    m = re.search(r'@RequestMapping\(\s*(?:value\s*=\s*)?"([^"]*)"', src)
    base = m.group(1) if m else ''
    rows = []
    for mm in CONTROLLER_RE.finditer(src):
        method, sub = mm.group(1).upper(), mm.group(2) or ''
        path = base + sub
        rows.append((method, path, auth_mark(path)))
    return rows


def collect():
    """返回 [(service, filename, [(method, path, mark)])]，按服务名与文件名排序（与既有文档顺序一致）。"""
    out = []
    for root, dirs, files in os.walk(AFTER):
        rp = root.replace('\\', '/')
        if '/target/' in rp or '/test/' in rp or '.bak' in rp:
            continue
        rel = os.path.relpath(root, AFTER).replace('\\', '/')
        service = rel.split('/')[0]
        for f in files:
            if not f.endswith('Controller.java'):
                continue
            rows = parse_controller(os.path.join(root, f))
            if rows:
                out.append((service, f, rows))
    out.sort(key=lambda x: (x[0], x[1]))
    return out


def render(controllers):
    total = sum(len(rows) for _, _, rows in controllers)
    lines = [
        '# 接口清单（自动从代码生成）',
        '',
        '> 生成方式：解析 `afterEnd/**/*Controller.java` 的类级 `@RequestMapping` + 方法级 `@GetMapping/@PostMapping/...`。',
        '> **鉴权**：`🔒` 需登录（`Authorization: Bearer <token>`）；`⚙️` 服务间 `/internal/**`；`🌐` 匿名可访问。',
        '>',
        '> 重新生成：`python tools/gen_api_doc.py`（`--check` 只比对，不一致 exit 1）。',
        '',
        '**合计 %d 个接口，来自 %d 个 Controller。**' % (total, len(controllers)),
        '',
    ]
    for service, filename, rows in controllers:
        lines.append('## %s · %s（%d 个）' % (service, filename, len(rows)))
        lines.append('')
        lines.append('| 方法 | 路径 | 鉴权 |')
        lines.append('|---|---|---|')
        for method, path, mark in rows:
            lines.append('| `%s` | `%s` | %s |' % (method, path, mark))
        lines.append('')
    return '\n'.join(lines).rstrip() + '\n'


def main():
    text = render(collect())
    if '--check' in sys.argv:
        old = io.open(OUT, encoding='utf-8').read()
        if old.replace('\r\n', '\n') == text:
            print('OK: docs/03-接口清单.md 与代码一致')
            return 0
        print('DRIFT: docs/03-接口清单.md 与代码不一致，请运行 python tools/gen_api_doc.py')
        return 1
    io.open(OUT, 'w', encoding='utf-8', newline='\n').write(text)
    print('已写入', OUT)
    return 0


if __name__ == '__main__':
    sys.exit(main())
