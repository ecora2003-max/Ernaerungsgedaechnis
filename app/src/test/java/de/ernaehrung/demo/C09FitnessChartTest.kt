package de.ernaehrung.demo

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import de.ernaehrung.demo.data.fitness.*
import de.ernaehrung.demo.ui.DemoTheme
import de.ernaehrung.demo.ui.c09.LocalC09Enabled
import de.ernaehrung.demo.ui.c09.fitness.C09BodyPeriod
import de.ernaehrung.demo.ui.screens.BodyRawScatter
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class C09FitnessChartTest {
    @get:Rule val compose = createComposeRule()

    @Test fun halfYearWindowsRemainAdjacentAcrossLeapDayAndMonthEnds() {
        val anchor = LocalDate.of(2024, 8, 31)
        val current = C09BodyPeriod.HALF_YEAR.window(anchor, 0)
        val preceding = C09BodyPeriod.HALF_YEAR.window(anchor, 1)
        assertEquals(LocalDate.of(2024, 3, 1), current.start)
        assertEquals(anchor, current.endInclusive)
        assertEquals(LocalDate.of(2023, 9, 1), preceding.start)
        assertEquals(current.start.minusDays(1), preceding.endInclusive)
    }

    @Test fun knownZeroAndExcludedReadingAreInspectableAndUnknownIsNotPlotted() {
        val first = LocalDate.of(2026, 6, 10)
        val last = first.plusDays(2)
        fun observation(id: String, day: LocalDate, value: String?, excluded: Boolean = false) =
            BodyRawObservation(id, BodyMeasurementInput(BodyMetric.WEIGHT, value, day.toString(),
                method = BodyMethod.SCALE, device = "Testwaage", excludedFromTrend = excluded))
        val series = BodyRawSeries(BodyRawMeasure(BodyMetric.WEIGHT, null, "kg"), listOf(
            observation("zero", first, "0,00"),
            observation("missing", first.plusDays(1), null),
            observation("excluded", last, "73,20", true)), null)
        compose.setContent {
            CompositionLocalProvider(LocalC09Enabled provides true) {
                DemoTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        BodyRawScatter(series, first, last, null) {}
                    }
                }
            }
        }
        compose.onNodeWithTag("body_plot_count_WEIGHT__kg")
            .assertTextEquals("Rohmesspunkte · 2 darstellbar · 1 unbekannt")
        val next = compose.onNodeWithTag("c09_body_next_point_WEIGHT__kg")
        val previous = compose.onNodeWithTag("c09_body_previous_point_WEIGHT__kg")
        val point = compose.onNodeWithTag("c09_body_point_WEIGHT__kg")
        previous.assertIsNotEnabled()
        next.performScrollTo().performClick()
        point.assertTextEquals("$first · 0,00 kg")
        next.performScrollTo().performClick().assertIsNotEnabled()
        point.assertTextEquals("$last · 73,20 kg · vom Trend ausgeschlossen")
        previous.performScrollTo().performClick()
        point.assertTextEquals("$first · 0,00 kg")
    }
}
