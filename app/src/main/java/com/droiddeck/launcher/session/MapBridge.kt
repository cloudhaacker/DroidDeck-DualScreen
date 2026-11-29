package com.droiddeck.launcher.session

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.util.Log
import com.droiddeck.launcher.core.SessionPart
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

object MapFeed {
    @Volatile var bitmap: Bitmap? = null
    @Volatile var title: String = ""
    @Volatile var idle: Boolean = false
    @Volatile var place: String = ""
    @Volatile var boot: Boolean = false
    @Volatile var backdrop: Bitmap? = null
    @Volatile var connected: Boolean = false
    /** The bottom-screen map hides the shop, church, inn and well icons while this is true (kept in SessionPrefs, sent to the mod on connect). */
    var iconsHidden by mutableStateOf(false)
    @Volatile var onChange: (() -> Unit)? = null
    @Volatile var onConnect: (() -> Unit)? = null
    @Volatile var sender: ((String) -> Unit)? = null

    /** Live field map: the app draws the field area map from tiles kept on the device; the mod sends only the hero spot. */
    var liveMap by mutableStateOf(false)
    @Volatile var liveDir: java.io.File? = null
    @Volatile var liveAreaView: Boolean = true
    @Volatile var liveField: Boolean = false
    @Volatile var heroX: Float = 0f
    @Volatile var heroY: Float = 0f
    @Volatile var heroFacing: Float = 0f
    @Volatile var cursor: Bitmap? = null
    /** Zoom of the live map relative to its start view; kept for the session. */
    @Volatile var liveZoom: Float = 1f
    // Full-size tiles for close views (a few at a time), plus a quarter-size copy of every tile (about 5 MB for all 42) for
    // zoomed-out views and as a stand-in while a full tile decodes, so a tile is never drawn as an empty square once known.
    private val tiles = android.util.LruCache<Int, Bitmap>(12)
    private val smallTiles = java.util.concurrent.ConcurrentHashMap<Int, Bitmap>()
    private val loading = java.util.Collections.synchronizedSet(HashSet<Int>())
    private val decoder = Executors.newSingleThreadExecutor { task -> Thread(task, "live-map-tiles").apply { isDaemon = true } }
    const val TILE_COLUMNS = 7
    const val TILE_ROWS = 6
    const val TILE_W = 1024f
    const val TILE_H = 896f
    private const val SMALL = 1000

    fun tileFile(index: Int): java.io.File? = liveDir?.let { java.io.File(it, "field/$index.jpg") }
    private fun cursorFile(): java.io.File? = liveDir?.let { java.io.File(it, "field/cursor.png") }

    /** The best decoded picture of a field tile: full size when [full] is asked for and ready, else the small copy; starts decoding what is missing. */
    fun tile(index: Int, full: Boolean): Bitmap? {
        if (full) tiles.get(index)?.let { return it }
        val small = smallTiles[index]
        if (small == null) decode(index, small = true)
        else if (full) decode(index, small = false)
        return small
    }

    private fun decode(index: Int, small: Boolean) {
        val file = tileFile(index) ?: return
        val key = if (small) index + SMALL else index
        if (!file.exists() || !loading.add(key)) return
        decoder.execute {
            try {
                val options = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
                    if (small) inSampleSize = 4
                }
                BitmapFactory.decodeFile(file.path, options)?.let { if (small) smallTiles[index] = it else tiles.put(index, it) }
            } finally {
                loading.remove(key)
                onChange?.invoke()
            }
        }
    }

    fun storeTile(index: Int, jpeg: ByteArray) {
        val file = tileFile(index) ?: return
        file.parentFile?.mkdirs()
        file.writeBytes(jpeg)
        tiles.remove(index)
        smallTiles.remove(index)
    }

    fun loadCursor(): Bitmap? {
        cursor?.let { return it }
        val file = cursorFile() ?: return null
        if (!file.exists()) return null
        return BitmapFactory.decodeFile(file.path)?.also { cursor = it }
    }

    fun storeCursor(png: ByteArray) {
        val file = cursorFile() ?: return
        file.parentFile?.mkdirs()
        file.writeBytes(png)
        cursor = BitmapFactory.decodeByteArray(png, 0, png.size)
    }

    /** What to tell the mod: switch live data on or off, and which tiles and cursor are still missing on the device. */
    fun liveCommands(): List<String> {
        if (!liveMap) return listOf("live:off")
        val missing = (0 until TILE_COLUMNS * TILE_ROWS).filter { tileFile(it)?.exists() != true }
        val cursorMissing = cursorFile()?.exists() != true
        return listOf("live:on", "live:need:" + missing.joinToString(",") + if (cursorMissing) ";cursor" else "")
    }

    fun sendCommand(command: String) {
        sender?.invoke(command)
    }

    fun reset() {
        bitmap = null
        title = ""
        idle = false
        place = ""
        boot = false
        backdrop = null
        connected = false
        liveField = false
        onChange?.invoke()
    }
}

/**
 * Loopback server a game mod connects to. Every message is a big-endian u32 length (type byte plus payload),
 * a type byte, then the payload: 1 = PNG or JPEG frame, 2 = UTF-8 title, 4 = nothing to show (payload "boot", or "place:" plus the place name, which may be empty), 5 = JPEG backdrop for that screen, 6 = live map state ("field x y facing" or "off"), 7 = field tile (row byte, column byte, JPEG), 8 = hero cursor PNG. Messages to the game use type 3 (UTF-8 command).
 */
class MapBridge : SessionPart() {
    @Volatile private var server: ServerSocket? = null
    @Volatile private var client: Socket? = null
    private var writer: ExecutorService? = null

    override fun start() {
        val socket = runCatching { ServerSocket(PORT, 1, InetAddress.getByName("127.0.0.1")) }
            .onFailure { Log.w(TAG, "map bridge unavailable on port $PORT", it) }
            .getOrNull() ?: return
        server = socket
        writer = Executors.newSingleThreadExecutor { task -> Thread(task, "map-bridge-writer").apply { isDaemon = true } }
        Thread({ serve(socket) }, "map-bridge").apply { isDaemon = true; start() }
        Log.i(TAG, "map bridge listening on 127.0.0.1:$PORT")
    }

    override fun stop() {
        MapFeed.sender = null
        runCatching { client?.close() }
        runCatching { server?.close() }
        writer?.shutdownNow()
        writer = null
        MapFeed.reset()
    }

    private fun serve(socket: ServerSocket) {
        while (!socket.isClosed) {
            val peer = runCatching { socket.accept() }.getOrNull() ?: break
            runCatching { client?.close() }
            client = peer
            Thread({ read(peer) }, "map-bridge-client").apply { isDaemon = true; start() }
        }
    }

    private fun read(peer: Socket) {
        val input = DataInputStream(peer.getInputStream().buffered())
        val output = DataOutputStream(peer.getOutputStream())
        MapFeed.connected = true
        MapFeed.sender = { text -> writer?.execute { write(output, text) } }
        MapFeed.onChange?.invoke()
        Log.i(TAG, "map bridge: game connected")
        MapFeed.onConnect?.invoke()
        try {
            while (true) {
                val length = input.readInt()
                if (length < 1 || length > MAX_MESSAGE) break
                val type = input.readUnsignedByte()
                val payload = ByteArray(length - 1)
                input.readFully(payload)
                when (type) {
                    TYPE_IMAGE -> BitmapFactory.decodeByteArray(payload, 0, payload.size)?.let {
                        MapFeed.bitmap = it
                        MapFeed.idle = false
                        MapFeed.onChange?.invoke()
                    }
                    TYPE_TITLE -> {
                        MapFeed.title = String(payload, Charsets.UTF_8)
                        MapFeed.onChange?.invoke()
                    }
                    TYPE_IDLE -> {
                        val text = String(payload, Charsets.UTF_8)
                        MapFeed.boot = text == "boot"
                        MapFeed.place = text.removePrefix("place:").takeUnless { MapFeed.boot } ?: ""
                        MapFeed.idle = true
                        MapFeed.onChange?.invoke()
                    }
                    TYPE_BACKDROP -> BitmapFactory.decodeByteArray(payload, 0, payload.size)?.let {
                        MapFeed.backdrop = it
                        MapFeed.onChange?.invoke()
                    }
                    TYPE_LIVE -> {
                        val parts = String(payload, Charsets.UTF_8).split(' ')
                        if (parts.size >= 4 && parts[0] == "field") {
                            MapFeed.heroX = parts[1].toFloatOrNull() ?: MapFeed.heroX
                            MapFeed.heroY = parts[2].toFloatOrNull() ?: MapFeed.heroY
                            MapFeed.heroFacing = parts[3].toFloatOrNull() ?: MapFeed.heroFacing
                            MapFeed.liveField = true
                        } else {
                            MapFeed.liveField = false
                        }
                        MapFeed.onChange?.invoke()
                    }
                    TYPE_TILE -> if (payload.size > 2) {
                        val index = payload[0].toInt() * MapFeed.TILE_COLUMNS + payload[1].toInt()
                        MapFeed.storeTile(index, payload.copyOfRange(2, payload.size))
                        Log.i(TAG, "live map: stored tile $index (${payload.size / 1024} KB)")
                        MapFeed.onChange?.invoke()
                    }
                    TYPE_CURSOR -> {
                        MapFeed.storeCursor(payload)
                        Log.i(TAG, "live map: stored the cursor")
                        MapFeed.onChange?.invoke()
                    }
                }
            }
        } catch (e: IOException) {
            Log.d(TAG, "map bridge: game disconnected (${e.message})")
        } finally {
            runCatching { peer.close() }
            if (client === peer) {
                client = null
                MapFeed.sender = null
                MapFeed.connected = false
                MapFeed.liveField = false
                // The game closed: drop the last map picture, or the screen shows it for a moment because the idle picture only draws while connected.
                MapFeed.bitmap = null
                MapFeed.idle = false
                MapFeed.onChange?.invoke()
            }
        }
    }

    private fun write(output: DataOutputStream, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        try {
            synchronized(output) {
                output.writeInt(1 + bytes.size)
                output.writeByte(TYPE_COMMAND)
                output.write(bytes)
                output.flush()
            }
        } catch (e: IOException) {
            Log.d(TAG, "map bridge: command not sent (${e.message})")
        }
    }

    companion object {
        const val PORT = 47200
        private const val TAG = "MapBridge"
        private const val MAX_MESSAGE = 16 shl 20
        private const val TYPE_IMAGE = 1
        private const val TYPE_TITLE = 2
        private const val TYPE_COMMAND = 3
        private const val TYPE_IDLE = 4
        private const val TYPE_BACKDROP = 5
        private const val TYPE_LIVE = 6
        private const val TYPE_TILE = 7
        private const val TYPE_CURSOR = 8
    }
}
