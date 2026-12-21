package me.yourschool.wall.qzone

/**
 * Qzone's g_tk hash algorithm (hash33).
 * Used to derive the CSRF token from p_skey for Qzone CGI requests.
 *
 * Algorithm:
 *   hash = 5381
 *   for each char in input:
 *       hash += (hash << 5) + char_code
 *   return hash & 0x7FFFFFFF
 *
 * Reference: NapCat napcat-core/apis/qzone.ts
 */
object HashUtils {

    /**
     * Compute g_tk from p_skey.
     * @param pSkey The p_skey cookie value for qzone.qq.com
     * @return The integer g_tk value
     */
    fun hash33(pSkey: String): Int {
        var hash = 5381
        for (i in pSkey.indices) {
            hash += (hash shl 5) + pSkey[i].code
        }
        return hash and 0x7FFFFFFF
    }

    /**
     * Generate the g_tk parameter for Qzone CGI URLs.
     * Some CGI endpoints also need a "g_tk" query param and a matching "g_tk" in POST body.
     */
    fun generateGTk(pSkey: String): String = hash33(pSkey).toString()
}
