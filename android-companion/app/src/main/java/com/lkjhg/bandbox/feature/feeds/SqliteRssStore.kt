package com.lkjhg.bandbox.feature.feeds

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * 基于 Android 内置 [SQLiteOpenHelper] 的 RSS 存储实现（零新增依赖）。
 */
class SqliteRssStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION),
    RssStore {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS feeds (
              id TEXT PRIMARY KEY,
              url TEXT NOT NULL UNIQUE,
              title TEXT NOT NULL,
              group_name TEXT NOT NULL DEFAULT '',
              enabled INTEGER NOT NULL DEFAULT 1,
              etag TEXT NOT NULL DEFAULT '',
              last_modified TEXT NOT NULL DEFAULT '',
              summary_only INTEGER NOT NULL DEFAULT 0,
              last_fetched_at INTEGER NOT NULL DEFAULT 0,
              last_manual_at INTEGER NOT NULL DEFAULT 0,
              last_error TEXT NOT NULL DEFAULT '',
              fail_count INTEGER NOT NULL DEFAULT 0,
              paused_until INTEGER NOT NULL DEFAULT 0,
              sort_order INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS articles (
              aid TEXT PRIMARY KEY,
              fid TEXT NOT NULL,
              ext_key TEXT NOT NULL,
              title TEXT NOT NULL,
              link TEXT NOT NULL DEFAULT '',
              body TEXT NOT NULL,
              content_hash TEXT NOT NULL,
              rev INTEGER NOT NULL DEFAULT 1,
              pub_at INTEGER,
              first_seen_at INTEGER NOT NULL,
              time_unknown INTEGER NOT NULL DEFAULT 0,
              truncated_phone INTEGER NOT NULL DEFAULT 0,
              summary_only INTEGER NOT NULL DEFAULT 0,
              read_state TEXT NOT NULL DEFAULT 'unread',
              read_offset INTEGER NOT NULL DEFAULT 0,
              last_read_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_articles_fid_time ON articles(fid, COALESCE(pub_at, first_seen_at) DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_articles_read ON articles(read_state, last_read_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    override fun listFeeds(): List<RssFeed> {
        val out = ArrayList<RssFeed>()
        readableDatabase.rawQuery(
            "SELECT id,url,title,group_name,enabled,etag,last_modified,summary_only,last_fetched_at,last_manual_at,last_error,fail_count,paused_until,sort_order FROM feeds ORDER BY sort_order ASC, title ASC",
            null,
        ).use { c ->
            while (c.moveToNext()) out.add(readFeed(c))
        }
        return out
    }

    override fun getFeed(fid: String): RssFeed? {
        readableDatabase.rawQuery(
            "SELECT id,url,title,group_name,enabled,etag,last_modified,summary_only,last_fetched_at,last_manual_at,last_error,fail_count,paused_until,sort_order FROM feeds WHERE id=?",
            arrayOf(fid),
        ).use { c ->
            return if (c.moveToFirst()) readFeed(c) else null
        }
    }

    override fun upsertFeed(feed: RssFeed) {
        val cv = ContentValues().apply {
            put("id", feed.id)
            put("url", feed.url)
            put("title", feed.title)
            put("group_name", feed.groupName)
            put("enabled", if (feed.enabled) 1 else 0)
            put("etag", feed.etag)
            put("last_modified", feed.lastModified)
            put("summary_only", if (feed.summaryOnly) 1 else 0)
            put("last_fetched_at", feed.lastFetchedAt)
            put("last_manual_at", feed.lastManualAt)
            put("last_error", feed.lastError)
            put("fail_count", feed.failCount)
            put("paused_until", feed.pausedUntil)
            put("sort_order", feed.sortOrder)
        }
        writableDatabase.insertWithOnConflict("feeds", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun deleteFeed(fid: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("articles", "fid=?", arrayOf(fid))
            db.delete("feeds", "id=?", arrayOf(fid))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun listArticles(filter: String, fid: String, limit: Int, offset: Int): List<RssArticle> {
        val (where, args, orderBy) = buildFilterQuery(filter, fid)
        val lim = if (limit == Int.MAX_VALUE) 1000 else limit.coerceAtLeast(0)
        val off = offset.coerceAtLeast(0)
        val out = ArrayList<RssArticle>()
        readableDatabase.rawQuery(
            "SELECT aid,fid,ext_key,title,link,body,content_hash,rev,pub_at,first_seen_at,time_unknown,truncated_phone,summary_only,read_state,read_offset,last_read_at FROM articles WHERE $where ORDER BY $orderBy LIMIT $lim OFFSET $off",
            args,
        ).use { c ->
            while (c.moveToNext()) out.add(readArticle(c))
        }
        return out
    }

    override fun countArticles(filter: String, fid: String): Int {
        val (where, args, _) = buildFilterQuery(filter, fid)
        readableDatabase.rawQuery("SELECT COUNT(*) FROM articles WHERE $where", args).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    override fun countUnread(fid: String?): Int {
        val sql = if (fid != null) {
            "SELECT COUNT(*) FROM articles WHERE fid=? AND read_state<>'read'"
        } else {
            "SELECT COUNT(*) FROM articles a JOIN feeds f ON a.fid=f.id WHERE f.enabled=1 AND a.read_state<>'read'"
        }
        val args = if (fid != null) arrayOf(fid) else null
        readableDatabase.rawQuery(sql, args).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    override fun getArticle(aid: String): RssArticle? {
        readableDatabase.rawQuery(
            "SELECT aid,fid,ext_key,title,link,body,content_hash,rev,pub_at,first_seen_at,time_unknown,truncated_phone,summary_only,read_state,read_offset,last_read_at FROM articles WHERE aid=?",
            arrayOf(aid),
        ).use { c ->
            return if (c.moveToFirst()) readArticle(c) else null
        }
    }

    override fun upsertParsedArticle(
        fid: String,
        entry: ParsedRssEntry,
        summaryOnly: Boolean,
        nowMillis: Long,
    ): Pair<Boolean, Boolean> {
        val existing = getArticle(entry.aid)
        if (existing == null) {
            val cv = ContentValues().apply {
                put("aid", entry.aid)
                put("fid", fid)
                put("ext_key", entry.extKey)
                put("title", entry.title)
                put("link", entry.link)
                put("body", entry.body)
                put("content_hash", entry.contentHash)
                put("rev", 1)
                if (entry.pubAtMillis != null) put("pub_at", entry.pubAtMillis) else putNull("pub_at")
                put("first_seen_at", nowMillis)
                put("time_unknown", if (entry.timeUnknown) 1 else 0)
                put("truncated_phone", if (entry.truncatedPhone) 1 else 0)
                put("summary_only", if (summaryOnly || !entry.hasFullContent) 1 else 0)
                put("read_state", RssArticle.STATE_UNREAD)
                put("read_offset", 0)
                put("last_read_at", 0L)
            }
            writableDatabase.insertWithOnConflict("articles", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            return true to false
        }
        if (existing.contentHash == entry.contentHash) {
            if (existing.pubAtMillis == null && entry.pubAtMillis != null) {
                val cv = ContentValues().apply {
                    put("pub_at", entry.pubAtMillis)
                    put("time_unknown", 0)
                }
                writableDatabase.update("articles", cv, "aid=?", arrayOf(entry.aid))
            }
            return false to false
        }
        val cv = ContentValues().apply {
            put("title", entry.title)
            put("link", entry.link.ifEmpty { existing.link })
            put("body", entry.body)
            put("content_hash", entry.contentHash)
            put("rev", existing.rev + 1)
            val pub = entry.pubAtMillis ?: existing.pubAtMillis
            if (pub != null) put("pub_at", pub) else putNull("pub_at")
            put("time_unknown", if (pub == null) 1 else 0)
            put("truncated_phone", if (entry.truncatedPhone) 1 else 0)
            put("summary_only", if (summaryOnly || !entry.hasFullContent) 1 else 0)
        }
        writableDatabase.update("articles", cv, "aid=?", arrayOf(entry.aid))
        return false to true
    }

    override fun updateReadState(
        aid: String,
        status: String,
        offset: Int,
        nowMillis: Long,
        allowDowngrade: Boolean,
    ): RssArticle? {
        val existing = getArticle(aid) ?: return null
        val nextState = RssStore.mergeReadState(existing.readState, status, allowDowngrade)
        val safeOffset = offset.coerceAtLeast(0)
        val finalOffset = if (allowDowngrade && status == RssArticle.STATE_UNREAD) {
            safeOffset
        } else {
            maxOf(existing.readOffset, safeOffset)
        }
        val cv = ContentValues().apply {
            put("read_state", nextState)
            put("read_offset", finalOffset)
            put("last_read_at", nowMillis)
        }
        writableDatabase.update("articles", cv, "aid=?", arrayOf(aid))
        return existing.copy(readState = nextState, readOffset = finalOffset, lastReadAtMillis = nowMillis)
    }

    override fun prune(nowMillis: Long, keepPerFeed: Int, maxAgeMillis: Long) {
        val db = writableDatabase
        val cutoff = nowMillis - maxAgeMillis
        // 两个时间列都是 INTEGER：参数必须以 Long 绑定。用 String 绑定时
        // COALESCE(...) 表达式无亲和性、整数 < 文本恒为真，会把刚抓到的未读文章整批删光。
        db.execSQL(
            "DELETE FROM articles WHERE COALESCE(pub_at, first_seen_at) < ? AND last_read_at < ?",
            arrayOf<Any>(cutoff, cutoff),
        )
        val fids = ArrayList<String>()
        db.rawQuery("SELECT DISTINCT fid FROM articles", null).use { c ->
            while (c.moveToNext()) fids.add(c.getString(0))
        }
        for (fid in fids) {
            db.execSQL(
                """
                DELETE FROM articles
                WHERE fid = ? AND aid NOT IN (
                  SELECT aid FROM articles
                  WHERE fid = ?
                  ORDER BY COALESCE(pub_at, first_seen_at) DESC
                  LIMIT ?
                )
                """.trimIndent(),
                arrayOf<Any>(fid, fid, keepPerFeed),
            )
        }
    }

    private fun buildFilterQuery(filter: String, fid: String): Triple<String, Array<String>, String> = when (filter) {
        "feed" -> Triple("fid=?", arrayOf(fid), "COALESCE(pub_at, first_seen_at) DESC")
        "recent" -> Triple("(last_read_at > 0 OR read_offset > 0)", emptyArray(), "last_read_at DESC")
        else -> Triple(
            "fid IN (SELECT id FROM feeds WHERE enabled=1) AND read_state<>'read'",
            emptyArray(),
            "COALESCE(pub_at, first_seen_at) DESC",
        )
    }

    private fun readFeed(c: Cursor): RssFeed = RssFeed(
        id = c.getString(0),
        url = c.getString(1),
        title = c.getString(2),
        groupName = c.getString(3),
        enabled = c.getInt(4) != 0,
        etag = c.getString(5),
        lastModified = c.getString(6),
        summaryOnly = c.getInt(7) != 0,
        lastFetchedAt = c.getLong(8),
        lastManualAt = c.getLong(9),
        lastError = c.getString(10),
        failCount = c.getInt(11),
        pausedUntil = c.getLong(12),
        sortOrder = c.getInt(13),
    )

    private fun readArticle(c: Cursor): RssArticle = RssArticle(
        aid = c.getString(0),
        fid = c.getString(1),
        extKey = c.getString(2),
        title = c.getString(3),
        link = c.getString(4),
        body = c.getString(5),
        contentHash = c.getString(6),
        rev = c.getInt(7),
        pubAtMillis = if (c.isNull(8)) null else c.getLong(8),
        firstSeenAtMillis = c.getLong(9),
        timeUnknown = c.getInt(10) != 0,
        truncatedPhone = c.getInt(11) != 0,
        summaryOnly = c.getInt(12) != 0,
        readState = c.getString(13),
        readOffset = c.getInt(14),
        lastReadAtMillis = c.getLong(15),
    )

    companion object {
        const val DB_NAME = "bandbox_rss.db"
        const val DB_VERSION = 1
    }
}
