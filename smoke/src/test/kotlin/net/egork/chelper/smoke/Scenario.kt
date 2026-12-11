package net.egork.chelper.smoke

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.nio.file.Path

/** `e2e/scenario.json`: the walk every front-end of CHelper does, with what differs per language. */
class Scenario(private val root: JsonNode) {
    class TextFile(val file: String, val text: String)

    class Edit(val find: String, val replace: String)

    class Language(val id: String, node: JsonNode) {
        val main: String = node["main"].asText()
        val tests: String = node["tests"].asText()
        val submission: String = node["submission"].asText()
        val setup: List<String> = node["setup"].map { it.asText() }
        val library: List<TextFile> = node["library"].map { TextFile(it["file"].asText(), it["text"].asText()) }
        val append: List<TextFile> = node["append"].map { TextFile(it["file"].asText(), it["text"].asText()) }
        val edits: List<Edit> = node["edits"].map { Edit(it["find"].asText(), it["replace"].asText()) }
        val submissionHas: List<String> = node["submissionHas"].map { it.asText() }
        val submissionLacks: List<String> = node["submissionLacks"].map { it.asText() }

        /**
         * Where the debugger is to stop: the last line the edits put into the solution, which in every
         * language is the one that prints the answer.
         */
        val breakpointText: String = edits.last().replace.lines().last { it.isNotBlank() }
    }

    /** The task as Competitive Companion sends it. */
    val taskJson: String = root["task"].toString()

    /** The directory the task gets, which is also the name of its run configuration. */
    val directory: String = root["directory"].asText()

    /** What the solution prints on the first test. */
    val output: String = root["output"].asText()

    fun language(id: String): Language = Language(id, root["languages"][id] ?: error("No language $id in the scenario"))

    companion object {
        fun load(file: Path): Scenario = Scenario(ObjectMapper().readTree(file.toFile()))
    }
}
