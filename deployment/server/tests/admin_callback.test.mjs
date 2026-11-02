/** 验证实际发布的 CAS 桥接页能够保留票据，并拒绝外部跳转参数。 */
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { runInNewContext } from 'node:vm';

const html = readFileSync(new URL('../../../maxkey-web-frontend/maxkey-web-mgt-ng/public/passport/trust/auth/index.html', import.meta.url), 'utf8');
const script = html.match(/<script>([\s\S]*?)<\/script>/)[1];

/** 在无浏览器网络能力的沙箱中执行真实桥接脚本并取得最终跳转。 */
function redirectFrom(href) {
  let destination;
  runInNewContext(script, {
    URL,
    window: { location: { href, replace: value => { destination = value; } } }
  });
  return destination;
}

test('CAS ticket survives the query-to-hash transition', () => {
  assert.equal(redirectFrom('https://sso.voion.com/maxkey-mgt/passport/trust/auth/?ticket=ST-a%2Bb%26c'),
    '/maxkey-mgt/#/passport/trust/auth?ticket=ST-a%2Bb%26c');
});

test('provider service and external redirect cannot change the destination', () => {
  assert.equal(redirectFrom('https://login.example.test:8443/maxkey-mgt/passport/trust/auth/?ticket=ST-test&service=https://example.invalid/&redirect=https://example.invalid/'),
    '/maxkey-mgt/#/passport/trust/auth?ticket=ST-test');
});

test('missing tickets return to the fixed management login', () => {
  assert.equal(redirectFrom('https://sso.voion.com/maxkey-mgt/passport/trust/auth/'),
    '/maxkey-mgt/#/passport/login');
});

test('direct index requests retain the management prefix', () => {
  assert.equal(redirectFrom('https://login.example.test/maxkey-mgt/passport/trust/auth/index.html?ticket=ST-test'),
    '/maxkey-mgt/#/passport/trust/auth?ticket=ST-test');
});
