package com.mewrix.flowloom.core.agent.mapper

import com.mewrix.flowloom.core.agent.entity.AgentSnapshot
import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Mapper
import org.apache.ibatis.annotations.Param
import org.apache.ibatis.annotations.Select

/**
 * `agent_snapshot` 表的 MyBatis Mapper。
 */
@Mapper
interface AgentSnapshotMapper {
    /**
     * 写入或覆盖更新指定 Agent 的最新运行态系统快照。
     *
     * @param snapshot 系统状态快照实体
     * @return 受影响的行数
     */
    @Insert(
        """
        INSERT INTO agent_snapshot (
            agent_id,
            cpu_usage_percent,
            memory_total_bytes,
            memory_used_bytes,
            disk_total_bytes,
            disk_used_bytes,
            process_count,
            network_rx_bytes,
            network_tx_bytes,
            network_rx_rate_bps,
            network_tx_rate_bps,
            updated_at
        )
        VALUES (
            #{agentId},
            #{cpuUsagePercent},
            #{memoryTotalBytes},
            #{memoryUsedBytes},
            #{diskTotalBytes},
            #{diskUsedBytes},
            #{processCount},
            #{networkRxBytes},
            #{networkTxBytes},
            #{networkRxRateBps},
            #{networkTxRateBps},
            #{updatedAt}
        )
        ON CONFLICT (agent_id) DO UPDATE SET
            cpu_usage_percent = EXCLUDED.cpu_usage_percent,
            memory_total_bytes = EXCLUDED.memory_total_bytes,
            memory_used_bytes = EXCLUDED.memory_used_bytes,
            disk_total_bytes = EXCLUDED.disk_total_bytes,
            disk_used_bytes = EXCLUDED.disk_used_bytes,
            process_count = EXCLUDED.process_count,
            network_rx_bytes = EXCLUDED.network_rx_bytes,
            network_tx_bytes = EXCLUDED.network_tx_bytes,
            network_rx_rate_bps = EXCLUDED.network_rx_rate_bps,
            network_tx_rate_bps = EXCLUDED.network_tx_rate_bps,
            updated_at = EXCLUDED.updated_at
        """
    )
    fun upsert(snapshot: AgentSnapshot): Int

    /**
     * 按 Agent 唯一标识查询最新系统快照。
     *
     * @param agentId Agent 唯一标识
     * @return 快照实体；尚未上报心跳快照时返回 null
     */
    @Select(
        """
        SELECT agent_id AS agentId,
               cpu_usage_percent AS cpuUsagePercent,
               memory_total_bytes AS memoryTotalBytes,
               memory_used_bytes AS memoryUsedBytes,
               disk_total_bytes AS diskTotalBytes,
               disk_used_bytes AS diskUsedBytes,
               process_count AS processCount,
               network_rx_bytes AS networkRxBytes,
               network_tx_bytes AS networkTxBytes,
               network_rx_rate_bps AS networkRxRateBps,
               network_tx_rate_bps AS networkTxRateBps,
               updated_at AS updatedAt
        FROM agent_snapshot
        WHERE agent_id = #{agentId}
        """
    )
    fun findByAgentId(@Param("agentId") agentId: String): AgentSnapshot?

    /**
     * 查询所有已注册 Agent 的最新系统快照。
     *
     * @return 快照实体列表
     */
    @Select(
        """
        SELECT agent_id AS agentId,
               cpu_usage_percent AS cpuUsagePercent,
               memory_total_bytes AS memoryTotalBytes,
               memory_used_bytes AS memoryUsedBytes,
               disk_total_bytes AS diskTotalBytes,
               disk_used_bytes AS diskUsedBytes,
               process_count AS processCount,
               network_rx_bytes AS networkRxBytes,
               network_tx_bytes AS networkTxBytes,
               network_rx_rate_bps AS networkRxRateBps,
               network_tx_rate_bps AS networkTxRateBps,
               updated_at AS updatedAt
        FROM agent_snapshot
        """
    )
    fun findAll(): List<AgentSnapshot>
}
