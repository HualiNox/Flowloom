package com.mewrix.flowloom.core.execution.host

import com.mewrix.flowloom.core.agent.AgentService
import com.mewrix.flowloom.core.agent.dto.response.AgentResponse
import com.mewrix.flowloom.core.agent.dto.response.AgentSnapshotResponse
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.database.DatabaseManager
import com.mewrix.flowloom.core.execution.ExecutionContext
import com.mewrix.flowloom.core.execution.ExecutionHostContributor
import com.mewrix.flowloom.core.script.HostFunction
import org.springframework.beans.factory.ObjectProvider
import org.springframework.core.io.ClassPathResource
import org.springframework.stereotype.Component

/**
 * 向工作流脚本注入已配对 Agent 设备实时状态与系统指标查询能力（`agents.list` / `agents.online` / `agents.default` / `agents.get`）。
 */
@Component
class AgentHostContributor(
    private val hostProperties: WorkflowHostProperties,
    private val databaseManager: DatabaseManager,
    private val agentServiceProvider: ObjectProvider<AgentService>
) : ExecutionHostContributor {

    override val order: Int = 50

    private val dtsContent: String by lazy {
        ClassPathResource(DTS_RESOURCE_PATH)
            .inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
    }

    override fun contributeBindings(context: ExecutionContext): Map<String, Any?> {
        if (!hostProperties.agents.enabled) {
            return emptyMap()
        }
        val agentsApi = linkedMapOf<String, Any?>(
            "list" to HostFunction { args ->
                val filter = args.getOrNull(0) as? Map<*, *>
                val onlineFilter = filter?.get("online") as? Boolean
                val tagFilter = filter?.get("tag")?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                val osFilter = filter?.get("os")?.toString()?.trim()?.takeIf { it.isNotEmpty() }

                queryAllAgents()
                    .filter { agent ->
                        (onlineFilter == null || agent.online == onlineFilter) &&
                                (tagFilter == null || agent.tag == tagFilter) &&
                                (osFilter == null || agent.os.equals(osFilter, ignoreCase = true))
                    }
                    .map { toAgentMap(it) }
            },
            "online" to HostFunction {
                queryAllAgents()
                    .filter { it.online }
                    .map { toAgentMap(it) }
            },
            "default" to HostFunction {
                if (!databaseManager.isInitialized()) {
                    return@HostFunction null
                }
                val service = agentServiceProvider.ifAvailable ?: return@HostFunction null
                service.getDefaultAgent().agent?.let { toAgentMap(it) }
            },
            "get" to HostFunction { args ->
                val agentId = args.getOrNull(0)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                if (!databaseManager.isInitialized()) {
                    return@HostFunction null
                }
                val service = agentServiceProvider.ifAvailable ?: return@HostFunction null
                val res = service.resolveExecutionAgent(agentId)
                if (res.errorCode == CommonErrorCode.OK && res.data != null) {
                    toAgentMap(res.data)
                } else {
                    null
                }
            }
        )
        return mapOf("agents" to agentsApi)
    }

    override fun contributeTypeDeclarations(): String? =
        if (hostProperties.agents.enabled) dtsContent else null

    private fun queryAllAgents(): List<AgentResponse> {
        if (!databaseManager.isInitialized()) {
            return emptyList()
        }
        val service = agentServiceProvider.ifAvailable ?: return emptyList()
        return service.listAgents().agents
    }

    private fun toAgentMap(agent: AgentResponse): Map<String, Any?> = linkedMapOf(
        "id" to agent.id,
        "hostname" to agent.hostname,
        "tag" to agent.tag,
        "agentVersion" to agent.agentVersion,
        "os" to agent.os,
        "arch" to agent.arch,
        "isDefault" to agent.isDefault,
        "online" to agent.online,
        "transport" to agent.transport.name,
        "lastHeartbeatAt" to agent.lastHeartbeatAt?.toString(),
        "snapshot" to agent.snapshot?.let { toSnapshotMap(it) }
    )

    private fun toSnapshotMap(snapshot: AgentSnapshotResponse): Map<String, Any?> {
        val memUsage = if (snapshot.memoryTotalBytes > 0) {
            (snapshot.memoryUsedBytes.toDouble() / snapshot.memoryTotalBytes.toDouble()) * 100.0
        } else {
            0.0
        }
        val diskUsage = if (snapshot.diskTotalBytes > 0) {
            (snapshot.diskUsedBytes.toDouble() / snapshot.diskTotalBytes.toDouble()) * 100.0
        } else {
            0.0
        }
        return linkedMapOf(
            "cpuUsagePercent" to snapshot.cpuUsagePercent,
            "memoryTotalBytes" to snapshot.memoryTotalBytes,
            "memoryUsedBytes" to snapshot.memoryUsedBytes,
            "memoryUsagePercent" to memUsage,
            "diskTotalBytes" to snapshot.diskTotalBytes,
            "diskUsedBytes" to snapshot.diskUsedBytes,
            "diskUsagePercent" to diskUsage,
            "processCount" to snapshot.processCount,
            "networkRxBytes" to snapshot.networkRxBytes,
            "networkTxBytes" to snapshot.networkTxBytes,
            "networkRxRateBps" to snapshot.networkRxRateBps,
            "networkTxRateBps" to snapshot.networkTxRateBps,
            "updatedAt" to snapshot.updatedAt?.toString()
        )
    }

    companion object {
        private const val DTS_RESOURCE_PATH = "workflow/host-dts/agents.d.ts"
    }
}
