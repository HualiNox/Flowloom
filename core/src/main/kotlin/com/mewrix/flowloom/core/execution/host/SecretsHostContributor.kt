package com.mewrix.flowloom.core.execution.host

import com.mewrix.flowloom.core.execution.ExecutionContext
import com.mewrix.flowloom.core.execution.ExecutionHostContributor
import com.mewrix.flowloom.core.script.HostFunction
import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Component

/**
 * 向工作流脚本注入只读 `secrets` 加密密钥库访问能力。
 */
@Component
class SecretsHostContributor(
    private val hostProperties: WorkflowHostProperties,
    private val secretService: WorkflowSecretService
) : ExecutionHostContributor {

    override val order: Int = 40

    private val dtsContent: String by lazy {
        ClassPathResource(DTS_RESOURCE_PATH)
            .inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
    }

    override fun contributeBindings(context: ExecutionContext): Map<String, Any?> {
        if (!hostProperties.secrets.enabled) {
            return emptyMap()
        }
        val secretsApi = linkedMapOf<String, Any?>(
            "get" to HostFunction { args ->
                val name = requireName(args.getOrNull(0), "secrets.get")
                secretService.getSecretValue(name)
            },
            "require" to HostFunction { args ->
                val name = requireName(args.getOrNull(0), "secrets.require")
                secretService.getSecretValue(name)
                    ?: throw IllegalStateException("Required workflow secret '$name' is not configured")
            },
            "has" to HostFunction { args ->
                val name = requireName(args.getOrNull(0), "secrets.has")
                secretService.hasSecret(name)
            },
            "names" to HostFunction {
                secretService.listSecretNames()
            }
        )
        return mapOf("secrets" to secretsApi)
    }

    override fun contributeTypeDeclarations(): String? =
        if (hostProperties.secrets.enabled) dtsContent else null

    private fun requireName(raw: Any?, label: String): String {
        val name = raw?.toString()?.trim()
        if (name.isNullOrEmpty()) {
            throw IllegalArgumentException("$label(name) requires a non-empty secret name")
        }
        return name
    }

    companion object {
        private const val DTS_RESOURCE_PATH = "workflow/host-dts/secrets.d.ts"
    }
}
