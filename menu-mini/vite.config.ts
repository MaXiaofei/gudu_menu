import { defineConfig } from "vite";
import { cpSync, mkdirSync } from 'node:fs'
import { resolve } from 'node:path'
import uni from "@dcloudio/vite-plugin-uni";

// https://vitejs.dev/config/
export default defineConfig({
  plugins: [uni(), {
    name: 'copy-weixin-tab-bar',
    apply: 'build',
    writeBundle(options) {
      if (process.env.UNI_PLATFORM !== 'mp-weixin') return
      const out = resolve(options.dir || process.env.UNI_OUTPUT_DIR || 'dist/build/mp-weixin', 'custom-tab-bar')
      mkdirSync(out, { recursive: true })
      cpSync(resolve('native-tab-bar'), out, { recursive: true })
    },
  }],
  server: {
    proxy: {
      '/gudu': {
        target: 'http://localhost:8080',
        changeOrigin: true,
        // 后端 context-path=/gudu，直接透传，无需 rewrite
      }
    }
  }
});
