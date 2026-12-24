## Agent skills

### Issue tracker

GitHub Issues on `eoliphan/jacoco` via the `gh` CLI. See `docs/agents/issue-tracker.md`.

### Triage labels

Default five-role vocabulary (`needs-triage`, `needs-info`, `ready-for-agent`, `ready-for-human`, `wontfix`). See `docs/agents/triage-labels.md`.

### Domain docs

Single-context layout (`GLOSSARY.md` and `docs/adr/` at repo root). See `docs/agents/domain.md`.

### PR merge gate

Light post-review merge gate for agent-authored PRs (CI truth, scope hygiene, acceptance evidence, cross-PR order, blast-radius check). See `docs/agents/pr-merge-gate.md`.

## Fork & CI conventions

- `tia/main` is the fork integration branch (`master` mirrors `upstream/master` only).
- Fork workflow shell blocks in `.github/workflows/tia-ci.yml` and `.github/workflows/upstream-sync-check.yml` must pass `actionlint` (with `shellcheck`) and use `set -euo pipefail` for pipelines.
