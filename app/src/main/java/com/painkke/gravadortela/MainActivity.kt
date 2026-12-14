package com.painkke.gravadortela

import android.Manifest
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var btnGravar: Button
    private lateinit var txtVazio: TextView
    private lateinit var adapter: GravacoesAdapter
    private val executor = Executors.newSingleThreadExecutor()

    private val pedirPermissoes =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { carregarLista() }

    private val pedirCaptura =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            if (res.resultCode == Activity.RESULT_OK && res.data != null) {
                val i = Intent(this, RecorderService::class.java)
                    .setAction(RecorderService.ACTION_INICIAR)
                    .putExtra(RecorderService.EXTRA_CODIGO, res.resultCode)
                    .putExtra(RecorderService.EXTRA_DADOS, res.data)
                ContextCompat.startForegroundService(this, i)
                moveTaskToBack(true) // vai para a tela inicial para gravar outros apps
            } else {
                Toast.makeText(this, "Gravação cancelada", Toast.LENGTH_SHORT).show()
            }
        }

    private val pedirExclusao =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { carregarLista() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        btnGravar = findViewById(R.id.btnGravar)
        txtVazio = findViewById(R.id.txtVazio)

        configurarOpcoes()

        adapter = GravacoesAdapter(
            this,
            aoAbrir = { abrir(it) },
            aoCompartilhar = { compartilhar(it) },
            aoApagar = { confirmarApagar(it) }
        )
        findViewById<RecyclerView>(R.id.lista).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }

        btnGravar.setOnClickListener {
            if (RecorderService.ativo) {
                startService(Intent(this, RecorderService::class.java).setAction(RecorderService.ACTION_PARAR))
            } else {
                iniciarGravacao()
            }
        }

        val faltando = permissoesNecessarias().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (faltando.isNotEmpty()) pedirPermissoes.launch(faltando.toTypedArray())
    }

    override fun onResume() {
        super.onResume()
        RecorderService.ouvinte = {
            atualizarBotao()
            carregarLista()
        }
        atualizarBotao()
        carregarLista()
    }

    override fun onPause() {
        super.onPause()
        RecorderService.ouvinte = null
    }

    private fun permissoesNecessarias(): List<String> = when {
        Build.VERSION.SDK_INT >= 33 -> listOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_MEDIA_VIDEO)
        Build.VERSION.SDK_INT >= 29 -> listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        else -> listOf(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    private fun configurarOpcoes() {
        val grupoRes = findViewById<MaterialButtonToggleGroup>(R.id.grupoResolucao)
        grupoRes.check(
            when (Prefs.resolucao(this)) {
                480 -> R.id.res480
                1080 -> R.id.res1080
                else -> R.id.res720
            }
        )
        grupoRes.addOnButtonCheckedListener { _, id, marcado ->
            if (marcado) Prefs.setResolucao(
                this, when (id) {
                    R.id.res480 -> 480
                    R.id.res1080 -> 1080
                    else -> 720
                }
            )
        }

        val grupoFps = findViewById<MaterialButtonToggleGroup>(R.id.grupoFps)
        grupoFps.check(if (Prefs.fps(this) == 60) R.id.fps60 else R.id.fps30)
        grupoFps.addOnButtonCheckedListener { _, id, marcado ->
            if (marcado) Prefs.setFps(this, if (id == R.id.fps60) 60 else 30)
        }

        val sw = findViewById<MaterialSwitch>(R.id.switchContagem)
        sw.isChecked = Prefs.contagem(this)
        sw.setOnCheckedChangeListener { _, v -> Prefs.setContagem(this, v) }
    }

    private fun iniciarGravacao() {
        if (Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(this, "Permita o acesso ao armazenamento para salvar os vídeos", Toast.LENGTH_LONG).show()
            pedirPermissoes.launch(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE))
            return
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        pedirCaptura.launch(mpm.createScreenCaptureIntent())
    }

    private fun atualizarBotao() {
        if (RecorderService.ativo) {
            btnGravar.text = "■ PARAR GRAVAÇÃO"
        } else {
            btnGravar.text = "● GRAVAR"
        }
    }

    private fun carregarLista() {
        executor.execute {
            val lista = Gravacoes.listar(this)
            runOnUiThread {
                adapter.atualizar(lista)
                txtVazio.visibility = if (lista.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun abrir(g: Gravacao) {
        val i = Intent(Intent.ACTION_VIEW)
            .setDataAndType(g.uri, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(i)
        } catch (e: Exception) {
            Toast.makeText(this, "Nenhum app de vídeo encontrado", Toast.LENGTH_SHORT).show()
        }
    }

    private fun compartilhar(g: Gravacao) {
        val i = Intent(Intent.ACTION_SEND)
            .setType("video/mp4")
            .putExtra(Intent.EXTRA_STREAM, g.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(i, "Compartilhar gravação"))
    }

    private fun confirmarApagar(g: Gravacao) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Apagar gravação?")
            .setMessage(g.nome)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Apagar") { _, _ -> apagar(g) }
            .show()
    }

    private fun apagar(g: Gravacao) {
        try {
            contentResolver.delete(g.uri, null, null)
            carregarLista()
        } catch (e: SecurityException) {
            // vídeo criado por uma instalação anterior do app: o Android pede confirmação
            val sender = when {
                Build.VERSION.SDK_INT >= 30 ->
                    MediaStore.createDeleteRequest(contentResolver, listOf(g.uri)).intentSender
                Build.VERSION.SDK_INT == 29 && e is RecoverableSecurityException ->
                    e.userAction.actionIntent.intentSender
                else -> null
            }
            if (sender != null) {
                pedirExclusao.launch(IntentSenderRequest.Builder(sender).build())
            } else {
                Toast.makeText(this, "Não foi possível apagar", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
