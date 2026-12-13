package io.prismy.core.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

class LocalLrcProvider(private val lyricsDirectory: Path?) : LyricsProvider {

    override val source: LyricsSource = LyricsSource.LOCAL_FILE

    private val parser: LrcParser = DefaultLrcParser()

    override suspend fun fetch(query: LyricsQuery): Lyrics? = withContext(Dispatchers.IO) {
        val directory = lyricsDirectory ?: return@withContext null
        if (!VIDEO_ID.matches(query.videoId)) return@withContext null
        val file = directory.resolve("${query.videoId}.lrc")
        val text = try {
            if (!Files.isRegularFile(file) || !Files.isReadable(file)) return@withContext null
            Files.readString(file)
        } catch (unreadable: IOException) {
            return@withContext null
        } catch (unreadable: SecurityException) {
            return@withContext null
        }
        parser.parse(text).takeIf { it.lines.isNotEmpty() }
    }

    private companion object {
        val VIDEO_ID = Regex("[A-Za-z0-9_-]+")
    }
}
