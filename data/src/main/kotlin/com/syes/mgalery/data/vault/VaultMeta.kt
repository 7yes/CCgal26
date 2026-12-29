package com.syes.mgalery.data.vault

import com.syes.mgalery.data.db.MediaEntity
import com.syes.mgalery.domain.model.MediaDetails
import org.json.JSONObject

/**
 * What the vault keeps ABOUT an item but not in plaintext columns: the real name and folder, EXIF,
 * GPS, codec details and the plaintext size and SHA-256. Stored only as an encrypted blob
 * (`vault_item.metaBlob`, `Purpose.META`). JSON via `org.json`: unknown fields are ignored and
 * optional ones default to null. [toString] redacts everything (the hash must never be logged).
 */
data class VaultMeta(
    val name: String,
    val relativePath: String?,
    val mimeType: String,
    val takenAt: Long?,
    val width: Int?,
    val height: Int?,
    val durationMs: Long?,
    val make: String?,
    val model: String?,
    val iso: Int?,
    val aperture: Double?,
    val exposureSeconds: Double?,
    val focalLengthMm: Double?,
    val latitude: Double?,
    val longitude: Double?,
    val videoCodec: String?,
    val frameRate: Double?,
    val bitrate: Long?,
    val plainSize: Long,
    /** Lowercase hex of the plaintext SHA-256. */
    val sha256: String,
    val originalName: String,
    val v: Int = VERSION,
) {
    fun toJsonBytes(): ByteArray {
        val json = JSONObject()
        json.put("v", v)
        json.put("name", name)
        json.put("mimeType", mimeType)
        json.put("plainSize", plainSize)
        json.put("sha256", sha256)
        json.put("originalName", originalName)
        putIfPresent(json, "relativePath", relativePath)
        putIfPresent(json, "takenAt", takenAt)
        putIfPresent(json, "width", width)
        putIfPresent(json, "height", height)
        putIfPresent(json, "durationMs", durationMs)
        putIfPresent(json, "make", make)
        putIfPresent(json, "model", model)
        putIfPresent(json, "iso", iso)
        putIfPresent(json, "aperture", aperture)
        putIfPresent(json, "exposureSeconds", exposureSeconds)
        putIfPresent(json, "focalLengthMm", focalLengthMm)
        putIfPresent(json, "latitude", latitude)
        putIfPresent(json, "longitude", longitude)
        putIfPresent(json, "videoCodec", videoCodec)
        putIfPresent(json, "frameRate", frameRate)
        putIfPresent(json, "bitrate", bitrate)
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    override fun toString(): String = "VaultMeta(v=$v, <redacted>)"

    companion object {
        const val VERSION = 1

        /** Throws (a `JSONException`) when [bytes] is not JSON or a required field is missing. */
        fun fromJsonBytes(bytes: ByteArray): VaultMeta {
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            return VaultMeta(
                name = json.getString("name"),
                relativePath = json.text("relativePath"),
                mimeType = json.getString("mimeType"),
                takenAt = json.number("takenAt")?.toLong(),
                width = json.number("width")?.toInt(),
                height = json.number("height")?.toInt(),
                durationMs = json.number("durationMs")?.toLong(),
                make = json.text("make"),
                model = json.text("model"),
                iso = json.number("iso")?.toInt(),
                aperture = json.number("aperture")?.toDouble(),
                exposureSeconds = json.number("exposureSeconds")?.toDouble(),
                focalLengthMm = json.number("focalLengthMm")?.toDouble(),
                latitude = json.number("latitude")?.toDouble(),
                longitude = json.number("longitude")?.toDouble(),
                videoCodec = json.text("videoCodec"),
                frameRate = json.number("frameRate")?.toDouble(),
                bitrate = json.number("bitrate")?.toLong(),
                plainSize = json.getLong("plainSize"),
                sha256 = json.getString("sha256"),
                originalName = json.text("originalName") ?: json.getString("name"),
                v = json.optInt("v", VERSION),
            )
        }

        /** Builds the metadata of [original]; [details] (EXIF, GPS, codec) may be null. */
        fun of(
            original: MediaEntity,
            details: MediaDetails?,
            plainSize: Long,
            sha256: ByteArray,
        ): VaultMeta = VaultMeta(
            name = original.name,
            relativePath = original.relativePath,
            mimeType = original.mimeType,
            // The REAL DATE_TAKEN (null when the original had none): sortKey is a made-up fallback.
            takenAt = original.dateTaken,
            width = details?.width ?: original.width,
            height = details?.height ?: original.height,
            durationMs = details?.durationMs ?: original.durationMs,
            make = details?.make,
            model = details?.model,
            iso = details?.iso,
            aperture = details?.aperture,
            exposureSeconds = details?.exposureSeconds,
            focalLengthMm = details?.focalLengthMm,
            latitude = details?.location?.latitude,
            longitude = details?.location?.longitude,
            videoCodec = details?.videoCodec,
            frameRate = details?.frameRate,
            bitrate = details?.bitrate,
            plainSize = plainSize,
            sha256 = sha256.joinToString("") { "%02x".format(it) },
            originalName = original.name,
        )

        private fun putIfPresent(json: JSONObject, key: String, value: Any?) {
            when (value) {
                null -> Unit
                is Double -> if (value.isFinite()) json.put(key, value)
                else -> json.put(key, value)
            }
        }

        private fun JSONObject.text(key: String): String? =
            if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

        private fun JSONObject.number(key: String): Number? =
            if (isNull(key)) null else opt(key) as? Number
    }
}
