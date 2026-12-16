package com.guenmaru.monolithagent.data

import android.os.Environment
import java.io.File

/**
 * Lightweight progressive-disclosure index of Markdown skill files under the user's Memory/Context folder.
 * Injects only (title + exact path) into the system prompt so even small local models can open the right
 * skill via readTextFile on step 1 without blind filesystem searches.
 */
object SkillIndexScanner {

    fun buildPromptSection(memoryFolderPath: String, maxSkills: Int = 20): String {
        val clean = memoryFolderPath.trim()
        if (clean.isEmpty()) return ""
        val baseDir = if (clean.startsWith("/")) {
            File(clean)
        } else {
            File(Environment.getExternalStorageDirectory(), clean)
        }

        val candidateDirs = buildList {
            add(File(baseDir, "assets/skills"))
            add(File(baseDir, "skills"))
            baseDir.parentFile?.let { parent ->
                add(File(parent, "assets/skills"))
                add(File(parent, "skills"))
            }
        }

        val seen = linkedSetOf<String>()
        val entries = mutableListOf<Pair<String, String>>()
        for (dir in candidateDirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            val files = runCatching { dir.listFiles() }.getOrNull().orEmpty()
                .filter { it.isFile && it.name.endsWith(".md", ignoreCase = true) }
                .sortedBy { it.name.lowercase() }
            for (f in files) {
                val canon = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
                if (!seen.add(canon)) continue
                val title = extractTitle(f)
                entries.add(title to f.absolutePath)
                if (entries.size >= maxSkills) break
            }
            if (entries.size >= maxSkills) break
        }

        if (entries.isEmpty()) return ""
        return buildString {
            append("\n\n【利用可能スキル（該当する依頼では探索せず、必ず以下のパスを readTextFile で読んで手順に従うこと）】")
            for ((title, path) in entries) {
                append("\n- $title: $path")
            }
        }
    }

    private fun extractTitle(file: File): String {
        return runCatching {
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                repeat(8) {
                    val line = reader.readLine() ?: return@use file.nameWithoutExtension
                    val trimmed = line.trim()
                    if (trimmed.startsWith("#")) {
                        val cleaned = trimmed.trimStart('#').trim()
                        if (cleaned.isNotEmpty()) return@use cleaned.take(60)
                    }
                }
                file.nameWithoutExtension
            }
        }.getOrDefault(file.nameWithoutExtension)
    }
}
