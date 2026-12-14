package com.painkke.gravadortela

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.format.Formatter
import android.util.LruCache
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class GravacoesAdapter(
    private val ctx: Context,
    private val aoAbrir: (Gravacao) -> Unit,
    private val aoCompartilhar: (Gravacao) -> Unit,
    private val aoApagar: (Gravacao) -> Unit
) : RecyclerView.Adapter<GravacoesAdapter.VH>() {

    private var itens: List<Gravacao> = emptyList()
    private val cache = LruCache<Long, Bitmap>(60)
    private val executor = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val fmtData = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale("pt", "BR"))

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val miniatura: ImageView = v.findViewById(R.id.miniatura)
        val nome: TextView = v.findViewById(R.id.txtNome)
        val info: TextView = v.findViewById(R.id.txtInfo)
        val compartilhar: ImageButton = v.findViewById(R.id.btnCompartilhar)
        val apagar: ImageButton = v.findViewById(R.id.btnApagar)
    }

    fun atualizar(novos: List<Gravacao>) {
        itens = novos
        notifyDataSetChanged()
    }

    override fun getItemCount() = itens.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_gravacao, parent, false))

    override fun onBindViewHolder(h: VH, pos: Int) {
        val g = itens[pos]
        h.nome.text = g.nome
        h.info.text = "${fmtData.format(Date(g.data * 1000))}\n${duracao(g.duracao)} • ${Formatter.formatShortFileSize(ctx, g.tamanho)}"
        h.itemView.setOnClickListener { aoAbrir(g) }
        h.compartilhar.setOnClickListener { aoCompartilhar(g) }
        h.apagar.setOnClickListener { aoApagar(g) }

        h.miniatura.tag = g.id
        val bmp = cache.get(g.id)
        if (bmp != null) {
            h.miniatura.setImageBitmap(bmp)
        } else {
            h.miniatura.setImageDrawable(null)
            executor.execute {
                val b = miniatura(g)
                if (b != null) {
                    cache.put(g.id, b)
                    main.post { if (h.miniatura.tag == g.id) h.miniatura.setImageBitmap(b) }
                }
            }
        }
    }

    private fun miniatura(g: Gravacao): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ctx.contentResolver.loadThumbnail(g.uri, Size(160, 280), null)
        } else {
            @Suppress("DEPRECATION")
            MediaStore.Video.Thumbnails.getThumbnail(
                ctx.contentResolver, g.id, MediaStore.Video.Thumbnails.MINI_KIND, null
            )
        }
    } catch (e: Exception) {
        null
    }

    private fun duracao(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
        else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }
}
