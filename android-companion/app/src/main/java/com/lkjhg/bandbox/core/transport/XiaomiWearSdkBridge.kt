package com.lkjhg.bandbox.core.transport

import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.lang.reflect.Array as ReflectArray
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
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

    class Timeout : WearSdkError("小米穿戴服务响应超时")

    class Unknown(detail: String) : WearSdkError("小米穿戴通信失败：$detail")
}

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
}

/** 小米穿戴 App 与它的服务连接状态（可选监听）。 */
interface WearServiceListener {
    fun onServiceConnected()
    fun onServiceDisconnected()
}

object XiaomiWearSdkBridge {
    private const val CLS_WEARABLE = "com.xiaomi.xms.wearable.Wearable"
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

    private const val HOST_PACKAGES = "com.xiaomi.wearable|com.mi.health"
    private const val TASK_TIMEOUT_MS = 12_000L

    /** 消息监听代理必须强引用，否则可能被 GC，SDK 回调就静默失效。 */
    private val messageListeners = ConcurrentHashMap<String, Any>()

    private var serviceListenerProxy: Any? = null
    private var serviceListenerSink: WearServiceListener? = null

    /** 当前 APK 是否带上了 AAR（仅 Class.forName，不加载实现）。 */
    fun isSdkPresent(): Boolean {
        return try {
            Class.forName(CLS_WEARABLE)
            true
        } catch (_: ClassNotFoundException) {
            false
        }
    }

    /** 手机是否装了小米运动健康 / 小米穿戴。注意 manifest 需要 <queries> 才能看见。 */
    fun isHostInstalled(context: Context): Boolean {
        for (pkg in HOST_PACKAGES.split('|')) {
            try {
                context.packageManager.getPackageInfo(pkg, 0)
                return true
            } catch (_: PackageManager.NameNotFoundException) {
                // 继续查下一个
            } catch (_: Exception) {
                // 包可见性/系统异常都按未安装处理
            }
        }
        return false
    }

    /** 查询已连接的穿戴设备；一次只会有一台。 */
    suspend fun connectedNode(context: Context): WearNode {
        val wearable = wearableClassOrThrow()
        val nodeApi = wearable.getMethod("getNodeApi", Context::class.java).invoke(null, context)
            ?: throw WearSdkError.Unknown("NodeApi 为空")
        val task = nodeApi.javaClass.getMethod("getConnectedNodes").invoke(nodeApi)
        val result = awaitTask(task)
        @Suppress("UNCHECKED_CAST")
        val nodes = result as? List<Any?> ?: emptyList()
        if (nodes.isEmpty()) throw WearSdkError.DeviceDisconnected()
        val node = nodes[0] ?: throw WearSdkError.DeviceDisconnected()
        val nodeCls = Class.forName(CLS_NODE)
        val id = nodeCls.getField("id").get(node) as? String ?: ""
        val name = nodeCls.getField("name").get(node) as? String ?: ""
        if (id.isBlank()) throw WearSdkError.Unknown("设备 id 为空")
        return WearNode(id = id, name = name.ifBlank { "小米手环" })
    }

    /**
     * 查询并（必要时）申请 DEVICE_MANAGER / NOTIFY。
     *
     * `requestPermission` 返回的是「本次授权成功的 Permission[]」，不是 boolean；
     * 因此逐项核对请求的权限是否都被授予，部分授权按未授权处理。
     */
    suspend fun ensurePermissions(context: Context, nodeId: String): PermissionResult {
        val wearable = wearableClassOrThrow()
        val authApi = wearable.getMethod("getAuthApi", Context::class.java).invoke(null, context)
            ?: throw WearSdkError.Unknown("AuthApi 为空")
        val permissionCls = Class.forName(CLS_PERMISSION)
        val permissions = permissionArray(permissionCls)
        val arrayCls = permissions.javaClass
        val requestedNames = permissionNames(permissions)

        val checkTask = authApi.javaClass
            .getMethod("checkPermissions", String::class.java, arrayCls)
            .invoke(authApi, nodeId, permissions)
        val checked = awaitTask(checkTask) as? BooleanArray
        if (checked != null && checked.isNotEmpty() && checked.all { it }) {
            return PermissionResult(allGranted = true, grantedNames = requestedNames, deniedNames = emptyList())
        }

        val requestTask = authApi.javaClass
            .getMethod("requestPermission", String::class.java, arrayCls)
            .invoke(authApi, nodeId, permissions)
        val granted = awaitTask(requestTask)
        val grantedNames = permissionNames(granted)
        val allGranted = PermissionGate.isFullyGranted(requestedNames, grantedNames)
        val denied = requestedNames.filter { it !in grantedNames.toSet() }
        return PermissionResult(allGranted = allGranted, grantedNames = grantedNames, deniedNames = denied)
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
     * 注册入站监听。返回 false 表示 SDK/接口不可用或注册失败。
     *
     * `addListener` 返回 Task，必须经 [awaitTask] 等它落定：注册是异步的，
     * 直接丢弃 Task 会让「注册失败」被静默吞掉、调用方仍以为监听已就位。
     * 失败时清掉 map 里可能残留的同节点条目（含上一次 connect 的旧 proxy），
     * 避免泄漏到下一次 connect 覆盖该条目之前一直挂着。
     */
    suspend fun addMessageListener(
        context: Context,
        nodeId: String,
        onMessage: (nodeId: String, payload: ByteArray) -> Unit,
    ): Boolean {
        return try {
            val wearable = Class.forName(CLS_WEARABLE)
            val api = wearable.getMethod("getMessageApi", Context::class.java).invoke(null, context)
                ?: return false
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
                    runCatching {
                        val rmTask = api.javaClass.getMethod("removeListener", String::class.java)
                            .invoke(api, nodeId)
                        awaitTask(rmTask)
                    }
                    awaitTask(addMethod.invoke(api, nodeId, proxy))
                } else {
                    throw e
                }
            }
            messageListeners[nodeId] = proxy
            true
        } catch (_: Throwable) {
            // 注册未落定（超时 / SDK 异常 / 反射失败）：自清理，绝不留半条监听。
            messageListeners.remove(nodeId)
            false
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

    /** 查询手环连接态（NodeApi.query + DataItem.ITEM_CONNECTION）。失败返回 null = 未知。 */
    suspend fun queryConnection(context: Context, nodeId: String): Boolean? {
        return try {
            val wearable = Class.forName(CLS_WEARABLE)
            val api = wearable.getMethod("getNodeApi", Context::class.java).invoke(null, context)
                ?: return null
            val dataItemCls = Class.forName(CLS_DATA_ITEM)
            val item = dataItemCls.getField("ITEM_CONNECTION").get(null) ?: return null
            val task = api.javaClass
                .getMethod("query", String::class.java, dataItemCls)
                .invoke(api, nodeId, item)
            val result = awaitTask(task) ?: return null
            result.javaClass.getField("isConnected").get(result) as? Boolean
        } catch (_: Throwable) {
            null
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
    ): Boolean {
        return try {
            val wearable = Class.forName(CLS_WEARABLE)
            val api = wearable.getMethod("getNodeApi", Context::class.java).invoke(null, context)
                ?: return false
            val dataItemCls = Class.forName(CLS_DATA_ITEM)
            val item = dataItemCls.getField("ITEM_CONNECTION").get(null) ?: return false
            val listenerCls = Class.forName(CLS_ON_DATA_CHANGED)
            val connectedStatus = Class.forName(CLS_DATA_SUBSCRIBE_RESULT)
                .getField("RESULT_CONNECTION_CONNECTED").getInt(null)
            val proxy = newInterfaceProxy(listenerCls) { methodName, args ->
                if (methodName == "onDataChanged") {
                    val result = args?.getOrNull(2)
                    val status = result?.javaClass?.getMethod("getConnectedStatus")?.invoke(result) as? Int
                    if (status != null) listener(status == connectedStatus)
                }
            }
            val task = api.javaClass
                .getMethod("subscribe", String::class.java, dataItemCls, listenerCls)
                .invoke(api, nodeId, item, proxy)
            awaitTask(task)
            true
        } catch (_: Throwable) {
            false
        }
    }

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

    /** 查询手环端是否已安装 BandBox（可选，失败返回 null = 未知）。 */
    suspend fun isWatchAppInstalled(context: Context, nodeId: String): Boolean? {
        return try {
            val wearable = Class.forName(CLS_WEARABLE)
            val api = wearable.getMethod("getNodeApi", Context::class.java).invoke(null, context) ?: return null
            val task = api.javaClass.getMethod("isWearAppInstalled", String::class.java).invoke(api, nodeId)
            awaitTask(task) as? Boolean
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

    /** 监听小米穿戴服务连接状态。只保留一个监听器。 */
    fun registerServiceListener(context: Context, sink: WearServiceListener): Boolean {
        return try {
            val wearable = Class.forName(CLS_WEARABLE)
            val api = wearable.getMethod("getServiceApi", Context::class.java).invoke(null, context)
                ?: return false
            val listenerCls = Class.forName(CLS_SERVICE_LISTENER)
            unregisterServiceListener(context)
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
        val proxy = serviceListenerProxy ?: return
        serviceListenerProxy = null
        serviceListenerSink = null
        try {
            val wearable = Class.forName(CLS_WEARABLE)
            val api = wearable.getMethod("getServiceApi", Context::class.java).invoke(null, context) ?: return
            val listenerCls = Class.forName(CLS_SERVICE_LISTENER)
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

    private fun permissionArray(permissionCls: Class<*>): Any {
        val array = ReflectArray.newInstance(permissionCls, 2)
        ReflectArray.set(array, 0, permissionCls.getField("DEVICE_MANAGER").get(null))
        ReflectArray.set(array, 1, permissionCls.getField("NOTIFY").get(null))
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
    private suspend fun awaitTask(task: Any?): Any? {
        if (task == null) return null
        return try {
            withTimeout(TASK_TIMEOUT_MS) {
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

    private fun mapError(t: Throwable): WearSdkError {
        val name = t.javaClass.simpleName
        return when (name) {
            "SignatureVerifyFailedException" -> WearSdkError.SignatureVerifyFailed()
            "AppNotInstalledException" -> WearSdkError.WatchAppNotInstalled()
            "PermissionDeniedException" -> WearSdkError.PermissionDenied()
            "DeviceDisconnectedException" -> WearSdkError.DeviceDisconnected()
            else -> WearSdkError.Unknown(t.message ?: name)
        }
    }
}
