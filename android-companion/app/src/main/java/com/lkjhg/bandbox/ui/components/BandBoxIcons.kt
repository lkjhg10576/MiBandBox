package com.lkjhg.bandbox.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.AddCircle
import top.yukonga.miuix.kmp.icon.symbol.Back
import top.yukonga.miuix.kmp.icon.symbol.Backup
import top.yukonga.miuix.kmp.icon.symbol.Bluetooth
import top.yukonga.miuix.kmp.icon.symbol.Bookmarked
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.ConnectionSpeed
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.CurrencyConversion
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.DigitalStatistics
import top.yukonga.miuix.kmp.icon.symbol.Download
import top.yukonga.miuix.kmp.icon.symbol.DrawerListHandle
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.Error1
import top.yukonga.miuix.kmp.icon.symbol.ExpandLess
import top.yukonga.miuix.kmp.icon.symbol.ExpandMore1
import top.yukonga.miuix.kmp.icon.symbol.ExpressDeliveryTakeout
import top.yukonga.miuix.kmp.icon.symbol.FavoritesFill
import top.yukonga.miuix.kmp.icon.symbol.Feedback1
import top.yukonga.miuix.kmp.icon.symbol.FullScreen
import top.yukonga.miuix.kmp.icon.symbol.Help
import top.yukonga.miuix.kmp.icon.symbol.Hide
import top.yukonga.miuix.kmp.icon.symbol.Import
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.GridView
import top.yukonga.miuix.kmp.icon.symbol.Key
import top.yukonga.miuix.kmp.icon.symbol.Link
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.icon.symbol.Lock
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.Music1
import top.yukonga.miuix.kmp.icon.symbol.Next
import top.yukonga.miuix.kmp.icon.symbol.NotesFill
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.OpenWithOtherApp
import top.yukonga.miuix.kmp.icon.symbol.Paste
import top.yukonga.miuix.kmp.icon.symbol.PasteEditPoint
import top.yukonga.miuix.kmp.icon.symbol.Pin
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Reset
import top.yukonga.miuix.kmp.icon.symbol.Scan
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.SearchBoxClear
import top.yukonga.miuix.kmp.icon.symbol.SecurityStatus
import top.yukonga.miuix.kmp.icon.symbol.Send
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.icon.symbol.SignalStrength
import top.yukonga.miuix.kmp.icon.symbol.Sort1
import top.yukonga.miuix.kmp.icon.symbol.Stopwatch
import top.yukonga.miuix.kmp.icon.symbol.SwapSmallWindows
import top.yukonga.miuix.kmp.icon.symbol.Timer
import top.yukonga.miuix.kmp.icon.symbol.Undo
import top.yukonga.miuix.kmp.icon.symbol.UniversalRemote
import top.yukonga.miuix.kmp.icon.symbol.UploadCloud
import top.yukonga.miuix.kmp.symbol.Symbol
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.theme.LocalContentColor

/**
 * 应用用到的 Miuix 可变 Symbol 图标（HyperOS 同款字形、连续字重）。
 * 统一从这里取，避免各页面散落 icon import；品牌标（GitHub / Google）仍用矢量 drawable。
 */
object BandBoxIcons {
    val Settings: VariableSymbol = MiuixIcons.Symbol.Settings
    val Back: VariableSymbol = MiuixIcons.Symbol.Back
    val Next: VariableSymbol = MiuixIcons.Symbol.Next
    val Refresh: VariableSymbol = MiuixIcons.Symbol.Refresh
    val More: VariableSymbol = MiuixIcons.Symbol.More
    val Send: VariableSymbol = MiuixIcons.Symbol.Send
    val Scan: VariableSymbol = MiuixIcons.Symbol.Scan
    val Search: VariableSymbol = MiuixIcons.Symbol.Search
    val Timer: VariableSymbol = MiuixIcons.Symbol.Timer
    val Stopwatch: VariableSymbol = MiuixIcons.Symbol.Stopwatch
    val Add: VariableSymbol = MiuixIcons.Symbol.Add
    val AddCircle: VariableSymbol = MiuixIcons.Symbol.AddCircle
    val Close: VariableSymbol = MiuixIcons.Symbol.Close1
    val Clear: VariableSymbol = MiuixIcons.Symbol.SearchBoxClear
    val Delete: VariableSymbol = MiuixIcons.Symbol.Delete
    val Edit: VariableSymbol = MiuixIcons.Symbol.Edit
    val Copy: VariableSymbol = MiuixIcons.Symbol.Copy
    val Paste: VariableSymbol = MiuixIcons.Symbol.Paste
    val PasteEditPoint: VariableSymbol = MiuixIcons.Symbol.PasteEditPoint
    val Ok: VariableSymbol = MiuixIcons.Symbol.Ok
    val Info: VariableSymbol = MiuixIcons.Symbol.Info
    val Help: VariableSymbol = MiuixIcons.Symbol.Help
    val Feedback: VariableSymbol = MiuixIcons.Symbol.Feedback1
    val Error: VariableSymbol = MiuixIcons.Symbol.Error1
    val ChevronRight: VariableSymbol = MiuixIcons.Symbol.ChevronForward
    val ChevronLeft: VariableSymbol = MiuixIcons.Symbol.ChevronBackward
    val DragHandle: VariableSymbol = MiuixIcons.Symbol.DrawerListHandle
    val Sort: VariableSymbol = MiuixIcons.Symbol.Sort1
    val Lock: VariableSymbol = MiuixIcons.Symbol.Lock
    val Pin: VariableSymbol = MiuixIcons.Symbol.Pin
    val Hide: VariableSymbol = MiuixIcons.Symbol.Hide
    val Undo: VariableSymbol = MiuixIcons.Symbol.Undo
    val Reset: VariableSymbol = MiuixIcons.Symbol.Reset
    val ArrowUp: VariableSymbol = MiuixIcons.Symbol.ExpandLess
    val ArrowDown: VariableSymbol = MiuixIcons.Symbol.ExpandMore1
    val FullScreen: VariableSymbol = MiuixIcons.Symbol.FullScreen
    val Link: VariableSymbol = MiuixIcons.Symbol.Link
    val OpenExternal: VariableSymbol = MiuixIcons.Symbol.OpenWithOtherApp
    val Import: VariableSymbol = MiuixIcons.Symbol.Import
    val Export: VariableSymbol = MiuixIcons.Symbol.UploadCloud
    val Download: VariableSymbol = MiuixIcons.Symbol.Download
    val Bluetooth: VariableSymbol = MiuixIcons.Symbol.Bluetooth
    val Shield: VariableSymbol = MiuixIcons.Symbol.SecurityStatus
    val Signal: VariableSymbol = MiuixIcons.Symbol.SignalStrength

    // 底部导航（使用通用四宫格仪表盘图标，避免米家 MiHome Logo 混淆）
    val Home: VariableSymbol = MiuixIcons.Symbol.GridView
    val Transfer: VariableSymbol = MiuixIcons.Symbol.SwapSmallWindows
    val Feeds: VariableSymbol = MiuixIcons.Symbol.ListView

    // 功能图标
    val Diagnostics: VariableSymbol = MiuixIcons.Symbol.ConnectionSpeed
    val Lyrics: VariableSymbol = MiuixIcons.Symbol.Music1
    val Totp: VariableSymbol = MiuixIcons.Symbol.Key
    val QrCode: VariableSymbol = MiuixIcons.Symbol.Scan
    val Note: VariableSymbol = MiuixIcons.Symbol.NotesFill
    val Remote: VariableSymbol = MiuixIcons.Symbol.UniversalRemote
    val Backup: VariableSymbol = MiuixIcons.Symbol.Backup
    val Stock: VariableSymbol = MiuixIcons.Symbol.DigitalStatistics
    val Exchange: VariableSymbol = MiuixIcons.Symbol.CurrencyConversion
    val Hot: VariableSymbol = MiuixIcons.Symbol.FavoritesFill
    val Express: VariableSymbol = MiuixIcons.Symbol.ExpressDeliveryTakeout
    val Rss: VariableSymbol = MiuixIcons.Symbol.Bookmarked
}

/** 用 Miuix 可变字重 Symbol 画图标；默认继承 Miuix 的 LocalContentColor。 */
@Composable
fun BandBoxIcon(
    icon: VariableSymbol,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    weight: Float = SymbolWeights.Medium,
) {
    Symbol(
        symbol = icon,
        contentDescription = contentDescription,
        modifier = modifier,
        weight = weight,
        tint = tint,
    )
}
