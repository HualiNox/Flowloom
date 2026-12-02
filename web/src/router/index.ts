/**
 * 应用路由定义与会话/引导阶段守卫。
 * 根据管理员登录状态与实例引导阶段（phase），在登录页、引导页与控制台面板之间执行自动导航。
 */

import {createRouter, createWebHistory, type RouteRecordRaw} from 'vue-router';
import {useAuthSession} from '@/composables/useAuthSession';
import {ROUTE_NAMES} from '@/router/routes';
import BootstrapView from '@/views/BootstrapView.vue';
import DashboardView from '@/views/DashboardView.vue';
import DeviceDetailView from '@/views/DeviceDetailView.vue';
import DevicesView from '@/views/DevicesView.vue';
import LoginView from '@/views/LoginView.vue';

const routes: RouteRecordRaw[] = [
  {
    path: '/',
    redirect: {name: ROUTE_NAMES.DASHBOARD},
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
  {
    path: '/dashboard',
    name: ROUTE_NAMES.DASHBOARD,
    component: DashboardView,
  },
  {
    path: '/devices',
    name: ROUTE_NAMES.DEVICES,
    component: DevicesView,
  },
  {
    path: '/devices/:agentId',
    name: ROUTE_NAMES.DEVICE_DETAIL,
    component: DeviceDetailView,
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
    if (!isAuthenticated.value) {
      return {name: ROUTE_NAMES.LOGIN};
    }
    if (isInitialized.value) {
      return {name: ROUTE_NAMES.DASHBOARD};
    }
    return true;
  }

  if (
    to.name === ROUTE_NAMES.DASHBOARD ||
    to.name === ROUTE_NAMES.DEVICES ||
    to.name === ROUTE_NAMES.DEVICE_DETAIL
  ) {
    if (!isAuthenticated.value) {
      return {name: ROUTE_NAMES.LOGIN};
    }
    if (!isInitialized.value) {
      return {name: ROUTE_NAMES.BOOTSTRAP};
    }
    return true;
  }

  if (to.name === ROUTE_NAMES.LOGIN && isAuthenticated.value) {
    return {
      name: isInitialized.value ? ROUTE_NAMES.DASHBOARD : ROUTE_NAMES.BOOTSTRAP,
    };
  }

  return true;
});
