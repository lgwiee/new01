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
      }
    }
  }
})
