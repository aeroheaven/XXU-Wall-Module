package me.yourschool.wall.source

import me.yourschool.wall.status.SerialNumber

/**
 * M5: Pluggable submission source.
 *
 * The "wall" service (a small server) exposes:
 *   GET  /api/pending  → list of submissions waiting to be published
 *   POST /api/done     → mark submission(s) as published / rejected
 *
 * The module is source-agnostic — implementations can be HTTP, file-based,
 * or even manual import. Swap by changing WallConfig.sourceApiUrl.
 */
interface SourceApi {

    /** Fetch submissions whose status == PENDING, oldest first. */
    fun fetchPending(limit: Int = 20): List<Submission>

    /** Mark a submission published, attaching the Qzone tid + final image path. */
    fun markDone(id: String, tid: String, publishedImagePath: String): Boolean

    /** Reject a submission (compliance failure, duplicate, operator decision). */
    fun markRejected(id: String, reason: String): Boolean
}

/**
 * One incoming post from the wall server.
 *
 * @param id            Internal id on server (or a UUID we generate)
 * @param category      表白/失物/二手/咨询/... used as the serial prefix
 * @param content       Text body
 * @param imagePaths    Pre-supplied image file paths (already downloaded)
 * @param submitter     Submitter handle / nickname
 * @param studentIdHash Optional passive provenance only (NOT enforced / does NOT gate publish)
 * @param submittedAtMs Unix millis
 */
data class Submission(
    val id: String,
    val category: String,
    val content: String,
    val imagePaths: List<String>,
    val submitter: String,
    val studentIdHash: String,
    val submittedAtMs: Long
) {
    fun deriveSerial(existing: Set<String>): SerialNumber {
        return SerialNumber.generate(category, existing)
    }
}
