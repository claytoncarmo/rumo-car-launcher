package app.rumo.core

import org.json.JSONObject

/** De onde o app lê as versões e os dados: releases públicas do repositório. */
object Endpoints {
    private const val BASE = "https://github.com/claytoncarmo/rumo-car-launcher/releases"

    /** `rumo.json` da última release estável (o GitHub redireciona `latest` para a mais recente que não é pré-release). */
    const val STABLE = "$BASE/latest/download/rumo.json"

    /** `rumo.json` da pré-release nightly, substituída a cada push na main. */
    const val NIGHTLY = "$BASE/download/nightly/rumo.json"

    /** `rumo-phone.json`: a versão de celular (`app.rumo.phone`), publicada em cada release ao lado da do multimídia. */
    const val STABLE_PHONE = "$BASE/latest/download/rumo-phone.json"
    const val NIGHTLY_PHONE = "$BASE/download/nightly/rumo-phone.json"

    /** `web-radio.json`: o app do rádio online (`app.rumo.webradio`), publicado em cada release ao lado do Rumo. */
    const val WEB_RADIO_STABLE = "$BASE/latest/download/web-radio.json"
    const val WEB_RADIO_NIGHTLY = "$BASE/download/nightly/web-radio.json"

    /** `data.json` dos dados offline (mapa, vias, radares). */
    const val DATA = "$BASE/download/rumo-data/data.json"

    /** `maparadar.json` da cópia original do maparadar.csv (workflow maparadar.yml). */
    const val MAPARADAR = "$BASE/download/rumo-maparadar/maparadar.json"
}

enum class Channel(val label: String, val url: String, val phoneUrl: String, val webRadioUrl: String) {
    STABLE("Estável", Endpoints.STABLE, Endpoints.STABLE_PHONE, Endpoints.WEB_RADIO_STABLE),
    NIGHTLY("Nightly", Endpoints.NIGHTLY, Endpoints.NIGHTLY_PHONE, Endpoints.WEB_RADIO_NIGHTLY),
}

/** Uma versão publicada do app (`rumo.json`, gerado pelo CI ao lado do APK). */
data class AppRelease(
    val versionName: String,
    val versionCode: Long,
    val sha256: String,
    val size: Long,
    val url: String,
    val builtAt: String,
    val commit: String,
    /** Novidades da versão, em frases curtas (release-notes/ do repositório); vazio nas versões antigas. */
    val notes: List<String> = emptyList(),
)

/** As notas vêm da rede e são lidas no carro: poucas e curtas. */
const val MAX_NOTES = 8
const val MAX_NOTE_CHARS = 120

fun parseAppRelease(text: String): AppRelease? = try {
    val j = JSONObject(text)
    val release = AppRelease(
        versionName = j.getString("versionName"),
        versionCode = j.getLong("versionCode"),
        sha256 = j.getString("sha256"),
        size = j.getLong("size"),
        url = j.getString("url"),
        builtAt = j.optString("builtAt"),
        commit = j.optString("commit"),
        notes = j.optJSONArray("notes")?.let { arr ->
            (0 until arr.length()).map { arr.optString(it).trim() }
                .filter { it.isNotEmpty() }
                .take(MAX_NOTES)
                .map { it.take(MAX_NOTE_CHARS) }
        }.orEmpty(),
    )
    release.takeIf { it.versionName.isNotBlank() && it.size > 0 && it.sha256.length == 64 && it.url.startsWith("https://") }
} catch (e: Exception) {
    null
}

/** O mesmo formato do `rumo.json`, para guardar a versão achada e ler de novo com [parseAppRelease]. */
fun AppRelease.toJson(): String = JSONObject()
    .put("versionName", versionName)
    .put("versionCode", versionCode)
    .put("sha256", sha256)
    .put("size", size)
    .put("url", url)
    .put("builtAt", builtAt)
    .put("commit", commit)
    .put("notes", org.json.JSONArray(notes))
    .toString()

/** A versão publicada em relação à instalada. O Android não deixa instalar uma versão de `versionCode` menor. */
enum class UpdateKind { NEWER, SAME, OLDER }

fun compareWithInstalled(installedCode: Long, release: AppRelease): UpdateKind = when {
    release.versionCode > installedCode -> UpdateKind.NEWER
    release.versionCode == installedCode -> UpdateKind.SAME
    else -> UpdateKind.OLDER
}

/** Canal da versão instalada pelo nome: `0.5.0-nightly.57` é nightly, `0.0.0-dev` é build local, o resto é estável. */
fun installedChannelLabel(versionName: String): String = when {
    "-nightly" in versionName -> "nightly"
    versionName.endsWith("-dev") -> "build local"
    else -> "estável"
}

/** Um arquivo dos dados offline: destino dentro da pasta Rumo, tamanho, SHA-256 e onde baixar. */
data class RemoteFile(val dest: String, val size: Long, val sha256: String, val url: String)

/** Um estado: [group] é a região do país ("Sul", "Sudeste") para agrupar na lista; pode vir vazio. */
data class Region(val id: String, val name: String, val files: List<RemoteFile>, val group: String = "") {
    val totalSize: Long get() = files.sumOf { it.size }
}

/** [common]: arquivos de qualquer estado (as fontes dos nomes de rua). */
data class DataManifest(val builtAt: String, val regions: List<Region>, val common: List<RemoteFile> = emptyList())

/** O id vira nome de pasta (`regions/<id>`) e vem da rede: só letras minúsculas, números e sublinhado. */
fun isSafeRegionId(id: String): Boolean = Regex("[a-z0-9_]{1,16}").matches(id)

/** O destino vem da rede: nunca pode sair da pasta Rumo. */
fun isSafeDestination(dest: String): Boolean =
    dest.isNotBlank() && !dest.startsWith("/") && '\\' !in dest && dest.none { it < ' ' } &&
        dest.split('/').none { it.isEmpty() || it == "." || it == ".." }

private fun parseFiles(arr: org.json.JSONArray?): List<RemoteFile> =
    if (arr == null) emptyList() else (0 until arr.length()).map { k ->
        val f = arr.getJSONObject(k)
        RemoteFile(f.getString("dest"), f.getLong("size"), f.getString("sha256"), f.getString("url"))
    }

private fun isValidFile(f: RemoteFile) =
    isSafeDestination(f.dest) && f.size > 0 && f.sha256.length == 64 && f.url.startsWith("https://")

fun parseDataManifest(text: String): DataManifest? = try {
    val j = JSONObject(text)
    val regions = j.getJSONArray("regions").let { arr ->
        (0 until arr.length()).map { i ->
            val r = arr.getJSONObject(i)
            Region(r.getString("id"), r.getString("name"), parseFiles(r.getJSONArray("files")), r.optString("group"))
        }
    }
    val common = parseFiles(j.optJSONArray("common"))
    val valid = regions.isNotEmpty() && regions.map { it.id }.distinct().size == regions.size &&
        common.all(::isValidFile) &&
        regions.all { region ->
            isSafeRegionId(region.id) && region.files.isNotEmpty() && region.files.all(::isValidFile)
        }
    if (valid) DataManifest(j.optString("generatedAt"), regions, common) else null
} catch (e: Exception) {
    null
}

/** O arquivo do `maparadar.json` (o CSV original do MapaRadar), ou null se o manifesto não presta. */
fun parseMapaRadarManifest(text: String): RemoteFile? = try {
    val f = JSONObject(text).getJSONObject("file")
    val file = RemoteFile(f.getString("dest"), f.getLong("size"), f.getString("sha256"), f.getString("url"))
    file.takeIf { it.dest == "maparadar.csv" && isValidFile(it) }
} catch (e: Exception) {
    null
}

/** O que há no aparelho sobre um arquivo dos dados: existe, tamanho e o SHA-256 gravado quando o app o baixou. */
data class LocalFile(val exists: Boolean, val size: Long, val recordedSha: String?)

/**
 * Registro de um arquivo de dados conferido: o SHA-256 e a data de modificação do arquivo naquela hora. A pasta Rumo
 * fica na memória compartilhada: se outro app (ou uma cópia à mão) trocar o arquivo, a data muda e o registro deixa
 * de valer, então o hash é conferido de novo.
 */
fun dataRecord(sha256: String, modifiedMs: Long): String = "$sha256@$modifiedMs"

/**
 * O SHA-256 que o [record] garante para um arquivo modificado em [modifiedMs]; null sem registro ou com o arquivo
 * mexido depois dele. Registros antigos (só o hash, sem a data) valem: o chamador regrava com a data.
 */
fun recordedSha(record: String?, modifiedMs: Long): String? {
    if (record == null) return null
    val at = record.indexOf('@')
    if (at < 0) return record
    return record.substring(0, at).takeIf { record.substring(at + 1).toLongOrNull() == modifiedMs }
}

enum class DataStatus { NOT_INSTALLED, UPDATE, UP_TO_DATE }

/**
 * O que baixar para deixar a região em dia. [verified] são arquivos que já estavam certos mas sem registro (copiados
 * à mão): o chamador grava o registro para não conferir de novo.
 */
data class DataPlan(val download: List<RemoteFile>, val verified: List<RemoteFile>, val existing: Int) {
    val bytes: Long get() = download.sumOf { it.size }

    val status: DataStatus
        get() = when {
            download.isEmpty() -> DataStatus.UP_TO_DATE
            existing == 0 -> DataStatus.NOT_INSTALLED
            else -> DataStatus.UPDATE
        }
}

/**
 * Arquivo certo = existe, tem o tamanho do manifesto e o hash gravado (ou, sem registro, o hash calculado em
 * [hashOf], que só é chamado quando o tamanho confere) bate com o do manifesto.
 */
fun planData(region: Region, local: (RemoteFile) -> LocalFile, hashOf: (RemoteFile) -> String): DataPlan {
    val download = mutableListOf<RemoteFile>()
    val verified = mutableListOf<RemoteFile>()
    var existing = 0
    for (f in region.files) {
        val l = local(f)
        if (l.exists) existing++
        when {
            !l.exists || l.size != f.size -> download += f
            l.recordedSha.equals(f.sha256, ignoreCase = true) -> {}
            hashOf(f).equals(f.sha256, ignoreCase = true) -> verified += f
            else -> download += f
        }
    }
    return DataPlan(download, verified, existing)
}
