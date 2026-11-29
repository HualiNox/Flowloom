/**
 * 应用路由定义与会话/引导阶段守卫。
 * 根据管理员登录状态与实例引导阶段（phase），在登录页与首次引导页之间执行自动导航。
 */

import {createRouter, createWebHistory, type RouteRecordRaw} from 'vue-router';
import {useAuthSession} from '@/composables/useAuthSession';
import {ROUTE_NAMES} from '@/router/routes';
import BootstrapView from '@/views/BootstrapView.vue';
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
  {
    path: '/bootstrap',
    name: ROUTE_NAMES.BOOTSTRAP,
    component: BootstrapView,
  },
];

export const router = createRouter({
  history: createWebHistory(),
  routes,
});

// 首次导航前探测会话 Cookie，并按登录状态与引导阶段拦截或跳转
router.beforeEach(async (to) => {
  const {ensureSessionChecked, isAuthenticated, isInitialized} =
    useAuthSession();
  await ensureSessionChecked();

  if (to.name === ROUTE_NAMES.BOOTSTRAP) {
    if (!isAuthenticated.value || isInitialized.value) {
      return {name: ROUTE_NAMES.LOGIN};
    }
    return true;
  }

  if (to.name === ROUTE_NAMES.LOGIN) {
    if (isAuthenticated.value && !isInitialized.value) {
      return {name: ROUTE_NAMES.BOOTSTRAP};
    }
  }

  return true;
});
