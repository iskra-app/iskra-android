package wtf.iskra.core

/**
 * Что за SDK лежит в приложении.
 *
 * Стабильные выпуски Android и Apple могут выходить с соседних ревизий Rust.
 * Каждый клиент сверяет загруженную библиотеку со своей ревизией (docs/PROMPT.md, 2.2).
 */
object MatrixSdk {
    /** Ревизия matrix-rust-sdk в sdk-android 2026.12.21 из Maven Central. */
    const val EXPECTED_COMMIT = "0b5a3e131fd3ea1ab707f39b9e39266ac6842e96"

    /**
     * Коммит библиотеки, которая на самом деле загрузилась, — сокращённый (`0b5a3e131`), каким его
     * отдаёт сам SDK. Первый вызов грузит нативный код.
     */
    fun commit(): String = org.matrix.rustcomponents.sdk.sdkGitSha()

    /** Сокращённый хеш из бинарного файла должен совпасть с началом полного. */
    fun isExpectedCommit(commit: String = commit()): Boolean =
        commit.length >= MIN_SHORT_SHA && EXPECTED_COMMIT.startsWith(commit)

    private const val MIN_SHORT_SHA = 7
}
