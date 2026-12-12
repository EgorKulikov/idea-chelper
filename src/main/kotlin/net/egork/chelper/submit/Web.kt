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

    /**
     * The address as it is stored and handed on: without the white space around it, as [URI] writes it.
     * Null for what is no web address.
     */
    @JvmStatic
    fun address(url: String?): String? = if (isWebAddress(url)) URI(url!!.trim()).toString() else null

    /** Sites the submitter tool knows; for the rest a submission is copied to the clipboard. */
    private val SUBMITTER_SITES = setOf("codeforces", "codechef", "ucup", "eolymp", "toph", "yandex", "uoj", "kattis",
        "atcoder", "luogu", "kep", "repovive", "yosupo", "doj", "samcoding")
    private val TOP_LEVEL = setOf("com", "org", "net", "co", "ac", "me", "ca", "cn", "ru", "jp", "uz", "kr")

    /** "https://contest.yandex.com/..." gives "yandex". */
    @JvmStatic
    fun site(url: String?): String {
        val host = host(url) ?: return ""
        return host.removePrefix("www.").split('.').lastOrNull { it !in TOP_LEVEL } ?: ""
    }

    /** Whether the submitter tool submits to the site of the address. */
    @JvmStatic
    fun submitterKnows(url: String?): Boolean = site(url) in SUBMITTER_SITES

    /** Host of a web address, lower case, or null. */
    fun host(url: String?): String? = if (isWebAddress(url)) URI(url!!.trim()).host.lowercase() else null
}
