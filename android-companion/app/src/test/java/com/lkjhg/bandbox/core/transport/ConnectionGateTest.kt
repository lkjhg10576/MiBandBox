package com.lkjhg.bandbox.core.transport

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ConnectionGate.decide] 决策表单测（纯 JVM，无 Android / SDK 依赖）。
 *
 * 锁定评审指出的漏洞：`query` 为 null（查询 API 不可用 / 异常）时绝不能被当成
 * 「通过」——只有订阅成功才允许报已连接；查询明确 false 时必须断开。
 */
class ConnectionGateTest {

    @Test
    fun queryFalseDisconnectsEvenWhenSubscribed() {
        val decision = ConnectionGate.decide(queried = false, subscribed = true)

        assertFalse(decision.connected)
        assertNotNull(decision.failureDetail)
        assertFalse(decision.subscriptionFallback)
        assertFalse(decision.subscriptionDegraded)
    }

    @Test
    fun queryFalseDisconnectsWhenSubscribeFailed() {
        val decision = ConnectionGate.decide(queried = false, subscribed = false)

        assertFalse(decision.connected)
        assertNotNull(decision.failureDetail)
    }

    @Test
    fun queryNullAndSubscribeFailedCannotVerifySoDisconnects() {
        val decision = ConnectionGate.decide(queried = null, subscribed = false)

        assertFalse(decision.connected)
        assertNotNull(decision.failureDetail)
        assertTrue(decision.failureDetail!!.contains("无法复核"))
        assertFalse(decision.subscriptionFallback)
    }

    @Test
    fun queryNullAndSubscribedFallsBackToSubscription() {
        val decision = ConnectionGate.decide(queried = null, subscribed = true)

        assertTrue(decision.connected)
        assertNull(decision.failureDetail)
        assertTrue(decision.subscriptionFallback)
        assertFalse(decision.subscriptionDegraded)
    }

    @Test
    fun queryTrueIsConnected() {
        val decision = ConnectionGate.decide(queried = true, subscribed = true)

        assertTrue(decision.connected)
        assertNull(decision.failureDetail)
        assertFalse(decision.subscriptionFallback)
        assertFalse(decision.subscriptionDegraded)
    }

    @Test
    fun queryTrueWithSubscribeFailureStaysConnectedButDegrades() {
        val decision = ConnectionGate.decide(queried = true, subscribed = false)

        assertTrue(decision.connected)
        assertNull(decision.failureDetail)
        assertFalse(decision.subscriptionFallback)
        assertTrue(decision.subscriptionDegraded)
    }
}
