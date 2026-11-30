"""A source-only rehearsal across one composite plan/version key in two synthetic sheets."""
if __package__:
    from .source_event_links import source_keys
else:
    from source_event_links import source_keys


def check_source_plan_links(sheets, headers):
    plan_key = ("Plan_ID", "Version")
    plans, unused_plans = source_keys(sheets, headers, "Plan", plan_key, plan_key)
    demands, unused_demands = source_keys(sheets, headers, "Bedarf", ("Bedarf_ID", "Plan_ID", "Plan_Version"),
                                         ("Bedarf_ID",))
    plan_versions = set(plans)
    referenced = {(plan_id, version) for _, plan_id, version in demands}
    if not referenced <= plan_versions:
        raise ValueError("Bedarf.Plan_ID,Plan_Version: unresolved source plan version reference")
    return {
        "source_reference": "Bedarf.(Plan_ID, Plan_Version) -> Plan.(Plan_ID, Version)",
        "plan_versions": len(plans),
        "linked_demands": len(demands),
        "referenced_plan_versions": len(referenced),
        "unreferenced_plan_versions": len(plan_versions - referenced),
        "uninterpreted_nonempty_cells": {"Plan": unused_plans, "Bedarf": unused_demands},
    }


def example_plan_sheets(headers):
    records = {
        "Plan": [{"Plan_ID": "synthetic-plan-A", "Version": version} for version in ("01", "1")],
        "Bedarf": [{"Bedarf_ID": "synthetic-demand-A", "Plan_ID": "synthetic-plan-A", "Plan_Version": "01"},
                   {"Bedarf_ID": "synthetic-demand-B", "Plan_ID": "synthetic-plan-A", "Plan_Version": "1"}],
    }
    return {name: {"headers": headers[name], "rows": [[row.get(k) for k in headers[name]] for row in rows]}
            for name, rows in records.items()}
