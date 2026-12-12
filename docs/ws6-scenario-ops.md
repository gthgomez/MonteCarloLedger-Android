# Scenario operations: "afford this?" and "what if my paycheck is late?" (WS6)

General-purpose purchase / delayed-paycheck comparisons for Android, mirroring the Python
engine's `decisions.simulate_purchase` and `decisions.simulate_paycheck_delay`.

## API

`com.montecarlo.ledger.scenario.ScenarioOps` (contract semantics only — no forecast math):

| Function | Meaning |
|---|---|
| `simulatePurchase(amountCents, date, inputs)` | baseline scenario vs. the same scenario plus one dated expense |
| `simulatePaycheckDelay(days, inputs)` | baseline scenario vs. the earliest in-window income moved `days` later |
| `applyPurchase(scenario, amountCents, date)` | the purchase scenario mutation alone |
| `applyPaycheckDelay(scenario, days)` | the delay scenario mutation alone |

Each `simulate*` call (a) builds the current scenario with
`adoption.ContractScenarioBridge.build`, (b) applies the mutation, (c) runs **both** scenarios
through `contract.ContractRunner`, and (d) returns `baseline` / `withPurchase` (or `delayed`) /
`change`, where each headline carries `safeToSpendCents`, `projectedLowPointCents`,
`projectedLowPointDate`, `probabilityNegativePpm` and `firstNegativeDate`, and `change` carries the
same fields as modified-minus-baseline (`firstNegativeDateShiftDays` is null unless both scenarios
have a first-negative date, so "appeared"/"disappeared" is never encoded as a zero).

`scenario.ScenarioComparisonText` formats those values for the UI (`ui/ScenarioWhatIfCard.kt`, shown
at the top of the Forecast tab). `MainViewModel` holds the canonical scenario inputs produced by the
latest `DashboardDeriver` derivation, so a hypothetical is always measured against the scenario on
screen.

## Scenario mutations and Python parity

**Purchase** requires a positive amount in cents and a date in
`[asOf, asOf + horizonDays)`. An invalid date would otherwise disappear during expansion,
making the two plans look identical. The UI can present the supported date range from the
validation error.

Both runs retain the original simulation parameters. Only the one proposed expense skips
variation and consumes no random draw. Kotlin marks the new event in memory so an existing
bill with the same date, label and amount still receives its own variation. Scenario JSON
cannot supply this instruction. Python and Web identify the fixed event by its input position.

The forecast should compare the resulting scheduled low and spending estimate against zero.
A lower spending estimate alone does not mean a purchase exceeds the available amount.

**Shared purchase check.** The Python/Web test
`tests/test_cross_surface_household.py::test_purchase_comparison_is_fixed_and_matches_web`
at `d31acc63` and Android's
`ScenarioOpsTest.keepsBothVariableBillsAndTheExactPurchaseOnTheirOriginalDrawStream`
use $1,000 on December 1, 2026, a monthly $100 bill on the 15th, and a $250 purchase on
December 20. Over 60 days with 200 runs, seed 7, ±10% bill variation, zero reserve and no
surprises, the scheduled low falls from $800 to $550. The estimated amount falls from $788
to $538. Accidentally turning off all bill variation yields $800 and $550 for both measures.

**Same-day order.** After recurrence expansion, product forecasts apply income, then spending
including debt, then adjustments. Events within a group are compared by Unicode code point
name, signed cents and category before variation. This keeps the seeded draws aligned with
the Python and Web builders. Raw scenarios still use date, sequence and input index.

**Paycheck delay.** The Android ledger, Python `build_scenario` and Web `evaluateIncomeDelay`
target the first scheduled paycheck in the forecast. A posted deposit stays on its actual
date. With no paycheck, the app reports that the comparison is unavailable. A zero-day delay
is a no-op on Android.

Android excludes the original occurrence and moves its amount once. A January 20 paycheck
delayed by 25 days arrives on February 14. February 20 and March 20 retain their usual
amounts and dates. The shifted paycheck keeps priority over income already on its new date.
If it leaves the forecast window, it contributes nothing in that window.

## Python parity harness

Run in the Python repository with the project installed. This fixture starts on January 1,
2026 with $2,000, a monthly $1,500 bill on the 10th and $1,000 income on the 20th.

```python
import json
from datetime import date, timedelta
from monte_carlo_ledger.contract import run_scenario, run_scenario_with_fixed_events

SIM = {
    "runs": 500, "seed": 42,
    "income_variation_min": -8, "income_variation_max": 8,
    "expense_variation_min": 0, "expense_variation_max": 0,
    "surprise_probability_ppm": 150000, "surprise_check_interval_days": 14,
    "surprise_amount_min": 2000, "surprise_amount_max": 15000,
    "quantile_num": 1, "quantile_den": 10, "reserve_cents": 0,
}

EVENTS = [
    {"date": "2026-01-10", "amount_cents": -150000, "type": "expense", "name": "Rent"},
    {"date": "2026-01-20", "amount_cents": 100000, "type": "income", "name": "Paycheck"},
    {"date": "2026-02-10", "amount_cents": -150000, "type": "expense", "name": "Rent"},
    {"date": "2026-02-20", "amount_cents": 100000, "type": "income", "name": "Paycheck"},
    {"date": "2026-03-10", "amount_cents": -150000, "type": "expense", "name": "Rent"},
    {"date": "2026-03-20", "amount_cents": 100000, "type": "income", "name": "Paycheck"},
]

BASELINE = {
    "contract_version": "1.2", "scenario_id": "ws6-parity", "as_of": "2026-01-01",
    "starting_balance_cents": 200000, "horizon_days": 90,
    "events": EVENTS, "simulation": SIM,
}

WITH_PURCHASE = json.loads(json.dumps(BASELINE))
WITH_PURCHASE["events"].append(
    {"date": "2026-01-15", "amount_cents": -20000, "type": "expense", "name": "Planned purchase"}
)

DELAYED = json.loads(json.dumps(BASELINE))
incomes = sorted((e for e in DELAYED["events"] if e["type"] == "income"), key=lambda e: e["date"])
incomes[0]["date"] = (date.fromisoformat(incomes[0]["date"]) + timedelta(days=25)).isoformat()

for label, scenario in (("baseline", BASELINE), ("with_purchase", WITH_PURCHASE), ("delayed", DELAYED)):
    if label == "with_purchase":
        result = run_scenario_with_fixed_events(scenario, {len(EVENTS)})
    else:
        result = run_scenario(scenario)
    print(label, json.dumps({"forecast": result["forecast"], "risk": result["risk"]}, sort_keys=True))
```

Observed output of the harness above (wrapped for width; the run prints the complete forecast and
risk blocks):

```
baseline {"forecast": {"ending_balance_cents": 50000, "first_negative_date": "2026-03-10",
    "minimum_balance_cents": -50000, "minimum_balance_date": "2026-03-10"},
  "risk": {"ending_balance_p10_cents": 25439, "ending_balance_p50_cents": 42179,
    "ending_balance_p90_cents": 57212, "minimum_balance_p10_cents": -70343,
    "minimum_balance_p50_cents": -56677, "minimum_balance_p90_cents": -43000,
    "negative_balance_probability_ppm": 1000000, "projected_low_point_cents": -50000,
    "safe_to_spend_cents": -70343}}
with_purchase {"forecast": {"ending_balance_cents": 30000, "first_negative_date": "2026-02-10",
    "minimum_balance_cents": -70000, "minimum_balance_date": "2026-03-10"},
  "risk": {"ending_balance_p10_cents": 5439, "ending_balance_p50_cents": 22179,
    "ending_balance_p90_cents": 37212, "minimum_balance_p10_cents": -90343,
    "minimum_balance_p50_cents": -76677, "minimum_balance_p90_cents": -63000,
    "negative_balance_probability_ppm": 1000000, "projected_low_point_cents": -70000,
    "safe_to_spend_cents": -90343}}
delayed {"forecast": {"ending_balance_cents": 50000, "first_negative_date": "2026-02-10",
    "minimum_balance_cents": -100000, "minimum_balance_date": "2026-02-10"},
  "risk": {"ending_balance_p10_cents": 25439, "ending_balance_p50_cents": 42179,
    "ending_balance_p90_cents": 57212, "minimum_balance_p10_cents": -113696,
    "minimum_balance_p50_cents": -100000, "minimum_balance_p90_cents": -100000,
    "negative_balance_probability_ppm": 1000000, "projected_low_point_cents": -100000,
    "safe_to_spend_cents": -113696}}
```

The purchase deltas implied by those runs (`-20000` for both `minimum_balance_p10_cents` and
`safe_to_spend_cents`, `0` for the probability) and the delay delta (`-43353` safe-to-spend) match
the earlier, more detailed harness run to the cent.

`ScenarioOpsTest.purchaseComparisonMatchesThePythonReferenceNumbers` and
`ScenarioOpsTest.paycheckDelayComparisonMatchesThePythonReferenceNumbers` assert exactly those
numbers against the **Android** pipeline — `ContractScenarioBridge` recurrences → `ContractRunner` →
`ScenarioOps`. The Android fixture reaches the same in-window events (rent 1/10, 2/10, 3/10;
paycheck 1/20, 2/20, 3/20) with no ordering ties, so the canonical ordering and the RNG draw stream
are identical to Python's materialized event list, and the simulation parameters are the ones
Python's `decisions.DEFAULT_SIM` resolves to (`runs 500`, `seed 42`, income ±8%, expense 0%,
surprises on).

`ScenarioOpsTest.purchaseDatedOnTheAsOfDayShiftsEverySimulatedTroughByExactlyTheAmount`
repeats the purchase with ±10% bill variation and the proposed expense on January 1.
The baseline 10th percentile is −$813.02. It becomes −$1,013.02 after the $200 purchase.

## Scope and limitations

- Match the inputs, calibrated ranges, horizon and seed before comparing results across
  platforms. The Python CLI defaults can differ from an Android household’s settings.
- Comparisons require a live canonical forecast. When new inputs replace that forecast
  or it becomes unavailable, the ViewModel clears previous results. A retained forecast
  remains useful as history only.
- The Android bridge includes projected debt payments in cash flow. A hypothetical
  purchase leaves the debt repayment schedule unchanged.
