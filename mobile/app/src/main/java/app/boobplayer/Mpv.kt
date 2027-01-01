package app.boobplayer

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface

/** libmpv. One instance per process; events arrive on the main thread. */
object Mpv {
    const val END_FILE = 7
    const val FILE_LOADED = 8
    const val PROPERTY = 22

    init {
        System.loadLibrary("mpv")
        System.loadLibrary("player")
    }

    @JvmStatic external fun create(context: Context): Boolean
    @JvmStatic external fun init(): Int
    @JvmStatic external fun destroy()
    @JvmStatic private external fun attach(surface: Surface?): Int
    @JvmStatic private external fun command(args: Array<ByteArray>): Int
    @JvmStatic private external fun set(name: ByteArray, value: ByteArray): Int
    @JvmStatic private external fun get(name: ByteArray): ByteArray?
    @JvmStatic private external fun observe(name: ByteArray)

    var listener: ((id: Int, name: String?, value: String?) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())

    @JvmStatic
    fun onEvent(id: Int, name: ByteArray?, value: ByteArray?) {
        val n = name?.decodeToString(); val v = value?.decodeToString()
        main.post { listener?.invoke(id, n, v) }
    }

    fun cmd(vararg args: String): Boolean {
        val r = command(Array(args.size) { args[it].toByteArray() })
        if (r < 0) Log.w("mpv", "command ${args.toList()} failed: $r")
        return r >= 0
    }

    fun set(name: String, value: String): Boolean {
        val r = set(name.toByteArray(), value.toByteArray())
        if (r < 0) Log.w("mpv", "$name=$value failed: $r")
        return r >= 0
    }

    fun get(name: String): String? = get(name.toByteArray())?.decodeToString()
    fun watch(vararg names: String) = names.forEach { observe(it.toByteArray()) }

    fun surface(surface: Surface?) {
        if (surface == null) set("vo", "null") // the renderer must be gone before its surface is
        attach(surface)
        if (surface != null) set("vo", "gpu-next")
    }
}
