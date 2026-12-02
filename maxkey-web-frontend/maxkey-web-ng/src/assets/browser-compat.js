/**
 * 在应用模块启动前补齐旧浏览器缺少的 URL.parse，避免认证成功后在授权续接处中断。
 * 保留原生实现；旧内核仍使用标准 URL 构造器解析并保留来源校验所需的字段。
 */
(function installUrlParseCompatibility() {
  if (typeof URL.parse === 'function') return;

  Object.defineProperty(URL, 'parse', {
    configurable: true,
    writable: true,
    /**
     * 解析绝对或相对地址，格式无效时按 URL.parse 的约定返回 null。
     * @param {string} input 待解析的地址。
     * @param {string|URL} [base] 相对地址使用的基准。
     * @returns {URL|null} 标准地址对象或 null。
     */
    value: function parse(input, base) {
      if (arguments.length === 0) throw new TypeError('URL.parse requires an input');
      try {
        return new URL(input, base);
      } catch {
        return null;
      }
    }
  });
})();
