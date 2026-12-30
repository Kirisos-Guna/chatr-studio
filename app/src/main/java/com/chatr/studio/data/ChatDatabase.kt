package com.chatr.studio.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors

/**
 * Local-first durable storage for threads and messages.
 * Lives entirely on-device — never touched by cookie wipes, proxy rotations,
 * or WebView recreation. Image bytes are stored on disk by ImageStore.
 */
class ChatRepository(context: Context) {
    private val helper = DbHelper(context.applicationContext)
    private val dbExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "chatr-db-writer").apply { isDaemon = true }
    }

    private val _threads = MutableStateFlow<List<ChatThread>>(emptyList())
    val threads: StateFlow<List<ChatThread>> = _threads.asStateFlow()

    private val _allMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val allMessages: StateFlow<List<ChatMessage>> = _allMessages.asStateFlow()

    init {
        reloadBlocking()
    }

    private fun reloadBlocking() {
        dbExecutor.submit {
            val loadedThreads = queryThreads()
            val loadedMessages = queryAllMessages()
            _threads.value = loadedThreads
            _allMessages.value = loadedMessages
        }.get()
    }

    fun refreshAsync() {
        dbExecutor.execute {
            _threads.value = queryThreads()
            _allMessages.value = queryAllMessages()
        }
    }

    fun upsertThread(thread: ChatThread) {
        dbExecutor.execute {
            val db = helper.writableDatabase
            db.insertWithOnConflict("threads", null, threadValues(thread), SQLiteDatabase.CONFLICT_REPLACE)
            _threads.value = queryThreads()
        }
    }

    fun updateThreadTitle(threadId: String, title: String) {
        dbExecutor.execute {
            val db = helper.writableDatabase
            val cv = ContentValues().apply {
                put("title", title)
                put("updated_at", System.currentTimeMillis())
            }
            db.update("threads", cv, "id = ?", arrayOf(threadId))
            _threads.value = queryThreads()
        }
    }

    fun touchThread(threadId: String, timestamp: Long, titleIfDefault: String? = null) {
        dbExecutor.execute {
            val db = helper.writableDatabase
            val cv = ContentValues().apply { put("updated_at", timestamp) }
            if (titleIfDefault != null) cv.put("title", titleIfDefault)
            db.update("threads", cv, "id = ?", arrayOf(threadId))
            _threads.value = queryThreads()
        }
    }

    fun deleteThread(threadId: String) {
        dbExecutor.execute {
            val db = helper.writableDatabase
            db.beginTransaction()
            try {
                db.delete("messages", "thread_id = ?", arrayOf(threadId))
                db.delete("threads", "id = ?", arrayOf(threadId))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            _threads.value = queryThreads()
            _allMessages.value = queryAllMessages()
        }
    }

    fun upsertMessage(message: ChatMessage) {
        // Optimistic in-memory update first so UI never stutters; FIFO executor persists in exact order.
        val current = _allMessages.value
        val idx = current.indexOfFirst { it.id == message.id }
        val next = if (idx >= 0) {
            current.toMutableList().apply { set(idx, message) }
        } else {
            current + message
        }.sortedBy { it.createdAt }
        _allMessages.value = next

        dbExecutor.execute {
            val db = helper.writableDatabase
            db.insertWithOnConflict("messages", null, messageValues(message), SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun getMessagesForThreadSync(threadId: String): List<ChatMessage> {
        return _allMessages.value.filter { it.threadId == threadId }.sortedBy { it.createdAt }
    }

    fun flushWrites() {
        // Blocks caller until all previously queued DB writes have completed (useful before image saves finish).
        dbExecutor.submit { }.get()
    }

    private fun threadValues(t: ChatThread) = ContentValues().apply {
        put("id", t.id)
        put("title", t.title)
        put("created_at", t.createdAt)
        put("updated_at", t.updatedAt)
    }

    private fun messageValues(m: ChatMessage) = ContentValues().apply {
        put("id", m.id)
        put("thread_id", m.threadId)
        put("role", m.role)
        put("text", m.text)
        put("sent_prompt", m.sentPrompt)
        put("model", m.model)
        put("aspect_ratio", m.aspectRatio)
        put("resolution", m.resolution)
        put("auto_optimize", if (m.autoOptimize) 1 else 0)
        put("status", m.status.name)
        put("status_detail", m.statusDetail)
        put("memory_merged", if (m.memoryMerged) 1 else 0)
        put("creation_id", m.creationId)
        put("server_project_id", m.serverProjectId)
        put("request_token", m.requestToken)
        put("remote_urls", m.remoteUrls.toJsonArrayString())
        put("local_paths", m.localPaths.toJsonArrayString())
        put("remaining_after", m.remainingAfter)
        put("exit_ip", m.exitIp)
        put("proxy_label", m.proxyLabel)
        put("gen_mode", m.genMode)
        put("ref_images", m.refImages.toJsonArrayString())
        put("answer", m.answer)
        put("reasoning", m.reasoning)
        put("attachments", m.attachments.toAttachmentsJsonString())
        put("created_at", m.createdAt)
        put("updated_at", m.updatedAt)
    }

    private fun queryThreads(): List<ChatThread> {
        val list = mutableListOf<ChatThread>()
        helper.readableDatabase.rawQuery(
            "SELECT id, title, created_at, updated_at FROM threads ORDER BY updated_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    ChatThread(
                        id = c.getString(0),
                        title = c.getString(1),
                        createdAt = c.getLong(2),
                        updatedAt = c.getLong(3)
                    )
                )
            }
        }
        return list
    }

    private fun queryAllMessages(): List<ChatMessage> {
        val list = mutableListOf<ChatMessage>()
        helper.readableDatabase.rawQuery(
            """SELECT id, thread_id, role, text, sent_prompt, model, aspect_ratio, resolution,
               auto_optimize, status, status_detail, memory_merged, creation_id, server_project_id,
               request_token, remote_urls, local_paths, remaining_after, exit_ip, proxy_label,
               created_at, updated_at, gen_mode, ref_images, answer, attachments, reasoning FROM messages ORDER BY created_at ASC""",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val statusStr = c.getString(9) ?: "FAILED"
                val status = runCatching { MsgStatus.valueOf(statusStr) }.getOrDefault(MsgStatus.FAILED)
                list.add(
                    ChatMessage(
                        id = c.getString(0),
                        threadId = c.getString(1),
                        role = c.getString(2),
                        text = c.getString(3) ?: "",
                        sentPrompt = c.getString(4) ?: "",
                        model = c.getString(5) ?: "qwen_2.1_nsfw",
                        aspectRatio = c.getString(6) ?: "1:1",
                        resolution = c.getString(7) ?: "1k",
                        autoOptimize = c.getInt(8) == 1,
                        status = status,
                        statusDetail = c.getString(10) ?: "",
                        memoryMerged = c.getInt(11) == 1,
                        creationId = c.getLong(12),
                        serverProjectId = c.getLong(13),
                        requestToken = c.getString(14) ?: "",
                        remoteUrls = (c.getString(15) ?: "").parseStringList(),
                        localPaths = (c.getString(16) ?: "").parseStringList(),
                        remainingAfter = c.getInt(17),
                        exitIp = c.getString(18) ?: "",
                        proxyLabel = c.getString(19) ?: "",
                        createdAt = c.getLong(20),
                        updatedAt = c.getLong(21),
                        genMode = c.getString(22) ?: "txt2img",
                        refImages = (c.getString(23) ?: "[]").parseStringList(),
                        answer = c.getString(24) ?: "",
                        attachments = (c.getString(25) ?: "[]").parseAttachments(),
                        reasoning = c.getString(26) ?: ""
                    )
                )
            }
        }
        return list
    }

    private class DbHelper(context: Context) : SQLiteOpenHelper(
        context, "chatr_studio.db", null, 5
    ) {
        override fun onConfigure(db: SQLiteDatabase) {
            super.onConfigure(db)
            db.setForeignKeyConstraintsEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """CREATE TABLE threads (
                    id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )"""
            )
            db.execSQL(
                """CREATE TABLE messages (
                    id TEXT PRIMARY KEY,
                    thread_id TEXT NOT NULL,
                    role TEXT NOT NULL,
                    text TEXT NOT NULL,
                    sent_prompt TEXT NOT NULL DEFAULT '',
                    model TEXT NOT NULL DEFAULT 'qwen_2.1_nsfw',
                    aspect_ratio TEXT NOT NULL DEFAULT '1:1',
                    resolution TEXT NOT NULL DEFAULT '1k',
                    auto_optimize INTEGER NOT NULL DEFAULT 1,
                    status TEXT NOT NULL,
                    status_detail TEXT NOT NULL DEFAULT '',
                    memory_merged INTEGER NOT NULL DEFAULT 0,
                    creation_id INTEGER NOT NULL DEFAULT 0,
                    server_project_id INTEGER NOT NULL DEFAULT 0,
                    request_token TEXT NOT NULL DEFAULT '',
                    remote_urls TEXT NOT NULL DEFAULT '[]',
                    local_paths TEXT NOT NULL DEFAULT '[]',
                    remaining_after INTEGER NOT NULL DEFAULT -1,
                    exit_ip TEXT NOT NULL DEFAULT '',
                    proxy_label TEXT NOT NULL DEFAULT '',
                    gen_mode TEXT NOT NULL DEFAULT 'txt2img',
                    ref_images TEXT NOT NULL DEFAULT '[]',
                    answer TEXT NOT NULL DEFAULT '',
                    attachments TEXT NOT NULL DEFAULT '[]',
                    reasoning TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    FOREIGN KEY(thread_id) REFERENCES threads(id) ON DELETE CASCADE
                )"""
            )
            db.execSQL("CREATE INDEX idx_messages_thread ON messages(thread_id, created_at)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE messages ADD COLUMN gen_mode TEXT NOT NULL DEFAULT 'txt2img'")
                db.execSQL("ALTER TABLE messages ADD COLUMN ref_images TEXT NOT NULL DEFAULT '[]'")
            }
            if (oldVersion < 3) {
                db.execSQL("ALTER TABLE messages ADD COLUMN answer TEXT NOT NULL DEFAULT ''")
            }
            if (oldVersion < 4) {
                db.execSQL("ALTER TABLE messages ADD COLUMN attachments TEXT NOT NULL DEFAULT '[]'")
            }
            if (oldVersion < 5) {
                db.execSQL("ALTER TABLE messages ADD COLUMN reasoning TEXT NOT NULL DEFAULT ''")
            }
        }
    }
}
