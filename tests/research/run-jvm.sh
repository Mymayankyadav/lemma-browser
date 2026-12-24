#!/usr/bin/env bash
# SPDX-License-Identifier: MPL-2.0
# Compile and run research's JVM tests with an existing Gradle distribution and a JDK.
set -euo pipefail

if (( $# < 1 || $# > 2 )); then
    echo 'Usage: bash tests/research/run-jvm.sh /path/to/gradle-8.13 [/path/to/java]' >&2
    exit 2
fi

gradle_lib=$(cd "$1/lib" && pwd)
b38_java=${2:-java}
if [[ "$b38_java" == */* ]]; then
    b38_java=$(cd "$(dirname "$b38_java")" && pwd)/$(basename "$b38_java")
fi
cd "$(dirname "$0")/../.."
work_dir=$(mktemp -d "${RESEARCH_TEST_TMPDIR:-/tmp}/lemma-research-jvm.XXXXXX")
trap 'rm -rf -- "$work_dir"' EXIT

classpath_jars=(
    "$gradle_lib"/kotlin-stdlib-*.jar "$gradle_lib"/annotations-*.jar
    "$gradle_lib"/junit-4*.jar "$gradle_lib"/hamcrest-core-*.jar
)
for jar in "${classpath_jars[@]}"; do
    if [[ ! -r "$jar" ]]; then
        echo "Missing bundled test library $jar" >&2
        exit 2
    fi
done
printf -v test_classpath '%s:' "${classpath_jars[@]}"
test_classpath=${test_classpath%:}

research=browser-shell/research/src/main/java/org/lemma/browser/shell/research
fixture_root=browser-shell/src/test/java/org/lemma/browser/shell/research
test_sources=("$fixture_root"/*.kt)
recipe_tests=(tests/research/kotlin/org/lemma/browser/lookups/*Test.kt)
probe_tests=(tests/research/kotlin/org/lemma/browser/guard/*Test.kt)
test_classes=()
for source in "$fixture_root"/*Test.kt; do
    class=${source##*/}
    test_classes+=("org.lemma.browser.shell.research.${class%.kt}")
done
for source in "${recipe_tests[@]}"; do
    class=${source##*/}
    test_classes+=("org.lemma.browser.lookups.${class%.kt}")
done
for source in "${probe_tests[@]}"; do
    class=${source##*/}
    test_classes+=("org.lemma.browser.guard.${class%.kt}")
done

# Android's generated IDs are the only SDK types referenced by these entry-point tests.
node --input-type=module - "$research/ResearchEntryPoints.kt" browser-shell/src/main/res/values/research.xml "$work_dir/R.kt" <<'B38_RESOURCES'
import { readFileSync, writeFileSync } from 'node:fs';

const [entryPoints, strings, output] = process.argv.slice(2);
const names = new Set([...readFileSync(entryPoints, 'utf8').matchAll(/\bR\.string\.([a-z0-9_]+)/g)].map(match => match[1]));
const resourceText = readFileSync(strings, 'utf8');
const generated = [...names].map((name, index) => {
  if (!resourceText.includes('<string name="' + name + '"')) throw new Error('Unknown research string ' + name);
  return 'const val ' + name + ' = ' + (index + 1);
});
writeFileSync(output, 'package org.lemma.browser.shell\nobject R { object string {\n' + generated.join('\n') + '\n} }\n');
B38_RESOURCES

"$b38_java" "-Djava.io.tmpdir=$work_dir" -cp "$gradle_lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -jvm-target 17 -classpath "$test_classpath" -d "$work_dir/classes" \
    rules/src/main/kotlin/org/lemma/browser/rules/*.kt \
    agent/{DriveStep,DriveRulePolicy,OwnedWriteFence,RequestApprovalLease,StepRunner}.kt \
    agent/tabs/*.kt agent/approval/*.kt agent/classify/DriveClassifier.kt agent/classify/ProviderOrigins.kt \
    agent/media/MediaSource.kt \
    secure-fill/src/main/kotlin/{SecureFill,SecureFillRun}.kt \
    lookups/src/main/kotlin/org/lemma/browser/lookups/PublicResearchPolicy.kt \
    lookups/src/main/kotlin/org/lemma/browser/lookups/PublicResearchAccess.kt \
    lookups/src/main/kotlin/org/lemma/browser/lookups/PublicResearchReadRoutes.kt \
    lookups/src/main/kotlin/org/lemma/browser/lookups/PublicResearchReadPermit.kt \
    lookups/src/main/kotlin/org/lemma/browser/lookups/PublicResearchRecipeSession.kt \
    lookups/src/recipes/kotlin/org/lemma/browser/lookups/{SiteRecipe,RecipeSession}.kt \
    guard-extension/guard/src/policy/kotlin/org/lemma/browser/guard/DrivePolicy.kt \
    browser-shell/research/gecko/src/debug/kotlin/org/lemma/browser/guard/ResearchCookiePage.kt \
    "$research"/{ResearchContractAdapter,ResearchEntryPoints,ResearchModels,ResearchRunController,ResearchSafety,ResearchSetupDraft,ResearchReportNavigation,LineResearchRun}.kt \
    "$work_dir/R.kt" "${test_sources[@]}" "${recipe_tests[@]}" "${probe_tests[@]}"

"$b38_java" -Djava.awt.headless=true \
    -cp "$work_dir/classes:$test_classpath:browser-shell/src/test/resources:rules/src/main/resources" \
    org.junit.runner.JUnitCore "${test_classes[@]}"
