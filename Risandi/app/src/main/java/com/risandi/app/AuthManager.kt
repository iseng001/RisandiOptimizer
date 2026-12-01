package com.risandi.app

import android.content.Context
import org.json.JSONObject
import java.util.UUID

object AuthManager {
    private const val PREF = "risandi_auth_prefs"
    private const val KEY_USERS = "users_json"

    private val defaultUsers = mapOf(
        "turmudzi" to "password2026",
        "usup" to "keceabis",
        "aiploser" to "ShizeUP0826",
        "bmpur" to "ShizeUP08261",
        "public" to ""
    )

    private val activeWebTokens = mutableMapOf<String, String>()
    var currentApkUser: String? = null
    var isGuestMode: Boolean = false

    fun getUsers(context: Context): MutableMap<String, String> {
        val sp = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val raw = sp.getString(KEY_USERS, null) ?: return defaultUsers.toMutableMap()
        val map = mutableMapOf<String, String>()
        val obj = JSONObject(raw)
        obj.keys().forEach { k -> map[k] = obj.optString(k) }
        return map
    }

    private fun saveUsers(context: Context, map: Map<String, String>) {
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString(KEY_USERS, obj.toString()).apply()
    }

    fun addOrUpdateUser(context: Context, user: String, pass: String) {
        val clean = user.trim()
        if (clean.isEmpty()) return
        val map = getUsers(context)
        map[clean] = pass.trim()
        saveUsers(context, map)
    }

    fun deleteUser(context: Context, user: String) {
        if (user.equals("public", true)) return
        val map = getUsers(context)
        map.remove(user)
        saveUsers(context, map)
    }

    fun authenticate(context: Context, user: String, pass: String): Boolean {
        val cleanUser = user.trim()
        if (cleanUser.equals("public", true) || cleanUser.equals("guest", true)) {
            currentApkUser = "Guest"
            isGuestMode = true
            return true
        }
        val expected = getUsers(context)[cleanUser] ?: return false
        if (expected == pass) {
            currentApkUser = cleanUser
            isGuestMode = false
            return true
        }
        return false
    }

    fun createWebSession(context: Context, user: String, pass: String): String? {
        val cleanUser = user.trim()
        val ok = if (cleanUser.equals("public", true) || cleanUser.equals("guest", true)) true
        else getUsers(context)[cleanUser] == pass
        if (!ok) return null
        val token = UUID.randomUUID().toString().replace("-", "")
        activeWebTokens[token] = if (cleanUser.equals("public", true)) "Guest" else cleanUser
        return token
    }

    fun getWebUser(token: String?): String? = if (token != null) activeWebTokens[token] else null
}

object PrefsStore {
    private const val PREF = "risandi_ui_prefs"

    fun getMiniBanner(ctx: Context): Boolean = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean("banner", false)
    fun setMiniBanner(ctx: Context, v: Boolean) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean("banner", v).apply()

    fun getBgUri(ctx: Context): String? = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("bg_uri", null)
    fun setBgUri(ctx: Context, v: String?) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("bg_uri", v).apply()

    fun getRoute(ctx: Context): BridgeRoute {
        val name = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("route", BridgeRoute.SHIZUKU.name)
        return BridgeRoute.entries.find { it.name == name } ?: BridgeRoute.SHIZUKU
    }
    fun setRoute(ctx: Context, r: BridgeRoute) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("route", r.name).apply()

    fun getWirelessIp(ctx: Context): String = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("wifi_adb", "127.0.0.1:5555") ?: "127.0.0.1:5555"
    fun setWirelessIp(ctx: Context, ip: String) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("wifi_adb", ip).apply()

    fun getCpuProfile(ctx: Context): CpuProfile {
        val name = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("cpu", CpuProfile.PERFORMANCE.name)
        return CpuProfile.entries.find { it.name == name } ?: CpuProfile.PERFORMANCE
    }
    fun setCpuProfile(ctx: Context, p: CpuProfile) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("cpu", p.name).apply()
}