package com.mewrix.flowloom.core.user

import com.mewrix.flowloom.core.common.Result
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 管理员头像图片校验与安全转码器：
 * - 拒绝空文件、超限文件与像素炸弹；
 * - 仅允许常规位图格式（PNG / JPEG / GIF / BMP），不信任客户端扩展名与 Content-Type；
 * - 统一缩放至不超过 512x512 并重编码为纯净 PNG，剥离 EXIF 等元数据与潜在夹带载荷。
 */
@Component
class AvatarImageProcessor {
    companion object {
        const val MAX_AVATAR_MB = 2
        const val MAX_AVATAR_BYTES = MAX_AVATAR_MB * 1024 * 1024
        private const val MAX_SOURCE_DIMENSION = 4096
        private const val MAX_SOURCE_PIXELS = 16_777_216L
        private const val MAX_TARGET_DIMENSION = 512
        private val SUPPORTED_FORMATS = setOf("png", "jpeg", "jpg", "gif", "bmp")
    }

    private val log = LoggerFactory.getLogger(AvatarImageProcessor::class.java)

    /**
     * 校验上传的图片字节流并重编码为规范化 PNG 字节数组。
     */
    fun process(rawBytes: ByteArray): Result<ByteArray> {
        if (rawBytes.isEmpty()) {
            return Result.error(UserErrorCode.INVALID_AVATAR_FILE)
        }
        if (rawBytes.size > MAX_AVATAR_BYTES) {
            return Result.error(UserErrorCode.AVATAR_TOO_LARGE, MAX_AVATAR_MB)
        }

        val sourceImage = try {
            decodeSafely(rawBytes)
        } catch (ex: Exception) {
            log.debug("Failed to decode uploaded avatar image", ex)
            null
        } ?: return Result.error(UserErrorCode.INVALID_AVATAR_FILE)

        val (targetWidth, targetHeight) = calculateTargetSize(sourceImage.width, sourceImage.height)
        val normalized = BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_ARGB)
        val graphics = normalized.createGraphics()
        try {
            graphics.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BICUBIC
            )
            graphics.setRenderingHint(
                RenderingHints.KEY_RENDERING,
                RenderingHints.VALUE_RENDER_QUALITY
            )
            graphics.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON
            )
            graphics.drawImage(sourceImage, 0, 0, targetWidth, targetHeight, null)
        } finally {
            graphics.dispose()
        }

        val output = ByteArrayOutputStream()
        if (!ImageIO.write(normalized, "png", output)) {
            return Result.error(UserErrorCode.INVALID_AVATAR_FILE)
        }
        val encoded = output.toByteArray()
        if (encoded.isEmpty() || encoded.size > MAX_AVATAR_BYTES) {
            return Result.error(UserErrorCode.AVATAR_TOO_LARGE, MAX_AVATAR_MB)
        }
        return Result.success(encoded)
    }

    private fun decodeSafely(rawBytes: ByteArray): BufferedImage? {
        ImageIO.createImageInputStream(ByteArrayInputStream(rawBytes)).use { imageStream ->
            if (imageStream == null) {
                return null
            }
            val readers = ImageIO.getImageReaders(imageStream)
            if (!readers.hasNext()) {
                return null
            }
            val reader = readers.next()
            try {
                val formatName = reader.formatName?.lowercase() ?: return null
                if (formatName !in SUPPORTED_FORMATS) {
                    return null
                }
                reader.setInput(imageStream, true, true)
                val width = reader.getWidth(0)
                val height = reader.getHeight(0)
                if (width <= 0 || height <= 0) {
                    return null
                }
                if (width > MAX_SOURCE_DIMENSION || height > MAX_SOURCE_DIMENSION) {
                    return null
                }
                if (width.toLong() * height.toLong() > MAX_SOURCE_PIXELS) {
                    return null
                }
                return reader.read(0, reader.defaultReadParam)
            } finally {
                reader.dispose()
            }
        }
    }

    private fun calculateTargetSize(width: Int, height: Int): Pair<Int, Int> {
        val largest = max(width, height)
        if (largest <= MAX_TARGET_DIMENSION) {
            return width to height
        }
        val scale = MAX_TARGET_DIMENSION.toDouble() / largest.toDouble()
        val targetWidth = (width * scale).roundToInt().coerceAtLeast(1)
        val targetHeight = (height * scale).roundToInt().coerceAtLeast(1)
        return targetWidth to targetHeight
    }
}
