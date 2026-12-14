package com.painkke.gravadortela

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodecList
import android.media.MediaRecorder
import android.media.MediaScannerConnection
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.DisplayMetrics
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class RecorderService : Service() {

    companion object {
        const val ACTION_INICIAR = "iniciar"
        const val ACTION_PARAR = "parar"
        const val ACTION_PAUSAR = "pausar"
        const val EXTRA_CODIGO = "codigo"
        const val EXTRA_DADOS = "dados"
        private const val CANAL = "gravacao"
        private const val NOTIF_ID = 1

        /** true enquanto o serviço está ativo (contagem ou gravando) */
        @Volatile
        var ativo = false
            private set

        /** chamado na thread principal quando o estado muda */
        var ouvinte: (() -> Unit)? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var recorder: MediaRecorder? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var pfd: ParcelFileDescriptor? = null
    private var uriSaida: Uri? = null
    private var arquivoSaida: File? = null
    private var gravando = false
    private var pausado = false
    private var parando = false
    private var toastContagem: Toast? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_INICIAR -> iniciar(intent)
            ACTION_PARAR -> parar()
            ACTION_PAUSAR -> alternarPausa()
        }
        return START_NOT_STICKY
    }

    private fun avisar() = handler.post { ouvinte?.invoke() }

    // ---------- início ----------

    private fun iniciar(intent: Intent) {
        criarCanal()
        val notif = notificacao("Preparando gravação…", false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        val codigo = intent.getIntExtra(EXTRA_CODIGO, 0)
        val dados: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_DADOS, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_DADOS)
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = try {
            if (dados != null) mpm.getMediaProjection(codigo, dados) else null
        } catch (e: Exception) {
            null
        }
        if (mp == null) {
            mostrarToast("Não foi possível iniciar a captura de tela")
            encerrarServico()
            return
        }
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                handler.post { parar() }
            }
        }, handler)

        ativo = true
        avisar()

        if (Prefs.contagem(this)) contagem(3) else handler.postDelayed({ comecarGravacao() }, 400)
    }

    private fun contagem(n: Int) {
        if (parando) return
        if (n == 0) {
            toastContagem?.cancel()
            handler.postDelayed({ comecarGravacao() }, 300)
            return
        }
        atualizarNotificacao("Gravando em $n…", false)
        toastContagem?.cancel()
        toastContagem = Toast.makeText(applicationContext, "Gravando em $n…", Toast.LENGTH_SHORT).also { it.show() }
        handler.postDelayed({ contagem(n - 1) }, 1000)
    }

    private fun comecarGravacao() {
        if (parando) return
        val mp = projection ?: return
        try {
            val metrics = DisplayMetrics()
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)

            val fps = Prefs.fps(this)
            val (w, h) = calcularTamanho(metrics.widthPixels, metrics.heightPixels, Prefs.resolucao(this), fps)
            val bitrate = (w.toDouble() * h * fps * 0.12).toInt().coerceIn(2_000_000, 25_000_000)

            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else {
                @Suppress("DEPRECATION") MediaRecorder()
            }
            recorder = rec
            rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            rec.setVideoSize(w, h)
            rec.setVideoFrameRate(fps)
            rec.setVideoEncodingBitRate(bitrate)
            prepararSaida(rec)
            rec.prepare()

            virtualDisplay = mp.createVirtualDisplay(
                "GravadorTela", w, h, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                rec.surface, null, null
            )
            rec.start()
            gravando = true
            atualizarNotificacao("Gravando a tela (${h.coerceAtMost(w).let { "${it}p" }} • ${fps} fps)", true)
            avisar()
        } catch (e: Exception) {
            mostrarToast("Erro ao iniciar: ${e.message ?: e.javaClass.simpleName}")
            parar()
        }
    }

    /** Reduz a tela para a resolução escolhida e garante que o codificador do aparelho aceita. */
    private fun calcularTamanho(telaW: Int, telaH: Int, alvo: Int, fps: Int): Pair<Int, Int> {
        val menor = minOf(telaW, telaH)
        val escala = if (menor > alvo) alvo.toDouble() / menor else 1.0
        var w = mult16(telaW * escala)
        var h = mult16(telaH * escala)

        val caps = try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .firstOrNull { it.isEncoder && it.supportedTypes.any { t -> t.equals("video/avc", true) } }
                ?.getCapabilitiesForType("video/avc")?.videoCapabilities
        } catch (e: Exception) {
            null
        }
        if (caps != null) {
            var tentativas = 0
            while (tentativas < 20 && !caps.areSizeAndRateSupported(w, h, fps.toDouble())) {
                w = mult16(w * 0.9)
                h = mult16(h * 0.9)
                tentativas++
            }
        }
        return w to h
    }

    private fun mult16(v: Double): Int = ((v / 16.0).roundToInt() * 16).coerceAtLeast(16)

    private fun prepararSaida(rec: MediaRecorder) {
        val nome = "Gravacao_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val valores = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, nome)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/${Gravacoes.PASTA}")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, valores)
                ?: throw IllegalStateException("não foi possível criar o arquivo")
            uriSaida = uri
            val fd = contentResolver.openFileDescriptor(uri, "w")
                ?: throw IllegalStateException("não foi possível abrir o arquivo")
            pfd = fd
            rec.setOutputFile(fd.fileDescriptor)
        } else {
            @Suppress("DEPRECATION")
            val pasta = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), Gravacoes.PASTA)
            pasta.mkdirs()
            val f = File(pasta, nome)
            arquivoSaida = f
            rec.setOutputFile(f.absolutePath)
        }
    }

    // ---------- pausa / parada ----------

    private fun alternarPausa() {
        val rec = recorder ?: return
        if (!gravando) return
        try {
            if (pausado) {
                rec.resume(); pausado = false
                atualizarNotificacao("Gravando a tela", true)
            } else {
                rec.pause(); pausado = true
                atualizarNotificacao("Gravação pausada", true)
            }
        } catch (_: Exception) {
        }
    }

    private fun parar() {
        if (parando) return
        parando = true
        handler.removeCallbacksAndMessages(null)
        toastContagem?.cancel()

        var ok = false
        if (gravando) {
            try {
                if (pausado) recorder?.resume()
                recorder?.stop()
                ok = true
            } catch (_: Exception) {
                ok = false // gravação curta demais ou erro: arquivo inválido
            }
        }
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
        try { pfd?.close() } catch (_: Exception) {}
        pfd = null

        finalizarArquivo(ok)
        if (gravando) mostrarToast(if (ok) "Gravação salva em Filmes/${Gravacoes.PASTA}" else "A gravação não pôde ser salva")
        gravando = false
        encerrarServico()
    }

    private fun finalizarArquivo(ok: Boolean) {
        uriSaida?.let { uri ->
            try {
                if (ok) {
                    val v = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                    contentResolver.update(uri, v, null, null)
                } else {
                    contentResolver.delete(uri, null, null)
                }
            } catch (_: Exception) {
            }
        }
        arquivoSaida?.let { f ->
            if (ok) MediaScannerConnection.scanFile(applicationContext, arrayOf(f.absolutePath), arrayOf("video/mp4")) { _, _ -> avisar() }
            else f.delete()
        }
        uriSaida = null
        arquivoSaida = null
    }

    private fun encerrarServico() {
        ativo = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION") stopForeground(true)
        }
        stopSelf()
        ouvinte?.invoke()
    }

    override fun onDestroy() {
        if (!parando && (gravando || projection != null)) parar()
        super.onDestroy()
    }

    // ---------- notificação ----------

    private fun criarCanal() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CANAL, "Gravação de tela", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun piServico(acao: String, req: Int): PendingIntent =
        PendingIntent.getService(
            this, req, Intent(this, RecorderService::class.java).setAction(acao),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun notificacao(texto: String, comPausa: Boolean): Notification {
        val abrir = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = NotificationCompat.Builder(this, CANAL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("Gravador de Tela")
            .setContentText(texto)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(abrir)
        if (comPausa) {
            b.addAction(0, if (pausado) "Continuar" else "Pausar", piServico(ACTION_PAUSAR, 2))
        }
        b.addAction(0, "Parar", piServico(ACTION_PARAR, 1))
        return b.build()
    }

    private fun atualizarNotificacao(texto: String, comPausa: Boolean) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try { nm.notify(NOTIF_ID, notificacao(texto, comPausa)) } catch (_: SecurityException) {}
    }

    private fun mostrarToast(msg: String) {
        Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show()
    }
}
