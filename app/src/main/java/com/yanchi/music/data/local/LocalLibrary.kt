package com.yanchi.music.data.local

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.yanchi.music.core.log.YLog
import com.yanchi.music.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 本机音频库：MediaStore 扫描 + 内存缓存。
 * 只收 is_music 的条目，铃声/录音/通知音不算歌。
 */
object LocalLibrary {

    private var cached: List<Song> = emptyList()
    private var scanned = false

    fun cached(): List<Song> = cached

    fun hasPermission(ctx: Context): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED
    }

    /** 申请权限时要用的那一个权限名 */
    fun permissionName(): String = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    suspend fun scan(ctx: Context): List<Song> = withContext(Dispatchers.IO) {
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATA,
        )
        val list = mutableListOf<Song>()
        runCatching {
            ctx.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.Audio.Media.IS_MUSIC} != 0",
                null,
                "${MediaStore.Audio.Media.TITLE} ASC",
            )?.use { c ->
                val idxId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val idxTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val idxArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val idxAlbum = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val idxAlbumId = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val idxDur = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val idxData = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                while (c.moveToNext()) {
                    val id = c.getLong(idxId)
                    val name = c.getString(idxTitle)?.trim().orEmpty()
                        .ifBlank { "未知曲目" }
                    val path = c.getString(idxData).orEmpty()
                    list += Song(
                        id = id.toString(),
                        sourceId = ID,
                        title = name,
                        artist = c.getString(idxArtist)?.trim()?.takeIf { it.isNotBlank() && it != "<unknown>" }
                            .orEmpty().ifBlank { "未知歌手" },
                        album = c.getString(idxAlbum)?.trim().orEmpty(),
                        coverUrl = albumArtUri(c.getLong(idxAlbumId)),
                        durationMs = c.getLong(idxDur),
                        extra = path,
                    )
                }
            }
        }.onFailure { YLog.e("local", "MediaStore 查询失败", it) }

        cached = list
        scanned = true
        YLog.i("local", "本地音乐扫描完成：${list.size} 首")
        list
    }

    fun isScanned(): Boolean = scanned

    private fun albumArtUri(albumId: Long): String? {
        if (albumId <= 0) return null
        return ContentUris.withAppendedId(
            Uri.parse("content://media/external/audio/albumart"),
            albumId,
        ).toString()
    }

    /** 从外部打开/分享进来的单个音频文件造一个曲目，信息取自文件本身 */
    suspend fun songFromUri(ctx: Context, uri: Uri): Song? = withContext(Dispatchers.IO) {
        var title = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.') ?: "本地音频"
        var artist = ""
        var duration = 0L
        runCatching {
            ctx.contentResolver.query(
                uri,
                arrayOf(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.DURATION,
                ),
                null, null, null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    c.getString(c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE))?.let { if (it.isNotBlank()) title = it }
                    c.getString(c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST))?.let { artist = it }
                    duration = c.getLong(c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION))
                }
            }
        }
        if (duration <= 0L) {
            runCatching {
                val mmr = android.media.MediaMetadataRetriever()
                mmr.setDataSource(ctx, uri)
                duration = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE)
                    ?.takeIf { it.isNotBlank() }?.let { title = it }
                mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?.takeIf { it.isNotBlank() }?.let { artist = it }
                mmr.release()
            }
        }
        YLog.i("local", "外部打开音频：$title / $artist / ${duration}ms")
        Song(
            id = uri.toString(),
            sourceId = ID,
            title = title,
            artist = artist.ifBlank { "未知歌手" },
            album = "",
            coverUrl = null,
            durationMs = duration,
            extra = uri.toString(),
        )
    }

    const val ID = "local"
}
