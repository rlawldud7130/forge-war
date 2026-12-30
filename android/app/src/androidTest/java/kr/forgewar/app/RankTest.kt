package kr.forgewar.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RankTest {
    @Test fun waitsOnlyAtTheHighestLevelBeforeTheThirdStar() {
        fun waiting(level: Int?, stars: Int) = ResourceReader.Rank(level, stars).waiting
        assertEquals(listOf(true, true, false, false, false),
            listOf(waiting(null, 2), waiting(100, 0), waiting(99, 2), waiting(null, 3), waiting(100, 3)))
    }
}
