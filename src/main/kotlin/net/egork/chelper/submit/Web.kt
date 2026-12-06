package net.egork.chelper.submit

import java.net.URI

object Web {
    /**
     * Whether the text is an http(s) address with a host. Addresses of problems and submissions come from
     * the browser and from tools; only such ones are opened or handed to the submitter.
     */
    @JvmStatic
    fun isWebAddress(url: String?): Boolean {
        if (url == null) {
            return false
        }
        return try {
            val uri = URI(url.trim())
            (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) && !uri.host.isNullOrEmpty()
        } catch (e: Exception) {
            false
        }
    }

    /** Host of a web address, lower case, or null. */
    fun host(url: String?): String? = if (isWebAddress(url)) URI(url!!.trim()).host.lowercase() else null
}
