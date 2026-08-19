# Compliance coverage measurement

`analyze.py` turns the unit-test coverage reports into a measured split between
compliance-critical and non-critical code. Coverage is attributed per function
(Python, via AST) or per method (Java, via JaCoCo), and `classify.json` maps each
unit to a bucket:

| Bucket | Meaning |
|---|---|
| `CC-AUTH` | authentication/authorization, JWT handling, credentials |
| `CC-MONEY` | transaction validation and money movement |
| `CC-LEDGER` | ledger integrity: reads, caches, ledger polling, transaction records |
| `CC-PII` | customer PII and account data persistence |
| `NC` | everything else: UI rendering, health probes, telemetry, bootstrap, load generation |

A unit with no entry in `classify.json` falls back to its file's or class's
`default` bucket. An unclassified Java class is an error rather than a silent
`NC`, so new classes have to be bucketed deliberately.

The `unit-tests` workflow runs this on every pull request and writes the tables
to the job summary. To reproduce locally:

```sh
# Python services
export REPO=$PWD
export COVERAGE_RCFILE=$REPO/tools/coverage/.coveragerc
mkdir -p "$REPO/coverage-out"
for svc in accounts/userservice accounts/contacts frontend loadgenerator; do
  name=$(basename "$svc")
  (cd "src/$svc" && uv sync --all-groups
   # exit code 5 means no tests collected, which is itself a measured result
   uv run --with 'pytest>=7.4,<9' --with 'coverage[toml]>=7.6,<8' coverage run -m pytest
   uv run --with 'coverage[toml]>=7.6,<8' coverage json \
     -o "$REPO/coverage-out/cov_$name.json")
done

# Java services
./mvnw -B verify

python3 tools/coverage/analyze.py --csv coverage-out/per_unit_coverage.csv
```

Services without a `tests/` directory are still measured (all lines uncovered)
so that their code stays in the denominator. A module with no tests produces no
`jacoco.exec`, so the workflow reports it from the compiled classes with the
JaCoCo CLI instead — see the `java` job.

## Gates

`gates.json` records the minimum line coverage each service must keep, as a
percentage of critical and of total lines. CI enforces it:

```sh
python3 tools/coverage/analyze.py --gates tools/coverage/gates.json
```

The minimums are the levels actually measured after the targeted tests landed,
floored to a whole percent — they are a ratchet against regression, not a
target. Adding uncovered code to a gated service lowers its percentage and
fails the job, so cover it or raise the coverage elsewhere in the same change.
Raise a minimum when coverage improves; lowering one needs a reason in the PR.
A gated service whose report goes missing fails too, rather than passing by
being absent from the aggregate.

Services are listed once they have tests. `ledgermonolith` and `frontend` are
still at 0% and are gated by their own stacks, so they are deliberately absent
here rather than pinned at 0.
