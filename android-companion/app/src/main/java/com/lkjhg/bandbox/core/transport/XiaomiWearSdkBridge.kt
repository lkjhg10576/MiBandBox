package com.lkjhg.bandbox.core.transport

import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IInterface
import android.os.Looper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.lang.reflect.Array as ReflectArray
import java.lang.reflect.Field
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.LinkedList
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 小米穿戴第三方 App 能力开放 SDK 的反射桥。
 *
 * 该 SDK（xms-wearable-lib_1.4_release.aar）是闭源厂商库，不提交进仓库：
 * 只有 android-companion/app/libs/ 里存在 AAR 时才真正可用；没有 AAR 的
 * 开源构建也能编译（全反射，无 compile-time 依赖）。
 *
 * 公开 API（见 SDK v1.4 文档 / javap）：
 *   Wearable.getNodeApi(ctx).getConnectedNodes()            -> List<Node>
 *   Wearable.getNodeApi(ctx).query(nodeId, ITEM_CONNECTION) -> DataQueryResult.isConnected
 *   Wearable.getNodeApi(ctx).subscribe(nodeId, ITEM_CONNECTION, listener)
 *   Wearable.getMessageApi(ctx).sendMessage(nodeId, byte[]) -> Void
 *   Wearable.getMessageApi(ctx).addListener(nodeId, listener)
 *   Wearable.getAuthApi(ctx).checkPermissions(nodeId, Permission[])
 *   Wearable.getAuthApi(ctx).requestPermission(nodeId, Permission...)
 *   Wearable.getServiceApi(ctx).registerServiceConnectionListener(listener)
 *
 * 注意：BandBox 不使用 NotifyApi，只申请/核验 DEVICE_MANAGER，避免因用户未授通知权限而整体断连。
 *
 * 包名/签名必须与手环端快应用一致（com.lkjhg.bandbox + sign/release 证书），
 * 否则小米穿戴会返回 SignatureVerifyFailedException。
 */
data class WearNode(val id: String, val name: String)

sealed class WearSdkError(message: String) : Exception(message) {
    class SdkUnavailable :
        WearSdkError("小米穿戴 SDK 未打包（app/libs 缺少 xms-wearable AAR）")

    class HostNotInstalled :
        WearSdkError("未安装小米运动健康，无法连接手环")

    class SignatureVerifyFailed :
        WearSdkError("签名校验失败：伴侣 App 必须与手环端使用同一张发行证书")

    class WatchAppNotInstalled :
        WearSdkError("手环端未安装 BandBox 快应用")

    class PermissionDenied :
        WearSdkError("未授予「设备管理」权限，请在系统弹窗中允许")

    class DeviceDisconnected :
        WearSdkError("手环未连接，请先在小米运动健康中连接手环")

    class ServiceBindFailed(detail: String) : WearSdkError(detail)

    class ForegroundRequiredForPermission :
        WearSdkError("需要授予「设备管理」权限，请打开 BandBox 后在小米运动健康弹窗中允许")

    class Timeout : WearSdkError("小米穿戴服务响应超时")

    class Unknown(detail: String) : WearSdkError("小米穿戴通信失败：$detail")
}

/** 连接态查询结果（保留失败原因，避免被静默吞成 null）。 */
data class QueryConnectionResult(
    val connected: Boolean?,
    val error: String? = null,
)

/** 连接态订阅结果（保留失败原因，避免被静默吞成 false）。 */
data class SubscribeConnectionResult(
    val ok: Boolean,
    val error: String? = null,
)

/**
 * 授权结果。[requestPermission] 返回的是「本次授权成功的权限」数组，
 * 必须逐项核对请求的权限是否都在里面（见 [PermissionGate]）。
 */
data class PermissionResult(
    val allGranted: Boolean,
    val grantedNames: List<String>,
    val deniedNames: List<String>,
)

/**
 * 授权判定（纯函数，无 Android / SDK 依赖，可单测）。
 */
object PermissionGate {

    /**
     * 请求的每一项都必须出现在已授予集合里，缺一即视为未全量授权。
     * 空请求直接判否（没有可确认的授权目标）。
     */
    fun isFullyGranted(requested: List<String>, grantedNames: Collection<String?>): Boolean {
        if (requested.isEmpty()) return false
        val granted = grantedNames.mapNotNull { it }.toSet()
        return requested.all { it in granted }
    }

    /** 把 SDK 内部权限名（如 `data_manager`）转为用户可读中文名。 */
    fun displayName(rawName: String): String = when (rawName.lowercase()) {
        "data_manager", "device_manager" -> "设备管理"
        "notify" -> "通知"
        else -> rawName
    }
}

/** SDK 异常 → [WearSdkError] 映射（纯函数，无 Android / SDK 依赖，可单测）。 */
object WearSdkErrorMapper {
    fun map(t: Throwable): WearSdkError {
        if (t is WearSdkError) return t
        val name = t.javaClass.simpleName
        return when {
            name == "SignatureVerifyFailedException" -> WearSdkError.SignatureVerifyFailed()
            name == "AppNotInstalledException" -> WearSdkError.WatchAppNotInstalled()
            name == "PermissionDeniedException" -> WearSdkError.PermissionDenied()
            name == "DeviceDisconnectedException" -> WearSdkError.DeviceDisconnected()
            name == "DeadObjectException" -> WearSdkError.DeviceDisconnected()
            t.message?.contains("permission denied", ignoreCase = true) == true ->
                WearSdkError.PermissionDenied()
            else -> WearSdkError.Unknown(t.message ?: name)
        }
    }
}

/** 节点选择与事件过滤纯函数（无 Android / SDK 依赖，可单测）。 */
object WearNodePolicy {
    /**
     * 多节点场景下，只有当前节点明确不可用（[WearSdkError.DeviceDisconnected]）时才继续尝试下一个节点；
     * 权限拒绝、超时、前台授权等全局/交互性错误必须立刻停止，避免重复弹窗。
     */
    fun shouldTryNextNode(error: WearSdkError): Boolean = error is WearSdkError.DeviceDisconnected

    /** 过滤连接态变化回调：忽略其他节点或其他 DataItem 类型的通知。 */
    fun matchesConnectionEvent(
        eventNodeId: String?,
        expectedNodeId: String,
        eventItemType: Int?,
        expectedItemType: Int?,
    ): Boolean {
        if (eventNodeId != null && eventNodeId != expectedNodeId) return false
        if (eventItemType != null && expectedItemType != null && eventItemType != expectedItemType) {
            return false
        }
        return true
    }
}

/** 小米穿戴 App 与它的服务连接状态（可选监听）。 */
interface WearServiceListener {
    fun onServiceConnected()
    fun onServiceDisconnected()
}

object XiaomiWearSdkBridge {
    private const val CLS_WEARABLE = "com.xiaomi.xms.wearable.Wearable"
    private const val CLS_CLIENT = "com.xiaomi.xms.wearable.d"
    private const val CLS_BINDER_IFACE = "com.xiaomi.xms.wearable.b"
    private const val CLS_NODE = "com.xiaomi.xms.wearable.node.Node"
    private const val CLS_DATA_ITEM = "com.xiaomi.xms.wearable.node.DataItem"
    private const val CLS_DATA_SUBSCRIBE_RESULT =
        "com.xiaomi.xms.wearable.node.DataSubscribeResult"
    private const val CLS_ON_DATA_CHANGED =
        "com.xiaomi.xms.wearable.node.OnDataChangedListener"
    private const val CLS_MESSAGE_API = "com.xiaomi.xms.wearable.message.MessageApi"
    private const val CLS_MESSAGE_LISTENER = "com.xiaomi.xms.wearable.message.OnMessageReceivedListener"
    private const val CLS_AUTH_API = "com.xiaomi.xms.wearable.auth.AuthApi"
    private const val CLS_PERMISSION = "com.xiaomi.xms.wearable.auth.Permission"
    private const val CLS_ON_SUCCESS = "com.xiaomi.xms.wearable.tasks.OnSuccessListener"
    private const val CLS_ON_FAILURE = "com.xiaomi.xms.wearable.tasks.OnFailureListener"
    private const val CLS_SERVICE_API = "com.xiaomi.xms.wearable.service.ServiceApi"
    private const val CLS_SERVICE_LISTENER = "com.xiaomi.xms.wearable.service.OnServiceConnectionListener"

    private const val ACTION_WEAR_SERVICE = "com.xiaomi.wearable.XMS_WEARABLE_SERVICE"
    // 与 SDK 内部 d.a() 探测顺序保持一致：先国内版 com.mi.health，再回退 com.xiaomi.wearable。
    private val HOST_PACKAGE_LIST = listOf("com.mi.health", "com.xiaomi.wearable")
    private const val TASK_TIMEOUT_MS = 12_000L
    private const val SERVICE_BIND_TIMEOUT_MS = 10_000L
    private const val SERVICE_BIND_POLL_MS = 100L
    private const val PERMISSION_TIMEOUT_MS = 45_000L
    private const val WATCH_APP_CHECK_TIMEOUT_MS = 4_000L

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    /** 消息监听代理必须强引用，否则可能被 GC，SDK 回调就静默失效。 */
    private val messageListeners = ConcurrentHashMap<String, Any>()

    private var serviceListenerProxy: Any? = null
    private var serviceListenerSink: WearServiceListener? = null

    private data class SdkClientFields(
        val context: Field,
        val isBinding: Field,
        val pendingCalls: Field,
        val remote: Field,
        val serviceConnection: Field,
        val messageListener: Field?,
        val bindMethod: Method,
    )

    /** 当前 APK 是否带上了 AAR（仅 Class.forName，不加载实现）。 */
    fun isSdkPresent(): Boolean {
        return try {
            Class.forName(CLS_WEARABLE)
            true
        } catch (_: ClassNotFoundException) {
            false
        }
    }

    /** 探测实际暴露了 XMS_WEARABLE_SERVICE 的宿主包名（顺序与 SDK 一致）；不可见返回 null。 */
    fun resolveHostServicePackage(context: Context): String? {
        val pm = context.packageManager
        for (pkg in HOST_PACKAGE_LIST) {
            try {
                val intent = Intent(ACTION_WEAR_SERVICE).setPackage(pkg)
                if (pm.resolveService(intent, 0) != null) return pkg
            } catch (_: Throwable) {
                // 继续查下一个候选包
            }
        }
        return null
    }

    /**
     * 手机是否装了小米运动健康 / 小米穿戴。
     *
     * 部分 ROM 在收紧「获取应用列表」隐私权限时会拦截 `getPackageInfo`，但仍允许
     * `resolveService` 命中 `<queries>` 声明的服务；两路任一命中即视为已安装。
     */
    fun isHostInstalled(context: Context): Boolean {
        if (resolveHostServicePackage(context) != null) return true
        for (pkg in HOST_PACKAGE_LIST) {
            try {
                context.packageManager.getPackageInfo(pkg, 0)
                return true
            } catch (_: PackageManager.NameNotFoundException) {
                // 继续查下一个
            } catch (_: Exception) {
                // 包可见性/系统异常继续回退下一个候选
            }
        }
        return false
    }

    /**
     * 确认 XMS_WEARABLE_SERVICE 已绑定且远程 Binder 存活。
     *
     * 修复闭源 SDK `com.xiaomi.xms.wearable.d`（v1.4）的三处已知缺陷：
     * 1. `bindService` 返回 `false` 时 `d.g` 代理静默丢弃调用返回 null，导致 Task 永远挂起；
     * 2. `bindService` 异步等待过久 / `onNullBinding` 时 `d.d` 永久停在 `true`，后续重试不再重绑；
     * 3. `onBindingDied` 调用 `d.a()` 前未清空 `d.f`，死 Binder 永久残留。
     *
     * 所有对 `d` 内部字段的访问均校验精确类型并只在主线程执行（与 Android `ServiceConnection`
     * 回调串行），未来 AAR 结构变化时自动退回 SDK 默认行为。
     */
    suspend fun ensureServiceBound(context: Context, onDiag: ((String) -> Unit)? = null) {
        wearableClassOrThrow()
        val hostPkg = resolveHostServicePackage(context)
            ?: throw WearSdkError.ServiceBindFailed(
                "小米运动健康未提供穿戴互联服务（未找到 XMS_WEARABLE_SERVICE），请更新小米运动健康并确认未开启双开/分身"
            )
        onDiag?.invoke("穿戴服务宿主：$hostPkg")

        val client = withContext(Dispatchers.Main.immediate) { getSdkClient(context) } ?: return
        val fields = resolveSdkClientFields(client.javaClass) ?: return

        val initialRemote = withContext(Dispatchers.Main.immediate) { fields.remote.get(client) }
        if (initialRemote != null) {
            val alive = isRemoteBinderAlive(initialRemote)
            if (alive) return
            onDiag?.invoke("检测到小米穿戴服务 Binder 已失效，正在重置重连")
            withContext(Dispatchers.Main.immediate) {
                if (fields.remote.get(client) === initialRemote) {
                    resetSdkClientBinding(client, fields, clearMessageListener = true)
                }
            }
        }

        val stateAfterKick = withContext(Dispatchers.Main.immediate) {
            val (remote, binding) = readClientState(client, fields)
            if (remote != null) return@withContext remote to binding
            if (!binding) {
                runCatching { fields.bindMethod.invoke(client) }
            }
            readClientState(client, fields)
        }
        if (stateAfterKick.first != null) return
        if (!stateAfterKick.second) {
            throw WearSdkError.ServiceBindFailed(
                "无法绑定小米运动健康服务（$hostPkg），请开启「自启动/关联启动」并打开小米运动健康后重试"
            )
        }

        val deadline = System.nanoTime() + SERVICE_BIND_TIMEOUT_MS * 1_000_000L
        while (System.nanoTime() < deadline) {
            delay(SERVICE_BIND_POLL_MS)
            val (remote, binding) = withContext(Dispatchers.Main.immediate) {
                readClientState(client, fields)
            }
            if (remote != null) return
            if (!binding) {
                throw WearSdkError.ServiceBindFailed(
                    "小米运动健康服务绑定中断（$hostPkg），请打开小米运动健康并允许后台运行后重试"
                )
            }
        }

        onDiag?.invoke("等待小米运动健康服务连接超时，重置绑定状态以便重试")
        withContext(Dispatchers.Main.immediate) {
            val (remoteNow, _) = readClientState(client, fields)
            if (remoteNow == null) {
                resetSdkClientBinding(client, fields, clearMessageListener = false)
            }
        }
        throw WearSdkError.ServiceBindFailed(
            "等待小米运动健康服务响应超时（$hostPkg），请确认小米运动健康正在运行且未被后台冻结"
        )
    }

    /** 查询已连接的穿戴设备列表（按 SDK 返回顺序过滤无效 id）。 */
    suspend fun connectedNodes(context: Context): List<WearNode> {
        val wearable = wearableClassOrThrow()
        val nodeApi = wearable.getMethod("getNodeApi", Context::class.java).invoke(null, context)
            ?: throw WearSdkError.Unknown("NodeApi 为空")
        val task = nodeApi.javaClass.getMethod("getConnectedNodes").invoke(nodeApi)
        val result = awaitTask(task)
        @Suppress("UNCHECKED_CAST")
        val rawNodes = result as? List<Any?> ?: emptyList()
        val nodeCls = Class.forName(CLS_NODE)
        val idField = nodeCls.getField("id")
        val nameField = nodeCls.getField("name")
        val nodes = rawNodes.mapNotNull { node ->
            if (node == null) return@mapNotNull null
            val id = idField.get(node) as? String ?: ""
            if (id.isBlank()) return@mapNotNull null
            val name = nameField.get(node) as? String ?: ""
            WearNode(id = id, name = name.ifBlank { "小米手环" })
        }
        if (nodes.isEmpty()) throw WearSdkError.DeviceDisconnected()
        return nodes
    }

    /** 查询已连接的穿戴设备；多台时取第一台。 */
    suspend fun connectedNode(context: Context): WearNode = connectedNodes(context).first()

    /**
     * 查询并（必要时）申请 DEVICE_MANAGER。
     *
     * BandBox 不使用 `NotifyApi`，因此不再申请/强求 `Permission.NOTIFY`——部分手机或
     * 小米运动健康版本会拒授/漏返 NOTIFY，导致明明可通信却被误判为未连接。
     *
     * `requestPermission` 返回的是「本次授权成功的 Permission[]」，不是 boolean；
     * 因此逐项核对请求的权限是否都被授予，缺失即按未授权处理。
     */
    suspend fun ensurePermissions(
        context: Context,
        nodeId: String,
        allowRequestDialog: Boolean = true,
    ): PermissionResult {
        val wearable = wearableClassOrThrow()
        val authApi = wearable.getMethod("getAuthApi", Context::class.java).invoke(null, context)
            ?: throw WearSdkError.Unknown("AuthApi 为空")
        val permissionCls = Class.forName(CLS_PERMISSION)
        val permissions = permissionArray(permissionCls)
        val arrayCls = permissions.javaClass
        val requestedNames = permissionNames(permissions)

        val alreadyGranted = checkDeviceManagerGranted(authApi, nodeId, permissionCls, permissions, arrayCls)
        if (alreadyGranted) {
            return PermissionResult(allGranted = true, grantedNames = requestedNames, deniedNames = emptyList())
        }
        if (!allowRequestDialog) {
            throw WearSdkError.ForegroundRequiredForPermission()
        }

        val requestTask = authApi.javaClass
            .getMethod("requestPermission", String::class.java, arrayCls)
            .invoke(authApi, nodeId, permissions)
        val granted = awaitTask(requestTask, timeoutMs = PERMISSION_TIMEOUT_MS)
        val grantedNames = permissionNames(granted)
        val allGranted = PermissionGate.isFullyGranted(requestedNames, grantedNames)
        val denied = requestedNames.filter { it !in grantedNames.toSet() }
        return PermissionResult(allGranted = allGranted, grantedNames = grantedNames, deniedNames = denied)
    }

    private suspend fun checkDeviceManagerGranted(
        authApi: Any,
        nodeId: String,
        permissionCls: Class<*>,
        permissions: Any,
        arrayCls: Class<*>,
    ): Boolean {
        try {
            val checkTask = authApi.javaClass
                .getMethod("checkPermissions", String::class.java, arrayCls)
                .invoke(authApi, nodeId, permissions)
            val checked = awaitTask(checkTask) as? BooleanArray
            if (checked != null && checked.isNotEmpty()) {
                return checked.all { it }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: WearSdkError) {
            if (e is WearSdkError.DeviceDisconnected ||
                e is WearSdkError.SignatureVerifyFailed ||
                e is WearSdkError.WatchAppNotInstalled ||
                e is WearSdkError.Timeout ||
                e.message?.contains("not bond", ignoreCase = true) == true
            ) {
                throw e
            }
            // 其他异常（如老宿主不兼容 checkPermissions）继续回退单权限 checkPermission
        } catch (_: Throwable) {
            // 回退单权限 checkPermission
        }

        val deviceManager = permissionCls.getField("DEVICE_MANAGER").get(null)
        val singleTask = authApi.javaClass
            .getMethod("checkPermission", String::class.java, permissionCls)
            .invoke(authApi, nodeId, deviceManager)
        return awaitTask(singleTask) as? Boolean == true
    }

    /** 发一条 UTF-8 JSON 文本（内部转 byte[]）。 */
    suspend fun sendMessage(context: Context, nodeId: String, payload: ByteArray) {
        val wearable = wearableClassOrThrow()
        val api = wearable.getMethod("getMessageApi", Context::class.java).invoke(null, context)
            ?: throw WearSdkError.Unknown("MessageApi 为空")
        val task = api.javaClass
            .getMethod("sendMessage", String::class.java, ByteArray::class.java)
            .invoke(api, nodeId, payload)
        awaitTask(task)
    }

    /**
     * 注册入站监听。失败时抛出映射后的 [WearSdkError]，不吞真实错误原因。
     *
     * `addListener` 返回 Task，必须经 [awaitTask] 等它落定：注册是异步的，
     * 直接丢弃 Task 会让「注册失败」被静默吞掉、调用方仍以为监听已就位。
     * 若 SDK 单例 `d.l` 因断连或远程 `removeListener` 失败而残留，清理后重试一次。
     * 失败时清掉 map 里可能残留的同节点条目，避免旧 proxy 泄漏。
     */
    suspend fun addMessageListener(
        context: Context,
        nodeId: String,
        onMessage: (nodeId: String, payload: ByteArray) -> Unit,
    ) {
        try {
            val wearable = wearableClassOrThrow()
            val api = wearable.getMethod("getMessageApi", Context::class.java).invoke(null, context)
                ?: throw WearSdkError.Unknown("MessageApi 为空")
            val listenerCls = Class.forName(CLS_MESSAGE_LISTENER)
            val proxy = newInterfaceProxy(listenerCls) { methodName, args ->
                if (methodName == "onMessageReceived") {
                    val node = args?.getOrNull(0) as? String ?: nodeId
                    val bytes = args?.getOrNull(1) as? ByteArray
                    if (bytes != null) onMessage(node, bytes)
                }
            }
            val addMethod = api.javaClass.getMethod("addListener", String::class.java, listenerCls)
            try {
                awaitTask(addMethod.invoke(api, nodeId, proxy))
            } catch (e: WearSdkError.Unknown) {
                // SDK 单例（d.l）在断连或异步 removeListener 未落定时仍残留旧监听，清理后重试一次。
                if (e.message?.contains("you have registered", ignoreCase = true) == true) {
                    val removed = try {
                        val rmTask = api.javaClass.getMethod("removeListener", String::class.java)
                            .invoke(api, nodeId)
                        awaitTask(rmTask)
                        true
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        false
                    }
                    if (!removed) {
                        // SDK 的 j$a 回调在失败分支不清空 d.l，断连重连后会永久卡在 "you have registered"。
                        withContext(Dispatchers.Main.immediate) {
                            clearStaleSdkMessageListener(context)
                        }
                    }
                    awaitTask(addMethod.invoke(api, nodeId, proxy))
                } else {
                    throw e
                }
            }
            messageListeners[nodeId] = proxy
        } catch (e: CancellationException) {
            messageListeners.remove(nodeId)
            throw e
        } catch (e: WearSdkError) {
            messageListeners.remove(nodeId)
            throw e
        } catch (t: Throwable) {
            // 注册未落定（反射失败 / SDK 异常）：自清理并保留真实原因。
            messageListeners.remove(nodeId)
            throw mapError(unwrap(t))
        }
    }

    fun removeMessageListener(context: Context, nodeId: String) {
        messageListeners.remove(nodeId)
        try {
            val wearable = Class.forName(CLS_WEARABLE)
            val api = wearable.getMethod("getMessageApi", Context::class.java).invoke(null, context) ?: return
            api.javaClass.getMethod("removeListener", String::class.java).invoke(api, nodeId)
        } catch (_: Throwable) {
            // 断连/进程重启时 removeListener 失败可忽略
        }
    }

    /** 查询手环连接态（NodeApi.query + DataItem.ITEM_CONNECTION）。保留失败原因供诊断。 */
    suspend fun queryConnectionDetailed(context: Context, nodeId: String): QueryConnectionResult {
        return try {
            val wearable = Class.forName(CLS_WEARABLE)
            val api = wearable.getMethod("getNodeApi", Context::class.java).invoke(null, context)
                ?: return QueryConnectionResult(connected = null, error = "NodeApi 为空")
            val dataItemCls = Class.forName(CLS_DATA_ITEM)
            val item = dataItemCls.getField("ITEM_CONNECTION").get(null)
                ?: return QueryConnectionResult(connected = null, error = "ITEM_CONNECTION 为空")
            val task = api.javaClass
                .getMethod("query", String::class.java, dataItemCls)
                .invoke(api, nodeId, item)
            val result = awaitTask(task)
                ?: return QueryConnectionResult(connected = null, error = "query 返回空结果")
            val connected = result.javaClass.getField("isConnected").get(result) as? Boolean
            QueryConnectionResult(connected = connected)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val mapped = mapError(unwrap(t))
            QueryConnectionResult(connected = null, error = mapped.message ?: t.javaClass.simpleName)
        }
    }

    /** 查询手环连接态（NodeApi.query + DataItem.ITEM_CONNECTION）。失败返回 null = 未知。 */
    suspend fun queryConnection(context: Context, nodeId: String): Boolean? =
        queryConnectionDetailed(context, nodeId).connected

    /**
     * 订阅手环连接态变化（NodeApi.subscribe + DataItem.ITEM_CONNECTION）。
     * 仅转发当前节点与 ITEM_CONNECTION 类型的状态变化，并保留失败原因供诊断。
     */
    suspend fun subscribeConnectionDetailed(
        context: Context,
        nodeId: String,
        listener: (Boolean) -> Unit,
    ): SubscribeConnectionResult {
        return try {
            val wearable = Class.forName(CLS_WEARABLE)
            val api = wearable.getMethod("getNodeApi", Context::class.java).invoke(null, context)
                ?: return SubscribeConnectionResult(ok = false, error = "NodeApi 为空")
            val dataItemCls = Class.forName(CLS_DATA_ITEM)
            val item = dataItemCls.getField("ITEM_CONNECTION").get(null)
                ?: return SubscribeConnectionResult(ok = false, error = "ITEM_CONNECTION 为空")
            val expectedItemType = runCatching {
                dataItemCls.getMethod("getType").invoke(item) as? Int
            }.getOrNull()
            val listenerCls = Class.forName(CLS_ON_DATA_CHANGED)
            val connectedStatus = Class.forName(CLS_DATA_SUBSCRIBE_RESULT)
                .getField("RESULT_CONNECTION_CONNECTED").getInt(null)
            val proxy = newInterfaceProxy(listenerCls) { methodName, args ->
                if (methodName == "onDataChanged") {
                    val eventNodeId = args?.getOrNull(0) as? String
                    val eventItem = args?.getOrNull(1)
                    val eventItemType = runCatching {
                        eventItem?.javaClass?.getMethod("getType")?.invoke(eventItem) as? Int
                    }.getOrNull()
                    if (!WearNodePolicy.matchesConnectionEvent(
                            eventNodeId,
                            nodeId,
                            eventItemType,
                            expectedItemType,
                        )
                    ) {
                        return@newInterfaceProxy
                    }
                    val result = args?.getOrNull(2)
                    val status = result?.javaClass?.getMethod("getConnectedStatus")?.invoke(result) as? Int
                    if (status != null) listener(status == connectedStatus)
                }
            }
            val task = api.javaClass
                .getMethod("subscribe", String::class.java, dataItemCls, listenerCls)
                .invoke(api, nodeId, item, proxy)
            awaitTask(task)
            SubscribeConnectionResult(ok = true)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val mapped = mapError(unwrap(t))
            SubscribeConnectionResult(ok = false, error = mapped.message ?: t.javaClass.simpleName)
        }
    }

    /**
     * 订阅手环连接态变化（NodeApi.subscribe + DataItem.ITEM_CONNECTION）。
     * [listener] 收到 true = 已连接、false = 已断开；注册失败返回 false。
     */
    suspend fun subscribeConnection(
        context: Context,
        nodeId: String,
        listener: (Boolean) -> Unit,
    ): Boolean = subscribeConnectionDetailed(context, nodeId, listener).ok

    /** 退订连接态变化；失败可忽略（断连/进程重启时常见）。 */
    fun unsubscribeConnection(context: Context, nodeId: String) {
        try {
            val wearable = Class.forName(CLS_WEARABLE)
            val api = wearable.getMethod("getNodeApi", Context::class.java).invoke(null, context) ?: return
            val dataItemCls = Class.forName(CLS_DATA_ITEM)
            val item = dataItemCls.getField("ITEM_CONNECTION").get(null) ?: return
            api.javaClass
                .getMethod("unsubscribe", String::class.java, dataItemCls)
                .invoke(api, nodeId, item)
        } catch (_: Throwable) {
            // 忽略
        }
    }

    /** 查询手环端是否已安装 BandBox（可选，短超时，失败返回 null = 未知）。 */
    suspend fun isWatchAppInstalled(context: Context, nodeId: String): Boolean? {
        return try {
            val wearable = Class.forName(CLS_WEARABLE)
            val api = wearable.getMethod("getNodeApi", Context::class.java).invoke(null, context) ?: return null
            val task = api.javaClass.getMethod("isWearAppInstalled", String::class.java).invoke(api, nodeId)
            awaitTask(task, timeoutMs = WATCH_APP_CHECK_TIMEOUT_MS) as? Boolean
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    /** 在手环上打开指定页面（例如让用户打开歌词传输页）。 */
    suspend fun launchWearApp(context: Context, nodeId: String, uri: String) {
        val wearable = wearableClassOrThrow()
        val api = wearable.getMethod("getNodeApi", Context::class.java).invoke(null, context)
            ?: throw WearSdkError.Unknown("NodeApi 为空")
        val task = api.javaClass
            .getMethod("launchWearApp", String::class.java, String::class.java)
            .invoke(api, nodeId, uri)
        awaitTask(task)
    }

    /**
     * 监听小米穿戴服务连接状态。只保留一个监听器。
     *
     * SDK 内部 `d.h` 是未加锁的 ArrayList，而 Android `ServiceConnection` 在主线程遍历它；
     * 因此统一切到主线程增删，避免并发修改异常。
     */
    suspend fun registerServiceListener(context: Context, sink: WearServiceListener): Boolean =
        withContext(Dispatchers.Main.immediate) {
            try {
                val wearable = Class.forName(CLS_WEARABLE)
                val api = wearable.getMethod("getServiceApi", Context::class.java).invoke(null, context)
                    ?: return@withContext false
                val listenerCls = Class.forName(CLS_SERVICE_LISTENER)
                serviceListenerProxy?.let { oldProxy ->
                    removeServiceListenerInternal(api, listenerCls, oldProxy)
                    serviceListenerProxy = null
                    serviceListenerSink = null
                }
                val proxy = newInterfaceProxy(listenerCls) { methodName, _ ->
                    when (methodName) {
                        "onServiceConnected" -> sink.onServiceConnected()
                        "onServiceDisconnected" -> sink.onServiceDisconnected()
                    }
                }
                api.javaClass
                    .getMethod("registerServiceConnectionListener", listenerCls)
                    .invoke(api, proxy)
                serviceListenerProxy = proxy
                serviceListenerSink = sink
                true
            } catch (_: Throwable) {
                false
            }
        }

    fun unregisterServiceListener(context: Context) {
        val appContext = context.applicationContext
        val detach: () -> Unit = {
            val proxy = serviceListenerProxy
            serviceListenerProxy = null
            serviceListenerSink = null
            if (proxy != null) {
                try {
                    val wearable = Class.forName(CLS_WEARABLE)
                    val api = wearable.getMethod("getServiceApi", Context::class.java)
                        .invoke(null, appContext)
                    val listenerCls = Class.forName(CLS_SERVICE_LISTENER)
                    if (api != null) {
                        removeServiceListenerInternal(api, listenerCls, proxy)
                    }
                } catch (_: Throwable) {
                    // 忽略
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            detach()
        } else {
            mainHandler.post(detach)
        }
    }

    private fun removeServiceListenerInternal(api: Any, listenerCls: Class<*>, proxy: Any) {
        try {
            api.javaClass
                .getMethod("unregisterServiceConnectionListener", listenerCls)
                .invoke(api, proxy)
        } catch (_: Throwable) {
            // 忽略
        }
    }

    // ------------------------------------------------------------------
    // 内部：反射与 Task 适配
    // ------------------------------------------------------------------

    private fun wearableClassOrThrow(): Class<*> {
        return try {
            Class.forName(CLS_WEARABLE)
        } catch (_: ClassNotFoundException) {
            throw WearSdkError.SdkUnavailable()
        }
    }

    private fun getSdkClient(context: Context): Any? = try {
        val wearable = Class.forName(CLS_WEARABLE)
        val serviceApi = wearable.getMethod("getServiceApi", Context::class.java)
            .invoke(null, context) ?: return null
        serviceApi.javaClass.getField("apiClient").get(serviceApi)
    } catch (_: Throwable) {
        try {
            Class.forName(CLS_CLIENT)
                .getMethod("a", Context::class.java)
                .invoke(null, context)
        } catch (_: Throwable) {
            null
        }
    }

    private fun resolveSdkClientFields(clientCls: Class<*>): SdkClientFields? = try {
        val contextField = clientCls.getField("c")
        val isBindingField = clientCls.getField("d")
        val pendingField = clientCls.getField("e")
        val remoteField = clientCls.getField("f")
        val connField = clientCls.getField("i")
        val bindMethod = clientCls.getMethod("a")
        val msgListenerField = runCatching {
            clientCls.getField("l").takeIf { it.type.name == CLS_MESSAGE_LISTENER }
        }.getOrNull()
        val typesValid =
            Context::class.java.isAssignableFrom(contextField.type) &&
                isBindingField.type == Boolean::class.javaPrimitiveType &&
                LinkedList::class.java.isAssignableFrom(pendingField.type) &&
                remoteField.type.name == CLS_BINDER_IFACE &&
                ServiceConnection::class.java.isAssignableFrom(connField.type)
        if (!typesValid) {
            null
        } else {
            SdkClientFields(
                context = contextField,
                isBinding = isBindingField,
                pendingCalls = pendingField,
                remote = remoteField,
                serviceConnection = connField,
                messageListener = msgListenerField,
                bindMethod = bindMethod,
            )
        }
    } catch (_: Throwable) {
        null
    }

    private fun readClientState(client: Any, fields: SdkClientFields): Pair<Any?, Boolean> =
        fields.remote.get(client) to (fields.isBinding.getBoolean(client))

    private fun isRemoteBinderAlive(remote: Any): Boolean = try {
        val binder = (remote as? IInterface)?.asBinder() ?: return true
        binder.isBinderAlive && binder.pingBinder()
    } catch (_: Throwable) {
        false
    }

    private fun resetSdkClientBinding(
        client: Any,
        fields: SdkClientFields,
        clearMessageListener: Boolean,
    ) {
        val appCtx = runCatching { fields.context.get(client) as? Context }.getOrNull()
        val conn = runCatching { fields.serviceConnection.get(client) as? ServiceConnection }.getOrNull()
        if (appCtx != null && conn != null) {
            runCatching { appCtx.unbindService(conn) }
        }
        runCatching { fields.remote.set(client, null) }
        runCatching { fields.isBinding.setBoolean(client, false) }
        runCatching {
            val pending = fields.pendingCalls.get(client) as? LinkedList<*>
            if (pending != null) {
                synchronized(pending) { pending.clear() }
            }
        }
        if (clearMessageListener) {
            runCatching { fields.messageListener?.set(client, null) }
        }
    }

    private fun clearStaleSdkMessageListener(context: Context) {
        val client = getSdkClient(context) ?: return
        val fields = resolveSdkClientFields(client.javaClass) ?: return
        runCatching { fields.messageListener?.set(client, null) }
    }

    private fun permissionArray(permissionCls: Class<*>): Any {
        val array = ReflectArray.newInstance(permissionCls, 1)
        ReflectArray.set(array, 0, permissionCls.getField("DEVICE_MANAGER").get(null))
        return array
    }

    /** 读取 Permission[] 的 getName() 列表；非数组 / 反射失败返回空表。 */
    private fun permissionNames(array: Any?): List<String> {
        if (array == null) return emptyList()
        return try {
            val length = ReflectArray.getLength(array)
            (0 until length).mapNotNull { index ->
                val item = ReflectArray.get(array, index) ?: return@mapNotNull null
                item.javaClass.getMethod("getName").invoke(item) as? String
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /**
     * 把 SDK 的 Task<T> 适配成挂起函数。
     *
     * Task 的 addOnSuccessListener / addOnFailureListener 参数是接口，
     * 用 java.lang.reflect.Proxy 在运行时实现；result 用 Any? 返回，由调用方转型。
     */
    private suspend fun awaitTask(task: Any?, timeoutMs: Long = TASK_TIMEOUT_MS): Any? {
        if (task == null) return null
        return try {
            withTimeout(timeoutMs) {
                suspendCancellableCoroutine { cont ->
                    val onSuccessCls = Class.forName(CLS_ON_SUCCESS)
                    val onFailureCls = Class.forName(CLS_ON_FAILURE)
                    val successProxy = newInterfaceProxy(onSuccessCls) { methodName, args ->
                        if (methodName == "onSuccess" && cont.isActive) {
                            cont.resume(args?.getOrNull(0))
                        }
                    }
                    val failureProxy = newInterfaceProxy(onFailureCls) { methodName, args ->
                        if (methodName == "onFailure" && cont.isActive) {
                            val raw = args?.getOrNull(0)
                            val error = (raw as? Throwable) ?: WearSdkError.Unknown("unknown")
                            cont.resumeWithException(mapError(error))
                        }
                    }
                    try {
                        val taskCls = task.javaClass
                        taskCls.getMethod("addOnSuccessListener", onSuccessCls).invoke(task, successProxy)
                        taskCls.getMethod("addOnFailureListener", onFailureCls).invoke(task, failureProxy)
                    } catch (t: Throwable) {
                        if (cont.isActive) cont.resumeWithException(mapError(unwrap(t)))
                    }
                }
            }
        } catch (_: TimeoutCancellationException) {
            throw WearSdkError.Timeout()
        } catch (e: WearSdkError) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            throw mapError(unwrap(t))
        }
    }

    /** 为单个 SDK 回调接口生成动态代理，统一处理 Object 基础方法避免 equals/hashCode NPE。 */
    private fun newInterfaceProxy(
        iface: Class<*>,
        onCall: (methodName: String, args: Array<out Any?>?) -> Unit,
    ): Any = Proxy.newProxyInstance(
        iface.classLoader,
        arrayOf(iface),
        InvocationHandler { proxy, method, args ->
            if (method.declaringClass == Any::class.java) {
                return@InvocationHandler when (method.name) {
                    "equals" -> proxy === args?.getOrNull(0)
                    "hashCode" -> System.identityHashCode(proxy)
                    "toString" -> "${iface.simpleName}@${System.identityHashCode(proxy).toString(16)}"
                    else -> null
                }
            }
            onCall(method.name, args)
            null
        },
    )

    private fun unwrap(t: Throwable): Throwable {
        return if (t is InvocationTargetException && t.targetException != null) {
            t.targetException
        } else {
            t
        }
    }

    private fun mapError(t: Throwable): WearSdkError = WearSdkErrorMapper.map(t)
}
