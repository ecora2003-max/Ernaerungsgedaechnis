package de.ernaehrung.demo.ui.c09.planning

import android.os.Bundle
import androidx.compose.runtime.saveable.listSaver
import de.ernaehrung.demo.data.local.BaseUnit
import de.ernaehrung.demo.data.local.PlanEntryInput
import de.ernaehrung.demo.data.local.PlanKind

/** Preserve editable positions, including nullable amounts and preparation links, across a report reload. */
internal val c09PlanDraftSaver = listSaver<List<PlanEntryInput>, Bundle>(
    save = { entries -> entries.map { entry ->
        Bundle().apply {
            putString("key", entry.key)
            putString("date", entry.date)
            putString("kind", entry.kind.name)
            putString("unit", entry.unit.name)
            putString("product", entry.productVersionId)
            putString("recipe", entry.recipeVersionId)
            entry.amount?.let { putLong("amount", it) }
            putString("preparation", entry.preparationKey)
            putString("label", entry.label)
            putString("position", entry.positionId)
        }
    } },
    restore = { rows -> rows.map { row ->
        PlanEntryInput(requireNotNull(row.getString("key")), requireNotNull(row.getString("date")),
            PlanKind.valueOf(requireNotNull(row.getString("kind"))), row.getString("product"), row.getString("recipe"),
            if (row.containsKey("amount")) row.getLong("amount") else null,
            BaseUnit.valueOf(requireNotNull(row.getString("unit"))), row.getString("preparation"),
            row.getString("label"), row.getString("position"))
    } }
)
