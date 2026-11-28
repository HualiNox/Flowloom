/**
 * 应用路由定义与会话初始化守卫。
 * 当前仅注册登录路由，不预设尚未实现的业务路由或未知路径兜底跳转。
 */

import {createRouter, createWebHistory, type RouteRecordRaw} from 'vue-router';
import {useAuthSession} from '@/composables/useAuthSession';
import {ROUTE_NAMES} from '@/router/routes';
import LoginView from '@/views/LoginView.vue';

const routes: RouteRecordRaw[] = [
  {
    path: '/',
    redirect: {name: ROUTE_NAMES.LOGIN},
  },
  {
    path: '/login',
    name: ROUTE_NAMES.LOGIN,
    component: LoginView,
  },
];

export const router = createRouter({
  history: createWebHistory(),
  routes,
});

// 首次导航前主动探测会话 Cookie 是否仍有效，保证刷新页面后能恢复登录状态
router.beforeEach(async () => {
  const {ensureSessionChecked} = useAuthSession();
  await ensureSessionChecked();
  return true;
});
