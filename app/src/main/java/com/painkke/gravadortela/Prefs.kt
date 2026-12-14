package com.painkke.gravadortela

import android.content.Context

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("config", Context.MODE_PRIVATE)

    fun resolucao(c: Context) = sp(c).getInt("resolucao", 720)
    fun setResolucao(c: Context, v: Int) = sp(c).edit().putInt("resolucao", v).apply()

    fun fps(c: Context) = sp(c).getInt("fps", 30)
    fun setFps(c: Context, v: Int) = sp(c).edit().putInt("fps", v).apply()

    fun contagem(c: Context) = sp(c).getBoolean("contagem", true)
    fun setContagem(c: Context, v: Boolean) = sp(c).edit().putBoolean("contagem", v).apply()
}
