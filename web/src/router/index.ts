/**
 * 应用路由定义与会话/引导阶段守卫。
 * 控制台路由统一挂载在持久化父布局 ConsoleLayout 下，确保侧栏与顶栏在页面切换时不重绘不闪白。
 * 使用 Hash 路由兼容 GitHub Pages 等纯静态托管场景，避免子路径刷新 404。
 */

import {
  createRouter,
  createWebHashHistory,
  type RouteRecordRaw,
} from 'vue-router';
import {useAuthSession} from '@/composables/useAuthSession';
import type {ConsoleNavKey} from '@/composables/useConsoleShell';
import ConsoleLayout from '@/layouts/ConsoleLayout.vue';
import {ROUTE_NAMES} from '@/router/routes';
import BootstrapView from '@/views/BootstrapView.vue';
import DashboardView from '@/views/DashboardView.vue';
import DeviceDetailView from '@/views/DeviceDetailView.vue';
import DevicesView from '@/views/DevicesView.vue';
import LoginView from '@/views/LoginView.vue';
import SettingsView from '@/views/SettingsView.vue';

declare module 'vue-router' {
  interface RouteMeta {
    /** 是否要求已完成登录与实例引导方可访问。 */
    requiresAuth?: boolean;
    /** 控制台左侧导航高亮键。 */
    activeNav?: ConsoleNavKey;
    /** 控制台顶部栏默认标题的 i18n 键。 */
    titleKey?: string;
    /** 是否启用全宽贴边工作台模式（用于工作流详情与编辑器视图）。 */
    fullWidth?: boolean;
  }
}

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
    path: '/',
    component: ConsoleLayout,
    meta: {requiresAuth: true},
    children: [
      {
        path: 'dashboard',
        name: ROUTE_NAMES.DASHBOARD,
        component: DashboardView,
        meta: {
          activeNav: 'overview',
          titleKey: 'dashboard.nav.overview',
        },
      },
      {
        path: 'devices',
        name: ROUTE_NAMES.DEVICES,
        component: DevicesView,
        meta: {
          activeNav: 'devices',
          titleKey: 'devices.title',
        },
      },
      {
        path: 'devices/:agentId',
        name: ROUTE_NAMES.DEVICE_DETAIL,
        component: DeviceDetailView,
        meta: {
          activeNav: 'devices',
          titleKey: 'deviceDetail.title',
        },
      },
      {
        path: 'workflows',
        name: ROUTE_NAMES.WORKFLOWS,
        component: () => import('@/views/WorkflowsView.vue'),
        meta: {
          activeNav: 'workflows',
          titleKey: 'workflows.title',
        },
      },
      {
        path: 'workflows/new',
        name: ROUTE_NAMES.WORKFLOW_NEW,
        component: () => import('@/views/WorkflowDetailView.vue'),
        meta: {
          activeNav: 'workflows',
          titleKey: 'workflows.newAction',
          fullWidth: true,
        },
      },
      {
        path: 'workflows/:workflowId',
        name: ROUTE_NAMES.WORKFLOW_DETAIL,
        component: () => import('@/views/WorkflowDetailView.vue'),
        meta: {
          activeNav: 'workflows',
          titleKey: 'workflows.title',
          fullWidth: true,
        },
      },
      {
        path: 'variables',
        name: ROUTE_NAMES.VARIABLES,
        component: () => import('@/views/VariablesView.vue'),
        meta: {
          activeNav: 'variables',
          titleKey: 'dashboard.nav.variables',
        },
      },
      {
        path: 'settings',
        name: ROUTE_NAMES.SETTINGS,
        component: SettingsView,
        meta: {
          activeNav: 'settings',
          titleKey: 'settings.title',
        },
      },
    ],
  },
];

export const router = createRouter({
  history: createWebHashHistory(import.meta.env.BASE_URL),
  routes,
  scrollBehavior(_to, _from, savedPosition) {
    if (savedPosition) {
      return savedPosition;
    }
    return {top: 0};
  },
});

// 首次导航前探测会话（Bearer Token 或 Cookie），并按登录状态与引导阶段拦截或跳转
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

  if (to.matched.some((record) => record.meta.requiresAuth)) {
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
