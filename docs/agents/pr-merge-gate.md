# PR Merge Gate

Light post-review merge gate for agent-authored pull requests that already completed local verification, independent code review (such as `open-code-review-delegate`), and CI.

Use this gate to verify properties that per-branch reviews miss. Do not repeat a full line-by-line code review unless the PR skipped independent review or carries unresolved review findings; in those cases, send the PR through full review first.

## Steps

Run every step in order for each candidate PR (or batch of open PRs).

### 1. Verify CI truth

Check the PR's status on its current head SHA (`gh pr view <n> --json headRefOid,statusCheckRollup` and job logs when needed).

- Confirm every required check passed on the latest commit.
- Confirm CI compiled and checked the modules or files actually modified by the PR rather than only unrelated default modules.
- Confirm CI tested the PR against the current tip of `origin/<integration-branch>` (note if the base branch moved after CI ran and whether shared build, CI, or threshold files changed).
- Confirm conditional or matrix steps executed their real targets instead of passing through a skip branch.
- Confirm negative or fail-closed checks (such as lint, format, license, or coverage gates) ran cleanly.

### 2. Check branch, review, and scope hygiene

Inspect the PR metadata, reviews, comments, and file list (`gh pr view <n> --json baseRefName,title,body,files,reviews,comments,reviewDecision`, plus GraphQL `reviewThreads` or `pull_request_read` for unresolved threads).

- Confirm zero unresolved PR review threads remain and that independent review (such as `open-code-review-delegate` or human review) ran; if skipped or unresolved, stop and route the PR to full review first.
- Confirm the PR targets the repo's integration branch.
- Confirm the PR links its issue (`Closes #<n>` or equivalent) when implementing a tracked issue.
- Confirm the diff contains no scratch outputs, temporary directories, or local tool artifacts.
- Confirm all files referenced by build or CI config are tracked in git rather than hidden locally by `.gitignore`.
- Confirm test-only, benchmark-only, spec-only, or doc-only tickets contain zero production changes.

### 3. Spot-check acceptance criteria

When the PR implements a tracked issue, read the issue and match each acceptance criterion to evidence in the diff, CI output, or PR body.

- Every criterion must map to observable evidence (a test, report, command output, or tracked artifact).
- If an issue requires recorded measurements or verification records in the PR body or beside a spec, confirm they are present and complete.
- Confirm no test assertion, verifier check, or coverage floor was weakened to achieve a green build.

### 4. Check cross-PR order and collisions

When multiple PRs are open against the same integration branch, inspect them together before merging the first one.

- Flag overlapping files across open PRs and decide merge order up front.
- When a PR changes shared CI workflows, build configuration, or quality floors, merge it in a deliberate order and re-verify remaining open PRs against the updated integration branch.

### 5. Scale inspection by blast radius

Classify the PR as a **two-way door** or a **one-way door**:

- **Two-way door** (isolated tests, benchmarks, documentation, standalone specs): if Steps 1 through 4 pass with no red flags, mark the PR ready to merge.
- **One-way door or high blast radius** (build or reactor configuration, CI workflows, core runtime or concurrency code, bytecode or persistence formats, public APIs or SPIs, enforced quality thresholds): inspect the risky surface directly before merging. Verify default-mode isolation, backward compatibility, failure visibility, and lock or lifecycle invariants.

## Stop conditions (red flags)

Hold the PR immediately if any of these appear:

- A required CI step skipped, ran against stale code, or silently ignored a missing suite.
- A coverage floor, lint rule, verifier flag, or test assertion was relaxed without explicit issue authorization.
- A test or workflow depends on an untracked or gitignored file that exists only in a local worktree.
- Unrelated or out-of-scope production changes entered the diff.
- A high-blast-radius change lacks targeted inspection of its failure modes.

## Verdict format

Every evaluated PR ends with one explicit verdict:

- **`MERGE`**: Steps 1 through 5 passed, no red flags, safe to merge in the stated order.
- **`HOLD`**: Blocked on pending CI, merge-order dependency, or a human decision.
- **`REWORK`**: Failed a step or triggered a red flag; cite the exact file, line, issue criterion, or CI run.

Report a concise summary table with: PR number, head SHA, door type (`two-way` or `one-way`), CI truth status, merge-order notes, and verdict.

If the gate catches a gap or friction that belongs earlier in the workflow (`implement`, `open-code-review-delegate`, or `pr`), add a short **Upstream process notes** section so the finding can be fed back into those skills.

## Repo configuration

Update this section when copying this doc to another repository.

- **Integration branch**: `tia/main` (`master` mirrors `upstream/master` only).
- **High-blast-radius paths**: `pom.xml`, `org.jacoco.build/pom.xml`, `.github/workflows/`, `org.jacoco.doc/self-coverage/`, `org.jacoco.core/src/`, `org.jacoco.agent.rt/src/`.
- **Conditional CI steps to confirm executed**: `org.jacoco.tia.test`, `formal-specs`, `self-coverage-check`, `workflow-lint`, and `heavy-verification` (when modifying `org.jacoco.benchmarks/**`, `jcstress`, or `pitest`).
