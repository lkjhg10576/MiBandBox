package com.lkjhg.bandbox.core.transport

/**
 * 「查询 + 订阅」组合的连接态结论（纯函数，无 Android / SDK 依赖，可单测）。
 *
 * 背景：`NodeApi.query` 可能返回 null（查询 API 不可用 / 异常），旧逻辑只判
 * `queried == false`，会把「未知」当通过、静默跳过真实连接态复核。这里把三种
 * 输入显式收口成一张决策表，调用方据此决定是否报 CONNECTED。
 */
data class ConnectionDecision(
    /** 是否可以报告已连接。 */
    val connected: Boolean,

    /** 断开时的可读原因；[connected] 为 true 时恒为 null。 */
    val failureDetail: String?,

    /**
     * 走了「查询不可用、改用订阅监听」分支。调用方需写一条 SYS 日志说明
     * 本次未能复核连接态，后续变化完全依赖订阅推送。
     */
    val subscriptionFallback: Boolean = false,

    /**
     * 查询明确为已连接、但订阅失败：连接仍可用，只是失去连接态变化推送。
     * 调用方记 warning，不阻断。
     */
    val subscriptionDegraded: Boolean = false,
)

/**
 * 连接态复核判定（纯逻辑）。
 *
 * 决策表：
 * - query=false → 断开；
 * - query=null 且 subscribe=false → 无法复核连接态，按断开处理并给出可读原因；
 * - query=null 且 subscribe=true → 视为已连接（后续变化由订阅推送）；
 * - query=true → 已连接（subscribe 失败只降级为 warning，不阻断）。
 */
object ConnectionGate {

    fun decide(queried: Boolean?, subscribed: Boolean): ConnectionDecision = when {
        // 查询明确说没连上：无论订阅是否成功都判断开。
        queried == false -> ConnectionDecision(
            connected = false,
            failureDetail = "手环未连接，请先在小米运动健康中连接手环",
        )

        // 查询不可用且订阅也失败：无法复核，绝不伪造已连接。
        queried == null && !subscribed -> ConnectionDecision(
            connected = false,
            failureDetail = "无法复核连接态（查询不可用且订阅失败），已按未连接处理",
        )

        // 查询不可用但订阅成功：先认已连接，后续断开由订阅推送。
        queried == null -> ConnectionDecision(
            connected = true,
            failureDetail = null,
            subscriptionFallback = true,
        )

        // 查询明确已连接：订阅失败只影响变化推送，不影响本次结论。
        else -> ConnectionDecision(
            connected = true,
            failureDetail = null,
            subscriptionDegraded = !subscribed,
        )
    }
}
