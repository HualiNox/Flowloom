package com.mewrix.flowloom.core.bootstrap.instance

import com.mewrix.flowloom.core.common.http.ErrorCode

/**
 * 实例 URL 配置与可达性探测相关的业务错误码及国际化消息键。
 *
 * @property messageKey 国际化资源文件中的消息键
 */
enum class InstanceErrorCode(
    private val messageKey: String
) : ErrorCode {
    /** 实例 URL 格式非法（协议仅支持 http/https、缺少主机、含认证信息或查询参数等） */
    INSTANCE_INVALID_URL("instance.invalid_url"),

    /** 后端无法通过该 URL 建立连接，或服务端返回非 2xx / 重定向响应 */
    INSTANCE_URL_UNREACHABLE("instance.url_unreachable"),

    /** 通过 HTTPS 请求该 URL 时发生 TLS 握手或证书校验失败 */
    INSTANCE_URL_TLS_FAILED("instance.url_tls_failed"),

    /** 目标 URL 可连通但未命中当前 Flowloom 后端实例（如反向代理未正确转发 `/api/`） */
    INSTANCE_URL_MISMATCH("instance.url_mismatch");

    /**
     * 获取业务错误码名称。
     *
     * @return 枚举名称
     */
    override fun getCode(): String = this.name

    /**
     * 获取国际化消息键。
     *
     * @return 消息键
     */
    override fun getMessageKey(): String = this.messageKey
}
