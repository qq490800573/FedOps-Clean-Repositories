const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const ts = require('typescript');
const source = fs.readFileSync(require.resolve('../src/config/links.ts'), 'utf8');
const compiled = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.CommonJS } }).outputText;

for (const origin of ['http://210.109.52.27:30080', 'https://fedops.example.org', 'http://localhost:8010']) {
  test(`production navigation stays on ${origin}`, () => {
    const exports = {};
    vm.runInNewContext(compiled, {
      exports,
      URL,
      window: { location: { origin } },
      process: { env: { NODE_ENV: 'production' } },
    });
    assert.equal(exports.HOME, `${origin}/fedops/`);
    assert.equal(exports.CONSOLE, `${origin}/fedops/console/task`);
    assert.equal(exports.REGISTRY, `${origin}/fedops/console/registry`);
    for (const link of [exports.DOCS, exports.BLOG, exports.NEWS, exports.doc('getting-started/')]) {
      assert.equal(new URL(link).searchParams.get('fedops_origin'), origin);
    }
    assert.equal(
      new URL(
        exports.contentLink('blog/example/', '?fedops_origin=https://wrong.example', '#section')
      ).searchParams.get('fedops_origin'),
      origin
    );
  });
}

test('explicit deployment overrides do not redirect the brand', () => {
  const exports = {};
  vm.runInNewContext(compiled, {
    exports,
    URL,
    window: {
      location: { origin: 'https://local.example' },
      __FEDOPS_CONFIG__: {
        consoleUrl: 'https://console.example/task',
        registryUrl: 'https://console.example/registry',
      },
    },
    process: { env: { NODE_ENV: 'production' } },
  });
  assert.equal(exports.HOME, 'https://local.example/fedops/');
  assert.equal(exports.CONSOLE, 'https://console.example/task');
  assert.equal(exports.REGISTRY, 'https://console.example/registry');
});
