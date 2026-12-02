package com.mewrix.flowloom.core.agent

import com.mewrix.flowloom.core.agent.crypto.AgentChallengeCrypto
import com.mewrix.flowloom.core.agent.dto.response.AgentRegistrationStatus
import com.mewrix.flowloom.core.agent.dto.response.AgentRegistrationStatusResponse
import com.mewrix.flowloom.core.agent.mapper.AgentMapper
import com.mewrix.flowloom.core.agent.mapper.AgentRegistrationMapper
import com.mewrix.flowloom.core.agent.mapper.AgentRegistrationStatusProjection
import com.mewrix.flowloom.core.agent.properties.AgentProperties
import com.mewrix.flowloom.core.bootstrap.instance.InstanceService
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.security.MessageDigest
import java.time.Instant

class AgentServiceStatusTest {

    private val agentMapper = mock(AgentMapper::class.java)
    private val agentRegistrationMapper = mock(AgentRegistrationMapper::class.java)
    private val instanceService = mock(InstanceService::class.java)
    private val agentProperties = AgentProperties()
    private val agentChallengeCrypto = AgentChallengeCrypto()

    private val agentService = AgentService(
        agentMapper = agentMapper,
        agentRegistrationMapper = agentRegistrationMapper,
        instanceService = instanceService,
        agentProperties = agentProperties,
        agentChallengeCrypto = agentChallengeCrypto
    )

    private fun sha256Hex(token: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(token.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    @Test
    fun `used token returns agentId and deletes registration record`() {
        val token = "valid-registration-token-0123456789abcdef"
        val tokenHash = sha256Hex(token)
        val agentId = "xYz91A_exampleEd25519Pubkey_0123456789abcde"

        `when`(agentRegistrationMapper.findStatusByTokenHash(tokenHash)).thenReturn(
            AgentRegistrationStatusProjection(
                used = true,
                agentId = agentId,
                expiredAt = Instant.now().plusSeconds(300)
            )
        )
        `when`(agentRegistrationMapper.deleteUsedByTokenHash(tokenHash)).thenReturn(1)

        val result = agentService.getRegistrationStatus(token)

        assertEquals(CommonErrorCode.OK, result.errorCode)
        assertEquals(AgentRegistrationStatus.USED, result.data?.status)
        assertEquals(agentId, result.data?.agentId)
        verify(agentRegistrationMapper).deleteUsedByTokenHash(tokenHash)
    }

    @Test
    fun `used token already consumed concurrently returns invalid registration token`() {
        val token = "valid-registration-token-0123456789abcdef"
        val tokenHash = sha256Hex(token)

        `when`(agentRegistrationMapper.findStatusByTokenHash(tokenHash)).thenReturn(
            AgentRegistrationStatusProjection(
                used = true,
                agentId = "xYz91A_exampleEd25519Pubkey_0123456789abcde",
                expiredAt = Instant.now().plusSeconds(300)
            )
        )
        `when`(agentRegistrationMapper.deleteUsedByTokenHash(tokenHash)).thenReturn(0)

        val result = agentService.getRegistrationStatus(token)

        assertEquals(AgentErrorCode.INVALID_REGISTRATION_TOKEN, result.errorCode)
        assertNull(result.data)
    }

    @Test
    fun `pending and expired tokens omit agentId and keep registration record`() {
        val pendingToken = "pending-registration-token-0123456789abcd"
        val pendingHash = sha256Hex(pendingToken)
        `when`(agentRegistrationMapper.findStatusByTokenHash(pendingHash)).thenReturn(
            AgentRegistrationStatusProjection(
                used = false,
                agentId = null,
                expiredAt = Instant.now().plusSeconds(300)
            )
        )

        val pendingResult = agentService.getRegistrationStatus(pendingToken)
        assertEquals(CommonErrorCode.OK, pendingResult.errorCode)
        assertEquals(AgentRegistrationStatus.PENDING, pendingResult.data?.status)
        assertNull(pendingResult.data?.agentId)
        verify(agentRegistrationMapper, never()).deleteUsedByTokenHash(pendingHash)

        val expiredToken = "expired-registration-token-0123456789abcd"
        val expiredHash = sha256Hex(expiredToken)
        `when`(agentRegistrationMapper.findStatusByTokenHash(expiredHash)).thenReturn(
            AgentRegistrationStatusProjection(
                used = false,
                agentId = null,
                expiredAt = Instant.now().minusSeconds(10)
            )
        )

        val expiredResult = agentService.getRegistrationStatus(expiredToken)
        assertEquals(CommonErrorCode.OK, expiredResult.errorCode)
        assertEquals(AgentRegistrationStatus.EXPIRED, expiredResult.data?.status)
        assertNull(expiredResult.data?.agentId)
        verify(agentRegistrationMapper, never()).deleteUsedByTokenHash(expiredHash)
    }

    @Test
    fun `status response serializes agentId only when non-null`() {
        val mapper = jacksonObjectMapper()

        val pendingJson = mapper.writeValueAsString(
            AgentRegistrationStatusResponse(status = AgentRegistrationStatus.PENDING)
        )
        assertFalse(pendingJson.contains("agentId"))

        val usedJson = mapper.writeValueAsString(
            AgentRegistrationStatusResponse(
                status = AgentRegistrationStatus.USED,
                agentId = "agent-pub-key"
            )
        )
        assertTrue(usedJson.contains("\"agentId\":\"agent-pub-key\""))
    }
}
