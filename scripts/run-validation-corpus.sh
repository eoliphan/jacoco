#!/usr/bin/env bash
#
# Dynamically discovers all eligible JaCoCo validation modules for a target
# bytecode version, executes them with strict JVM verification (-Xverify:all)
# with method-entry probes both off and on, verifies standard coverage
# equivalence and zero unexpected omissions, and publishes the corpus report.
#
set -euo pipefail

bytecode_version="25"
out_dir=""
skip_verifier_compile="false"

for arg in "$@"; do
  case "$arg" in
    --bytecode-version=*)
      bytecode_version="${arg#--bytecode-version=}"
      ;;
    --out-dir=*)
      out_dir="${arg#--out-dir=}"
      ;;
    --skip-verifier-compile)
      skip_verifier_compile="true"
      ;;
    *)
      echo "ERROR: Unknown argument: $arg" >&2
      echo "Usage: $0 [--bytecode-version=25] [--out-dir=PATH] [--skip-verifier-compile]" >&2
      exit 2
      ;;
  esac
done

if [ -z "$out_dir" ]; then
  out_dir="org.jacoco.tia.test/target/validation-corpus-jdk${bytecode_version}"
fi

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$repo_root"

verifier_classes="org.jacoco.tia.test/target/classes"
verifier_class_file="${verifier_classes}/org/jacoco/tia/validation/ValidationCorpusVerifier.class"

if [ "$skip_verifier_compile" != "true" ] || [ ! -f "$verifier_class_file" ]; then
  ./mvnw -V -B -e test-compile -Ptia-fork \
    -pl org.jacoco.tia.test -am \
    -Djacoco.skip=true
fi

rm -rf "$out_dir"
mkdir -p "$out_dir/off-surefire" "$out_dir/on-surefire" "$out_dir/off-coverage" "$out_dir/on-coverage"
out_dir_abs="$(cd "$out_dir" && pwd)"

if ! modules="$(java -cp "$verifier_classes" \
  org.jacoco.tia.validation.ValidationCorpusVerifier discover \
  --repo-root="$repo_root" \
  --bytecode-version="$bytecode_version" 2> "${out_dir_abs}/discovery-errors.txt")"; then
  cat "${out_dir_abs}/discovery-errors.txt" >&2
  {
    echo "### Validation corpus discovery failed (bytecode ${bytecode_version})"
    echo ""
    echo '```'
    cat "${out_dir_abs}/discovery-errors.txt"
    echo '```'
  } > "${out_dir_abs}/validation-corpus-summary.md"
  exit 1
fi
rm -f "${out_dir_abs}/discovery-errors.txt"

if [ -z "$modules" ]; then
  echo "ERROR: No eligible validation modules discovered for bytecode.version=${bytecode_version}" >&2
  exit 1
fi

IFS=',' read -r -a module_list <<< "$modules"

printf '%s\n' "${module_list[@]}" > "${out_dir_abs}/discovered-modules.txt"

clean_module_surefire_reports() {
  local mod
  for mod in "${module_list[@]}"; do
    rm -rf "${repo_root}/${mod}/target/surefire-reports"
  done
}

collect_module_surefire_reports() {
  local dest_root="$1"
  local mod
  for mod in "${module_list[@]}"; do
    local src_dir="${repo_root}/${mod}/target/surefire-reports"
    local dest_dir="${dest_root}/${mod}"
    mkdir -p "$dest_dir"
    if [ -d "$src_dir" ]; then
      local xml
      shopt -s nullglob
      for xml in "${src_dir}"/TEST-*.xml; do
        cp "$xml" "$dest_dir/"
      done
      shopt -u nullglob
    fi
  done
}

echo "=== Validation corpus pass 1/2: entryProbes=false (bytecode ${bytecode_version}, -Xverify:all) ==="
clean_module_surefire_reports
./mvnw -V -B -e test -Ptia-fork \
  -pl "$modules" -am \
  -Djacoco.skip=true \
  -Dbytecode.version="$bytecode_version" \
  -Djvm.args="-Xverify:all" \
  -Djacoco.validation.entryprobes=false \
  -Djacoco.validation.coverage.dir="${out_dir_abs}/off-coverage"
collect_module_surefire_reports "${out_dir_abs}/off-surefire"

echo "=== Validation corpus pass 2/2: entryProbes=true (bytecode ${bytecode_version}, -Xverify:all) ==="
clean_module_surefire_reports
./mvnw -V -B -e test -Ptia-fork \
  -pl "$modules" -am \
  -Djacoco.skip=true \
  -Dbytecode.version="$bytecode_version" \
  -Djvm.args="-Xverify:all" \
  -Djacoco.validation.entryprobes=true \
  -Djacoco.validation.coverage.dir="${out_dir_abs}/on-coverage"
collect_module_surefire_reports "${out_dir_abs}/on-surefire"

echo "=== Verifying corpus completeness and standard coverage equivalence ==="
java -cp "$verifier_classes" \
  org.jacoco.tia.validation.ValidationCorpusVerifier verify \
  --repo-root="$repo_root" \
  --bytecode-version="$bytecode_version" \
  --off-surefire-root="${out_dir_abs}/off-surefire" \
  --on-surefire-root="${out_dir_abs}/on-surefire" \
  --off-coverage-dir="${out_dir_abs}/off-coverage" \
  --on-coverage-dir="${out_dir_abs}/on-coverage" \
  --report-out="${out_dir_abs}/validation-corpus-report.md" \
  --summary-out="${out_dir_abs}/validation-corpus-summary.md"
