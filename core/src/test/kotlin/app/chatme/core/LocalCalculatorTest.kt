package app.chatme.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LocalCalculatorTest {
    @Test fun evaluatesOperatorPrecedenceParenthesesUnaryAndDecimals() {
        assertEquals("14", LocalCalculator.prepare("2 + 3 * 4").result)
        assertEquals("20", LocalCalculator.prepare("(2 + 3) * 4").result)
        assertEquals("0.3", LocalCalculator.prepare("0.1 + 0.2").result)
        assertEquals("-8", LocalCalculator.prepare("(12.5 + 3.5) * -2 / 4").result)
        assertEquals("5", LocalCalculator.prepare("--5").result)
        assertEquals("-5", LocalCalculator.prepare("-(2 + 3)").result)
        assertEquals("0", LocalCalculator.prepare("0.1 + 0.2 - 0.3").result)
        assertEquals("0", LocalCalculator.prepare("-0.00").result)
        assertEquals("18", LocalCalculator.prepare("（12＋6）× 2 ÷ 2").result)
        assertEquals("0." + "3".repeat(34), LocalCalculator.prepare("1 / 3").result)
    }

    @Test fun legacyBinaryModeMatchesExistingContract() {
        val plan = LocalCalculator.prepareBinary("1", "/", "3")
        assertEquals("1 / 3", plan.normalizedExpression)
        assertEquals("0." + "3".repeat(34), plan.result)
        assertEquals("0.3", LocalCalculator.prepareBinary("0.1", "+", "0.2").result)
        assertEquals("0", LocalCalculator.prepareBinary("-0.00", "+", "0").result)
    }

    @Test fun rejectsInvalidExpressionsDivideByZeroAndBounds() {
        val invalid = listOf(
            "",
            "   ",
            "1 / 0",
            "10 / (3 - 3)",
            "(1 + 2",
            "1 + 2)",
            "1 + * 2",
            "1e9 + 1",
            ".5 + 1",
            "1. + 2",
            "1,000 + 2",
            "eval(1)",
            "1".repeat(17) + " + 1",
            "0." + "1".repeat(13) + " + 1",
            "(".repeat(35) + "1" + ")".repeat(35),
        )
        for (expr in invalid) {
            assertFailsWith<IllegalArgumentException>("Expected failure for: $expr") {
                LocalCalculator.prepare(expr)
            }
        }
    }
}
