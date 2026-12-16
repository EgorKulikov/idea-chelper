package net.egork.chelper.submit

import java.net.URI

/**
 * A judge the submitter logs in to: how it is shown, the name `submitter login` takes, what [Web.site]
 * makes of the addresses of its problems, where it is, and, for a judge that shares its site with
 * another (the three of Yandex), the host its problems are at.
 */
class Judge(val title: String, val name: String, val site: String, val address: String, val host: String = "") {
    override fun toString(): String = title

    companion object {
        /** The judges of `submitter login`, as its README lists them. The list of the extension, JUDGES of commands.ts. */
        @JvmField
        val ALL = listOf(
            Judge("Codeforces", "codeforces", "codeforces", "https://codeforces.com"),
            Judge("CodeChef", "codechef", "codechef", "https://www.codechef.com"),
            Judge("AtCoder", "atcoder", "atcoder", "https://atcoder.jp"),
            Judge("Universal Cup", "ucup", "ucup", "https://contest.ucup.ac"),
            Judge("Yandex Contest", "yandex", "yandex", "https://contest.yandex.com"),
            Judge("Yandex Contest (new)", "newyandex", "yandex", "https://new.contest.yandex.ru", "new.contest.yandex.ru"),
            Judge("Yandex CodeRun", "coderun", "yandex", "https://coderun.yandex.ru", "coderun.yandex.ru"),
            Judge("Eolymp", "eolymp", "eolymp", "https://eolymp.com"),
            Judge("Kattis", "kattis", "kattis", "https://open.kattis.com"),
            Judge("Toph", "toph", "toph", "https://toph.co"),
            Judge("UOJ", "uoj", "uoj", "https://uoj.ac"),
            Judge("Luogu", "luogu", "luogu", "https://www.luogu.com.cn"),
            Judge("Library Checker", "yosupo", "yosupo", "https://judge.yosupo.jp"),
            Judge("KEP.uz", "kep", "kep", "https://kep.uz"),
            Judge("Repovive", "repovive", "repovive", "https://repovive.com"),
            Judge("DOJ", "doj", "doj", "https://doj.kr"),
            Judge("SamCoding", "samcoding", "samcoding", "https://samcoding.uz"),
        )

        /**
         * The judge of a problem at that address, if it is one of them: the one whose host it is at, else
         * the first of its site.
         */
        @JvmStatic
        fun of(url: String?): Judge? {
            val host = Web.host(url) ?: return null
            ALL.firstOrNull { it.host.isNotEmpty() && (host == it.host || host.endsWith("." + it.host)) }?.let { return it }
            val site = Web.site(url)
            return if (site.isEmpty()) null else ALL.firstOrNull { it.host.isEmpty() && it.site == site }
        }
    }
}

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
     * The address as it is stored and handed on: without the white space around it, and with every
     * character that is not plainly of an address written as the bytes it is, see [encoded]. Null for
     * what is no web address then.
     */
    @JvmStatic
    fun address(url: String?): String? {
        val written = encoded(url?.trim() ?: return null)
        return if (isWebAddress(written)) written else null
    }

    /** What an address is left with as it is: letters, digits and `. _ ~ : / ? # @ % = + , & -`. */
    private val KEPT = Regex("[A-Za-z0-9._~:/?#@%=+,&-]")

    /**
     * The text with every character but the ones of [KEPT] percent-encoded, as UTF-8. An address comes
     * from the browser, and is an argument of the submitter: a submitter that is run through a shell
     * (`wsl submitter` is, wsl.exe hands its command line to one) would have `; $ ( ) ' | { }`, a
     * backtick and the like in a query run as commands. Encoded they are the same address to a site
     * and nothing to a shell. `&` is kept, as queries are made of it: see [submitterRefusal]. The rule
     * of the extension, webAddress of tasks.ts.
     */
    @JvmStatic
    fun encoded(text: String): String {
        val result = StringBuilder()
        var index = 0
        while (index < text.length) {
            val point = text.codePointAt(index)
            val character = String(Character.toChars(point))
            index += character.length
            if (KEPT.matches(character)) {
                result.append(character)
            } else {
                for (byte in character.toByteArray(Charsets.UTF_8)) {
                    result.append('%').append("%02X".format(byte.toInt() and 0xFF))
                }
            }
        }
        return result.toString()
    }

    /**
     * Why an address cannot be handed to the submitter, or null if it can: an `&` in it would end the
     * command for a shell and start another, and `wsl` without `--exec` (or `-e`) runs what it is given
     * through a shell, as do ssh, cmd, the shells themselves and a .cmd or .bat script. `&` cannot be encoded as the rest is, a query would not be the same query.
     * `--exec` is one only among the options of wsl itself, see [wslRunsNoShell]. The rule of the
     * extension, submitterRefusal of commands.ts.
     *
     * @param command the words of the submitter, see Submissions.command
     */
    @JvmStatic
    fun submitterRefusal(command: List<String>, url: String): String? {
        val program = command.firstOrNull()?.substringAfterLast('/')?.substringAfterLast('\\')?.lowercase() ?: return null
        if ('&' !in url) {
            return null
        }
        val name = program.removeSuffix(".exe")
        if (name == "wsl") {
            if (wslRunsNoShell(command.drop(1))) {
                return null
            }
            return "the address has an & in it, which wsl would hand to a shell as the end of a command: " +
                "make the submitter of the project settings `wsl --exec submitter`"
        }
        // the other programs that are a shell or give their words to one: a script of cmd among them
        if (name in SHELLS || program.endsWith(".cmd") || program.endsWith(".bat")) {
            return "the address has an & in it, which $program would hand to a shell as the end of a command: " +
                "make the submitter of the project settings the program itself"
        }
        return null
    }

    /**
     * Whether the words after `wsl` tell it to run the command with no shell: `--exec` or `-e` among its
     * own options. Those end at `--` or at the first word that is no option of it, where the command for
     * Linux starts: the `-e` of `wsl -- sh -e wrapper` or of `wsl sh -e wrapper` is an option of sh, and
     * a shell runs that. An option that takes a value is passed with its value, so that a distribution
     * or a user called `-e` is not taken for the option.
     */
    private fun wslRunsNoShell(words: List<String>): Boolean {
        var index = 0
        while (index < words.size) {
            val word = words[index]
            when {
                word == "--exec" || word == "-e" -> return true
                word in WSL_OPTIONS_WITH_A_VALUE -> index += 2
                word in WSL_OPTIONS -> index++
                else -> return false
            }
        }
        return false
    }

    private val WSL_OPTIONS_WITH_A_VALUE = setOf("-d", "--distribution", "-u", "--user", "--cd", "--shell-type")
    private val WSL_OPTIONS = setOf("--system")

    private val SHELLS = setOf("ssh", "cmd", "powershell", "pwsh", "sh", "bash", "zsh", "fish", "dash")

    /** Sites the submitter tool knows; for the rest a submission is copied to the clipboard. */
    internal val SUBMITTER_SITES = setOf("codeforces", "codechef", "ucup", "eolymp", "toph", "yandex", "uoj", "kattis",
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
