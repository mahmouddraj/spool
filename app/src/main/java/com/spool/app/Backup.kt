package com.spool.app

import android.content.Context
import android.net.Uri
import org.json.JSONObject

/** Saves and restores Spool's settings as a small JSON file. Login details are never included. */
object Backup {
    private val yotoKeys = listOf("opt_even" to "b", "opt_trim" to "b", "opt_fade" to "f", "opt_iconfb" to "i")

    fun export(ctx: Context, uri: Uri) {
        val root = JSONObject().put("app", "spool").put("version", 1)
        root.put("theme", ctx.getSharedPreferences("prefs", 0).getInt("theme", 0))

        val yp = ctx.getSharedPreferences("yoto", 0)
        val yoto = JSONObject()
        for ((k, type) in yotoKeys) {
            if (!yp.contains(k)) continue
            when (type) {
                "b" -> yoto.put(k, yp.getBoolean(k, false))
                "f" -> yoto.put(k, yp.getFloat(k, 0f).toDouble())
                else -> yoto.put(k, yp.getInt(k, 0))
            }
        }
        root.put("yoto", yoto)

        val sp = JSONObject()
        for ((k, v) in ctx.getSharedPreferences("spool_prefs", 0).all) {
            when (v) {
                is Boolean -> sp.put(k, v)
                is Int -> sp.put(k, v)
                is Float -> sp.put(k, v.toDouble())
            }
        }
        root.put("spool", sp)

        ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(root.toString(2).toByteArray()) }
    }

    /** Returns how many settings were restored. */
    fun import(ctx: Context, uri: Uri): Int {
        val text = ctx.contentResolver.openInputStream(uri)!!.use { String(it.readBytes()) }
        val root = JSONObject(text)
        if (root.optString("app") != "spool") error("That isn't a Spool settings file")
        var n = 0

        if (root.has("theme")) {
            ctx.getSharedPreferences("prefs", 0).edit().putInt("theme", root.getInt("theme")).apply()
            n++
        }

        root.optJSONObject("yoto")?.let { o ->
            val e = ctx.getSharedPreferences("yoto", 0).edit()
            for ((k, type) in yotoKeys) {
                if (!o.has(k)) continue
                when (type) {
                    "b" -> e.putBoolean(k, o.getBoolean(k))
                    "f" -> e.putFloat(k, o.getDouble(k).toFloat())
                    else -> e.putInt(k, o.getInt(k))
                }
                n++
            }
            e.apply()
        }

        root.optJSONObject("spool")?.let { o ->
            val e = ctx.getSharedPreferences("spool_prefs", 0).edit()
            for (k in o.keys()) {
                when (val v = o.get(k)) {
                    is Boolean -> e.putBoolean(k, v)
                    is Int -> e.putInt(k, v)
                    is Double -> e.putFloat(k, v.toFloat())
                    else -> continue
                }
                n++
            }
            e.apply()
        }

        ThemePrefs.load(ctx)
        YotoState.loadOptions(ctx)
        SpoolState.loadPrefs(ctx)
        return n
    }
}
