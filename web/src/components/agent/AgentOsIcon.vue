<script setup lang="ts">
/**
 * 设备操作系统品牌 Logo 图标组件。
 * 基于 `@iconify/vue/offline` 与 `@iconify-icons/fa6-brands` 离线内联渲染对应操作系统官方矢量标识
 * （macOS / Apple、Linux、Windows、FreeBSD 及常见发行版），未识别系统自动回退为通用终端图标。
 */

import androidIcon from '@iconify-icons/fa6-brands/android';
import appleIcon from '@iconify-icons/fa6-brands/apple';
import centosIcon from '@iconify-icons/fa6-brands/centos';
import debianIcon from '@iconify-icons/fa6-brands/debian';
import fedoraIcon from '@iconify-icons/fa6-brands/fedora';
import freebsdIcon from '@iconify-icons/fa6-brands/freebsd';
import linuxIcon from '@iconify-icons/fa6-brands/linux';
import redhatIcon from '@iconify-icons/fa6-brands/redhat';
import suseIcon from '@iconify-icons/fa6-brands/suse';
import ubuntuIcon from '@iconify-icons/fa6-brands/ubuntu';
import windowsIcon from '@iconify-icons/fa6-brands/windows';
import {Icon, type IconifyIcon} from '@iconify/vue/offline';
import {Laptop} from '@lucide/vue';
import {computed} from 'vue';

interface AgentOsIconProps {
  /** 设备上报的操作系统标识（如 macos / darwin / linux / windows / freebsd）。 */
  os?: string | null;
  /** 图标视觉高度（px）。 */
  size?: number;
}

const props = withDefaults(defineProps<AgentOsIconProps>(), {
  os: null,
  size: 16,
});

const EXACT_OS_ICONS: Record<string, IconifyIcon> = {
  macos: appleIcon,
  darwin: appleIcon,
  osx: appleIcon,
  'mac os': appleIcon,
  'mac os x': appleIcon,
  apple: appleIcon,
  ios: appleIcon,
  windows: windowsIcon,
  win32: windowsIcon,
  win64: windowsIcon,
  msys: windowsIcon,
  cygwin: windowsIcon,
  linux: linuxIcon,
  freebsd: freebsdIcon,
  ubuntu: ubuntuIcon,
  debian: debianIcon,
  fedora: fedoraIcon,
  centos: centosIcon,
  redhat: redhatIcon,
  rhel: redhatIcon,
  suse: suseIcon,
  opensuse: suseIcon,
  sles: suseIcon,
  android: androidIcon,
};

function resolveOsIcon(rawOs: string | null | undefined): IconifyIcon | null {
  const key = rawOs?.trim().toLowerCase();
  if (!key) {
    return null;
  }

  const exact = EXACT_OS_ICONS[key];
  if (exact) {
    return exact;
  }

  if (key.includes('ubuntu')) return ubuntuIcon;
  if (key.includes('debian')) return debianIcon;
  if (key.includes('fedora')) return fedoraIcon;
  if (key.includes('centos')) return centosIcon;
  if (key.includes('red hat') || key.includes('redhat') || key.includes('rhel'))
    return redhatIcon;
  if (key.includes('suse')) return suseIcon;
  if (key.includes('freebsd')) return freebsdIcon;
  if (key.includes('android')) return androidIcon;
  if (key.includes('linux')) return linuxIcon;
  if (key.includes('windows') || key.includes('win32') || key.includes('win64'))
    return windowsIcon;
  if (
    key.includes('macos') ||
    key.includes('mac os') ||
    key.includes('darwin') ||
    key.includes('apple') ||
    key.includes('ios')
  ) {
    return appleIcon;
  }

  return null;
}

const resolvedIcon = computed<IconifyIcon | null>(() =>
  resolveOsIcon(props.os),
);
</script>

<template>
  <span class="agent-os-icon" aria-hidden="true">
    <Icon
      v-if="resolvedIcon"
      :icon="resolvedIcon"
      :height="props.size"
      class="agent-os-icon__svg"
    />
    <Laptop v-else :size="props.size" />
  </span>
</template>

<style scoped>
.agent-os-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  line-height: 1;
}

.agent-os-icon__svg {
  display: block;
}
</style>
