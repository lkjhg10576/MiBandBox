package com.lkjhg.bandbox.core.transport

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PermissionGate.isFullyGranted] 纯逻辑单测。
 *
 * `requestPermission` 返回的是「本次授权成功的权限」数组，必须逐项核对请求的
 * DEVICE_MANAGER / NOTIFY 是否都被授予；部分授权按未授权处理。
 */
class PermissionGateTest {

    private val requested = listOf("DEVICE_MANAGER", "NOTIFY")

    @Test
    fun allRequestedGrantedIsFullyGranted() {
        assertTrue(PermissionGate.isFullyGranted(requested, listOf("DEVICE_MANAGER", "NOTIFY")))
    }

    @Test
    fun partialPermissionIsNotFullyGranted() {
        assertFalse(PermissionGate.isFullyGranted(requested, listOf("NOTIFY")))
    }

    @Test
    fun emptyGrantedIsNotFullyGranted() {
        assertFalse(PermissionGate.isFullyGranted(requested, emptyList()))
    }

    @Test
    fun emptyRequestIsNotFullyGranted() {
        assertFalse(PermissionGate.isFullyGranted(emptyList(), listOf("DEVICE_MANAGER")))
    }

    @Test
    fun nullGrantedNamesAreIgnored() {
        assertFalse(PermissionGate.isFullyGranted(requested, listOf("NOTIFY", null)))
        assertTrue(PermissionGate.isFullyGranted(requested, listOf("NOTIFY", null, "DEVICE_MANAGER")))
    }
}
