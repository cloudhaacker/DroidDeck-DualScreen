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
    /** Live town or dungeon map: the art's name while the hero is in one (heroX/heroY are then pixels of that art), else null. */
    @Volatile var liveTown: String? = null
    @Volatile var heroStar: Boolean = false
    @Volatile var townZoom: Float = 1f
    private val townArts = android.util.LruCache<String, Bitmap>(3)
    private val townLoading = java.util.Collections.synchronizedSet(HashSet<String>())
    private val townAsked = java.util.Collections.synchronizedSet(HashSet<String>())
    private fun townFile(name: String, variant: Int): java.io.File? = liveDir?.let { java.io.File(it, "town/${name}_$variant.jpg") }

    /** The town art to draw (variant 1 lacks the shop, inn, church and well icons); decodes in the background on first use. */
    fun townArt(name: String, variant: Int): Bitmap? {
        val key = "${name}_$variant"
        townArts.get(key)?.let { return it }
        val file = townFile(name, variant) ?: return null
        if (!file.exists() || !townLoading.add(key)) return null
        decoder.execute {
            try {
                val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
                BitmapFactory.decodeFile(file.path, options)?.let { townArts.put(key, it) }
            } finally {
                townLoading.remove(key)
                onChange?.invoke()
            }
        }
        return null
    }

    fun storeTownArt(name: String, variant: Int, jpeg: ByteArray) {
        val file = townFile(name, variant) ?: return
        file.parentFile?.mkdirs()
        file.writeBytes(jpeg)
        townArts.remove("${name}_$variant")
    }

    /** Asks the mod once per session for town art the device does not have. */
    fun checkTownArt(name: String) {
        if (townFile(name, 0)?.exists() == true && townFile(name, 1)?.exists() == true) return
        if (townAsked.add(name)) sendCommand("live:td:$name")
    }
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

    /** Field place dots: sheet position and kind (0 town, 1 dungeon) by map number, and which ones the game shows now. */
    class Place(val mapNo: Int, val kind: Int, val x: Float, val y: Float)
    @Volatile var places: List<Place> = emptyList()
    @Volatile var seen: Set<Int> = emptySet()
    /** Marks: 0 town dot, 1 dungeon dot, 2 the star the game shows instead of the arrow inside buildings (drawn at the arrow
     *  picture's scale), 5 closed chest, 6 opened chest, 7 and 8 the same in a badge (all four drawn by the mod, 32 dp each).
     *  3 and 4 were the game's chest dots, sent by mods up to 0.7.5; no longer used. */
    const val MARKS = 9
    private val marks = arrayOfNulls<Bitmap>(MARKS)
    private fun markFile(kind: Int): java.io.File? = liveDir?.let { java.io.File(it, "field/mark$kind.png") }

    fun mark(kind: Int): Bitmap? {
        if (kind !in 0 until MARKS) return null
        marks[kind]?.let { return it }
        val file = markFile(kind) ?: return null
        if (!file.exists()) return null
        return BitmapFactory.decodeFile(file.path)?.also { marks[kind] = it }
    }

    fun storeMark(kind: Int, png: ByteArray) {
        if (kind !in 0 until MARKS) return
        val file = markFile(kind) ?: return
        file.parentFile?.mkdirs()
        file.writeBytes(png)
        marks[kind] = BitmapFactory.decodeByteArray(png, 0, png.size)
    }

    /** Chest markers from the game's chest option: the sheet they belong to ("field" or a town art name) and x, y, opened. */
    class Chest(val x: Float, val y: Float, val opened: Boolean)
    @Volatile var chestSheet: String? = null
    @Volatile var chests: List<Chest> = emptyList()
    /** Chest marker style: false shows the bare chest (marks 5 and 6), true the chest in a navy shop-style tile (7 and 8). */
    @Volatile var chestBadge: Boolean = false

    fun storeChests(text: String) {
        val lines = text.lines()
        chests = lines.drop(1).mapNotNull { line ->
            val p = line.trim().split(' ')
            val x = p.getOrNull(0)?.toFloatOrNull(); val y = p.getOrNull(1)?.toFloatOrNull()
            if (x == null || y == null) null else Chest(x, y, p.getOrNull(2) == "1")
        }
        chestSheet = lines.firstOrNull()?.trim()
    }

    fun storePlaces(text: String) {
        places = text.lineSequence().mapNotNull { line ->
            val p = line.trim().split(' ')
            if (p.size < 4) null else {
                val mapNo = p[0].toIntOrNull(); val kind = p[1].toIntOrNull(); val x = p[2].toFloatOrNull(); val y = p[3].toFloatOrNull()
                if (mapNo == null || kind == null || x == null || y == null) null else Place(mapNo, kind, x, y)
            }
        }.toList()
    }

    /** What to tell the mod: switch live data on or off, and which art is still missing on the device. The place list is asked for
     *  every time: the mod needs it to work out which dots the save shows. */
    fun liveCommands(): List<String> {
        if (!liveMap) return listOf("live:off")
        townAsked.clear()
        val missing = (0 until TILE_COLUMNS * TILE_ROWS).filter { tileFile(it)?.exists() != true }
        val extras = buildList {
            if (cursorFile()?.exists() != true) add("cursor")
            add("places")
            if (markFile(0)?.exists() != true || markFile(1)?.exists() != true) add("marks")
        }
        return listOf("live:on", "live:need:" + missing.joinToString(",") + ";" + extras.joinToString(";"), "live:have:" + townsKept())
    }

    /** The town and dungeon art kept on the device (both variants), as "name=WxH" items, so the mod photographs only what is
     *  missing or kept at another size (an older, blurrier copy). Reads only each picture's header. */
    private fun townsKept(): String {
        val files = liveDir?.let { java.io.File(it, "town").listFiles() } ?: return ""
        return files.mapNotNull { file ->
            val name = file.name.removeSuffix("_0.jpg")
            if (name == file.name || townFile(name, 1)?.exists() != true) return@mapNotNull null
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) null else "$name=${options.outWidth}x${options.outHeight}"
        }.joinToString(",")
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
        liveTown = null
        onChange?.invoke()
    }
}

/**
 * Loopback server a game mod connects to. Every message is a big-endian u32 length (type byte plus payload),
 * a type byte, then the payload: 1 = PNG or JPEG frame, 2 = UTF-8 title, 4 = nothing to show (payload "boot", or "place:" plus the place name, which may be empty), 5 = JPEG backdrop for that screen, 6 = live map state ("field x y facing", "td name x y facing arrow|star" or "off"), 7 = field tile (row byte, column byte, JPEG), 8 = hero cursor PNG, 9 = field places, 10 = places shown, 11 = mark (kind byte, PNG), 12 = town art ("name variant\\n", JPEG), 13 = chests (sheet line, then "x y opened" lines). Messages to the game use type 3 (UTF-8 command).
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
                            MapFeed.liveTown = null
                            MapFeed.liveField = true
                        } else if (parts.size >= 6 && parts[0] == "td") {
                            MapFeed.heroX = parts[2].toFloatOrNull() ?: MapFeed.heroX
                            MapFeed.heroY = parts[3].toFloatOrNull() ?: MapFeed.heroY
                            MapFeed.heroFacing = parts[4].toFloatOrNull() ?: MapFeed.heroFacing
                            MapFeed.heroStar = parts[5] == "star"
                            MapFeed.liveField = false
                            MapFeed.liveTown = parts[1]
                            MapFeed.checkTownArt(parts[1])
                        } else {
                            MapFeed.liveField = false
                            MapFeed.liveTown = null
                        }
                        MapFeed.onChange?.invoke()
                    }
                    TYPE_TILE -> if (payload.size > 2) {
                        val index = payload[0].toInt() * MapFeed.TILE_COLUMNS + payload[1].toInt()
                        MapFeed.storeTile(index, payload.copyOfRange(2, payload.size))
                        Log.i(TAG, "live map: stored tile $index (${payload.size / 1024} KB)")
                        MapFeed.onChange?.invoke()
                    }
                    TYPE_PLACES -> {
                        MapFeed.storePlaces(String(payload, Charsets.UTF_8))
                        Log.i(TAG, "live map: ${MapFeed.places.size} places")
                        MapFeed.onChange?.invoke()
                    }
                    TYPE_SEEN -> {
                        MapFeed.seen = String(payload, Charsets.UTF_8).split(',').mapNotNull { it.trim().toIntOrNull() }.toSet()
                        MapFeed.onChange?.invoke()
                    }
                    TYPE_MARK -> if (payload.size > 1) {
                        MapFeed.storeMark(payload[0].toInt(), payload.copyOfRange(1, payload.size))
                        MapFeed.onChange?.invoke()
                    }
                    TYPE_CHESTS -> {
                        MapFeed.storeChests(String(payload, Charsets.UTF_8))
                        MapFeed.onChange?.invoke()
                    }
                    TYPE_TOWN_ART -> {
                        val end = payload.indexOf('\n'.code.toByte())
                        val head = if (end > 0) String(payload, 0, end, Charsets.UTF_8).split(' ') else emptyList()
                        val variant = head.getOrNull(1)?.toIntOrNull()
                        if (head.size >= 2 && variant != null) {
                            MapFeed.storeTownArt(head[0], variant, payload.copyOfRange(end + 1, payload.size))
                            Log.i(TAG, "live map: stored town art ${head[0]} variant $variant (${payload.size / 1024} KB)")
                            MapFeed.onChange?.invoke()
                        }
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
                MapFeed.liveTown = null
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
        private const val TYPE_PLACES = 9
        private const val TYPE_SEEN = 10
        private const val TYPE_MARK = 11
        private const val TYPE_TOWN_ART = 12
        private const val TYPE_CHESTS = 13
    }
}
