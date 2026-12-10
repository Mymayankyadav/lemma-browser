// SPDX-License-Identifier: MPL-2.0
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

function staleJvmReferences(documentation, sources) {
  const table = documentation.match(/^### Focused regressions\r?\n\r?\n((?:\|[^\n]*\n)+)/m)?.[1];
  if (!table) throw new Error('B25 must retain its final-release regression table');
  const references = [...table.matchAll(/`((?:[A-Za-z_]\w*\.)?[A-Za-z_]\w*)`/g)].map(match => match[1]);
  if (!references.length) throw new Error('The regression table must cite JVM tests');
  const declared = Object.fromEntries(Object.entries(sources).map(([name, source]) => [
    name, new Set([...source.matchAll(/@Test\s+fun\s+(\w+)\s*\(/g)].map(match => match[1])),
  ]));
  return references.filter(reference => {
    const [owner, method] = reference.includes('.')
      ? reference.split('.') : ['PasskeyStepRunnerTest', reference];
    return !declared[owner]?.has(method);
  });
}

test('B25 final-release regression evidence names existing annotated JVM tests', async () => {
  const [documentation, passkeyTests, runnerTests] = await Promise.all([
    readFile(new URL('../../docs/current/B25.md', import.meta.url), 'utf8'),
    readFile(new URL('../../sample/src/test/java/org/lemma/browser/sample/PasskeyStepRunnerTest.kt', import.meta.url), 'utf8'),
    readFile(new URL('../../sample/src/test/java/org/lemma/browser/sample/StepRunnerTest.kt', import.meta.url), 'utf8'),
  ]);
  assert.deepEqual(staleJvmReferences(documentation, {
    PasskeyStepRunnerTest: passkeyTests,
    StepRunnerTest: runnerTests,
  }), [], 'Every JVM test cited in the B25 regression table must exist and carry @Test');
});
