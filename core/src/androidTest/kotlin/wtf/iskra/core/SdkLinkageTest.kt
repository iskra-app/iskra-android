package wtf.iskra.core

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.runner.RunWith
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * SDK линкуется и отвечает (docs/PROMPT.md, 20, этап 1). На JVM хоста это не проверить: в артефакте
 * только `.so` под ABI Android. Проверяем ревизию стабильной сборки Android.
 */
@RunWith(AndroidJUnit4::class)
class SdkLinkageTest {
    @Test
    fun sdkLoadsAndMatchesPinnedAndroidCommit() {
        val commit = MatrixSdk.commit()
        assertTrue(MatrixSdk.isExpectedCommit(commit), "SDK $commit, ожидается ${MatrixSdk.EXPECTED_COMMIT}")
    }
}
