# -*- coding: utf-8 -*-
"""图3.11 找回密码（邮箱验证码）顺序图（T177 新增）。

事实来源：user-service/service/impl/PasswordResetCodeService.java（T174）
类头注释给出的四段状态，本图逐条对应：
    POST /reset/code          {email}
      → reset:code:{email}      = SHA-256(code + email)   TTL 300s（只存哈希）
      → reset:code:try:{email}  = 0                        TTL 300s（错误次数，≥5 锁定）
      → reset:code:cd:{email}   = "1"                      TTL 60s（频控）
    POST /reset/verify-code   {email, code}
      → 校验通过：DEL code + DEL try，发 reset:ticket:{ticket} = userId  TTL 600s
    POST /reset/confirm-by-code {resetTicket, password}
      → GETDEL 票（一次性）+ 写新密码（BCrypt）
密码强度校验：common/utils/PasswordPolicy.java
码取值 100000~999999（不留前导零），避免前端按数字解析丢掉首位。
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from figlib import *  # noqa

s = Seq(16.0, [
    ("用户", ""),
    ("前端\nForgotPassword", ""),
    ("PasswordReset\nController", ""),
    ("PasswordReset\nCodeService", ""),
    ("Redis", ":6379"),
    ("EmailService", ""),
    ("MySQL\nsys_user", ""),
], dy_call=0.58, dy_ret=0.50)
s.name = "fig3_11_seq_reset"

s.call(0, 1, "输入邮箱，点「获取验证码」")
s.call(1, 2, "POST /api/user/reset/code {email}")
s.call(2, 3, "sendCode(email)")
s.call(3, 4, "GET reset:code:cd:{email}（60 秒频控）")
s.ret(4, 3, "存在则拒绝重发", dy=0.70)
s.call(3, 5, "发送 6 位验证码（100000~999999）")
s.call(3, 4, "SET code = SHA-256(码+邮箱) 300s；try = 0 300s；cd = 1 60s", dy=0.94)
s.note(3, "只存哈希不存明文：Redis 会被 redis-cli 直接读、也会进 RDB 快照；\n"
          "把 email 一起哈希，避免 90 万个码的字典被预计算反查。", w=6.8)
s.ret(3, 1, "已发送，60 秒后可重发", dy=0.78)

s.call(0, 1, "输入收到的 6 位码")
s.call(1, 2, "POST /api/user/reset/verify-code {email, code}")
s.call(2, 3, "verifyCode(email, code)")
s.call(3, 4, "GET reset:code:{email} + GET reset:code:try")
s.ret(4, 3, "哈希值 / 已错次数", dy=0.74)
s.note(3, "比对 SHA-256(码 + 邮箱)；不一致则 INCR try，\n"
          "错满 5 次即锁定，必须重新获取验证码。", w=6.0)
s.call(3, 4, "DEL code / DEL try；SET reset:ticket:{uuid} = userId  TTL 600s", dy=0.92)
s.ret(3, 2, "resetTicket", dy=0.70)
s.ret(2, 1, "跳转到「设置新密码」页", dy=0.74)

s.call(0, 1, "输入新密码并提交")
s.call(1, 2, "POST /api/user/reset/confirm-by-code {resetTicket, password}")
s.self_call(2, "PasswordPolicy.check(password)", dw=0.72)
s.call(2, 4, "GETDEL reset:ticket:{uuid}（一次性，取完即失效）", dy=0.92)
s.ret(4, 2, "userId / 票不存在或已过期", dy=0.80)
s.call(2, 6, "UPDATE sys_user SET password = BCrypt(新密码)", dy=0.84)
s.ret(6, 2, "rows affected", dy=0.66)
s.ret(2, 1, "重置成功，引导回登录页", dy=0.72)
s.ret(1, 0, "用新密码登录", dy=0.68)
s.render()
