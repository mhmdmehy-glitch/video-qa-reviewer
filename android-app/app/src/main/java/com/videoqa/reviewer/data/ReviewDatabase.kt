package com.videoqa.reviewer.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class ReviewDatabase(context: Context) : SQLiteOpenHelper(context, "video_qa.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE reviews (
                id TEXT PRIMARY KEY,
                created_at INTEGER NOT NULL,
                channel_name TEXT NOT NULL,
                format TEXT NOT NULL,
                file_name TEXT NOT NULL,
                sha256 TEXT NOT NULL,
                watch_percent INTEGER NOT NULL,
                verdict TEXT NOT NULL,
                report_text TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_reviews_sha ON reviews(sha256)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun saveReview(review: SavedReview) {
        val cv = ContentValues().apply {
            put("id", review.id)
            put("created_at", review.createdAtMs)
            put("channel_name", review.channelName)
            put("format", review.format.name)
            put("file_name", review.fileName)
            put("sha256", review.sha256)
            put("watch_percent", review.watchPercent)
            put("verdict", review.verdict.name)
            put("report_text", review.reportText)
        }
        writableDatabase.insertWithOnConflict("reviews", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getAllReviews(): List<SavedReview> {
        val list = mutableListOf<SavedReview>()
        readableDatabase.rawQuery("SELECT * FROM reviews ORDER BY created_at DESC", null).use { c ->
            while (c.moveToNext()) {
                list += SavedReview(
                    id = c.getString(0),
                    createdAtMs = c.getLong(1),
                    channelName = c.getString(2),
                    format = runCatching { VideoFormat.valueOf(c.getString(3)) }.getOrDefault(VideoFormat.SHORT),
                    fileName = c.getString(4),
                    sha256 = c.getString(5),
                    watchPercent = c.getInt(6),
                    verdict = runCatching { VerdictCode.valueOf(c.getString(7)) }.getOrDefault(VerdictCode.INCOMPLETE),
                    reportText = c.getString(8)
                )
            }
        }
        return list
    }

    fun findBySha(sha256: String): SavedReview? {
        if (sha256.isBlank()) return null
        readableDatabase.rawQuery("SELECT * FROM reviews WHERE sha256 = ? ORDER BY created_at DESC LIMIT 1", arrayOf(sha256)).use { c ->
            if (c.moveToFirst()) {
                return SavedReview(
                    id = c.getString(0),
                    createdAtMs = c.getLong(1),
                    channelName = c.getString(2),
                    format = runCatching { VideoFormat.valueOf(c.getString(3)) }.getOrDefault(VideoFormat.SHORT),
                    fileName = c.getString(4),
                    sha256 = c.getString(5),
                    watchPercent = c.getInt(6),
                    verdict = runCatching { VerdictCode.valueOf(c.getString(7)) }.getOrDefault(VerdictCode.INCOMPLETE),
                    reportText = c.getString(8)
                )
            }
        }
        return null
    }
}
