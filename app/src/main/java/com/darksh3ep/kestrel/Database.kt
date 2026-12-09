package com.darksh3ep.kestrel

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

class Database(context: Context) : SQLiteOpenHelper(context, "kestrel.db", null, 1) {

    data class Msg(val id: Long, val role: String, val content: String)

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE chats (id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "title TEXT NOT NULL, timestamp INTEGER NOT NULL)"
        )
        db.execSQL(
            "CREATE TABLE messages (id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "chat_id INTEGER NOT NULL REFERENCES chats(id) ON DELETE CASCADE, " +
                "role TEXT NOT NULL, content TEXT NOT NULL)"
        )
        db.execSQL("CREATE INDEX idx_messages_chat ON messages(chat_id, id)")
        db.execSQL(
            "CREATE TABLE facts (id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "text TEXT NOT NULL UNIQUE, timestamp INTEGER NOT NULL)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    // ---- chats ----

    fun createChat(title: String): Long {
        val cv = ContentValues().apply {
            put("title", title)
            put("timestamp", System.currentTimeMillis())
        }
        return writableDatabase.insert("chats", null, cv)
    }

    fun chatExists(id: Long): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM chats WHERE id=?", arrayOf(id.toString()))
            .use { it.moveToFirst() }

    fun listChats(): JSONArray {
        val arr = JSONArray()
        readableDatabase.rawQuery(
            "SELECT id, title, timestamp FROM chats ORDER BY timestamp DESC", null
        ).use { c ->
            while (c.moveToNext()) {
                arr.put(
                    JSONObject()
                        .put("id", c.getLong(0))
                        .put("title", c.getString(1))
                        .put("timestamp", c.getLong(2))
                )
            }
        }
        return arr
    }

    fun touchChat(id: Long) {
        val cv = ContentValues().apply { put("timestamp", System.currentTimeMillis()) }
        writableDatabase.update("chats", cv, "id=?", arrayOf(id.toString()))
    }

    fun deleteChat(id: Long) {
        writableDatabase.delete("chats", "id=?", arrayOf(id.toString()))
    }

    // ---- messages ----

    fun addMessage(chatId: Long, role: String, content: String): Long {
        val cv = ContentValues().apply {
            put("chat_id", chatId)
            put("role", role)
            put("content", content)
        }
        return writableDatabase.insert("messages", null, cv)
    }

    /** Deletes every message of [chatId] whose 0-based position (ORDER BY id) is >= [keep]. */
    fun truncateMessages(chatId: Long, keep: Long) {
        writableDatabase.execSQL(
            "DELETE FROM messages WHERE chat_id=? AND id IN " +
                "(SELECT id FROM messages WHERE chat_id=? ORDER BY id ASC LIMIT -1 OFFSET ?)",
            arrayOf<Any>(chatId, chatId, keep)
        )
    }

    /** Runs [block] in one transaction; any exception rolls everything back. */
    fun <T> inTransaction(block: () -> T): T {
        val d = writableDatabase
        d.beginTransaction()
        try {
            val r = block()
            d.setTransactionSuccessful()
            return r
        } finally {
            d.endTransaction()
        }
    }

    fun updateMessage(id: Long, content: String) {
        val cv = ContentValues().apply { put("content", content) }
        writableDatabase.update("messages", cv, "id=?", arrayOf(id.toString()))
    }

    fun messages(chatId: Long): List<Msg> =
        query("SELECT id, role, content FROM messages WHERE chat_id=? ORDER BY id ASC", chatId)

    /** Newest [limit] messages, returned oldest-first. */
    fun recentMessages(chatId: Long, limit: Int): List<Msg> =
        query(
            "SELECT id, role, content FROM messages WHERE chat_id=? ORDER BY id DESC LIMIT $limit",
            chatId
        ).reversed()

    private fun query(sql: String, chatId: Long): List<Msg> {
        val out = ArrayList<Msg>()
        readableDatabase.rawQuery(sql, arrayOf(chatId.toString())).use { c ->
            while (c.moveToNext()) out.add(Msg(c.getLong(0), c.getString(1), c.getString(2)))
        }
        return out
    }

    // ---- long-term facts ----

    fun addFact(text: String) {
        val cv = ContentValues().apply {
            put("text", text)
            put("timestamp", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("facts", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** Newest [limit] facts, returned oldest-first (stable order keeps the prompt prefix stable). */
    fun recentFacts(limit: Int): List<String> {
        val out = ArrayList<String>()
        readableDatabase.rawQuery(
            "SELECT text FROM facts ORDER BY id DESC LIMIT $limit", null
        ).use { c -> while (c.moveToNext()) out.add(c.getString(0)) }
        return out.reversed()
    }

    fun clearFacts() {
        writableDatabase.delete("facts", null, null)
    }
}
