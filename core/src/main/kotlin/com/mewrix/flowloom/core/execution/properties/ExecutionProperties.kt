package com.mewrix.flowloom.core.execution.properties

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Core 编排执行引擎基础配置。
 *
 * @property maxConcurrentRuns 全局最大并发执行运行数（虚拟线程许可上限）
 * @property defaultMaxConcurrentPerTask 任务启用并行策略时的默认单任务并发上限
 * @property historyCapacityPerTask 每个任务在内存中保留的最近执行历史条数
 * @property minIntervalMs 高频轮询/定时间隔触发器允许的最小周期（毫秒）
 * @property schedulerPoolSize 定时触发器分发线程池大小（仅做轻量异步派发，不阻塞执行）
 * @property maxEventChainDepth `emitEvent` / `triggerTask` 级联触发允许的最大调用链深度（防环路风暴）
 */
@ConfigurationProperties(prefix = "flowloom.execution")
data class ExecutionProperties(
    val maxConcurrentRuns: Int = 64,
    val defaultMaxConcurrentPerTask: Int = 4,
    val historyCapacityPerTask: Int = 50,
    val minIntervalMs: Long = 50L,
    val schedulerPoolSize: Int = 2,
    val maxEventChainDepth: Int = 8
) {
    init {
        require(maxConcurrentRuns > 0) {
            "flowloom.execution.max-concurrent-runs must be positive"
        }
        require(defaultMaxConcurrentPerTask > 0) {
            "flowloom.execution.default-max-concurrent-per-task must be positive"
        }
        require(historyCapacityPerTask >= 0) {
            "flowloom.execution.history-capacity-per-task must be non-negative"
        }
        require(minIntervalMs > 0) {
            "flowloom.execution.min-interval-ms must be positive"
        }
        require(schedulerPoolSize > 0) {
            "flowloom.execution.scheduler-pool-size must be positive"
        }
        require(maxEventChainDepth > 0) {
            "flowloom.execution.max-event-chain-depth must be positive"
        }
    }
}
