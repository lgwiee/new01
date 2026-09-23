#!/usr/bin/env python3
"""
造一个与 JwtUtils.generateToken 等价的 JWT（HS256，claim 结构一致），用于本地联调 / 接口自测。

────────────────────────────────────────────────────────────────────────────
密钥来源：环境变量
────────────────────────────────────────────────────────────────────────────
读取顺序（**与服务端 JwtSecretInitializer 的优先级完全一致**，避免两边取到不同的值）：

    1. APP_JWT_SECRET    ← 规范名，Spring 对 app.jwt.secret 的宽松绑定规则
                           （全大写、点换下划线），与项目里已有的
                           app.crypto.key ← APP_CRYPTO_KEY 完全同构
    2. JWT_SECRET        ← 兼容别名（早期文档与脚本里用的名字）

* 必须与服务端一致。服务端读配置项 `app.jwt.secret`，上表两个环境变量都能喂给它。
  两边不一致 → 签出来的 token 到服务端会因签名校验失败而被判为无效（表现为 code=401）。
* 本文件**不保留任何默认密钥**。两个环境变量都没设时，脚本不生成任何 token，
  直接以退出码 1 失败并给出提示 —— 免得"随手跑一下"就签出一个能过校验的 token 出来。
* 密钥长度需 ≥ 32 字节（HS256 要求 256 bit）。两边都会拦：
  服务端 JwtUtils.init 在 2026-09-22 起加了显式下限校验（抛带修法的中文异常），
  JJWT 的 Keys.hmacShaKeyFor 本身也会抛 WeakKeyException —— 即签得出也验不过。

────────────────────────────────────────────────────────────────────────────
用法
────────────────────────────────────────────────────────────────────────────
    # Git Bash / Linux / macOS
    APP_JWT_SECRET='<与服务端一致的密钥>' python gen_token.py
    JWT_SECRET='<与服务端一致的密钥>'     python gen_token.py      # 别名，也可用

    # Windows PowerShell
    $env:APP_JWT_SECRET='<与服务端一致的密钥>'; python gen_token.py

    # 可选：指定 userId / username / role（位置固定，可只给前几个）
    APP_JWT_SECRET='...' python gen_token.py 5 demo1@example.com 0

参数默认值：userId=1, username=longyi, role=0
role 取值：0 = 求职者，1 = 管理员（脚本不校验，可任意填 —— 这正是"知道密钥就能伪造角色"的
           原因，答辩时如实讲：本方案里角色判定完全依赖 token 签名，所以**密钥的保密性
           就是全部的鉴权强度**，这也是服务端"不配密钥就拒绝启动"的理由，
           见 afterEnd/部署必配项.md §1）

────────────────────────────────────────────────────────────────────────────
退出码
────────────────────────────────────────────────────────────────────────────
    0  成功，token 打到 stdout（只有 token 本身，不带任何多余输出，方便重定向）
    1  两个环境变量都没设 / 都为空 / 密钥过短，或命令行参数不是合法整数
"""
import base64
import hashlib
import hmac
import json
import os
import sys
import time

# 顺序即优先级，必须与服务端 @Value("${app.jwt.secret:${JWT_SECRET:}}") 一致。
ENV_NAMES = ("APP_JWT_SECRET", "JWT_SECRET")

# HS256 = HMAC-SHA256，密钥长度下限 256 bit = 32 字节。
# 与服务端 JJWT Keys.hmacShaKeyFor() 的下限一致。
MIN_SECRET_BYTES = 32

# 有效期：与服务端 JwtUtils 的兜底值（DEV_FALLBACK_EXPIRATION_MS = 7 天）对齐。
# 服务端校验只看签名与 exp 是否过期，不看签发时长是否为某个固定值，所以这里固定 7 天即可。
TOKEN_TTL_SECONDS = 7 * 24 * 3600


def b64(raw: bytes) -> str:
    """base64url 编码，去掉尾部 '=' 填充 —— 与 JJWT 的输出格式一致。"""
    return base64.urlsafe_b64encode(raw).rstrip(b"=").decode()


def load_secret():
    """
    按 ENV_NAMES 的顺序读取密钥。**没有任何默认值**：都读不到就退出，
    绝不"退化为某个内置密钥"。

    返回 (secret_bytes, 命中的环境变量名)。
    """
    for name in ENV_NAMES:
        raw = os.environ.get(name)
        if raw is not None and raw.strip():
            secret = raw.strip().encode("utf-8")
            if len(secret) < MIN_SECRET_BYTES:
                sys.stderr.write(
                    "\n[gen_token] 拒绝生成：%s 长度为 %d 字节，短于 HS256 要求的 %d 字节。\n"
                    "  这么短的密钥服务端 JJWT 会抛 WeakKeyException（签得出、验不过），换一个更长的。\n"
                    "" % (name, len(secret), MIN_SECRET_BYTES)
                )
                raise SystemExit(1)
            return secret, name

    hint = (
        "\n[gen_token] 拒绝生成：以下环境变量都没设置（或为空）：\n"
        "%s"
        "\n"
        "  本脚本刻意不提供默认密钥 —— 否则任何人拿到这份代码就能签出可用的 token。\n"
        "  密钥必须与服务端的 app.jwt.secret 一致（上面两个名字喂的都是它），请向部署方索取。\n"
        "\n"
        "  正确用法：\n"
        "    Git Bash / Linux :  APP_JWT_SECRET='<密钥>' python gen_token.py\n"
        "    PowerShell       :  $env:APP_JWT_SECRET='<密钥>'; python gen_token.py\n"
        "    （JWT_SECRET 是兼容别名，用它也可以）\n"
        % "".join("    - %s\n" % n for n in ENV_NAMES)
    )
    sys.stderr.write(hint)
    raise SystemExit(1)


def make_token(user_id: int, username: str, role: str, secret: bytes) -> str:
    """
    生成 JWT。secret 为必填参数（不给默认值），避免误用内置密钥。
    """
    header = {"alg": "HS256"}
    now = int(time.time())
    payload = {
        "userId": user_id,
        "username": username,
        "role": role,
        "sub": username,
        "iat": now,
        "exp": now + TOKEN_TTL_SECONDS,
    }
    h = b64(json.dumps(header, separators=(",", ":")).encode())
    p = b64(json.dumps(payload, separators=(",", ":")).encode())
    signing_input = f"{h}.{p}".encode()
    sig = hmac.new(secret, signing_input, hashlib.sha256).digest()
    return f"{h}.{p}.{b64(sig)}"


if __name__ == "__main__":
    secret, used_name = load_secret()

    argv = sys.argv[1:]
    try:
        user_id = int(argv[0]) if len(argv) > 0 else 1
    except ValueError:
        sys.stderr.write("[gen_token] 拒绝生成：第一个参数 userId 必须是整数，收到 %r\n" % argv[0])
        raise SystemExit(1)
    username = argv[1] if len(argv) > 1 else "longyi"
    role = argv[2] if len(argv) > 2 else "0"

    # stdout 只输出 token 本身，方便 `> token.txt` 重定向。
    # 用了哪个环境变量只写到 stderr，不污染 stdout。
    sys.stderr.write("[gen_token] 使用密钥来源：%s（user=%s role=%s）\n"
                     % (used_name, user_id, role))
    print(make_token(user_id, username, role, secret))
