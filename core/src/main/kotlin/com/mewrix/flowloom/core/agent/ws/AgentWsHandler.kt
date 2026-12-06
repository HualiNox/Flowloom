package com.mewrix.flowloom.core.agent.ws

import com.mewrix.flowloom.core.agent.AgentErrorCode
import com.mewrix.flowloom.core.agent.AgentService
import com.mewrix.flowloom.core.agent.crypto.AgentWsCryptoSession
import com.mewrix.flowloom.core.agent.dto.request.AgentHeartbeatRequest
import com.mewrix.flowloom.core.agent.dto.request.UpdateAgentMetadataRequest
import com.mewrix.flowloom.core.agent.terminal.AgentTerminalRelayService
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import com.mewrix.flowloom.core.execution.AgentWorkflowRelayService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.socket.BinaryMessage
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.PongMessage
import org.springframework.web.socket.TextMessage
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.handler.AbstractWebSocketHandler
import tools.jackson.databind.ObjectMapper

/**
 * Agent 主 WebSocket 连接处理器。
 *
 * 负责解密 Agent 上行二进制帧、将 `heartbeat` 与 `metadata` 请求路由至 [AgentService] 并回传加密 ACK 帧，
 * 将远程登录终端帧转发至 [AgentTerminalRelayService]，以及将远端工作流执行上报、实时日志与宿主 RPC 帧路由至 [AgentWorkflowRelayService]。
 */
@Component
class AgentWsHandler(
    private val agentWsRegistry: AgentWsRegistry,
    private val agentService: AgentService,
    private val agentTerminalRelayService: AgentTerminalRelayService,
    private val agentWorkflowRelayService: AgentWorkflowRelayService,
    private val objectMapper: ObjectMapper
) : AbstractWebSocketHandler() {

    private val log = LoggerFactory.getLogger(AgentWsHandler::class.java)

    companion object {
        private val CLOSE_AGENT_NOT_FOUND = CloseStatus(4004, "AGENT_NOT_FOUND")
    }

    override fun afterConnectionEstablished(session: WebSocketSession) {
        val agentId = session.attributes[AgentWsHandshakeInterceptor.ATTR_AGENT_ID] as? String
        val crypto = session.attributes[AgentWsHandshakeInterceptor.ATTR_CRYPTO_SESSION] as? AgentWsCryptoSession
        if (agentId == null || crypto == null) {
            session.close(CloseStatus.SERVER_ERROR)
            return
        }

        agentWsRegistry.register(agentId, session, crypto)
        log.info("Agent WebSocket connected: agentId={}, sessionId={}", agentId, session.id)
    }

    override fun handleBinaryMessage(session: WebSocketSession, message: BinaryMessage) {
        val agentId = session.attributes[AgentWsHandshakeInterceptor.ATTR_AGENT_ID] as? String ?: return
        val active = agentWsRegistry.getActive(agentId)
        if (active == null || active.session.id != session.id) {
            return
        }

        val payloadBuffer = message.payload
        val frameBytes = ByteArray(payloadBuffer.remaining())
        payloadBuffer.get(frameBytes)

        val plaintext = active.cryptoSession.decryptClientFrame(frameBytes)
        if (plaintext == null) {
            log.warn("Rejected invalid or replayed WS frame from agent {}", agentId)
            closeAndUnregister(agentId, session, CloseStatus.POLICY_VIOLATION)
            return
        }

        active.touch()

        val clientFrame = try {
            objectMapper.readValue(plaintext, AgentWsClientFrame::class.java)
        } catch (ex: Exception) {
            log.debug("Failed to deserialize WS frame from agent {}", agentId, ex)
            sendFrame(
                active,
                AgentWsServerFrame(
                    type = "error",
                    ok = false,
                    code = CommonErrorCode.BAD_REQUEST.getCode()
                )
            )
            return
        }

        when (clientFrame.type) {
            "heartbeat" -> handleHeartbeat(agentId, active, session, clientFrame)
            "metadata" -> handleMetadata(agentId, active, session, clientFrame)
            "terminal_opened" -> agentTerminalRelayService.handleAgentTerminalOpened(
                agentId = agentId,
                agentWsSessionId = session.id,
                sessionId = clientFrame.sessionId ?: clientFrame.id,
                ok = clientFrame.ok == true,
                code = clientFrame.code,
                message = clientFrame.message
            )

            "terminal_output" -> agentTerminalRelayService.handleAgentTerminalOutput(
                agentId = agentId,
                agentWsSessionId = session.id,
                sessionId = clientFrame.sessionId,
                dataB64 = clientFrame.dataB64
            )

            "terminal_closed" -> agentTerminalRelayService.handleAgentTerminalClosed(
                agentId = agentId,
                agentWsSessionId = session.id,
                sessionId = clientFrame.sessionId,
                exitCode = clientFrame.exitCode,
                reason = clientFrame.reason
            )

            "workflow_step" -> agentWorkflowRelayService.handleWorkflowStep(
                agentId = agentId,
                agentWsSessionId = session.id,
                frame = clientFrame
            )

            "workflow_log" -> agentWorkflowRelayService.handleWorkflowLog(
                agentId = agentId,
                agentWsSessionId = session.id,
                frame = clientFrame
            )

            "workflow_host_call" -> agentWorkflowRelayService.handleWorkflowHostCall(
                agentId = agentId,
                agentWsSessionId = session.id,
                frame = clientFrame
            )

            "workflow_result" -> agentWorkflowRelayService.handleWorkflowResult(
                agentId = agentId,
                agentWsSessionId = session.id,
                frame = clientFrame
            )

            "ping" -> sendFrame(active, AgentWsServerFrame(type = "pong", id = clientFrame.id, ok = true))
            else -> sendFrame(
                active,
                AgentWsServerFrame(
                    type = "error",
                    id = clientFrame.id,
                    ok = false,
                    code = CommonErrorCode.BAD_REQUEST.getCode()
                )
            )
        }
    }

    override fun handleTextMessage(session: WebSocketSession, message: TextMessage) {
        val agentId = session.attributes[AgentWsHandshakeInterceptor.ATTR_AGENT_ID] as? String
        log.warn("Rejected unexpected plaintext WS message from agent {}", agentId ?: session.id)
        if (agentId != null) {
            closeAndUnregister(agentId, session, CloseStatus.NOT_ACCEPTABLE)
        } else if (session.isOpen) {
            session.close(CloseStatus.NOT_ACCEPTABLE)
        }
    }

    override fun handlePongMessage(session: WebSocketSession, message: PongMessage) {
        val agentId = session.attributes[AgentWsHandshakeInterceptor.ATTR_AGENT_ID] as? String ?: return
        agentWsRegistry.touch(agentId, session.id)
    }

    override fun handleTransportError(session: WebSocketSession, exception: Throwable) {
        val agentId = session.attributes[AgentWsHandshakeInterceptor.ATTR_AGENT_ID] as? String
        log.debug("Agent WebSocket transport error: agentId={}, sessionId={}", agentId, session.id, exception)
        if (agentId != null) {
            agentWsRegistry.unregister(agentId, session.id, CloseStatus.SERVER_ERROR)
        }
    }

    override fun afterConnectionClosed(session: WebSocketSession, status: CloseStatus) {
        val agentId = session.attributes[AgentWsHandshakeInterceptor.ATTR_AGENT_ID] as? String ?: return
        agentWsRegistry.unregister(agentId, session.id, status)
        log.info(
            "Agent WebSocket closed: agentId={}, sessionId={}, code={}, reason={}",
            agentId,
            session.id,
            status.code,
            status.reason
        )
    }

    private fun handleHeartbeat(
        agentId: String,
        active: AgentWsRegistry.ActiveAgentSession,
        session: WebSocketSession,
        frame: AgentWsClientFrame
    ) {
        val fingerprint = frame.fingerprint
        val snapshot = frame.snapshot
        if (fingerprint == null || snapshot == null) {
            sendFrame(
                active,
                AgentWsServerFrame(
                    type = "heartbeat_ack",
                    id = frame.id,
                    ok = false,
                    code = CommonErrorCode.BAD_REQUEST.getCode()
                )
            )
            return
        }

        val result = agentService.heartbeat(
            agentId,
            AgentHeartbeatRequest(
                fingerprint = fingerprint,
                snapshot = snapshot
            )
        )
        if (result.errorCode == CommonErrorCode.OK) {
            sendFrame(
                active,
                AgentWsServerFrame(
                    type = "heartbeat_ack",
                    id = frame.id,
                    ok = true,
                    data = result.data
                )
            )
            return
        }

        sendFrame(
            active,
            AgentWsServerFrame(
                type = "heartbeat_ack",
                id = frame.id,
                ok = false,
                code = result.errorCode.getCode()
            )
        )
        if (result.errorCode == AgentErrorCode.AGENT_NOT_FOUND) {
            closeAndUnregister(agentId, session, CLOSE_AGENT_NOT_FOUND)
        }
    }

    private fun handleMetadata(
        agentId: String,
        active: AgentWsRegistry.ActiveAgentSession,
        session: WebSocketSession,
        frame: AgentWsClientFrame
    ) {
        val result = agentService.updateMetadata(
            agentId,
            UpdateAgentMetadataRequest(
                hostname = frame.hostname,
                tag = frame.tag,
                agentVersion = frame.agentVersion,
                os = frame.os,
                arch = frame.arch
            )
        )
        if (result.errorCode == CommonErrorCode.OK) {
            sendFrame(
                active,
                AgentWsServerFrame(
                    type = "metadata_ack",
                    id = frame.id,
                    ok = true,
                    data = result.data
                )
            )
            return
        }

        sendFrame(
            active,
            AgentWsServerFrame(
                type = "metadata_ack",
                id = frame.id,
                ok = false,
                code = result.errorCode.getCode()
            )
        )
        if (result.errorCode == AgentErrorCode.AGENT_NOT_FOUND) {
            closeAndUnregister(agentId, session, CLOSE_AGENT_NOT_FOUND)
        }
    }

    private fun sendFrame(active: AgentWsRegistry.ActiveAgentSession, frame: AgentWsServerFrame) {
        val bytes = objectMapper.writeValueAsBytes(frame)
        active.sendEncrypted(bytes)
    }

    private fun closeAndUnregister(agentId: String, session: WebSocketSession, status: CloseStatus) {
        agentWsRegistry.unregister(agentId, session.id, status)
        try {
            if (session.isOpen) {
                session.close(status)
            }
        } catch (_: Exception) {
            // 忽略关闭底层连接时的异常
        }
    }
}
