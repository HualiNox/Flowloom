package com.mewrix.flowloom.core.agent

import com.mewrix.flowloom.core.agent.crypto.AgentChallengeCrypto
import com.mewrix.flowloom.core.agent.entity.Agent
import com.mewrix.flowloom.core.agent.mapper.AgentMapper
import com.mewrix.flowloom.core.agent.mapper.AgentRegistrationMapper
import com.mewrix.flowloom.core.agent.properties.AgentProperties
import com.mewrix.flowloom.core.bootstrap.instance.InstanceService
import com.mewrix.flowloom.core.common.http.CommonErrorCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.time.Instant

class AgentServiceCrudTest {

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

    @Test
    fun `listAgents returns mapped agents from mapper`() {
        val t1 = Instant.parse("2026-12-02T12:00:00Z")
        val t2 = Instant.parse("2026-12-02T11:00:00Z")
        `when`(agentMapper.findAll()).thenReturn(
            listOf(
                Agent(id = "agent_a", createdAt = t1),
                Agent(id = "agent_b", createdAt = t2)
            )
        )

        val response = agentService.listAgents()

        assertEquals(2, response.agents.size)
        assertEquals("agent_a", response.agents[0].id)
        assertEquals(t1, response.agents[0].createdAt)
        assertEquals("agent_b", response.agents[1].id)
        assertEquals(t2, response.agents[1].createdAt)
    }

    @Test
    fun `getAgent validates format and handles found or missing agent`() {
        val invalid = agentService.getAgent("bad id!")
        assertEquals(AgentErrorCode.INVALID_AGENT_ID, invalid.errorCode)
        assertNull(invalid.data)

        val agentId = "xYz91A_exampleEd25519Pubkey_0123456789abcde"
        `when`(agentMapper.findById(agentId)).thenReturn(null)
        val missing = agentService.getAgent(agentId)
        assertEquals(AgentErrorCode.AGENT_NOT_FOUND, missing.errorCode)
        assertNull(missing.data)

        val createdAt = Instant.parse("2026-12-02T12:30:00Z")
        `when`(agentMapper.findById(agentId)).thenReturn(Agent(id = agentId, createdAt = createdAt))
        val found = agentService.getAgent(agentId)
        assertEquals(CommonErrorCode.OK, found.errorCode)
        assertEquals(agentId, found.data?.id)
        assertEquals(createdAt, found.data?.createdAt)
    }

    @Test
    fun `deleteAgent validates format deletes row and clears pending challenges`() {
        val invalid = agentService.deleteAgent("bad id!")
        assertEquals(AgentErrorCode.INVALID_AGENT_ID, invalid.errorCode)

        val agentId = "xYz91A_exampleEd25519Pubkey_0123456789abcde"
        `when`(agentMapper.deleteById(agentId)).thenReturn(0)
        val missing = agentService.deleteAgent(agentId)
        assertEquals(AgentErrorCode.AGENT_NOT_FOUND, missing.errorCode)
        verify(agentRegistrationMapper, never()).clearAllPendingByAgentId(agentId)

        `when`(agentMapper.deleteById(agentId)).thenReturn(1)
        val deleted = agentService.deleteAgent(agentId)
        assertEquals(CommonErrorCode.OK, deleted.errorCode)
        verify(agentRegistrationMapper).clearAllPendingByAgentId(agentId)
    }
}
