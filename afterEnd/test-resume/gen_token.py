#!/usr/bin/env python3
"""造一个和 JwtUtils.generateToken 等价的 JWT，用于本地联调（密钥来自 common/JwtUtils）。"""
import base64
import hashlib
import hmac
import json
import time

SECRET = b"smart-recruit-secret-key-for-jwt-token-generation-2024"


def b64(raw: bytes) -> str:
    return base64.urlsafe_b64encode(raw).rstrip(b"=").decode()


def make_token(user_id: int, username: str, role: str) -> str:
    header = {"alg": "HS256"}
    now = int(time.time())
    payload = {
        "userId": user_id,
        "username": username,
        "role": role,
        "sub": username,
        "iat": now,
        "exp": now + 7 * 24 * 3600,
    }
    h = b64(json.dumps(header, separators=(",", ":")).encode())
    p = b64(json.dumps(payload, separators=(",", ":")).encode())
    signing_input = f"{h}.{p}".encode()
    sig = hmac.new(SECRET, signing_input, hashlib.sha256).digest()
    return f"{h}.{p}.{b64(sig)}"


if __name__ == "__main__":
    print(make_token(1, "longyi", "0"))
