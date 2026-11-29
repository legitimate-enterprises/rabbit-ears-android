package android.database

/**
 * The platform's exception, which the unit tests' android.jar stubs without its message; the
 * bundled driver throws it with SQLite's result code and words, which the replica reads.
 */
open class SQLException(message: String?, cause: Throwable?) : RuntimeException(message, cause) {
    constructor() : this(null, null)

    constructor(message: String?) : this(message, null)
}
