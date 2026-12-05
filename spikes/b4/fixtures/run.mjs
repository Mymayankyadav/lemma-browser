// SPDX-License-Identifier: MPL-2.0
import { createFixtureServer } from './server.mjs';

createFixtureServer().listen(8766, '127.0.0.1', () => {
  process.stdout.write('B4 fixtures ready at http://127.0.0.1:8766\n');
});
