<script setup lang="ts">
/**
 * 管理员头像设置卡片组件。
 * 支持点击头像或按钮选择本地图片，在浏览器端居中裁剪并缩放为正方形后再上传至 Core，
 * 并支持移除已设置头像恢复默认占位图标。
 */

import {Camera, Trash2, Upload, User} from '@lucide/vue';
import {computed, ref, watch} from 'vue';
import {useI18n} from 'vue-i18n';
import FlAlert from '@/components/base/FlAlert.vue';
import FlButton from '@/components/base/FlButton.vue';
import FlCard from '@/components/base/FlCard.vue';

const MAX_RAW_FILE_BYTES = 15 * 1024 * 1024;
const MAX_UPLOAD_BYTES = 2 * 1024 * 1024;
const AVATAR_DIMENSION_CANDIDATES = [512, 384, 256] as const;
const ACCEPTED_MIME_TYPES = new Set([
  'image/png',
  'image/jpeg',
  'image/webp',
  'image/gif',
]);

interface AdminAvatarCardProps {
  /** 当前生效的头像图片 URL；未设置头像时为 null。 */
  avatarUrl?: string | null;
  /** 当前是否已存在自定义头像。 */
  hasAvatar?: boolean;
  /** 是否正在上传头像。 */
  uploading?: boolean;
  /** 是否正在移除头像。 */
  deleting?: boolean;
  /** 外部禁用状态（例如账号重置提交中）。 */
  disabled?: boolean;
  /** 上传或校验错误消息。 */
  errorMessage?: string | null;
}

const props = withDefaults(defineProps<AdminAvatarCardProps>(), {
  avatarUrl: null,
  hasAvatar: false,
  uploading: false,
  deleting: false,
  disabled: false,
  errorMessage: null,
});

const emit = defineEmits<{
  /** 裁剪并编码完成后向父视图派发上传请求。 */
  upload: [file: Blob, fileName: string];
  /** 请求移除当前自定义头像。 */
  delete: [];
  /** 前端校验失败时通知父视图展示错误文案。 */
  validationError: [message: string];
  /** 选择新文件或重新操作前清空旧错误提示。 */
  clearError: [];
}>();

const {t} = useI18n();
const fileInputRef = ref<HTMLInputElement | null>(null);
const processing = ref<boolean>(false);
const imageLoadError = ref<boolean>(false);

const isBusy = computed<boolean>(
  () => props.uploading || props.deleting || props.disabled || processing.value,
);

watch(
  () => props.avatarUrl,
  () => {
    imageLoadError.value = false;
  },
);

function openFilePicker(): void {
  if (isBusy.value) {
    return;
  }
  emit('clearError');
  fileInputRef.value?.click();
}

function handleDelete(): void {
  if (isBusy.value || !props.hasAvatar) {
    return;
  }
  emit('clearError');
  emit('delete');
}

function renderSquareBlob(
  source: CanvasImageSource,
  cropX: number,
  cropY: number,
  cropSize: number,
  outputSize: number,
  mimeType: 'image/png' | 'image/jpeg',
  quality?: number,
): Promise<Blob | null> {
  const canvas = document.createElement('canvas');
  canvas.width = outputSize;
  canvas.height = outputSize;
  const context = canvas.getContext('2d');
  if (!context) {
    return Promise.resolve(null);
  }
  context.imageSmoothingEnabled = true;
  context.imageSmoothingQuality = 'high';
  context.drawImage(
    source,
    cropX,
    cropY,
    cropSize,
    cropSize,
    0,
    0,
    outputSize,
    outputSize,
  );
  return new Promise((resolve) => {
    canvas.toBlob((blob) => resolve(blob), mimeType, quality);
  });
}

async function decodeImageSource(file: File): Promise<{
  source: CanvasImageSource;
  width: number;
  height: number;
  cleanup: () => void;
}> {
  if (typeof createImageBitmap === 'function') {
    const bitmap = await createImageBitmap(file);
    return {
      source: bitmap,
      width: bitmap.width,
      height: bitmap.height,
      cleanup: () => bitmap.close(),
    };
  }

  const objectUrl = URL.createObjectURL(file);
  try {
    const image = await new Promise<HTMLImageElement>((resolve, reject) => {
      const element = new Image();
      element.onload = () => resolve(element);
      element.onerror = () => reject(new Error('Failed to load image'));
      element.src = objectUrl;
    });
    return {
      source: image,
      width: image.naturalWidth,
      height: image.naturalHeight,
      cleanup: () => URL.revokeObjectURL(objectUrl),
    };
  } catch (error) {
    URL.revokeObjectURL(objectUrl);
    throw error;
  }
}

/** 将用户选择的图片居中裁剪为正方形并压缩到服务端 2 MB 限制内。 */
async function prepareAvatarPayload(
  file: File,
): Promise<{blob: Blob; fileName: string}> {
  const decoded = await decodeImageSource(file);
  try {
    const minSide = Math.min(decoded.width, decoded.height);
    if (minSide <= 0) {
      throw new Error('INVALID_DIMENSIONS');
    }
    const cropX = Math.floor((decoded.width - minSide) / 2);
    const cropY = Math.floor((decoded.height - minSide) / 2);

    for (const candidateSize of AVATAR_DIMENSION_CANDIDATES) {
      const targetSize = Math.min(candidateSize, minSide);
      const pngBlob = await renderSquareBlob(
        decoded.source,
        cropX,
        cropY,
        minSide,
        targetSize,
        'image/png',
      );
      if (pngBlob && pngBlob.size <= MAX_UPLOAD_BYTES) {
        return {blob: pngBlob, fileName: 'avatar.png'};
      }
    }

    const fallbackSize = Math.min(512, minSide);
    const jpegBlob = await renderSquareBlob(
      decoded.source,
      cropX,
      cropY,
      minSide,
      fallbackSize,
      'image/jpeg',
      0.9,
    );
    if (jpegBlob && jpegBlob.size <= MAX_UPLOAD_BYTES) {
      return {blob: jpegBlob, fileName: 'avatar.jpg'};
    }

    throw new Error('TOO_LARGE');
  } finally {
    decoded.cleanup();
  }
}

async function handleFileChange(event: Event): Promise<void> {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  input.value = '';
  if (!file) {
    return;
  }

  emit('clearError');

  if (!ACCEPTED_MIME_TYPES.has(file.type)) {
    emit('validationError', t('settings.avatar.invalidType'));
    return;
  }

  if (file.size > MAX_RAW_FILE_BYTES) {
    emit('validationError', t('settings.avatar.fileTooLarge'));
    return;
  }

  processing.value = true;
  try {
    const prepared = await prepareAvatarPayload(file);
    emit('upload', prepared.blob, prepared.fileName);
  } catch (error) {
    if (error instanceof Error && error.message === 'TOO_LARGE') {
      emit('validationError', t('settings.avatar.fileTooLarge'));
    } else {
      emit('validationError', t('settings.avatar.invalidType'));
    }
  } finally {
    processing.value = false;
  }
}
</script>

<template>
  <FlCard padding="lg" :elevated="false">
    <template #header>
      <div class="avatar-card__heading">
        <h2 class="avatar-card__title">
          {{ t('settings.avatar.title') }}
        </h2>
        <p class="avatar-card__subtitle">
          {{ t('settings.avatar.subtitle') }}
        </p>
      </div>
    </template>

    <div class="avatar-card__content">
      <Transition name="fl-fade-slide">
        <FlAlert v-if="props.errorMessage" variant="error">
          {{ props.errorMessage }}
        </FlAlert>
      </Transition>

      <div class="avatar-card__row">
        <button
          type="button"
          class="avatar-card__preview"
          :disabled="isBusy"
          :aria-label="
            props.hasAvatar
              ? t('settings.avatar.changeAction')
              : t('settings.avatar.uploadAction')
          "
          @click="openFilePicker"
        >
          <img
            v-if="props.avatarUrl && !imageLoadError"
            :src="props.avatarUrl"
            :alt="t('settings.avatar.title')"
            class="avatar-card__img"
            @error="imageLoadError = true"
          />
          <User v-else :size="28" aria-hidden="true" />
          <span class="avatar-card__overlay" aria-hidden="true">
            <Camera :size="18" />
          </span>
        </button>

        <div class="avatar-card__actions-wrap">
          <div class="avatar-card__actions">
            <FlButton
              type="button"
              variant="secondary"
              size="sm"
              :loading="props.uploading || processing"
              :disabled="props.deleting || props.disabled"
              @click="openFilePicker"
            >
              <Upload
                v-if="!props.uploading && !processing"
                :size="14"
                aria-hidden="true"
              />
              <span>
                {{
                  props.uploading || processing
                    ? t('settings.avatar.uploading')
                    : props.hasAvatar
                      ? t('settings.avatar.changeAction')
                      : t('settings.avatar.uploadAction')
                }}
              </span>
            </FlButton>

            <FlButton
              v-if="props.hasAvatar"
              type="button"
              variant="ghost"
              size="sm"
              :loading="props.deleting"
              :disabled="props.uploading || processing || props.disabled"
              @click="handleDelete"
            >
              <Trash2 v-if="!props.deleting" :size="14" aria-hidden="true" />
              <span>
                {{
                  props.deleting
                    ? t('settings.avatar.removing')
                    : t('settings.avatar.removeAction')
                }}
              </span>
            </FlButton>
          </div>

          <p class="avatar-card__hint">
            {{ t('settings.avatar.hint') }}
          </p>
        </div>
      </div>

      <input
        ref="fileInputRef"
        type="file"
        class="avatar-card__file-input"
        accept="image/png,image/jpeg,image/webp,image/gif"
        @change="handleFileChange"
      />
    </div>
  </FlCard>
</template>

<style scoped>
.avatar-card__heading {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.avatar-card__title {
  font-size: 1rem;
  font-weight: 600;
  letter-spacing: -0.015em;
  color: var(--fl-fg-primary);
}

.avatar-card__subtitle {
  font-size: 0.8125rem;
  line-height: 1.55;
  color: var(--fl-fg-secondary);
  max-width: 600px;
}

.avatar-card__content {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-4);
}

.avatar-card__row {
  display: flex;
  align-items: center;
  gap: var(--fl-space-5);
  flex-wrap: wrap;
}

.avatar-card__preview {
  position: relative;
  width: 72px;
  height: 72px;
  flex-shrink: 0;
  border-radius: var(--fl-radius-full);
  border: 1px solid var(--fl-border-default);
  background-color: var(--fl-bg-subtle);
  color: var(--fl-fg-muted);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  cursor: pointer;
  transition:
    border-color var(--fl-transition-fast),
    color var(--fl-transition-fast);
}

.avatar-card__preview:hover:not(:disabled) {
  border-color: var(--fl-border-strong);
  color: var(--fl-fg-primary);
}

.avatar-card__preview:disabled {
  cursor: not-allowed;
  opacity: 0.6;
}

.avatar-card__img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.avatar-card__overlay {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  background-color: rgba(9, 9, 11, 0.48);
  color: #ffffff;
  opacity: 0;
  transition: opacity var(--fl-transition-fast);
}

.avatar-card__preview:hover:not(:disabled) .avatar-card__overlay,
.avatar-card__preview:focus-visible .avatar-card__overlay {
  opacity: 1;
}

.avatar-card__actions-wrap {
  display: flex;
  flex-direction: column;
  gap: var(--fl-space-2);
  min-width: 0;
}

.avatar-card__actions {
  display: flex;
  align-items: center;
  gap: var(--fl-space-2);
  flex-wrap: wrap;
}

.avatar-card__hint {
  margin: 0;
  font-size: 0.78125rem;
  line-height: 1.5;
  color: var(--fl-fg-muted);
}

.avatar-card__file-input {
  display: none;
}
</style>
