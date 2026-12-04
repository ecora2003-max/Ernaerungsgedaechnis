package de.ernaehrung.demo

import de.ernaehrung.demo.ui.screens.workoutPacePerKilometre
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorkoutPaceTest {
    @Test fun paceUsesOneSessionsDecimalMinutesAndMetresAndRoundsOnlyTheResult() {
        assertEquals("5:02 min/km", workoutPacePerKilometre("20.1", "4000"))
        assertEquals("5:22 min/km", workoutPacePerKilometre("21.5", "4001"))
        assertEquals("6:00 min/km", workoutPacePerKilometre("5.999", "1000"))
        assertEquals("unter 1 s/km", workoutPacePerKilometre("0.001", "1000"))
    }

    @Test fun missingOrNonpositiveValuesDoNotProducePace() {
        for (invalid in listOf(null, "0.000", "-1", "unbekannt")) {
            assertNull(workoutPacePerKilometre(invalid, "1000"))
            assertNull(workoutPacePerKilometre("6", invalid))
        }
    }
}
