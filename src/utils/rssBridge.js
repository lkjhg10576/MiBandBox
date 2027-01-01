/**
 * RSS 桥接适配器：按需向 feedTransport 注册 rss* 槽位（零 stock/fx / hot 依赖）。
 * 传输经 ./feedTransportShim 转发到应用入口注册的完整实现。
 */
import transport from './feedTransportShim.js'
import rss from './rssProtocol.js'
import rssCache from './rssCache.js'

transport.register('rssFeeds', {
  aliases: ['rss_feeds_req'],
  pushType: rss.TYPES.RSS_FEEDS_PUSH,
  resType: rss.TYPES.RSS_FEEDS_RES,
  validate: rss.validateRssFeedsRes,
  onPush: (res) => { if (res.ok) rssCache.saveRssMeta(res) },
  onRes: (res) => { if (res.ok) rssCache.saveRssMeta(res) },
  buildReq: (id, o) => rss.rssFeedsReqMessage({
    id: id,
    force: o.force === undefined ? 1 : o.force
  })
})

transport.register('rssList', {
  aliases: ['rss_list_req'],
  resType: rss.TYPES.RSS_LIST_RES,
  validate: rss.validateRssListRes,
  onRes: (res) => {
    if (res.ok && res.page === 1) rssCache.saveRssList(res.filter, res.fid, res)
  },
  buildReq: (id, o) => rss.rssListReqMessage({
    id: id,
    filter: o.filter,
    fid: o.fid,
    page: o.page,
    pageSize: o.pageSize
  })
})

transport.register('rssBody', {
  aliases: ['rss_body_req'],
  resType: rss.TYPES.RSS_BODY_RES,
  validate: rss.validateRssBodyRes,
  buildReq: (id, o) => rss.rssBodyReqMessage({
    id: id,
    aid: o.aid,
    rev: o.rev,
    page: o.page,
    count: o.count,
    dictVersion: o.dictVersion,
    pageBytes: o.pageBytes
  })
})

transport.register('rssRead', {
  aliases: ['rss_read'],
  resType: rss.TYPES.RSS_READ_ACK,
  handleRaw: (ctx) => {
    const checked = rss.validateRssReadAck(ctx.raw)
    if (!checked.ok) {
      const entry = ctx.st.pending.rssRead
      if (entry && entry.id === ctx.parsed.msg.id) {
        ctx.finish('rssRead', entry, { ok: false, invalid: true, requestFailed: true, reason: checked.reason })
      }
      return
    }
    if (checked.res.ok) rssCache.ackPendingRead(checked.res)
    ctx.notify({ kind: 'rssRead', res: checked.res, ack: true })
    const entry = ctx.st.pending.rssRead
    if (entry && entry.id === checked.res.id) {
      ctx.finish('rssRead', entry, { ok: true, res: checked.res, requestFailed: false })
    }
  },
  buildReq: (id, o) => rss.rssReadMessage({
    id: id,
    aid: o.aid,
    rev: o.rev,
    offset: o.offset,
    status: o.status
  })
})

export default transport
