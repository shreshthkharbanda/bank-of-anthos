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
