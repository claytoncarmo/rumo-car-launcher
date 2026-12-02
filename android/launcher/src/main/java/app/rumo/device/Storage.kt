package app.rumo.device

import android.content.Context
import android.os.Environment
import app.rumo.BuildConfig
import java.io.File

/**
 * Onde fica a pasta Rumo (mapa, vias, radares, registros, relatórios, pontos marcados, backup).
 * - Multimídia: `/sdcard/Rumo`, na memória interna, que sobrevive a desinstalar o app e o dono abre pelo gerenciador de
 *   arquivos (no Android 9, com a permissão de leitura e escrita).
 * - Celular: a pasta do próprio app (`Android/data/app.rumo.phone/files/Rumo`). No Android 11 ou mais novo um app comum
 *   não lê nem grava na raiz da memória; a pasta do app dispensa permissão. Apagada ao desinstalar o app.
 */
object Storage {
    private lateinit var app: Context

    /** Na abertura do processo ([app.rumo.RumoApp]), antes de qualquer tela ou serviço. */
    fun init(context: Context) {
        app = context.applicationContext
    }

    /** A pasta de arquivos é do próprio app: não pede permissão de leitura nem de escrita. */
    val ownFolder: Boolean get() = BuildConfig.PHONE

    @Suppress("DEPRECATION") // getExternalStorageDirectory: no Android 9 é o jeito de achar /sdcard
    fun rumoDir(): File =
        if (ownFolder) File(app.getExternalFilesDir(null) ?: app.filesDir, FOLDER)
        else File(Environment.getExternalStorageDirectory(), FOLDER)

    const val FOLDER = "Rumo"
}
