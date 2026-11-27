package com.exteragram.messenger.nativecore

import android.text.TextUtils
import androidx.annotation.Keep
import org.telegram.SQLite.SQLiteCursor
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.FileLog
import org.telegram.messenger.MediaDataController
import org.telegram.messenger.MessageObject
import org.telegram.messenger.MessagesStorage
import org.telegram.messenger.UserConfig
import org.telegram.messenger.Utilities
import org.telegram.tgnet.NativeByteBuffer
import org.telegram.tgnet.TLRPC
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

@Keep
object LocalMediaIndex {

    fun interface ResultCallback {
        fun onResult(results: ArrayList<MessageObject>)
    }

    private class BucketState {
        val loaded = AtomicBoolean(false)
        val loading = AtomicBoolean(false)
        val messagesByKey = ConcurrentHashMap<String, MessageObject>()
        val waiters = CopyOnWriteArrayList<Runnable>()
    }

    private val buckets = ConcurrentHashMap<Long, BucketState>()

    private fun bucketKey(account: Int, mediaType: Int): Long {
        return (account.toLong() shl 32) or (mediaType.toLong() and 0xffffffffL)
    }

    private fun getBucket(account: Int, mediaType: Int): BucketState {
        val k = bucketKey(account, mediaType)
        return buckets[k] ?: buckets.putIfAbsent(k, BucketState()) ?: buckets[k]!!
    }

    private fun msgKey(dialogId: Long, msgId: Int): String = "$dialogId:$msgId"

    @JvmStatic
    fun ensureLoadedAsync(account: Int, mediaType: Int, onLoaded: Runnable?) {
        val bucket = getBucket(account, mediaType)
        if (bucket.loaded.get()) {
            if (onLoaded != null) {
                AndroidUtilities.runOnUIThread(onLoaded)
            }
            return
        }
        if (onLoaded != null) {
            bucket.waiters.add(onLoaded)
        }
        if (!bucket.loading.compareAndSet(false, true)) {
            return
        }
        val storage = MessagesStorage.getInstance(account)
        storage.storageQueue.postRunnable {
            val loadedMap = HashMap<String, MessageObject>(512)
            val tsv = StringBuilder(32 * 1024)
            var cursor: SQLiteCursor? = null
            try {
                val sql = String.format(
                    Locale.US,
                    "SELECT uid, mid, date, data FROM media_v4 WHERE mid > 0 AND type = %d ORDER BY date DESC, mid DESC LIMIT 4000",
                    mediaType
                )
                cursor = storage.database.queryFinalized(sql)
                val selfUserId = UserConfig.getInstance(account).clientUserId
                while (cursor.next()) {
                    val uid = cursor.longValue(0)
                    val mid = cursor.intValue(1)
                    val date = cursor.intValue(2)
                    val data: NativeByteBuffer? = cursor.byteBufferValue(3)
                    if (data != null) {
                        val message = TLRPC.Message.TLdeserialize(data, data.readInt32(false), false)
                        if (message != null) {
                            message.readAttachPath(data, selfUserId)
                            data.reuse()
                            message.id = mid
                            message.dialog_id = uid
                            if (message.date == 0) {
                                message.date = date
                            }
                            val msgObj = MessageObject(account, message, false, true)
                            val searchText = extractSearchText(msgObj, mediaType)
                            if (searchText.isNotEmpty()) {
                                val key = msgKey(uid, mid)
                                loadedMap[key] = msgObj
                                tsv.append(uid).append('\t')
                                    .append(mid).append('\t')
                                    .append(msgObj.messageOwner.date).append('\t')
                                    .append(searchText).append('\n')
                            }
                        } else {
                            data.reuse()
                        }
                    }
                }
            } catch (t: Throwable) {
                FileLog.e("LocalMediaIndex: load media_v4 failed", t)
            } finally {
                cursor?.dispose()
            }

            if (loadedMap.isNotEmpty()) {
                bucket.messagesByKey.putAll(loadedMap)
            }
            if (tsv.isNotEmpty()) {
                NotRustedNative.searchIndexReplace(account, mediaType, tsv.toString())
            }
            bucket.loaded.set(true)
            bucket.loading.set(false)

            val pendingWaiters = ArrayList(bucket.waiters)
            bucket.waiters.clear()
            if (pendingWaiters.isNotEmpty()) {
                AndroidUtilities.runOnUIThread {
                    for (r in pendingWaiters) {
                        r.run()
                    }
                }
            }
        }
    }

    @JvmStatic
    fun indexMessages(account: Int, mediaType: Int, messages: Collection<MessageObject>?) {
        if (messages == null || messages.isEmpty()) return
        val copy = ArrayList(messages)
        val bucket = getBucket(account, mediaType)
        Utilities.searchQueue.postRunnable {
            val tsv = StringBuilder()
            for (msg in copy) {
                if (msg == null || msg.messageOwner == null) continue
                val uid = msg.dialogId
                val mid = msg.id
                if (uid == 0L || mid <= 0) continue
                val text = extractSearchText(msg, mediaType)
                if (text.isEmpty()) continue
                bucket.messagesByKey[msgKey(uid, mid)] = msg
                tsv.append(uid).append('\t')
                    .append(mid).append('\t')
                    .append(msg.messageOwner.date).append('\t')
                    .append(text).append('\n')
            }
            if (tsv.isNotEmpty()) {
                NotRustedNative.searchIndexUpsert(account, mediaType, tsv.toString())
            }
        }
    }

    @JvmStatic
    fun searchAsync(
        account: Int,
        mediaType: Int,
        dialogId: Long,
        query: String?,
        limit: Int,
        extraRam: List<MessageObject>?,
        callback: ResultCallback
    ) {
        val q = query?.trim().orEmpty()
        if (q.isEmpty()) {
            AndroidUtilities.runOnUIThread { callback.onResult(ArrayList()) }
            return
        }
        val bucket = getBucket(account, mediaType)
        val ramCopy = if (extraRam != null && extraRam.isNotEmpty()) ArrayList(extraRam) else null

        Utilities.searchQueue.postRunnable {
            if (ramCopy != null) {
                val tsv = StringBuilder()
                for (msg in ramCopy) {
                    if (msg == null || msg.messageOwner == null) continue
                    val uid = msg.dialogId
                    val mid = msg.id
                    if (uid == 0L || mid <= 0) continue
                    val text = extractSearchText(msg, mediaType)
                    if (text.isEmpty()) continue
                    bucket.messagesByKey[msgKey(uid, mid)] = msg
                    tsv.append(uid).append('\t')
                        .append(mid).append('\t')
                        .append(msg.messageOwner.date).append('\t')
                        .append(text).append('\n')
                }
                if (tsv.isNotEmpty()) {
                    NotRustedNative.searchIndexUpsert(account, mediaType, tsv.toString())
                }
            }

            val results = runLocalQuery(bucket, account, mediaType, dialogId, q, limit)
            AndroidUtilities.runOnUIThread { callback.onResult(results) }
        }

        if (!bucket.loaded.get()) {
            ensureLoadedAsync(account, mediaType, Runnable {
                Utilities.searchQueue.postRunnable {
                    val refreshed = runLocalQuery(bucket, account, mediaType, dialogId, q, limit)
                    AndroidUtilities.runOnUIThread { callback.onResult(refreshed) }
                }
            })
        }
    }

    private fun runLocalQuery(
        bucket: BucketState,
        account: Int,
        mediaType: Int,
        dialogId: Long,
        query: String,
        limit: Int
    ): ArrayList<MessageObject> {
        val out = ArrayList<MessageObject>()
        if (NotRustedNative.nativeLoaded) {
            val rawKeys = NotRustedNative.searchIndexQuery(account, mediaType, dialogId, query, limit)
            if (!TextUtils.isEmpty(rawKeys)) {
                for (line in rawKeys!!.split('\n')) {
                    if (line.isEmpty()) continue
                    val msg = bucket.messagesByKey[line]
                    if (msg != null) {
                        out.add(msg)
                    }
                }
                return out
            }
        }
        for (msg in bucket.messagesByKey.values) {
            if (dialogId != 0L && msg.dialogId != dialogId) continue
            val text = extractSearchText(msg, mediaType)
            if (NotRustedNative.searchMatchText(query, text, "", "")) {
                out.add(msg)
                if (out.size >= limit) break
            }
        }
        return out
    }

    private fun cleanPart(sb: StringBuilder, value: CharSequence?) {
        if (value == null || value.isEmpty()) return
        if (sb.isNotEmpty()) sb.append(' ')
        for (i in 0 until value.length) {
            val c = value[i]
            sb.append(if (c == '\t' || c == '\r' || c == '\n') ' ' else c)
        }
    }

    private fun extractSearchText(msg: MessageObject, mediaType: Int): String {
        val sb = StringBuilder()
        if (mediaType == MediaDataController.MEDIA_MUSIC) {
            cleanPart(sb, msg.musicTitle)
            cleanPart(sb, msg.musicAuthor)
            cleanPart(sb, msg.documentName)
            cleanPart(sb, msg.messageOwner?.message)
        } else if (mediaType == MediaDataController.MEDIA_FILE) {
            cleanPart(sb, msg.documentName)
            cleanPart(sb, msg.messageOwner?.message)
        } else if (mediaType == MediaDataController.MEDIA_URL) {
            cleanPart(sb, msg.messageOwner?.message)
            val wp = msg.messageOwner?.media?.webpage
            if (wp != null) {
                cleanPart(sb, wp.url)
                cleanPart(sb, wp.title)
                cleanPart(sb, wp.site_name)
                cleanPart(sb, wp.display_url)
            }
            val entities = msg.messageOwner?.entities
            if (entities != null) {
                for (e in entities) {
                    if (e is TLRPC.TL_messageEntityTextUrl) {
                        cleanPart(sb, e.url)
                    }
                }
            }
        }
        return sb.toString().trim()
    }
}
