package com.lkjhg.bandbox.core.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [WearSdkErrorMapper]、[WearNodePolicy] 与 [PermissionGate.displayName] 纯 JVM 单测。
 *
 * 锁定真机连接修复的关键回归点：
 * - 已经是 [WearSdkError] 的异常绝不能被再次包成 [WearSdkError.Unknown]；
 * - SDK `o$a.onPermissionGranted` 抛出的普通 `Exception("permission denied")` 映射为 [WearSdkError.PermissionDenied]；
 * - `DeadObjectException` 映射为 [WearSdkError.DeviceDisconnected]；
 * - 多节点重试只针对 [WearSdkError.DeviceDisconnected]，避免重复弹授权框或吞掉全局错误；
 * - 连接态订阅回调严格按节点 id 与 DataItem 类型过滤。
 */
class XiaomiWearBridgePolicyTest {

    @Test
    fun mapPreservesExistingWearSdkErrorWithoutDoubleWrapping() {
        val signature = WearSdkError.SignatureVerifyFailed()
        val permission = WearSdkError.PermissionDenied()
        val notInstalled = WearSdkError.WatchAppNotInstalled()
        val disconnected = WearSdkError.DeviceDisconnected()
        val bindFailed = WearSdkError.ServiceBindFailed("无法绑定")
        val foreground = WearSdkError.ForegroundRequiredForPermission()
        val timeout = WearSdkError.Timeout()

        assertSame(signature, WearSdkErrorMapper.map(signature))
        assertSame(permission, WearSdkErrorMapper.map(permission))
        assertSame(notInstalled, WearSdkErrorMapper.map(notInstalled))
        assertSame(disconnected, WearSdkErrorMapper.map(disconnected))
        assertSame(bindFailed, WearSdkErrorMapper.map(bindFailed))
        assertSame(foreground, WearSdkErrorMapper.map(foreground))
        assertSame(timeout, WearSdkErrorMapper.map(timeout))
    }

    @Test
    fun mapRecognizesPlainPermissionDeniedMessage() {
        val mapped = WearSdkErrorMapper.map(Exception("permission denied"))
        assertTrue(mapped is WearSdkError.PermissionDenied)
    }

    @Test
    fun mapRecognizesDeadObjectExceptionBySimpleName() {
        class DeadObjectException : Exception("binder died")
        val mapped = WearSdkErrorMapper.map(DeadObjectException())
        assertTrue(mapped is WearSdkError.DeviceDisconnected)
    }

    @Test
    fun mapRecognizesSdkExceptionsBySimpleName() {
        class SignatureVerifyFailedException : Exception("sig")
        class AppNotInstalledException : Exception("app")
        class PermissionDeniedException : Exception("perm")
        class DeviceDisconnectedException : Exception("disc")

        assertTrue(WearSdkErrorMapper.map(SignatureVerifyFailedException()) is WearSdkError.SignatureVerifyFailed)
        assertTrue(WearSdkErrorMapper.map(AppNotInstalledException()) is WearSdkError.WatchAppNotInstalled)
        assertTrue(WearSdkErrorMapper.map(PermissionDeniedException()) is WearSdkError.PermissionDenied)
        assertTrue(WearSdkErrorMapper.map(DeviceDisconnectedException()) is WearSdkError.DeviceDisconnected)
    }

    @Test
    fun shouldTryNextNodeOnlyForDeviceDisconnected() {
        assertTrue(WearNodePolicy.shouldTryNextNode(WearSdkError.DeviceDisconnected()))
        assertFalse(WearNodePolicy.shouldTryNextNode(WearSdkError.PermissionDenied()))
        assertFalse(WearNodePolicy.shouldTryNextNode(WearSdkError.ForegroundRequiredForPermission()))
        assertFalse(WearNodePolicy.shouldTryNextNode(WearSdkError.SignatureVerifyFailed()))
        assertFalse(WearNodePolicy.shouldTryNextNode(WearSdkError.ServiceBindFailed("err")))
        assertFalse(WearNodePolicy.shouldTryNextNode(WearSdkError.Timeout()))
        assertFalse(WearNodePolicy.shouldTryNextNode(WearSdkError.WatchAppNotInstalled()))
    }

    @Test
    fun matchesConnectionEventFiltersByNodeAndItemType() {
        assertTrue(WearNodePolicy.matchesConnectionEvent("n1", "n1", 1, 1))
        assertTrue(WearNodePolicy.matchesConnectionEvent(null, "n1", null, 1))
        assertFalse(WearNodePolicy.matchesConnectionEvent("n2", "n1", 1, 1))
        assertFalse(WearNodePolicy.matchesConnectionEvent("n1", "n1", 2, 1))
    }

    @Test
    fun permissionDisplayNameFormatsInternalNames() {
        assertEquals("设备管理", PermissionGate.displayName("data_manager"))
        assertEquals("设备管理", PermissionGate.displayName("DEVICE_MANAGER"))
        assertEquals("通知", PermissionGate.displayName("notify"))
        assertEquals("通知", PermissionGate.displayName("NOTIFY"))
        assertEquals("custom_perm", PermissionGate.displayName("custom_perm"))
    }
}
