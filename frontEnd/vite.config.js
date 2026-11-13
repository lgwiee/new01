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
        experimentalMinChunkSize: 20000,

        // ── T205：把两个 1MB 大块按"库"切开（不改业务代码，只改分组）────────────
        // 改前（2026-11-13）：index-*.js = 1,166kB（gzip 375kB）：vue 全家桶 + Element Plus
        // 全量安装（main.js 里 app.use(ElementPlus)）+ 业务公共代码；
        // Dashboard-*.js = 1,038kB（gzip 343kB）：ECharts 全量（import * as echarts）。
        // Vite 每次都警告超 500kB。
        //
        // 为什么不是"按页面路径分"：路由本来就是懒加载，按页面路径再切只会把懒加载块
        // 切碎（同一个库在多个页面块里各留一份入口胶水），既不减总量也降低缓存命中。
        // 按"第三方库"分的收益是：库代码变动的频率远低于业务代码，浏览器能长期缓存，
        // 且 echarts 这种只被单个懒加载页用的库可以彻底移出首屏。
        //
        // 用函数形式（不用对象形式）的原因：函数按**包路径**判定，命中不到的一律不返回，
        // 交给 Rollup 自己按引用关系切 —— 对象形式会把列出的包"连同依赖"整体拖进一个块，
        // 更容易出现块之间互相引用。
        manualChunks (id) {
          if (!id.includes('node_modules')) return
          const p = id.replace(/\\/g, '/')

          // ECharts 系：只在管理端看板（懒加载路由）用，必须继续只在进看板时下载。
          // vue-echarts 虽然当前没被引用，一起归到这里，防止以后有人用上却被塞进首屏。
          if (/node_modules\/(echarts|zrender|vue-echarts)\//.test(p)) return 'echarts'

          // Vue 全家桶：运行时 + 路由 + 状态 + @vueuse（Element Plus 内部也用它）
          if (/node_modules\/(vue|vue-router|pinia)\/|node_modules\/@vue\//.test(p)) return 'vue'
          if (/node_modules\/@vueuse\//.test(p)) return 'vue'

          // Element Plus + 图标（main.js 全量注册了所有图标，单独成块便于长期缓存）
          if (/node_modules\/(element-plus|@element-plus)\//.test(p)) return 'element'

          // ★ gsap 故意**不**放进 vendor，返回 undefined 交给 Rollup 自己切。
          // 实测理由（2026-11-13，第一版全丢 vendor 的结果）：gsap 只在
          // MatchRecommend / ResumeUpload / Profile 这些**懒加载路由**里用，
          // 改前它是躺在懒加载块里的（基线有独立的 ScrollTrigger-*.js，index 里
          // grep "gsap" = 0 处）。一旦丢进 vendor，而 vendor 被 element 静态引用
          // （element 依赖 lodash-es / dayjs，也在 vendor 里），依赖链就变成
          // index → element → vendor ⇒ **登录页就要下 gsap**，
          // 且基线那个独立的 ScrollTrigger 块直接消失 —— 首屏凭空多约 100kB。
          // 这不是"分组"，这是把懒加载改成了预加载，与工单第 4 条冲突。
          if (/node_modules\/gsap\//.test(p)) return

          // 其余第三方：axios / lodash-es / dayjs / @popperjs 等
          return 'vendor'
        }
      }
    }
  }
})
