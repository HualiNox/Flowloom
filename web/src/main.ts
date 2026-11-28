/**
 * 应用入口：初始化全局样式、国际化插件与路由实例并挂载根组件。
 */

import {createApp} from 'vue';
import App from '@/App.vue';
import {i18n} from '@/i18n';
import {router} from '@/router';
import '@/styles/tokens.css';
import '@/styles/base.css';

createApp(App).use(i18n).use(router).mount('#app');
