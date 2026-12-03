"""Read the geometry of the actual catalog swipes for the optional recording pair."""
import re


def read_scroll_inputs(lines, directions, display_size, bottom_anchor):
    rows = iter(line.split("\t") for line in lines)
    screen = None
    if display_size is not None:
        size = re.fullmatch(r"(?:Physical size: )?(\d+)x(\d+)(?:\nOverride size: (\d+)x(\d+))?", display_size)
        if not size:
            raise ValueError("Missing or ambiguous Android display size for catalog geometry")
        screen = tuple(map(int, size.groups()[2:] if size[3] else size.groups()[:2]))

    def coordinates(prefix, size):
        row = next(rows, [])
        values = row[len(prefix):]
        if (row[:len(prefix)] != prefix or len(values) != size
                or not all(re.fullmatch(r"[0-9]{1,10}", value) for value in values)):
            raise ValueError("Missing or invalid catalog scroll geometry: " + " ".join(prefix))
        numbers = [int(value) for value in values]
        if max(numbers) > 2_147_483_647:
            raise ValueError("Catalog input coordinate exceeds the Android integer range")
        return numbers

    def check_rect(rect):
        left, top, right, bottom = rect
        if left >= right or top >= bottom:
            raise ValueError("Empty catalog scroll rectangle")
        if screen is not None and (right > screen[0] or bottom > screen[1]):
            raise ValueError("Catalog scroll rectangle outside the measured display")

    def require_overlap(rect, viewport):
        if (max(rect[0], viewport[0]) >= min(rect[2], viewport[2])
                or max(rect[1], viewport[1]) >= min(rect[3], viewport[3])):
            raise ValueError("Catalog anchor outside the observed scroll viewport")

    def anchor(prefix, label):
        rect = coordinates([*prefix, label], 4)
        check_rect(rect)
        return {"label": label, "bounds": rect}

    start_anchor = anchor(["heading"], "Deine Arbeitsbereiche")
    for direction, target_label in (("down", bottom_anchor), ("up", "Katalog")):
        observed = directions[direction]
        swipes = []
        for attempt in range(1, observed["gestures"] + 1):
            values = coordinates(["swipe", direction, str(attempt)], 9)
            viewport, vector, steps = values[:4], values[4:8], values[8]
            check_rect(viewport)
            left, top, right, bottom = viewport
            x1, y1, x2, y2 = vector
            if (not (left <= x1 < right and left <= x2 < right and top <= y1 < bottom and top <= y2 < bottom)
                    or steps < 1 or (y1 <= y2 if direction == "down" else y1 >= y2)):
                raise ValueError("Invalid catalog swipe vector or steps")
            swipes.append({"viewport": viewport, "coordinates": vector, "steps": steps})
        require_overlap(start_anchor["bounds"], swipes[0]["viewport"])
        observed["startAnchor"] = start_anchor
        observed["swipes"] = swipes
        start_anchor = anchor(["reached", direction], target_label)
        require_overlap(start_anchor["bounds"], swipes[-1]["viewport"])
        observed["reachedTarget"] = start_anchor
    if next(rows, None) is not None:
        raise ValueError("Unexpected trailing catalog scroll geometry")


def compare_scroll_inputs(recorded, control):
    """Compare inputs separately from timings and reached-target geometry."""
    result = {}
    for direction in ("down", "up"):
        first, second = (leg["directions"][direction] for leg in (recorded, control))
        differences = []
        if first["startAnchor"] != second["startAnchor"]:
            differences.append("startAnchor")
        if first["gestures"] != second["gestures"]:
            differences.append("gestureCount")
        for field in ("viewport", "coordinates", "steps"):
            if any(a[field] != b[field] for a, b in zip(first["swipes"], second["swipes"])):
                differences.append(field)
        result[direction] = {
            "status": "UNGLEICHE_EINGABE" if differences else "GLEICHE_EINGABE",
            "differences": differences,
            "recordedIntervalNs": first["markerIntervalNs"],
            "controlIntervalNs": second["markerIntervalNs"],
        }
    return result
