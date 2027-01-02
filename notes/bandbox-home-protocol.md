# BandBox 首页自定义排序同步协议（`bandbox-home` v1）

本文档定义 Android 手机伴侣与 BandBox 手环端之间用于同步首页自定义排序与可选首页样式的双向协议。

## 传输与接入

- 复用现有 Xiaomi Wear interconnect 通道与 `bandbox-hb` 双向心跳机制。
- 公共 JSON 信封：`{ "app": "bandbox-home", "v": 1, "type": "...", "id": "...", ... }`
- 请求 `id` 校验规则：`^[A-Za-z0-9_.:-]{1,64}$`，单帧上限 `16 KB`。
- 冷启动减负：`src/app.ux` **不**引入 `homeProtocol.js` / `homeBridge.js`；`pushInbox.js` 仅按 `"bandbox-home"` 字符串将消息分入 `home` 缓冲桶。
- 认领入口：手环首页（`src/pages/home/home.ux`）与统一接收页（`src/pages/set/transfer/transfer.ux`）在 `onShow` 中调用 `homeBridge.init(...)` 认领 `home` 桶；离页 `disarm` 仅释放本页监听与 `layoutApi` 引用。

## 消息定义

### 1. `get`（手机 → 手环）

```json
{ "app": "bandbox-home", "v": 1, "type": "get", "id": "get-m9ab1-1" }
```

### 2. `state`（手环 → 手机）

```json
{
  "app": "bandbox-home",
  "v": 1,
  "type": "state",
  "id": "get-m9ab1-1",
  "profile": "band10",
  "shape": "pill-shaped",
  "cols": 2,
  "layout": "grid",
  "homeStyle": "grid",
  "todayAuto": false,
  "hasToday": true,
  "showToday": true,
  "lowPerf": false,
  "rev": "1e8-a1b2c3d4",
  "catalog": ["calculator", "notebook", "..."],
  "order": ["calculator", "notebook", "..."],
  "hasCustomOrder": false,
  "pin": ["calculator"],
  "favCount": 2,
  "hasFav": true,
  "hide": []
}
```

说明：
- 目标日仅同步布尔值 `todayAuto` / `hasToday` / `showToday`，**不读取也不传输用户目标日标题、日期或内容**。
- 工具图标由手机端构建期脚本（`android-companion/scripts/prepare-home-preview.py`）从仓库真源生成，蓝牙只传工具 ID 与必要状态。
- `rev` 为基于快照全部字段计算的确定性 FNV-1a 版本标识；置顶、收藏数量、隐藏、排序、样式、目标日显隐、低性能模式或目录任一变化都会改变 `rev`。

### 3. `set`（手机 → 手环）

```json
{
  "app": "bandbox-home",
  "v": 1,
  "type": "set",
  "id": "set-m9ab2-2",
  "profile": "band10",
  "baseRev": "1e8-a1b2c3d4",
  "order": ["rss", "calculator", "..."],
  "applyLayout": false
}
```

字段约束：
- `profile`：若非空则必须等于当前手环 `PROFILE`，不一致返回 `err(profile-mismatch)`（附最新 `state`）。
- `baseRev`：必须等于手环当前快照 `rev`，不一致返回 `err(conflict)`（附最新 `rev` 与 `state`）。
- `clearOrder`：可选布尔值；为 `true` 时移除 KV 键 `homeOrder`（恢复默认排序），此时无需传 `order`。
- `order`：`clearOrder != true` 时必填，必须是当前目录全部工具 ID 的完整排列（无重复、无未知、无缺失）。
- `applyLayout`：可选布尔值；为 `true` 时校验 `layout`：
  - 2 列机型（`band9` / `band10`）：允许 `grid`、`list`。
  - 3 列机型（`pro336` / `rw432`）：允许 `grid2`、`list`（不允许将三栏 `grid` 或 `cat` 作为自定义排序应用样式）。
  - 仅在 `kv.flush(cb)` 确认落盘成功后才同步写入 `layoutFlag` 与 `app.setHomeLayout`。

### 4. `ack`（手环 → 手机）

```json
{
  "app": "bandbox-home",
  "v": 1,
  "type": "ack",
  "id": "set-m9ab2-2",
  "ok": true,
  "rev": "1e8-deadbeef",
  "state": { "...": "更新后的完整快照" }
}
```

### 5. `err`（手环 → 手机）

```json
{
  "app": "bandbox-home",
  "v": 1,
  "type": "err",
  "id": "set-m9ab2-2",
  "reason": "conflict",
  "rev": "1e8-99999999",
  "state": { "...": "冲突/机型不匹配时附带当前快照" }
}
```

错误码：
- `bad-json` / `version` / `bad-type` / `bad-request`：帧格式或版本非法。
- `profile-mismatch`：连接设备机型与草稿来源不符。
- `conflict`：`baseRev` 与当前手环配置版本不一致。
- `bad-order`：排序数组不完整、有重复或含未知 ID。
- `bad-layout`：目标样式不合法。
- `busy`：上一条 `set` 正在写盘中。
- `storage-failed`：KV 读盘未确认，拒绝覆盖。
- `write-failed`：持久化写入失败，已回滚内存状态，未发送 `ack`。

## 可靠性与持久化语义

1. **持久化确认回调**：`src/utils/kv.js` 新增 `flush(cb)`：
   - 非 `band9`：仅在 `file.writeText` 成功时回调 `cb(true)`。
   - `band9`（双存储）：仅在文件或 `@system.storage` 镜像至少一路确认落盘，且失败侧已完成元信息/旧镜像清理后回调 `cb(true)`；两路均失败回调 `cb(false, 'write-failed')`。
   - `readUnconfirmed` / 序列化失败：立即回调 `cb(false, reason)`，绝不误报成功。
2. **重复请求幂等**：手环端维护最近 16 条 `set` 请求缓存（`id + 参数指纹`）。相同 `id` 且参数一致时直接重放已缓存 `ack` / `err`，不重复写盘；相同 `id` 但参数不同返回 `err(bad-request)`。
3. **写失败回滚**：`kv.flush(cb)` 回调失败时恢复修改前的 `homeOrder` / `home` / `homeStyle` 内存值，不更新 `layoutFlag` 或页面布局，并返回 `err(write-failed)`。
4. **回执丢失判定**：手机端等待 `ack` 超时后再次执行 `probeLink()`：
   - 仍在线 → 提示「未收到保存确认（回执可能丢失）」，保留请求 `id`，再次点击保存可复用同 `id` 触发幂等重放。
   - 离线 → 提示链路中断并保留草稿。
5. **旧版手环兼容**：打开编辑器时若 `probeLink()` 心跳成功但 `get` 超时，再探活确认仍在线，则提示「手环端 BandBox 版本较旧，暂不支持首页布局同步」。
6. **圆屏支持**：支持 `band9` / `band10` / `pro336` / `rw432` 与圆屏 `watch466` / `watch466_41` / `watch480`（`shape === "circle"`）。圆屏 `grid` 模式对应 3-4-3 网格（每页 10 项、底部 `.pagerC` + `.pgNumC` 翻页条），`list` 模式仍为每页 8 项；仅在 `profile` 与 `shape` 组合合法且属于支持集时开放编辑，否则展示不支持提示。

## 排序规则与备份兼容

- KV 键名：`homeOrder`（完整工具 ID 排列）。
- 首页构建顺序：`置顶工具 → 收藏入口 → 自定义排序的普通工具 → 设置`。
- 隐藏与置顶工具保留在 `homeOrder` 原始位置，恢复显示或取消置顶后自动回到原位。
- 仅 `list`、原生双栏/圆屏 3-4-3 `grid`（2 列机）和大屏双栏 `grid2`（3 列机）应用自定义排序；三栏 `grid` 与分类 `cat` 保持原有默认顺序。
- 全量备份与冷启动原子恢复直接包含整个 `kv` 对象，`homeOrder` 自动随备份恢复。
- 设置页「恢复默认设置」执行 `g.kv.reset()`，`homeOrder` 同步清空。
