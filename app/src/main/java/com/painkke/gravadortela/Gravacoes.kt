package com.painkke.gravadortela

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

data class Gravacao(
    val id: Long,
    val uri: Uri,
    val nome: String,
    val data: Long,      // segundos
    val duracao: Long,   // ms
    val tamanho: Long    // bytes
)

object Gravacoes {
    const val PASTA = "GravadorTela"

    fun listar(c: Context): List<Gravacao> {
        val colecao = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projecao = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE
        )
        val (sel, args) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?" to arrayOf("Movies/$PASTA%")
        } else {
            @Suppress("DEPRECATION")
            "${MediaStore.Video.Media.DATA} LIKE ?" to arrayOf("%/Movies/$PASTA/%")
        }
        val lista = mutableListOf<Gravacao>()
        try {
            c.contentResolver.query(
                colecao, projecao, sel, args,
                "${MediaStore.Video.Media.DATE_ADDED} DESC"
            )?.use { cur ->
                val iId = cur.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val iNome = cur.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val iData = cur.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val iDur = cur.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val iTam = cur.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                while (cur.moveToNext()) {
                    val id = cur.getLong(iId)
                    lista += Gravacao(
                        id,
                        ContentUris.withAppendedId(colecao, id),
                        cur.getString(iNome) ?: "video.mp4",
                        cur.getLong(iData),
                        cur.getLong(iDur),
                        cur.getLong(iTam)
                    )
                }
            }
        } catch (_: Exception) {
        }
        return lista
    }
}
