/**
 * SHA-256（十六进制小写）—— T222 ② 投递文案指纹。
 *
 * <p><b>为什么要自己带一份实现，而不是只调 {@code crypto.subtle}</b>：
 * {@code window.crypto.subtle} <b>只在安全上下文（https / localhost）可用</b>。
 * 本项目答辩与演示常跑在 {@code http://<局域网IP>:5173}，那种页面上
 * {@code crypto.subtle} 是 {@code undefined} —— 只用它会让"确认发送"在演示时直接报错，
 * 而失败点还藏在弹窗里。
 *
 * <p>所以：<b>优先 crypto.subtle（原生、快），拿不到就退回本文件的纯 JS 实现</b>。
 * 两条路的结果必须逐字一致（同为 UTF-8 + 小写 hex），否则后端会判定"指纹与文案不一致"。
 * 一致性有单测口径：纯 JS 实现的输出与 Node {@code crypto.createHash('sha256')}
 * 对同一批样本（含中文、emoji、空串）逐字比对过，见 T222 交付报告。
 *
 * <p>⚠️ 这不是密码学意义上的密钥用途：指纹只用来证明"这份文本没被改过"，
 * 真正的安全边界在服务端（它还要逐字比对库内文案）。所以纯 JS 实现不需要抗侧信道。
 */

/** SHA-256 轮常量：前 64 个素数立方根小数部分的前 32 位。 */
const K = [
  0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
  0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
  0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
  0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
  0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
  0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
  0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
  0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
]

/** 字符串 → UTF-8 字节数组。优先 TextEncoder（浏览器原生），老环境手动编码。 */
function utf8Bytes (str) {
  if (typeof TextEncoder !== 'undefined') {
    return new TextEncoder().encode(str)
  }
  const out = []
  for (let i = 0; i < str.length; i++) {
    let c = str.charCodeAt(i)
    if (c < 0x80) {
      out.push(c)
    } else if (c < 0x800) {
      out.push(0xc0 | (c >> 6), 0x80 | (c & 63))
    } else if (c >= 0xd800 && c <= 0xdbff && i + 1 < str.length) {
      const next = str.charCodeAt(++i)
      const cp = 0x10000 + ((c - 0xd800) << 10) + (next - 0xdc00)
      out.push(0xf0 | (cp >> 18), 0x80 | ((cp >> 12) & 63), 0x80 | ((cp >> 6) & 63), 0x80 | (cp & 63))
    } else {
      out.push(0xe0 | (c >> 12), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63))
    }
  }
  return Uint8Array.from(out)
}

function rotr (x, n) {
  return (x >>> n) | (x << (32 - n))
}

/** 纯 JS 实现：返回 64 位小写 hex。 */
function sha256HexPure (bytes) {
  const bitLenHi = Math.floor((bytes.length * 8) / 0x100000000)
  const bitLenLo = (bytes.length * 8) >>> 0
  const padded = new Uint8Array((((bytes.length + 8) >> 6) + 1) << 6)
  padded.set(bytes)
  padded[bytes.length] = 0x80
  const view = new DataView(padded.buffer)
  view.setUint32(padded.length - 8, bitLenHi)
  view.setUint32(padded.length - 4, bitLenLo)

  const h = [0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
    0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19]
  const w = new Uint32Array(64)

  for (let offset = 0; offset < padded.length; offset += 64) {
    for (let i = 0; i < 16; i++) {
      w[i] = view.getUint32(offset + i * 4)
    }
    for (let i = 16; i < 64; i++) {
      const s0 = rotr(w[i - 15], 7) ^ rotr(w[i - 15], 18) ^ (w[i - 15] >>> 3)
      const s1 = rotr(w[i - 2], 17) ^ rotr(w[i - 2], 19) ^ (w[i - 2] >>> 10)
      w[i] = (w[i - 16] + s0 + w[i - 7] + s1) >>> 0
    }

    let [a, b, c, d, e, f, g, hh] = h
    for (let i = 0; i < 64; i++) {
      const S1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25)
      const ch = (e & f) ^ (~e & g)
      const t1 = (hh + S1 + ch + K[i] + w[i]) >>> 0
      const S0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22)
      const maj = (a & b) ^ (a & c) ^ (b & c)
      const t2 = (S0 + maj) >>> 0

      hh = g
      g = f
      f = e
      e = (d + t1) >>> 0
      d = c
      c = b
      b = a
      a = (t1 + t2) >>> 0
    }
    h[0] = (h[0] + a) >>> 0
    h[1] = (h[1] + b) >>> 0
    h[2] = (h[2] + c) >>> 0
    h[3] = (h[3] + d) >>> 0
    h[4] = (h[4] + e) >>> 0
    h[5] = (h[5] + f) >>> 0
    h[6] = (h[6] + g) >>> 0
    h[7] = (h[7] + hh) >>> 0
  }

  return h.map((x) => x.toString(16).padStart(8, '0')).join('')
}

/**
 * 计算 {@code SHA-256(text)} 的十六进制小写串（UTF-8）。
 *
 * @param {string} text 原文；null/undefined 按空串处理
 * @returns {Promise<string>} 64 字符 hex
 */
export async function sha256Hex (text) {
  const str = text === null || text === undefined ? '' : String(text)
  const subtle = typeof crypto !== 'undefined' ? crypto.subtle : undefined
  if (subtle && typeof subtle.digest === 'function') {
    try {
      const digest = await subtle.digest('SHA-256', utf8Bytes(str))
      return Array.from(new Uint8Array(digest))
        .map((b) => b.toString(16).padStart(2, '0'))
        .join('')
    } catch (e) {
      // 安全上下文判断失误/浏览器实现异常：退回纯 JS，绝不让"算指纹"成为发送的拦路虎
    }
  }
  return sha256HexPure(utf8Bytes(str))
}

/** 同步版本（纯 JS）。弹窗需要在打开当刻就拿到指纹时用它，避免 async 竞态。 */
export function sha256HexSync (text) {
  return sha256HexPure(utf8Bytes(text === null || text === undefined ? '' : String(text)))
}
