package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Chapter

/**
 * A file's chapters as every client's player moves by them. Fewer than two is none, so such a title
 * shows no chapter interface.
 */
class Chapters(chapters: List<Chapter>) {
    val list: List<Chapter> = chapters.sortedBy { it.startMs }.takeIf { it.size >= 2 }.orEmpty()

    /** The last chapter starting at or before [ms]; -1 before the first start, or with none. */
    fun at(ms: Long): Int = list.indexOfLast { it.startMs <= ms }

    fun name(index: Int): String =
        list[index].title?.takeIf { it.isNotBlank() } ?: "Chapter ${index + 1}"

    /** `Chapter 3 of 8, Lighthouse Keeper`; an untitled chapter's number is said once. */
    fun spoken(index: Int): String {
        val number = "Chapter ${index + 1}"
        val name = name(index)
        return "$number of ${list.size}" + if (name == number) "" else ", $name"
    }

    /** `12:04`, where the chapter starts. */
    fun start(index: Int): String = Format.clock(list[index].startMs / 1000)

    /** `Chapter 3 of 8, Lighthouse Keeper, from 12:04`, as a list of them says each. */
    fun described(index: Int): String = "${spoken(index)}, from ${start(index)}"

    /** Null on the last chapter, whose Next chapter is disabled. */
    fun next(ms: Long): Long? = list.firstOrNull { it.startMs > ms }?.startMs

    /**
     * This chapter's start once more than 3 s into it, else the one before's. Null, which disables
     * Previous chapter, before the first start and within the first chapter's first 3 s.
     */
    fun previous(ms: Long): Long? {
        val index = at(ms)
        if (index < 0) return null
        val start = list[index].startMs
        return if (ms - start > RESTART_MS) start else list.getOrNull(index - 1)?.startMs
    }

    private companion object {
        const val RESTART_MS = 3_000L
    }
}
