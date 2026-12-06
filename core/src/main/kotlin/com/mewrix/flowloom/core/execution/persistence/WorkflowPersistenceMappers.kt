package com.mewrix.flowloom.core.execution.persistence

import org.apache.ibatis.annotations.Delete
import org.apache.ibatis.annotations.Insert
import org.apache.ibatis.annotations.Mapper
import org.apache.ibatis.annotations.Param
import org.apache.ibatis.annotations.Select
import org.apache.ibatis.annotations.Update
import java.time.Instant

/**
 * `workflow_definition` 表 MyBatis Mapper。
 */
@Mapper
interface WorkflowDefinitionMapper {

    @Insert(
        """
        INSERT INTO workflow_definition (
            id,
            name,
            script,
            agent_id,
            agent_tags_json,
            trigger_type,
            trigger_config_json,
            overlap_policy,
            max_concurrent_runs,
            enabled,
            limits_json,
            default_bindings_json,
            metadata_json,
            created_at,
            updated_at
        )
        VALUES (
            #{id},
            #{name},
            #{script},
            #{agentId},
            #{agentTagsJson},
            #{triggerType},
            #{triggerConfigJson},
            #{overlapPolicy},
            #{maxConcurrentRuns},
            #{enabled},
            #{limitsJson},
            #{defaultBindingsJson},
            #{metadataJson},
            #{createdAt},
            #{updatedAt}
        )
        ON CONFLICT (id) DO UPDATE SET
            name = EXCLUDED.name,
            script = EXCLUDED.script,
            agent_id = EXCLUDED.agent_id,
            agent_tags_json = EXCLUDED.agent_tags_json,
            trigger_type = EXCLUDED.trigger_type,
            trigger_config_json = EXCLUDED.trigger_config_json,
            overlap_policy = EXCLUDED.overlap_policy,
            max_concurrent_runs = EXCLUDED.max_concurrent_runs,
            enabled = EXCLUDED.enabled,
            limits_json = EXCLUDED.limits_json,
            default_bindings_json = EXCLUDED.default_bindings_json,
            metadata_json = EXCLUDED.metadata_json,
            updated_at = EXCLUDED.updated_at
        """
    )
    fun upsertDefinition(entity: WorkflowDefinitionEntity): Int

    @Update(
        """
        UPDATE workflow_definition
        SET enabled = #{enabled},
            updated_at = #{updatedAt}
        WHERE id = #{id}
        """
    )
    fun updateEnabled(
        @Param("id") id: String,
        @Param("enabled") enabled: Boolean,
        @Param("updatedAt") updatedAt: Instant
    ): Int

    @Update(
        """
        UPDATE workflow_definition
        SET next_run_number = #{nextRunNumber},
            total_runs = #{totalRuns},
            succeeded_runs = #{succeededRuns},
            failed_runs = #{failedRuns},
            cancelled_runs = #{cancelledRuns},
            skipped_runs = #{skippedRuns},
            has_last_succeeded_output = #{hasLastSucceededOutput},
            last_succeeded_output_json = #{lastSucceededOutputJson},
            last_changed_output_json = #{lastChangedOutputJson},
            last_changed_at = #{lastChangedAt},
            updated_at = #{updatedAt}
        WHERE id = #{id}
        """
    )
    fun updateCounters(entity: WorkflowDefinitionEntity): Int

    @Update(
        """
        UPDATE workflow_definition
        SET failed_runs = failed_runs + 1,
            updated_at = #{updatedAt}
        WHERE id = #{id}
        """
    )
    fun incrementFailedRuns(
        @Param("id") id: String,
        @Param("updatedAt") updatedAt: Instant
    ): Int

    @Update(
        """
        UPDATE workflow_definition
        SET skipped_runs = skipped_runs + 1,
            updated_at = #{updatedAt}
        WHERE id = #{id}
        """
    )
    fun incrementSkippedRuns(
        @Param("id") id: String,
        @Param("updatedAt") updatedAt: Instant
    ): Int

    @Delete(
        """
        DELETE FROM workflow_definition
        WHERE id = #{id}
        """
    )
    fun deleteById(@Param("id") id: String): Int

    @Select(
        """
        SELECT id,
               name,
               script,
               agent_id AS agentId,
               agent_tags_json AS agentTagsJson,
               trigger_type AS triggerType,
               trigger_config_json AS triggerConfigJson,
               overlap_policy AS overlapPolicy,
               max_concurrent_runs AS maxConcurrentRuns,
               enabled,
               limits_json AS limitsJson,
               default_bindings_json AS defaultBindingsJson,
               metadata_json AS metadataJson,
               next_run_number AS nextRunNumber,
               total_runs AS totalRuns,
               succeeded_runs AS succeededRuns,
               failed_runs AS failedRuns,
               cancelled_runs AS cancelledRuns,
               skipped_runs AS skippedRuns,
               has_last_succeeded_output AS hasLastSucceededOutput,
               last_succeeded_output_json AS lastSucceededOutputJson,
               last_changed_output_json AS lastChangedOutputJson,
               last_changed_at AS lastChangedAt,
               created_at AS createdAt,
               updated_at AS updatedAt
        FROM workflow_definition
        ORDER BY created_at ASC, id ASC
        """
    )
    fun findAll(): List<WorkflowDefinitionEntity>
}

/**
 * `workflow_run` 表 MyBatis Mapper。
 */
@Mapper
interface WorkflowRunMapper {

    @Insert(
        """
        INSERT INTO workflow_run (
            run_id,
            task_id,
            run_number,
            message,
            agent_id,
            agent_hostname,
            agent_tags_json,
            trigger_source,
            status,
            started_at,
            finished_at,
            duration_ms,
            instructions_executed,
            output_json,
            output_changed,
            logs_json,
            steps_json,
            error_code,
            error_message,
            chain_depth,
            trigger_event_json
        )
        VALUES (
            #{runId},
            #{taskId},
            #{runNumber},
            #{message},
            #{agentId},
            #{agentHostname},
            #{agentTagsJson},
            #{triggerSource},
            #{status},
            #{startedAt},
            #{finishedAt},
            #{durationMs},
            #{instructionsExecuted},
            #{outputJson},
            #{outputChanged},
            #{logsJson},
            #{stepsJson},
            #{errorCode},
            #{errorMessage},
            #{chainDepth},
            #{triggerEventJson}
        )
        ON CONFLICT (run_id) DO UPDATE SET
            message = EXCLUDED.message,
            agent_id = EXCLUDED.agent_id,
            agent_hostname = EXCLUDED.agent_hostname,
            agent_tags_json = EXCLUDED.agent_tags_json,
            status = EXCLUDED.status,
            finished_at = EXCLUDED.finished_at,
            duration_ms = EXCLUDED.duration_ms,
            instructions_executed = EXCLUDED.instructions_executed,
            output_json = EXCLUDED.output_json,
            output_changed = EXCLUDED.output_changed,
            logs_json = EXCLUDED.logs_json,
            steps_json = EXCLUDED.steps_json,
            error_code = EXCLUDED.error_code,
            error_message = EXCLUDED.error_message
        """
    )
    fun upsertRun(entity: WorkflowRunEntity): Int

    @Select(
        """
        SELECT run_id AS runId,
               task_id AS taskId,
               run_number AS runNumber,
               message,
               agent_id AS agentId,
               agent_hostname AS agentHostname,
               agent_tags_json AS agentTagsJson,
               trigger_source AS triggerSource,
               status,
               started_at AS startedAt,
               finished_at AS finishedAt,
               duration_ms AS durationMs,
               instructions_executed AS instructionsExecuted,
               output_json AS outputJson,
               output_changed AS outputChanged,
               logs_json AS logsJson,
               steps_json AS stepsJson,
               error_code AS errorCode,
               error_message AS errorMessage,
               chain_depth AS chainDepth,
               trigger_event_json AS triggerEventJson
        FROM workflow_run
        WHERE run_id = #{runId}
        """
    )
    fun findByRunId(@Param("runId") runId: String): WorkflowRunEntity?

    @Select(
        """
        SELECT run_id AS runId,
               task_id AS taskId,
               run_number AS runNumber,
               message,
               agent_id AS agentId,
               agent_hostname AS agentHostname,
               agent_tags_json AS agentTagsJson,
               trigger_source AS triggerSource,
               status,
               started_at AS startedAt,
               finished_at AS finishedAt,
               duration_ms AS durationMs,
               instructions_executed AS instructionsExecuted,
               output_json AS outputJson,
               output_changed AS outputChanged,
               logs_json AS logsJson,
               steps_json AS stepsJson,
               error_code AS errorCode,
               error_message AS errorMessage,
               chain_depth AS chainDepth,
               trigger_event_json AS triggerEventJson
        FROM workflow_run
        WHERE task_id = #{taskId}
        ORDER BY run_number DESC
        LIMIT #{limit}
        """
    )
    fun findRecentByTaskId(
        @Param("taskId") taskId: String,
        @Param("limit") limit: Int
    ): List<WorkflowRunEntity>

    @Select(
        """
        <script>
        SELECT run_id AS runId,
               task_id AS taskId,
               run_number AS runNumber,
               message,
               agent_id AS agentId,
               agent_hostname AS agentHostname,
               agent_tags_json AS agentTagsJson,
               trigger_source AS triggerSource,
               status,
               started_at AS startedAt,
               finished_at AS finishedAt,
               duration_ms AS durationMs,
               instructions_executed AS instructionsExecuted,
               output_json AS outputJson,
               output_changed AS outputChanged,
               logs_json AS logsJson,
               steps_json AS stepsJson,
               error_code AS errorCode,
               error_message AS errorMessage,
               chain_depth AS chainDepth,
               trigger_event_json AS triggerEventJson
        FROM workflow_run
        WHERE status IN
        <foreach collection="statuses" item="s" open="(" separator="," close=")">
            #{s}
        </foreach>
        </script>
        """
    )
    fun findByStatuses(@Param("statuses") statuses: List<String>): List<WorkflowRunEntity>
}

/**
 * `workflow_run_log` 表 MyBatis Mapper。
 */
@Mapper
interface WorkflowRunLogMapper {

    @Insert(
        """
        <script>
        INSERT INTO workflow_run_log (run_id, seq, step_index, stream, text, timestamp)
        VALUES
        <foreach collection="chunks" item="c" separator=",">
            (#{c.runId}, #{c.seq}, #{c.stepIndex}, #{c.stream}, #{c.text}, #{c.timestamp})
        </foreach>
        ON CONFLICT (run_id, seq) DO NOTHING
        </script>
        """
    )
    fun insertBatchIgnoreConflict(@Param("chunks") chunks: List<WorkflowRunLogEntity>): Int

    @Select(
        """
        <script>
        SELECT run_id AS runId,
               seq,
               step_index AS stepIndex,
               stream,
               text,
               timestamp
        FROM workflow_run_log
        WHERE run_id = #{runId}
          AND seq &gt; #{afterSeq}
        <if test="stepIndex != null">
          AND step_index = #{stepIndex}
        </if>
        ORDER BY seq ASC
        </script>
        """
    )
    fun findByRunId(
        @Param("runId") runId: String,
        @Param("afterSeq") afterSeq: Long,
        @Param("stepIndex") stepIndex: Int?
    ): List<WorkflowRunLogEntity>
}
