import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import vm from 'node:vm';

const script = readFileSync(new URL('../../src/assets/browser-compat.js', import.meta.url), 'utf8');

/** 创建没有静态 parse 方法的 URL 构造器，模拟用户旧浏览器的能力。 */
function legacyUrl() {
  class LegacyURL extends URL {}
  Object.defineProperty(LegacyURL, 'parse', { configurable: true, writable: true, value: undefined });
  return LegacyURL;
}

test('旧浏览器可解析 OAuth 确认页并继续解析站内授权地址', () => {
  const LegacyURL = legacyUrl();
  vm.runInNewContext(script, { URL: LegacyURL });
  const origin = 'https://sso.example.com';
  const target = LegacyURL.parse('/#/authz/oauth2approve?oauth_approval=synthetic-ticket', origin);
  assert.equal(target.origin, origin);
  const route = LegacyURL.parse(target.hash.slice(1), origin);
  assert.equal(route.pathname, '/authz/oauth2approve');
  assert.equal(route.searchParams.get('oauth_approval'), 'synthetic-ticket');
  assert.equal(LegacyURL.parse('/sign/authz/oauth/v20/authorize', origin).origin, origin);
});

test('无效地址返回 null，外部地址保持其真实来源供调用方拒绝', () => {
  const LegacyURL = legacyUrl();
  vm.runInNewContext(script, { URL: LegacyURL });
  assert.equal(LegacyURL.parse('http://['), null);
  assert.equal(LegacyURL.parse('//other.example.com/path', 'https://sso.example.com').origin, 'https://other.example.com');
  assert.throws(() => LegacyURL.parse(), { name: 'TypeError' });
});

test('已有原生能力时不覆盖，兼容脚本重复加载也不替换实现', () => {
  const LegacyURL = legacyUrl();
  vm.runInNewContext(script, { URL: LegacyURL });
  const installed = LegacyURL.parse;
  vm.runInNewContext(script, { URL: LegacyURL });
  assert.equal(LegacyURL.parse, installed);
  const native = URL.parse;
  vm.runInNewContext(script, { URL });
  assert.equal(URL.parse, native);
});

test('页面在加载应用模块前加载兼容脚本，并带有缓存版本', () => {
  const html = readFileSync(new URL('../../src/index.html', import.meta.url), 'utf8');
  const compatibility = html.indexOf('assets/browser-compat.js?v=20261202-url-parse');
  assert.ok(compatibility > 0);
  assert.ok(compatibility < html.indexOf('assets/transform.js'));
});
