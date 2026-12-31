package io.silex.backend

internal fun String.utf8(): ByteArray {
    require('\u0000' !in this) { "Package fields cannot contain NUL" }
    return encodeToByteArray(throwOnInvalidSequence = true)
}

internal data class NativeEvent(
    val kind: Int, val stage: Stage, val flags: Int, val action: Int, val reason: Int, val code: Int,
    val name: String, val before: String, val after: String, val source: String, val message: String,
    val download: Long?, val disk: Long?, val current: Long, val total: Long,
)

/** Native pointers are confined to the IO owner, apart from answer and cancel. */
internal class NativeCalls(private val receive: (NativeEvent) -> Unit) {
    external fun discover(dir: ByteArray): Int
    external fun open(path: ByteArray): Long
    external fun query(handle: Long, kind: Int, name: ByteArray): Int
    external fun put(handle: Long, action: Int, name: ByteArray, version: ByteArray, source: ByteArray, options: ByteArray): Int
    external fun resolve(handle: Long): Long
    external fun execute(handle: Long, revision: Long): Int
    external fun cancel(handle: Long): Int
    external fun answer(handle: Long, yes: Boolean): Int
    external fun destroy(handle: Long)

    @Suppress("unused") // JNI callback on the calling IO thread
    private fun accept(
        kind: Int, stage: Int, flags: Int, action: Int, reason: Int, code: Int,
        name: ByteArray?, before: ByteArray?, after: ByteArray?, source: ByteArray?, message: ByteArray?,
        download: Long, disk: Long, current: Long, total: Long,
    ) {
        receive(NativeEvent(
            kind, Stage.entries.getOrElse(stage) { Stage.FAILED }, flags, action, reason, code,
            name?.decodeToString().orEmpty(), before?.decodeToString().orEmpty(), after?.decodeToString().orEmpty(),
            source?.decodeToString().orEmpty(), message?.decodeToString().orEmpty(),
            download.takeUnless { it == Long.MIN_VALUE }, disk.takeUnless { it == Long.MIN_VALUE }, current, total,
        ))
    }

    companion object {
        const val STAGE = 0
        const val CHANGE = 1
        const val PACKAGE = 2
        const val PROGRESS = 3
        const val LOG = 4
        const val PROBLEM = 5
        const val QUESTION = 6
        const val RESULT = 7
        const val BACKEND = 8
        const val CANCELLED = 4
        const val STALE = 5
    }
}
