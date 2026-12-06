import {fileURLToPath, URL} from 'node:url';
import vue from '@vitejs/plugin-vue';
import {defineConfig, loadEnv} from 'vite';

// https://vite.dev/config/
export default defineConfig(({command, mode}) => {
  const env = loadEnv(mode, process.cwd(), '');
  const apiProxyTarget = (
    env.VITE_API_PROXY_TARGET || 'http://localhost:8080'
  ).replace(/\/+$/, '');

  const rawPublicBase = (env.VITE_PUBLIC_BASE || '/').trim();
  const publicBase = rawPublicBase
    ? `${rawPublicBase.startsWith('/') ? '' : '/'}${rawPublicBase.replace(/\/+$/, '')}/`.replace(
        /\/{2,}/g,
        '/',
      )
    : '/';

  return {
    base: publicBase,
    plugins: [vue()],
    define: {
      // 开发模式下将默认代理目标透传给前端，用于实例访问地址表单默认填充
      'import.meta.env.VITE_DEFAULT_API_BASE_URL': JSON.stringify(
        command === 'serve'
          ? apiProxyTarget
          : (env.VITE_API_PROXY_TARGET || '').replace(/\/+$/, ''),
      ),
    },
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url)),
      },
    },
    server: {
      // 开发环境下将 /api HTTP 与 WebSocket 请求代理至 Flowloom Core 后端
      proxy: {
        '/api': {
          target: apiProxyTarget,
          changeOrigin: true,
          ws: true,
        },
      },
    },
  };
});
