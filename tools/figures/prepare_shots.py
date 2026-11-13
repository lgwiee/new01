# -*- coding: utf-8 -*-
"""把界面截图裁切 / 缩放到文档版心内，并登记尺寸（T177）。

原则
----
* 只等比缩放，**不拉伸**：宽度固定，高度按原图比例算。
* 长截图（整页 1823x3351）不硬塞进一页，只取首屏，宁可少给也不压扁。
* 版心宽 16.0cm；截图统一取 15.0cm，两侧各留 0.5cm 余量，避免贴边。
* 同一张图被两处引用时（图3.2 与 图5.1 都是登录页）只生成一份，
  由 build_docx_figures.py 复用同一个 media part，不重复占体积。
"""
import json
import os

from PIL import Image

BASE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(BASE, "out", "shots")
DST = os.path.join(BASE, "out", "shots_ready")
MANIFEST = os.path.join(DST, "shots_manifest.json")

DPI = 300
TARGET_W_CM = 15.0

# 名字: (源文件, 顶部裁切比例 0~1, 说明)
JOBS = {
    "shot_login": ("01-login.png", 1.0, "登录页（用户 CDP 截图，1842x1117）"),
    "shot_register": ("03-register.png", 1.0, "注册页（本目录 capture_shots.py 补截）"),
    "shot_login_error": ("09-login-error.png", 1.0, "登录错误提示（demo1 + 错误密码，真实失败态）"),
    "shot_home": ("06-home-demo1.png", 1.0, "demo1 登录后首页"),
}


def main():
    os.makedirs(DST, exist_ok=True)
    mf = {}
    for name, (fn, keep, desc) in JOBS.items():
        src = os.path.join(SRC, fn)
        if not os.path.exists(src):
            print("  !! 缺失", src)
            continue
        im = Image.open(src).convert("RGB")
        w0, h0 = im.size
        if keep < 1.0:
            im = im.crop((0, 0, w0, int(h0 * keep)))
            w0, h0 = im.size
        px_w = int(round(TARGET_W_CM / 2.54 * DPI))
        px_h = int(round(px_w * h0 / w0))
        im = im.resize((px_w, px_h), Image.LANCZOS)
        out = os.path.join(DST, name + ".png")
        im.save(out, "PNG", optimize=True)
        cm_w = px_w / DPI * 2.54
        cm_h = px_h / DPI * 2.54
        mf[name] = {"file": name + ".png", "w_cm": round(cm_w, 2),
                    "h_cm": round(cm_h, 2), "px": [px_w, px_h],
                    "src": fn, "src_px": [w0, h0], "note": desc}
        print("  %-18s %5.2f x %5.2f cm  (%dx%d)  ← %s"
              % (name + ".png", cm_w, cm_h, px_w, px_h, fn))
    json.dump(mf, open(MANIFEST, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    print("manifest:", MANIFEST)


if __name__ == "__main__":
    main()
