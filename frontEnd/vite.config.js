import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { resolve } from 'path'

export default defineConfig({
  plugins: [vue()],
  resolve: {
    alias: {
      '@': resolve(__dirname, 'src')
    }
  },
  server: {
    // T51/E4：只监听回环，局域网内的其它机器不再能直接访问开发服务器。
    // 注意：命令行 `vite --host`（或 --host 0.0.0.0）会覆盖这一项，
    // 演示时如果确实要用手机/别人电脑访问，需要显式加 --host，那是你主动开的口子。
    host: '127.0.0.1',
    proxy: {
      '/api': {
        target: 'http://localhost:8080',
        changeOrigin: true
      },
      // T203：下载页（/downloads/latest.json、exe）在生产由 8088 那台静态服务提供，
      // 开发态 Vite 自己不认识这个前缀 —— 不加这条，dev 下下载页直接 404（生产是好的）。
      // 与 /api 分开写两个 target：8088 是静态文件服务，不经过网关。
      '/downloads': {
        target: 'http://127.0.0.1:8088',
        changeOrigin: true
      }
    }
  },
  build: {
    rollupOptions: {
      output: {
        // ── 合并"碎 chunk"（不改任何业务代码，只影响打包分组）──────────────────
        // 为什么会有碎块：src/api/*.js 被多个**懒加载路由**共用（如 api/notification.js
        // 同时被 Navbar 和 Notifications 页引用），Rollup 会把这类"被多处引用的模块"
        // 单独提成一个 chunk，于是产出 notification-*.js(286B)、job-*.js(500B)、
        // application-*.js(620B) 这种"一行、几百字节"的小文件。
        // 这是 Rollup 的正常行为，不是 bug。
        //
        // 这个开关让"小于 N 字节的 chunk"并入相邻 chunk（Rollup 4 支持，默认值 1 = 不合并）。
        // 实测（本仓库，2026-10-08）：20000 ⇒ js 文件数 36 → 26，1KB 以下的碎块全部消失，
        // 体积总量不变（只是少了 10 个 HTTP 请求）；两个 1MB 大块不受影响。
        // 已用"静态服务 + 无头 Edge 真渲染"验证：题库页/通知页 0 控制台错误、0 资源 404。
        experimentalMinChunkSize: 20000
      }
    }
  }
})
