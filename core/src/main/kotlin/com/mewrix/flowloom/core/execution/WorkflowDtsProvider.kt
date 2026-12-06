package com.mewrix.flowloom.core.execution

import com.mewrix.flowloom.core.execution.dto.WorkflowDtsLibraryDto
import com.mewrix.flowloom.core.execution.dto.WorkflowRuntimeDtsResponse
import org.springframework.beans.factory.ObjectProvider
import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import org.springframework.stereotype.Service
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * 工作流脚本运行时 TypeScript 类型声明（`.d.ts`）组装与下发服务：
 * - 核心声明以资源文件形式存放于 classpath 的 workflow/dts 目录（后缀 .d.ts），按文件名排序后统一下发给前端 Monaco Editor；
 * - 自动收集并按序合并所有 [ExecutionHostContributor] 声明的扩展宿主 API 类型，便于后续 Kotlin 接口能力自动暴露给工作流脚本。
 */
@Service
class WorkflowDtsProvider(
    private val contributorProvider: ObjectProvider<ExecutionHostContributor>
) {

    /** 内置资源声明（进程内只读一次） */
    private val coreLibs: List<WorkflowDtsLibraryDto> by lazy { loadCoreLibs() }

    /**
     * 构建当前 Core 实例全量工作流运行时 `.d.ts` 声明集合及内容指纹版本。
     */
    fun buildRuntimeDts(): WorkflowRuntimeDtsResponse {
        val libs = ArrayList<WorkflowDtsLibraryDto>(coreLibs)

        val contributors = contributorProvider.orderedStream()
            .toList()
            .sortedBy { it.order }

        contributors.forEachIndexed { index, contributor ->
            val fragment = contributor.contributeTypeDeclarations()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return@forEachIndexed
            val simpleName = contributor::class.simpleName
                ?.replace(Regex("[^a-zA-Z0-9_-]"), "")
                ?.takeIf { it.isNotEmpty() }
                ?: "ext"
            libs.add(
                WorkflowDtsLibraryDto(
                    filePath = "file:///flowloom-host-$index-$simpleName.d.ts",
                    content = fragment
                )
            )
        }

        return WorkflowRuntimeDtsResponse(
            version = computeVersion(libs),
            libs = libs
        )
    }

    private fun loadCoreLibs(): List<WorkflowDtsLibraryDto> =
        PathMatchingResourcePatternResolver()
            .getResources(CORE_DTS_PATTERN)
            .filter { it.filename?.endsWith(".d.ts") == true }
            .sortedBy { it.filename }
            .map { resource ->
                WorkflowDtsLibraryDto(
                    filePath = "file:///${resource.filename}",
                    content = resource.inputStream.use { String(it.readBytes(), StandardCharsets.UTF_8) }
                )
            }

    private fun computeVersion(libs: List<WorkflowDtsLibraryDto>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (lib in libs) {
            digest.update(lib.filePath.toByteArray(StandardCharsets.UTF_8))
            digest.update('\n'.code.toByte())
            digest.update(lib.content.toByteArray(StandardCharsets.UTF_8))
            digest.update('\n'.code.toByte())
        }
        return digest.digest().take(8).joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val CORE_DTS_PATTERN = "classpath:workflow/dts/*.d.ts"
    }
}
